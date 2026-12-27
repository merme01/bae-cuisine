package app.toque.core.machine

import app.toque.core.i18n.tr
import app.toque.core.i18n.trKey
import app.toque.core.protocol.BoardCodec
import app.toque.core.protocol.ConnectCodec
import app.toque.core.protocol.Direction
import app.toque.core.protocol.MccProtocolException
import app.toque.core.protocol.Operation
import app.toque.core.protocol.Telemetry
import app.toque.core.protocol.hex

interface Clock {
    fun nowMs(): Long
}

object MonotonicClock : Clock {
    override fun nowMs(): Long = System.nanoTime() / 1_000_000L
}

enum class LinkState(private val fr: String) {
    OFFLINE(trKey("Base non connectée")),
    ARMING(trKey("Connexion…")),
    READY(trKey("Prête")),
    LOST(trKey("Connexion perdue"));

    val label: String get() = tr(fr)
}

enum class JobState { STARTING, RUNNING, STOPPING, PAUSED, FINISHED, ABORTED }

enum class PauseReason(private val fr: String) {
    USER(trKey("En pause")),
    LID(trKey("Couvercle ouvert")),
    SAFETY(trKey("Interrompu par sécurité"));

    val label: String get() = tr(fr)
}

enum class FaultCode {
    COMM_LOST, WRITE_FAILED, TRANSPORT_FAILED, BOARD_ERROR, STOP_TIMEOUT, UNEXPECTED_MOTION, UNEXPECTED_HEAT,
}

data class Fault(val code: FaultCode, val message: String, val boardCode: Int = 0)

class Verdict private constructor(val ok: Boolean, val violations: List<Violation>) {
    val message: String get() = violations.joinToString("\n") { it.message }
    fun has(code: String): Boolean = violations.any { it.code == code }

    companion object {
        val OK = Verdict(true, emptyList())
        fun refuse(v: List<Violation>) = if (v.isEmpty()) OK else Verdict(false, v)
        fun refuse(code: String, message: String) = Verdict(false, listOf(Violation(code, message)))
    }
}

enum class EventType {
    JOB_STARTED, JOB_PAUSED, JOB_RESUMED, PHASE_CHANGED, JOB_FINISHED, JOB_ABORTED,
    LID_OPENED, LID_CLOSED, FAULT, FAULT_CLEARED, LINK_CHANGED, TURBO_END,
}

data class MachineEvent(val type: EventType, val message: String)

class ControllerConfig(
    /** Âge maximal d'un échantillon pour autoriser un démarrage. */
    val freshMs: Long = 800,
    /** Au-delà, la liaison est considérée perdue et tout s'arrête. */
    val staleMs: Long = 1_500,
    /** Échantillons valides consécutifs exigés avant d'autoriser une commande. */
    val armingSamples: Int = 3,
    /** Délai maximal pour observer l'arrêt du moteur après un STOP. */
    val stopTimeoutMs: Long = 8_000,
    /** Après ce délai en STOP, un moteur ou une chauffe encore actifs déclenchent une alerte. */
    val unexpectedGraceMs: Long = 8_000,
    /** Une pause plus longue annule le programme. */
    val pauseMaxMs: Long = 10 * 60_000L,
    /** Un retard d'ordonnanceur ne fait jamais avancer le minuteur de plus que ceci. */
    val maxTickGapMs: Long = 500,
    /** Montée progressive de la vitesse : un niveau toutes les… (0 = vitesse demandée directement). */
    val rampStepMs: Long = 0,
    /** … et quand le contenu est chaud (≥ 60 °C), pour limiter les projections. */
    val hotRampStepMs: Long = 250,
    /** Montée progressive à chaud (désactivable dans les réglages). */
    val hotRamp: Boolean = true,
    /** Exiger le capteur du bol (bit NTC) avant tout démarrage. */
    val requireBowl: Boolean = false,
    /**
     * Durée d'absence du bol au terme de laquelle la présomption de contenu chaud est levée : le
     * retrait a emporté le contenu. Une trame isolée ne suffit pas, le bit du bol pouvant sauter.
     */
    val bowlAbsentClearMs: Long = 1_000,
    /** Sonde du bol déjà vue en vie (mémorisé). */
    val probeSeen: Boolean = false,
    /** Remise à zéro de la balance : attente après la demande, durée de poids stable exigée, abandon. */
    val tareDelayMs: Long = 900,
    val tareSteadyMs: Long = 800,
    val tareGiveUpMs: Long = 10_000,
)

/** Écart toléré pour un poids « stable » (la balance compte de 5 en 5 g). */
private const val STEADY_G = 5
/** « Le même poids, autant que la balance puisse en juger » : tolérance de comparaison, en grammes. */
private const val TARE_SAME_G = 15

/**
 * Cœur de pilotage. Un seul fil d'exécution doit l'appeler (voir [MachineLoop]).
 *
 * Corrige les défauts de l'appli d'origine relevés par l'analyse du SDK :
 *  - les préconditions (couvercle, erreurs, fraîcheur) sont vérifiées AVANT chaque démarrage ;
 *  - une liaison muette ou une écriture en échec arrêtent tout (l'original les ignorait) ;
 *  - un STOP est confirmé par un échantillon reçu APRÈS lui avant tout redémarrage ou
 *    changement de sens (l'original pouvait enchaîner STOP puis START sans trame d'arrêt) ;
 *  - les alertes sont verrouillées jusqu'à acquittement ; rien ne redémarre tout seul.
 */
class MachineController(
    private val clock: Clock,
    var config: ControllerConfig = ControllerConfig(),
    /** Protocole de la base pilotée. Le Connect reste le défaut. */
    private val codec: BoardCodec = ConnectCodec,
) {
    var listener: ((MachineEvent) -> Unit)? = null

    private val parser = codec.newRxParser()
    private val frameBuffer = ArrayList<ByteArray>(4)

    var latest: Telemetry? = null
        private set
    private var latestAtMs = Long.MIN_VALUE / 4
    private var seq = 0L

    var link = LinkState.OFFLINE
        private set
    private var armingCount = 0
    var fault: Fault? = null
        private set
    var transportName = ""
    var transportUp = false
        private set

    private var job: ActiveJob? = null
    private var turboStartedAt: Long? = null
    /** La sonde du bol a déjà donné une température. */
    var probeSeen = config.probeSeen
        private set
    /**
     * Contenu potentiellement chaud, faute de mesure exploitable (cf. [BoardCodec.temperatureReliable]).
     * Toujours faux sur le Connect, dont la sonde répond. Cf. [updateHeatPresumption].
     *
     * **Armé d'emblée** sur une base dont la mesure ne dit rien : au démarrage de Bae, le bol a pu être
     * chauffé par l'appli d'origine, ou par Bae avant un plantage. Une température inconnue ne vaut
     * jamais « froid » : il faut avoir *constaté* le retrait du bol pour la lever.
     */
    var contentMayBeHot = !codec.temperatureReliable
        private set
    /**
     * Une tare envoyée à la base a-t-elle pu **effacer du contenu** de la lecture ?
     *
     * Une tare déplace le zéro de la balance : le contenu présent à cet instant disparaît des lectures
     * suivantes. La carte du Connect pèse déjà net et garde elle-même ce décalage, si bien que le
     * contrôleur n'a aucune référence à corriger : 800 g de soupe, un appui sur « Zéro » pour peser un
     * ajout, et le net retombe à 0 g sur un bol plein. Un tel zéro est **fabriqué**, pas mesuré : il ne
     * prouve rien, et la règle de chauffe à vide doit alors se taire comme devant n'importe quel poids
     * inconnu ([LoadState]) — jamais refuser sur une ignorance, surtout sans chemin de confirmation.
     *
     * Armé seulement quand la tare a pu cacher quelque chose, c'est-à-dire quand le net d'avant n'était
     * **pas** établi comme sous le seuil : tarer un bol déjà vide n'efface rien, et la protection reste
     * entière pour la séquence qui compte (« Zéro » sur un bol vide, puis chauffe sans rien verser).
     *
     * Rien ne le désarme avant un redémarrage de l'appli : la carte garde son décalage et aucune mesure
     * ne vient le contredire. C'est le sens d'erreur sûr — la règle se tait plutôt que de refuser à
     * tort — et la protection reste, partout, plus forte qu'avant, où elle n'existait que sur une route.
     */
    private var tareMayHideContents = false
    /**
     * Ce que le zéro de la carte cache, en grammes, cumulé sur les tares que **l'application** a
     * demandées — elle les demande toutes, `tarePending` est le seul chemin. La carte pèse net et
     * garde elle-même son décalage ; l'application peut donc le tenir en parallèle et reconstituer
     * un poids absolu, au lieu de subir son ignorance. Ajouté seulement une fois la tare
     * **constatée** (cf. [observeTare]), jamais sur la seule intention.
     */
    private var tareOffsetG = 0
    /** Lecture stable juste avant la tare envoyée, et l'instant de l'envoi. `null` hors fenêtre. */
    private var tareSentNet: Int? = null
    private var tareSentAt: Long? = null
    private var tarePending = false
    private var tareAskedAt: Long? = null
    /** Début de l'absence du bol en cours, pour ne pas lever la présomption sur une trame isolée. */
    private var bowlAbsentSince: Long? = null
    /** Dernière lecture stable bol posé : ce que le bol pesait avant qu'on le retire. */
    private var lastWeightWithBowl: Int? = null
    /** La même, figée au début de l'absence en cours. */
    private var weightBeforeRemoval: Int? = null
    /**
     * Poids qu'avait le bol quand son retrait a levé la présomption de contenu chaud ; `null` quand
     * aucune levée n'est en attente de vérification. Cf. [updateHeatPresumption].
     */
    private var clearedAtWeight: Int? = null
    /** Poids stable : les capteurs sont sous le robot, un doigt sur l'écran ou le couvercle qu'on ferme pèsent aussi. */
    private var steadyWeight = 0
    private var steadySince = 0L

    private var lastWire: Setting = Setting.STOP
    private var stopSinceMs: Long? = null
    private var rampLevel = 0
    private var rampAtMs = 0L
    private var lastLidOpen = false

    var txFrames = 0L
        private set
    var rxFrames = 0L
        private set
    var lastTxHex = ""
        private set

    private class Barrier(val afterSeq: Long, val sinceMs: Long)

    private inner class ActiveJob(var spec: JobSpec, now: Long) {
        var state = JobState.STARTING
        var phaseIndex = 0
        var phaseElapsed = 0L
        var totalElapsed = 0L
        var lastUpdate = now
        var barrier: Barrier? = Barrier(seq, now)
        var waitingStop: Barrier? = null
        var pauseReason: PauseReason? = null
        var pausedAt = 0L
        var endReason = ""
        var everStarted = false

        val phase: Phase get() = spec.phases[phaseIndex]
        val active: Boolean get() = state == JobState.STARTING || state == JobState.RUNNING || state == JobState.PAUSED
        val ended: Boolean get() = state == JobState.FINISHED || state == JobState.ABORTED
    }

    /** Un programme ou un Turbo est en cours (y compris en pause ou en arrêt). */
    val busy: Boolean
        get() {
            val j = job
            return turboStartedAt != null || (j != null && !j.ended)
        }

    // ------------------------------------------------------------------ réception

    fun onBytes(data: ByteArray, length: Int = data.size) {
        frameBuffer.clear()
        parser.feed(data, length, frameBuffer)
        for (frame in frameBuffer) onFrame(frame)
    }

    val invalidFrames: Long get() = parser.invalidFrames
    val discardedBytes: Long get() = parser.discardedBytes

    private fun onFrame(raw: ByteArray) {
        val t = try {
            codec.decodeRx(raw)
        } catch (e: MccProtocolException) {
            return
        }
        val now = clock.nowMs()
        seq++
        rxFrames++
        latest = t
        latestAtMs = now
        if (t.bowlPresent && t.actualTemperature > 0) probeSeen = true
        updateHeatPresumption(t, now)
        if (Math.abs(t.weight - steadyWeight) > STEADY_G) {
            steadyWeight = t.weight
            steadySince = now
        }
        observeTare(t, now)

        when (link) {
            LinkState.OFFLINE, LinkState.LOST -> {
                armingCount = 1
                setLink(LinkState.ARMING)
            }
            LinkState.ARMING -> {
                armingCount++
                if (armingCount >= config.armingSamples && t.motorStopped && !t.heaterOn) setLink(LinkState.READY)
            }
            LinkState.READY -> Unit
        }

        if (t.lidOpen != lastLidOpen) {
            lastLidOpen = t.lidOpen
            if (t.lidOpen) {
                emit(EventType.LID_OPENED, tr("Couvercle ouvert"))
                onLidOpened(now)
            } else {
                emit(EventType.LID_CLOSED, tr("Couvercle fermé"))
            }
        }

        if (t.errorDetected && fault?.code != FaultCode.BOARD_ERROR) {
            raiseFault(FaultCode.BOARD_ERROR, codec.errorMessage(t.errorCode), t.errorCode)
        }

        val since = stopSinceMs
        if (since != null && now - since > config.unexpectedGraceMs) {
            if (t.motorOn || t.actualRpm > 0) {
                if (fault?.code != FaultCode.UNEXPECTED_MOTION)
                    raiseFault(FaultCode.UNEXPECTED_MOTION, tr("Le moteur tourne alors qu'il devrait être arrêté. Coupez l'interrupteur principal."))
            } else if (t.heaterOn) {
                if (fault?.code != FaultCode.UNEXPECTED_HEAT)
                    raiseFault(FaultCode.UNEXPECTED_HEAT, tr("La chauffe reste active alors qu'elle devrait être coupée. Coupez l'interrupteur principal."))
            }
        }
    }

    private fun onLidOpened(now: Long) {
        turboStartedAt = null
        val j = job ?: return
        if (j.state == JobState.RUNNING || j.state == JobState.STARTING) pauseJob(j, PauseReason.LID, now)
    }

    // ------------------------------------------------------------------ transport

    fun onTransportUp(name: String) {
        transportName = name
        transportUp = true
        parser.reset()
    }

    fun onTransportDown(reason: String) {
        val wasUp = transportUp
        transportUp = false
        parser.reset()
        bowlAbsentSince = null
        lastWeightWithBowl = null
        weightBeforeRemoval = null
        clearedAtWeight = null
        // Après une coupure on ne sait plus rien : même expression qu'à la construction de
        // [contentMayBeHot]. Sans cela, un bol chaud retiré (présomption levée), une liaison qui
        // saute et revient, puis le bol reposé plein : le réarmement est sauté (`bowlAbsentSince` a
        // été remis à zéro) et le Turbo serait accordé sur un contenu bouillant.
        contentMayBeHot = contentMayBeHot || !codec.temperatureReliable
        if (link != LinkState.OFFLINE) setLink(LinkState.OFFLINE)
        if (wasUp && (job?.active == true || turboStartedAt != null))
            raiseFault(FaultCode.TRANSPORT_FAILED, tr("Liaison interrompue : %s", reason))
    }

    fun onWriteFailed(reason: String) {
        raiseFault(FaultCode.WRITE_FAILED, tr("Impossible d'envoyer les commandes : %s", reason))
    }

    // ------------------------------------------------------------------ émission

    /** À appeler toutes les ~100 ms : met à jour l'état et renvoie la trame à émettre. */
    fun tick(): ByteArray {
        val now = clock.nowMs()
        if ((link == LinkState.READY || link == LinkState.ARMING) && now - latestAtMs > config.staleMs) {
            setLink(LinkState.LOST)
            if (job?.active == true || turboStartedAt != null)
                raiseFault(FaultCode.COMM_LOST, tr("Plus de réponse de la base moteur : tout est arrêté"))
        }
        updateTurbo(now)
        updateJob(now)
        updateTare(now)

        val wire = applyRamp(desiredSetting(), now)
        if (wire.isRest) {
            if (stopSinceMs == null) stopSinceMs = now
        } else {
            stopSinceMs = null
        }
        armHeatIfUnreliable(wire)
        val tare = tarePending
        val frame = codec.encodeTx(
            wire.operation, wire.speed, wire.temperatureLevel, wire.direction, tare,
            program = wire.program, smartTemperatureLevel = wire.smartTemperatureLevel,
        )
        tarePending = false
        // Tare réellement partie : jusqu'à ce qu'on ait constaté ce que la carte en a fait, un net nul
        // peut n'être que le zéro qu'elle vient de déplacer.
        if (tare) {
            tareSentNet = steadyWeight
            tareSentAt = clock.nowMs()
            if (!load().verifiedEmpty) tareMayHideContents = true
        }
        lastWire = wire
        txFrames++
        lastTxHex = hex(frame)
        return frame
    }

    /** Trame d'arrêt immédiate (fermeture, plantage). */
    fun stopFrame(): ByteArray = codec.stopFrame(lastWire.direction)

    private fun stopSetting() = Setting(Operation.STOP, 0, 0, lastWire.direction)

    private fun desiredSetting(): Setting {
        if (fault != null || link != LinkState.READY) return stopSetting()
        if (turboStartedAt != null) return Programs.turboSetting()
        val j = job ?: return stopSetting()
        if (j.state != JobState.RUNNING || j.waitingStop != null) return stopSetting()
        val s = j.phase.setting
        return if (s.isRest) Setting(Operation.STOP, 0, 0, s.direction) else s
    }

    private fun applyRamp(target: Setting, now: Long): Setting {
        if (target.isRest || target.operation == Operation.TURBO || target.speed == 0) {
            rampLevel = target.speed
            rampAtMs = now
            return target
        }
        // La présomption compte autant qu'une mesure : sur une base qui ment au repos, une montée en
        // vitesse brusque dans un contenu peut-être bouillant est exactement ce que la rampe évite.
        val step = if (heat().hot) (if (config.hotRamp) config.hotRampStepMs else 0L) else config.rampStepMs
        if (step <= 0) {
            rampLevel = target.speed
            rampAtMs = now
            return target
        }
        val sameMotion = lastWire.operation == target.operation && lastWire.direction == target.direction && lastWire.speed > 0
        if (!sameMotion) rampLevel = 0
        if (target.speed <= rampLevel) {
            rampLevel = target.speed
            rampAtMs = now
            return target
        }
        if (rampLevel == 0 || now - rampAtMs >= step) {
            rampLevel++
            rampAtMs = now
        }
        return target.copy(speed = rampLevel)
    }

    // ------------------------------------------------------------------ commandes

    private fun fresh(now: Long): Boolean = latest != null && now - latestAtMs <= config.freshMs

    private fun baseChecks(now: Long): List<Violation> {
        val v = ArrayList<Violation>(2)
        val t = latest
        when {
            link == LinkState.OFFLINE -> v += Violation("offline", tr("Base moteur non connectée"))
            link == LinkState.LOST -> v += Violation("lost", tr("Connexion à la base perdue"))
            link == LinkState.ARMING -> v += Violation("arming", tr("Connexion en cours, patientez"))
        }
        if (fault != null) v += Violation("fault", tr("Acquittez d'abord l'alerte : %s", fault!!.message))
        if (t == null || !fresh(now)) {
            if (v.isEmpty()) v += Violation("stale", tr("Pas de mesure récente de la base"))
            return v
        }
        if (t.lidOpen) v += Violation("lid", tr("Fermez et verrouillez le couvercle"))
        if (t.errorDetected) v += Violation("board_error", codec.errorMessage(t.errorCode))
        if (config.requireBowl && !t.bowlPresent) v += Violation("bowl", tr("Bol non détecté"))
        return v
    }

    /**
     * Présomption de contenu chaud sur une base dont la température ment au repos.
     *
     * Inerte dès que la base mesure vraiment ([BoardCodec.temperatureReliable]) : le Connect sort ici
     * à la première ligne et rien de ce qui suit ne le concerne.
     *
     * Elle ne se lève que sur un retrait du bol **constaté dans la durée** : le retrait emporte le
     * contenu chaud avec lui. Elle se réarme si le bol revient en pesant ce qu'il pesait en partant,
     * car il n'a alors pas été vidé — soulever un bol plein et le reposer ne refroidit rien.
     */
    private fun updateHeatPresumption(t: Telemetry, now: Long) {
        if (codec.temperatureReliable) return
        if (!t.bowlPresent) {
            val since = bowlAbsentSince ?: now.also {
                bowlAbsentSince = it
                weightBeforeRemoval = lastWeightWithBowl
            }
            if (now - since >= config.bowlAbsentClearMs && contentMayBeHot) {
                contentMayBeHot = false
                clearedAtWeight = weightBeforeRemoval
            }
            return
        }
        if (bowlAbsentSince != null) {
            // Le bol revient. S'il pèse ce qu'il pesait en partant, il n'a pas été vidé. Un poids
            // **déjà nul** avant le retrait ne prouve rien : un bol qui ne pesait rien revient
            // forcément « au même poids », vidé ou non. On ne réarme que sur une comparaison qui a
            // un sens.
            val before = clearedAtWeight
            // Au **retour**, c'est bien la lecture instantanée qui sert : [steadyWeight] n'est remis
            // à jour qu'après cet appel et vaudrait encore le poids « bol absent », ce qui raterait
            // le réarmement.
            if (before != null && before > TARE_SAME_G && Math.abs(t.weight - before) <= TARE_SAME_G)
                contentMayBeHot = true
            clearedAtWeight = null
            weightBeforeRemoval = null
        }
        bowlAbsentSince = null
        // Le poids **établi**, pas la lecture instantanée : les jauges de contrainte et le bit du bol
        // ne changent pas au même instant, et la trame prise au moment où le bol commence à se
        // soulever peut lire bien en deçà du poids réel. Comparée telle quelle, elle ferait rater le
        // réarmement — une fausse négation, c'est-à-dire le mauvais sens.
        lastWeightWithBowl = steadyWeight
        if (t.heaterOn || t.targetTemperatureLevel > 0 || t.actualTemperature >= Limits.HOT_C) contentMayBeHot = true
    }

    /** Même présomption, armée dès la commande : la chauffe est demandée avant d'être constatée. */
    private fun armHeatIfUnreliable(wire: Setting) {
        if (!codec.temperatureReliable && wire.temperatureLevel > 0) contentMayBeHot = true
    }

    /** Ce que l'on sait de la chaleur du contenu : la mesure, et la présomption quand elle ment. */
    private fun heat(): HeatState = HeatState(latest?.actualTemperature, contentMayBeHot)

    /** Jamais de chauffe à l'aveugle : sans bol, ou avec une sonde dont on n'a encore jamais vu de mesure. */
    /**
     * Ce que la carte a fait de la tare qu'on vient de lui envoyer. On le **constate**, on ne le
     * suppose pas, et c'est ce constat qui rend le poids de nouveau exploitable.
     *
     * Une fois la lecture redevenue stable : retombée à zéro, la carte a taré, et ce qu'elle cache
     * est exactement le net d'avant — il s'ajoute à [tareOffsetG] et le poids absolu redevient
     * calculable. Inchangée, elle a ignoré la demande, donc rien n'a été effacé. Tout autre poids :
     * quelque chose a bougé entretemps, et l'ignorance reste honnête.
     *
     * **Le bol doit être présent.** Sans lui, la balance du Connect lit ≈ −1650 g, ce qu'aucune des
     * deux branches ne confondrait avec un zéro ; la condition est là pour que cela reste vrai si
     * la lecture à vide changeait.
     */
    private fun observeTare(t: Telemetry, now: Long) {
        val sentAt = tareSentAt ?: return
        val before = tareSentNet ?: return
        if (!t.bowlPresent) { tareSentAt = null; tareSentNet = null; return }
        if (now - sentAt < config.tareSteadyMs || now - steadySince < config.tareSteadyMs) return
        tareSentAt = null
        tareSentNet = null
        val w = steadyWeight
        when {
            // Rien à remettre à zéro : la demande n'a rien pu effacer.
            Math.abs(before) <= TARE_SAME_G -> tareMayHideContents = false
            // Demande ignorée : la lecture n'a pas bougé.
            Math.abs(w - before) <= TARE_SAME_G -> tareMayHideContents = false
            // La carte a taré : ce qu'elle cache, c'est le net d'avant.
            Math.abs(w) <= TARE_SAME_G -> {
                tareOffsetG += before
                tareMayHideContents = false
            }
            else -> Unit   // autre chose a bougé : on reste dans l'ignorance
        }
    }

    /**
     * Ce que l'on sait de la charge du bol, pour la règle de chauffe à vide.
     *
     * Le poids n'est rendu que si la balance **dit elle-même** qu'elle va bien : `scaleState` vaut
     * `"normal"`. Une cellule de pesée en panne ou débranchée répond `"not_available"` avec un poids
     * de 0, et la croire rendrait le robot incapable de chauffer quoi que ce soit, pour toujours, en
     * annonçant « le bol est vide » — ce qui envoie chercher le problème au mauvais endroit. En
     * `"overload"` ou `"calibration"`, la valeur n'est pas non plus une mesure de ce qu'il y a dans
     * le bol. Dans tous ces cas, et sans aucun échantillon, [LoadState.UNKNOWN] : la règle se tait
     * plutôt que de refuser sur une ignorance.
     */
    private fun load(): LoadState {
        val t = latest ?: return LoadState.UNKNOWN
        return if (t.scaleState == "normal") LoadState.net(t.weight + tareOffsetG) else LoadState.UNKNOWN
    }

    /**
     * Le même poids, pour la seule règle de chauffe à vide : une tare qui a pu effacer du contenu rend le
     * net inexploitable **pour elle** (cf. [tareMayHideContents]). Les autres lecteurs du poids —
     * affichage, suivi des ajouts, alerte de surcharge — ne sont pas concernés : ils ne concluent pas
     * « le bol est vide » d'un zéro.
     */
    private fun loadForDryHeat(): LoadState = if (tareMayHideContents) LoadState.UNKNOWN else load()

    /** Refus de démarrer une chauffe sur un bol mesuré vide. Vide quand rien n'est à reprocher. */
    private fun dryHeatCheck(): List<Violation> =
        SafetyPolicy.checkDryHeatStart(loadForDryHeat())?.let { listOf(it) } ?: emptyList()

    private fun probeCheck(): List<Violation> {
        val t = latest ?: return emptyList()
        if (!t.bowlPresent) return listOf(Violation("bowl", tr("Bol non détecté")))
        // Bol froid : la base envoie 0 °C. On n'autorise la chauffe qu'une fois la sonde vue en vie (bol tiède).
        if (t.actualTemperature <= 0 && !probeSeen)
            return listOf(Violation("probe", tr("Sonde de température jamais vérifiée : verse de l'eau chaude dans le bol, la température doit s'afficher.")))
        return emptyList()
    }

    fun startJob(spec: JobSpec): Verdict {
        val now = clock.nowMs()
        val j = job
        if (j != null && !j.ended) return Verdict.refuse("busy", tr("Un programme est déjà en cours"))
        if (turboStartedAt != null) return Verdict.refuse("busy", tr("Turbo en cours"))
        val v = ArrayList(baseChecks(now))
        v += SafetyPolicy.checkJob(spec, heat(), codec)
        if (spec.phases.any { it.setting.heated }) { v += probeCheck(); v += dryHeatCheck() }
        if (v.isNotEmpty()) return Verdict.refuse(v)
        job = ActiveJob(spec, now)
        return Verdict.OK
    }

    fun pause(): Verdict {
        val j = job ?: return Verdict.refuse("idle", tr("Aucun programme"))
        if (j.state != JobState.RUNNING && j.state != JobState.STARTING) return Verdict.refuse("state", tr("Rien à mettre en pause"))
        pauseJob(j, PauseReason.USER, clock.nowMs())
        return Verdict.OK
    }

    fun resume(hotBlendConfirmed: Boolean = false): Verdict {
        val now = clock.nowMs()
        val j = job ?: return Verdict.refuse("idle", tr("Aucun programme"))
        if (j.state != JobState.PAUSED) return Verdict.refuse("state", tr("Le programme n'est pas en pause"))
        if (hotBlendConfirmed && !j.spec.hotBlendConfirmed) j.spec = j.spec.copy(hotBlendConfirmed = true)
        val v = ArrayList(baseChecks(now))
        if (!j.phase.setting.isRest)
            v += SafetyPolicy.checkSetting(j.phase.setting, j.spec.kind, j.spec.accessory, heat(), j.spec.hotBlendConfirmed, codec)
        if (j.spec.phases.any { it.setting.heated }) v += probeCheck()
        if (v.isNotEmpty()) return Verdict.refuse(v)
        j.state = JobState.STARTING
        j.barrier = Barrier(seq, now)
        j.waitingStop = null
        j.pauseReason = null
        j.lastUpdate = now
        return Verdict.OK
    }

    /** Arrêt demandé par l'utilisateur. Toujours accepté. */
    fun stop(): Verdict {
        turboStartedAt = null
        val j = job ?: return Verdict.OK
        if (!j.ended && j.state != JobState.STOPPING) {
            j.state = JobState.ABORTED
            j.endReason = tr("Arrêté")
            emit(EventType.JOB_ABORTED, tr("Arrêté"))
        } else if (j.state == JobState.STOPPING) {
            j.state = JobState.FINISHED
        }
        return Verdict.OK
    }

    /** Efface un programme terminé de l'affichage. */
    fun clearFinished() {
        val j = job ?: return
        if (j.ended) job = null
    }

    /**
     * Modifie un travail manuel en cours (vitesse, température, sens, durée totale).
     * Un changement de sens passe par un arrêt confirmé.
     */
    fun adjust(speed: Int? = null, temperatureLevel: Int? = null, direction: Direction? = null,
               totalMs: Long? = null, hotBlendConfirmed: Boolean = false): Verdict {
        val now = clock.nowMs()
        val j = job ?: return Verdict.refuse("idle", tr("Aucun programme"))
        if (j.ended || j.state == JobState.STOPPING) return Verdict.refuse("state", tr("Programme terminé"))
        if (j.spec.kind != JobKind.MANUAL || j.spec.phases.size != 1) return Verdict.refuse("kind", tr("Réglage fixe pour ce programme"))
        val old = j.phase.setting
        val s = old.copy(
            speed = speed ?: old.speed,
            temperatureLevel = temperatureLevel ?: old.temperatureLevel,
            direction = direction ?: old.direction,
        )
        val newTotal = totalMs ?: j.spec.totalMs
        val spec = j.spec.copy(
            phases = listOf(Phase(s, newTotal)),
            totalMs = newTotal,
            hotBlendConfirmed = j.spec.hotBlendConfirmed || hotBlendConfirmed,
        )
        val v = ArrayList(SafetyPolicy.checkJob(spec, heat(), codec))
        if (s.heated) v += probeCheck()
        // Seulement si ce réglage *introduit* la chauffe : voir le KDoc de SafetyPolicy.checkDryHeatStart.
        if (s.heated && !old.heated) v += dryHeatCheck()
        if (newTotal < j.totalElapsed + 1_000) v += Violation("past", tr("Durée déjà écoulée"))
        if (v.isNotEmpty()) return Verdict.refuse(v)
        j.spec = spec
        if (s.direction != old.direction && j.state == JobState.RUNNING) j.waitingStop = Barrier(seq, now)
        return Verdict.OK
    }

    fun turboPress(accessory: Accessory = Accessory.BLADE): Verdict {
        val now = clock.nowMs()
        val j = job
        if (j != null && !j.ended) return Verdict.refuse("busy", tr("Arrêtez d'abord le programme en cours"))
        val v = ArrayList(baseChecks(now))
        val t = latest
        if (v.isEmpty() && t != null && !t.motorStopped) v += Violation("moving", tr("Attendez l'arrêt complet du moteur"))
        v += SafetyPolicy.checkSetting(Programs.turboSetting(), JobKind.TURBO, accessory, heat(), false, codec)
        if (v.isNotEmpty()) return Verdict.refuse(v)
        turboStartedAt = now
        return Verdict.OK
    }

    fun turboRelease() {
        turboStartedAt = null
    }

    /** Remise à zéro, faite une fois le poids stable (doigt retiré de l'écran) ; abandonnée s'il ne se stabilise pas. */
    fun tare() {
        tareAskedAt = clock.nowMs()
    }

    private fun updateTare(now: Long) {
        val asked = tareAskedAt ?: return
        // sans bol, la carte prendrait son zéro à vide : le bol reposé compterait ensuite comme du contenu (audit de merme01).
        // Seulement si le capteur de bol est jugé fiable (Réglages › Sécurité › Exiger la détection du bol).
        if (config.requireBowl && latest?.bowlPresent == false) { tareAskedAt = null; return }
        if (now - asked >= config.tareDelayMs && now - steadySince >= config.tareSteadyMs) {
            tarePending = true
            tareAskedAt = null
        } else if (now - asked > config.tareGiveUpMs) tareAskedAt = null
    }

    fun acknowledgeFault(): Verdict {
        val f = fault ?: return Verdict.OK
        val now = clock.nowMs()
        val t = latest
        val ok = when (f.code) {
            FaultCode.BOARD_ERROR -> t != null && fresh(now) && !t.errorDetected
            FaultCode.COMM_LOST, FaultCode.TRANSPORT_FAILED, FaultCode.WRITE_FAILED -> link == LinkState.READY && transportUp
            FaultCode.UNEXPECTED_MOTION, FaultCode.STOP_TIMEOUT -> t != null && fresh(now) && t.motorStopped
            FaultCode.UNEXPECTED_HEAT -> t != null && fresh(now) && !t.heaterOn
        }
        if (!ok) return Verdict.refuse("fault_active", tr("La cause est toujours présente : %s", f.message))
        fault = null
        emit(EventType.FAULT_CLEARED, tr("Alerte acquittée"))
        return Verdict.OK
    }

    // ------------------------------------------------------------------ déroulement

    private fun updateTurbo(now: Long) {
        val since = turboStartedAt ?: return
        if (now - since >= Limits.MAX_MS_TURBO_PRESS) {
            turboStartedAt = null
            emit(EventType.TURBO_END, tr("Turbo limité à %d s par appui", Limits.MAX_MS_TURBO_PRESS / 1000))
        }
    }

    private fun barrierMet(b: Barrier, now: Long): Boolean {
        val t = latest ?: return false
        return seq > b.afterSeq && fresh(now) && t.motorStopped
    }

    private fun updateJob(now: Long) {
        val j = job ?: return
        val dt = (now - j.lastUpdate).coerceIn(0, config.maxTickGapMs)
        j.lastUpdate = now
        when (j.state) {
            JobState.STARTING -> {
                val b = j.barrier ?: Barrier(seq, now).also { j.barrier = it }
                if (barrierMet(b, now)) {
                    j.barrier = null
                    if (!enterPhase(j, now)) return
                    j.state = JobState.RUNNING
                    if (j.everStarted) emit(EventType.JOB_RESUMED, j.spec.label)
                    else emit(EventType.JOB_STARTED, j.spec.label)
                    j.everStarted = true
                } else if (now - b.sinceMs > config.stopTimeoutMs) {
                    raiseFault(FaultCode.STOP_TIMEOUT, tr("Le moteur ne s'arrête pas : démarrage annulé"))
                }
            }
            JobState.RUNNING -> {
                j.totalElapsed += dt
                val ws = j.waitingStop
                if (ws != null) {
                    if (barrierMet(ws, now)) {
                        j.waitingStop = null
                        if (!enterPhase(j, now)) return
                    } else if (now - ws.sinceMs > config.stopTimeoutMs) {
                        raiseFault(FaultCode.STOP_TIMEOUT, tr("Le moteur ne s'arrête pas entre deux phases"))
                        return
                    }
                } else {
                    j.phaseElapsed += dt
                }
                if (j.totalElapsed >= j.spec.totalMs) {
                    j.state = JobState.STOPPING
                    j.barrier = Barrier(seq, now)
                    return
                }
                if (ws == null && j.phaseElapsed >= j.phase.durationMs) advancePhase(j, now)
            }
            JobState.STOPPING -> {
                val b = j.barrier ?: Barrier(seq, now).also { j.barrier = it }
                if (barrierMet(b, now)) {
                    j.state = JobState.FINISHED
                    j.endReason = tr("Terminé")
                    emit(EventType.JOB_FINISHED, j.spec.label)
                } else if (now - b.sinceMs > config.stopTimeoutMs) {
                    j.state = JobState.FINISHED
                    j.endReason = tr("Terminé")
                    raiseFault(FaultCode.STOP_TIMEOUT, tr("Le moteur ne s'est pas arrêté à la fin du programme"))
                }
            }
            JobState.PAUSED -> {
                if (now - j.pausedAt > config.pauseMaxMs) {
                    j.state = JobState.ABORTED
                    j.endReason = tr("Pause trop longue : programme annulé")
                    emit(EventType.JOB_ABORTED, j.endReason)
                }
            }
            JobState.FINISHED, JobState.ABORTED -> Unit
        }
    }

    /** Vérifie qu'on peut (re)lancer la phase courante ; sinon met en pause. */
    private fun enterPhase(j: ActiveJob, now: Long): Boolean {
        val s = j.phase.setting
        if (s.isRest) return true
        val v = ArrayList(baseChecks(now))
        v += SafetyPolicy.checkSetting(s, j.spec.kind, j.spec.accessory, heat(), j.spec.hotBlendConfirmed, codec)
        if (v.isEmpty()) return true
        val reason = if (latest?.lidOpen == true) PauseReason.LID else PauseReason.SAFETY
        pauseJob(j, reason, now, v.first().message)
        return false
    }

    private fun advancePhase(j: ActiveJob, now: Long) {
        val phases = j.spec.phases
        var next = j.phaseIndex + 1
        if (next >= phases.size) {
            if (!j.spec.cyclic) {
                j.state = JobState.STOPPING
                j.barrier = Barrier(seq, now)
                return
            }
            next = 0
        }
        val cur = j.phase.setting
        val nxt = phases[next].setting
        j.phaseIndex = next
        j.phaseElapsed = 0
        val directionChange = !cur.isRest && !nxt.isRest && cur.direction != nxt.direction && nxt.speed > 0
        when {
            nxt.isRest && !cur.isRest -> j.waitingStop = Barrier(seq, now)
            directionChange -> j.waitingStop = Barrier(seq, now)
            // Même sens : on passe directement au réglage suivant, après l'avoir revérifié
            // (le contenu a pu chauffer pendant la phase précédente).
            !nxt.isRest -> if (!enterPhase(j, now)) return
        }
        emit(EventType.PHASE_CHANGED, j.spec.label)
    }

    private fun pauseJob(j: ActiveJob, reason: PauseReason, now: Long, detail: String? = null) {
        j.state = JobState.PAUSED
        j.pauseReason = reason
        j.pausedAt = now
        j.waitingStop = null
        j.barrier = null
        emit(EventType.JOB_PAUSED, detail ?: reason.label)
    }

    private fun raiseFault(code: FaultCode, message: String, boardCode: Int = 0) {
        fault = Fault(code, message, boardCode)
        turboStartedAt = null
        val j = job
        if (j != null && !j.ended) {
            j.state = JobState.ABORTED
            j.endReason = message
            emit(EventType.JOB_ABORTED, message)
        }
        emit(EventType.FAULT, message)
    }

    private fun setLink(state: LinkState) {
        if (link == state) return
        link = state
        if (state != LinkState.ARMING) armingCount = 0
        emit(EventType.LINK_CHANGED, state.label)
    }

    private fun emit(type: EventType, message: String) {
        val l = listener ?: return
        try {
            l(MachineEvent(type, message))
        } catch (_: Throwable) {
        }
    }

    // ------------------------------------------------------------------ état

    fun snapshot(): Snapshot {
        val now = clock.nowMs()
        val t = latest
        val j = job
        val remaining = if (j == null) 0L else (j.spec.totalMs - j.totalElapsed).coerceAtLeast(0)
        val s = j?.phase?.setting
        return Snapshot(
            link = link,
            transportName = transportName,
            transportUp = transportUp,
            faultCode = fault?.code?.name ?: "",
            faultMessage = fault?.message ?: "",
            hasSample = t != null,
            sampleAgeMs = if (t == null) -1 else now - latestAtMs,
            actualTempC = t?.actualTemperature ?: 0,
            targetTempC = t?.targetTemperature ?: 0,
            rpm = t?.actualRpm ?: 0,
            speedLevel = t?.actualSpeedLevel ?: 0,
            weightG = t?.weight ?: 0,
            netLoadG = loadForDryHeat().netWeightG,
            scaleStable = t?.scaleStable ?: false,
            scaleState = t?.androidScaleState ?: "",
            lidOpen = t?.lidOpen ?: false,
            bowlDetected = t?.bowlPresent ?: false,
            motorOn = t?.motorOn ?: false,
            heaterOn = t?.heaterOn ?: false,
            boardErrorCode = if (t?.errorDetected == true) t.errorCode else 0,
            firmware = t?.firmwareVersion ?: 0,
            rxHex = t?.hex ?: "",
            jobActive = j != null,
            jobKind = j?.spec?.kind?.name ?: "",
            jobLabel = j?.spec?.label ?: "",
            jobState = j?.state?.name ?: "",
            pauseReason = j?.pauseReason?.name ?: "",
            endReason = j?.endReason ?: "",
            phaseIndex = j?.phaseIndex ?: 0,
            phaseCount = j?.spec?.phases?.size ?: 0,
            elapsedMs = j?.totalElapsed ?: 0,
            totalMs = j?.spec?.totalMs ?: 0,
            remainingMs = remaining,
            waitingStop = j != null && (j.waitingStop != null || j.state == JobState.STARTING || j.state == JobState.STOPPING),
            jobSpeed = s?.speed ?: 0,
            jobTempLevel = s?.temperatureLevel ?: 0,
            jobReverse = s?.direction == Direction.COUNTER_CLOCKWISE,
            accessory = j?.spec?.accessory?.name ?: Accessory.BLADE.name,
            hotBlendConfirmed = j?.spec?.hotBlendConfirmed ?: false,
            contentMayBeHot = contentMayBeHot,
            turboActive = turboStartedAt != null,
            wireOperation = lastWire.operation.name,
            wireSpeed = lastWire.speed,
            wireTempLevel = lastWire.temperatureLevel,
            txHex = lastTxHex,
            txFrames = txFrames,
            rxFrames = rxFrames,
            invalidFrames = parser.invalidFrames,
        )
    }
}
