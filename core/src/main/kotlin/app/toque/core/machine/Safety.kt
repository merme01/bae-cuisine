package app.toque.core.machine

import app.toque.core.i18n.tr
import app.toque.core.i18n.trKey
import app.toque.core.protocol.BoardCodec
import app.toque.core.protocol.BoardProgram
import app.toque.core.protocol.Direction
import app.toque.core.protocol.Mcc
import app.toque.core.protocol.Operation

/** Accessoire monté dans le bol : il limite la vitesse autorisée. */
enum class Accessory(private val fr: String, val maxSpeed: Int) {
    BLADE(trKey("Lame"), 10),
    WHISK(trKey("Fouet"), 4);

    val label: String get() = tr(fr)
}

/**
 * Réglage machine transmis à la base pendant une phase.
 *
 * [program] et [smartTemperatureLevel] sont les deux voies par lesquelles un réglage atteint ce que
 * la base sait faire et que le trio vitesse / niveau / sens ne sait pas dire. Tous deux sont nuls
 * par défaut, et une base qui ne les connaît pas les refuse au lieu de les ignorer
 * (cf. [BoardCodec]) : c'est `BoardOffer` qui les pose, jamais un écran.
 *
 * @property program programme imposé de la base par lequel cette phase doit passer, ou `null` pour
 *   le réglage libre. Seule voie admise pour une phase chauffée à l'arrêt sur le Smart.
 * @property smartTemperatureLevel cran de la table **du fil** quand celle de l'application n'a pas
 *   la température voulue (les 40 °C du Smart) ; [temperatureLevel] reste alors le cran de
 *   l'application le plus proche en dessous, et la base vérifie la cohérence des deux.
 */
data class Setting(
    val operation: Operation,
    val speed: Int,
    val temperatureLevel: Int,
    val direction: Direction,
    val program: BoardProgram? = null,
    val smartTemperatureLevel: Int? = null,
) {
    val heated: Boolean get() = temperatureLevel > 0
    /**
     * Degrés correspondant au cran demandé, **dans la table du Connect**.
     *
     * Règle de toute l'application, écrite ici parce que c'est ici qu'elle se lit : un
     * `temperatureLevel` est **toujours** un cran de la table du Connect ([Mcc.TEMPERATURE_LEVELS]),
     * quel que soit le robot piloté. La traduction vers la table de la base réelle se fait au seul
     * endroit qui touche le fil, `SmartCodec.smartLevelForToqueLevel`, et elle se fait **par valeur en
     * degrés**, pas par numéro de cran. Le cran 40 °C que la base Smart connaît en propre, absent de
     * la table d'origine, se demande donc à côté, par [smartTemperatureLevel] : ce que renvoie
     * `temperatureC` est alors le cran de l'application en dessous (37 °C), pas la consigne réelle.
     */
    val temperatureC: Int get() = Mcc.celsiusForLevel(temperatureLevel)
    val isRest: Boolean get() = operation == Operation.STOP

    companion object {
        val STOP = Setting(Operation.STOP, 0, 0, Direction.CLOCKWISE)
        fun rest(direction: Direction = Direction.CLOCKWISE) = Setting(Operation.STOP, 0, 0, direction)
    }
}

enum class JobKind(val fr: String) {
    MANUAL(trKey("Cuisson manuelle")),
    KNEAD(trKey("Pétrir")),
    STEAM(trKey("Vapeur")),
    TOAST(trKey("Rissoler")),
    TURBO(trKey("Turbo"));

    val label: String get() = tr(fr)
}

data class Phase(val setting: Setting, val durationMs: Long)

/**
 * Description complète d'un travail à exécuter. Les phases sont rejouées en boucle si
 * [cyclic] jusqu'à [totalMs], sinon enchaînées une seule fois.
 */
data class JobSpec(
    val kind: JobKind,
    val label: String,
    val phases: List<Phase>,
    val totalMs: Long,
    val cyclic: Boolean,
    val accessory: Accessory = Accessory.BLADE,
    val hotBlendConfirmed: Boolean = false,
)

/**
 * Ce que l'on sait de la charge du bol, pour la règle de chauffe à vide.
 *
 * Ignorer le poids vaut « on ne sait pas », et le mode sûr est alors de **ne pas refuser** : un refus
 * fondé sur l'ignorance n'empêche aucun dégât et interdirait de cuisiner. La règle ne tranche donc que
 * sur un poids net connu.
 *
 * **Le sens de l'inconnu est ici l'inverse de celui de [HeatState], et ce n'est pas une incohérence.**
 * Pour la température, ignorer vaut « peut-être brûlant » : le mode sûr est de *refuser*, parce qu'une
 * lame lancée dans une soupe bouillante éclabousse. Pour le poids, ignorer vaut « on ne sait pas » et le
 * mode sûr est de *ne pas refuser* : un refus fondé sur l'ignorance interdirait toute chauffe sur une
 * base qui pèse brut et dont le bol vide n'a jamais été pesé, sans rien prouver — un poids inconnu ne
 * dit pas que le bol est vide. Dans les deux cas la règle choisit le défaut qui ne nuit pas ; les
 * défauts diffèrent parce que les dégâts diffèrent.
 */
data class LoadState(val netWeightG: Int? = null) {
    /** Bol dont on sait — mesure à l'appui — qu'il n'a pas de quoi absorber une chauffe. */
    val verifiedEmpty: Boolean get() = netWeightG != null && netWeightG <= Limits.EMPTY_BOWL_G

    companion object {
        /** Poids net non connu : la règle se tait (cf. KDoc de la classe). */
        val UNKNOWN = LoadState(null)
        /** Poids net connu, bol déduit. */
        fun net(grams: Int) = LoadState(grams)
    }
}

/**
 * Ce que l'on sait de la chaleur du contenu du bol.
 *
 * Sur une base dont la température mesurée n'est pas exploitable (le Smart renvoie 0 °C dès qu'elle
 * ne chauffe pas, contenu bouillant compris), une mesure nulle ou absente ne vaut **jamais**
 * « froid » : [mayBeHot] porte alors la présomption, armée par le contrôleur dès qu'une chauffe a
 * eu lieu. Une mesure positive, elle, reste vraie sur les deux bases (la base sous-estime, elle ne
 * surestime pas) : elle sert donc toujours.
 */
data class HeatState(
    /** Température mesurée par la base, ou `null` quand on n'a aucun échantillon. */
    val measuredC: Int? = null,
    /** Contenu à traiter comme chaud faute de mesure exploitable. */
    val mayBeHot: Boolean = false,
) {
    /** Contenu chaud au sens des règles : mesuré chaud, ou présumé chaud. */
    val hot: Boolean get() = mayBeHot || (measuredC != null && measuredC >= Limits.HOT_C)

    /** Température à citer dans un refus, ou `null` quand seule la présomption parle. */
    val shownC: Int? get() = measuredC?.takeIf { it >= Limits.HOT_C }

    companion object {
        /** Base dont la mesure est exploitable : elle dit tout, y compris le froid. */
        fun measured(celsius: Int?) = HeatState(celsius, mayBeHot = false)
    }
}

/** Raison précise d'un refus, affichable telle quelle. */
data class Violation(val code: String, val message: String)

object Limits {
    const val MAX_SPEED_HEATED = 3
    const val MAX_SPEED_REVERSE = 3
    const val MAX_SPEED_KNEAD = 4
    const val HOT_C = 60
    /**
     * Charge au-dessous de laquelle le bol est tenu pour **vide**, en grammes.
     *
     * C'est un zéro, pas un seuil de recette : un bol vide pèse zéro, et la seule marge nécessaire
     * est le bruit propre de la balance — la même tolérance que `TARE_SAME_G` dans le contrôleur,
     * qui sert déjà à dire « le même poids, autant que la balance puisse en juger ». Rien n'est
     * inventé ici : au-dessus de ce bruit, il y a quelque chose dans le bol.
     *
     * Ne pas confondre avec [MIN_HEAT_LOAD_G], qui est tout autre chose.
     */
    const val EMPTY_BOWL_G = 15

    /**
     * Charge minimale exigée pour démarrer une chauffe **commandée à distance**, en grammes.
     *
     * Ce n'est pas une règle de l'appareil mais de la commande sans témoin : d'ici personne ne voit
     * le bol, et un maintien au chaud dure jusqu'à une heure. Le seuil est celui que la route
     * `/api/warm` appliquait déjà avant que la règle de chauffe à vide existe, et il y reste.
     *
     * Devant le robot, c'est [EMPTY_BOWL_G] qui tranche : fondre 80 g de beurre n'est pas une
     * chauffe à vide, et le refuser là où l'utilisateur a les yeux sur le bol ne protège de rien
     * tout en empêchant de cuisiner.
     */
    const val MIN_HEAT_LOAD_G = 150
    const val MAX_MS_HIGH_SPEED = 15 * 60_000L    // vitesse > 6
    const val MAX_MS_DEFAULT = 99 * 60_000L
    const val MAX_MS_KNEAD = 120_000L
    const val MAX_MS_TOAST = 840_000L
    const val MAX_MS_TURBO_PRESS = 3_000L
    const val MIN_MS = 1_000L
}

/**
 * Règles de sécurité. Reprend toutes les limites de l'appli d'origine (vitesse en chauffe,
 * sens inverse, durées, Turbo) et en ajoute : accessoire fouet, confirmation de mixage
 * chaud, températures uniquement issues de la table d'origine.
 */
object SafetyPolicy {

    fun checkSetting(
        setting: Setting,
        kind: JobKind,
        accessory: Accessory,
        heat: HeatState,
        hotBlendConfirmed: Boolean,
        codec: BoardCodec,
    ): List<Violation> {
        val v = ArrayList<Violation>(2)
        // Bornes de la base pilotée, jamais celles du Connect en dur.
        if (setting.speed !in 0..codec.maxSpeed)
            v += Violation("speed_range", tr("Vitesse hors plage (0 à %d)", codec.maxSpeed))
        if (setting.temperatureLevel !in 0 until codec.temperatureLevelCount)
            v += Violation("temp_range", tr("Température hors table"))
        if (v.isNotEmpty()) return v
        if (setting.isRest) return v

        val expectedOp = when (kind) {
            JobKind.MANUAL -> Operation.STANDARD
            JobKind.KNEAD -> Operation.KNEAD
            JobKind.STEAM -> Operation.STEAM
            JobKind.TOAST -> Operation.TOAST
            JobKind.TURBO -> Operation.TURBO
        }
        if (setting.operation != expectedOp) v += Violation("operation", tr("Opération incohérente avec le programme"))

        when (kind) {
            JobKind.MANUAL -> {
                if (setting.speed < 1) v += Violation("speed_min", tr("Vitesse minimale : 1"))
                if (setting.heated && setting.speed > Limits.MAX_SPEED_HEATED)
                    v += Violation("heated_speed", tr("En chauffe, vitesse %d maximum", Limits.MAX_SPEED_HEATED))
                if (setting.direction == Direction.COUNTER_CLOCKWISE && setting.speed > Limits.MAX_SPEED_REVERSE)
                    v += Violation("reverse_speed", tr("En sens inverse, vitesse %d maximum", Limits.MAX_SPEED_REVERSE))
            }
            JobKind.KNEAD -> {
                if (setting.speed > Limits.MAX_SPEED_KNEAD) v += Violation("knead_speed", tr("Pétrissage : vitesse 4 maximum"))
                if (setting.heated) v += Violation("knead_heat", tr("Pas de chauffe en pétrissage"))
            }
            JobKind.TOAST -> {
                if (setting.speed > 1) v += Violation("toast_speed", tr("Rissoler : vitesse 1 maximum"))
                if (setting.direction != Direction.COUNTER_CLOCKWISE) v += Violation("toast_dir", tr("Rissoler se fait en sens inverse"))
            }
            JobKind.STEAM -> {
                if (setting.speed > 1) v += Violation("steam_speed", tr("Vapeur : vitesse 1 maximum"))
            }
            JobKind.TURBO -> {
                if (setting.speed != 10) v += Violation("turbo_speed", tr("Turbo = vitesse 10"))
                if (setting.heated) v += Violation("turbo_heat", tr("Turbo sans chauffe uniquement"))
                if (setting.direction != Direction.CLOCKWISE) v += Violation("turbo_dir", tr("Turbo en sens normal uniquement"))
                if (heat.hot) v += Violation("turbo_hot", heat.shownC?.let {
                    tr("Turbo interdit : contenu à %d °C (≥ %d °C)", it, Limits.HOT_C)
                // « Retirez le bol » seul serait un contresens dangereux : la règle conclut que le
                // retrait a **emporté le contenu**. Soulever le bol plein et le reposer ne refroidit
                // rien (et le contrôleur réarme alors la présomption, cf. MachineController).
                } ?: tr("Turbo interdit : le bol a chauffé et cette base ne mesure pas le refroidissement. Videz le bol de son contenu chaud pour repartir d'un contenu froid : le soulever puis le reposer plein ne change rien."))
            }
        }
        if (setting.speed > accessory.maxSpeed)
            v += Violation("accessory_speed", tr("%s : vitesse %d maximum", accessory.label, accessory.maxSpeed))
        if (accessory == Accessory.WHISK && kind == JobKind.TURBO)
            v += Violation("accessory_turbo", tr("Pas de Turbo avec le fouet"))
        if (kind != JobKind.TURBO && heat.hot && setting.speed >= 4 && !hotBlendConfirmed)
            v += Violation(HOT_BLEND, heat.shownC?.let {
                tr("Contenu chaud (%d °C) : confirmez le mixage à vitesse %d", it, setting.speed)
            } ?: tr("Le bol a chauffé et cette base ne mesure pas le refroidissement : confirmez le mixage à vitesse %d", setting.speed))
        // Croisement avec la base pilotée : un réglage qu'elle refuserait ne doit jamais atteindre le
        // fil (sinon `encodeTx` lève et le pilotage part en alerte interne, programme déjà commencé).
        if (!codec.supports(setting.operation))
            v += Violation("board_operation", tr("%s : programme absent de la base moteur de ce robot", kind.label))
        else if (!codec.accepts(
                setting.operation, setting.speed, setting.temperatureLevel, setting.direction,
                setting.program, setting.smartTemperatureLevel,
            )
        )
            v += Violation("board_setting", tr("Réglage refusé par la base moteur de ce robot"))
        return v
    }

    /** Durée maximale autorisée pour un travail, d'après son réglage le plus rapide. */
    fun maxDurationMs(spec: JobSpec): Long {
        val fastest = spec.phases.maxOfOrNull { it.setting.speed } ?: 0
        val base = if (fastest > 6) Limits.MAX_MS_HIGH_SPEED else Limits.MAX_MS_DEFAULT
        return when (spec.kind) {
            JobKind.KNEAD -> minOf(base, Limits.MAX_MS_KNEAD)
            JobKind.TOAST -> minOf(base, Limits.MAX_MS_TOAST)
            JobKind.TURBO -> Limits.MAX_MS_TURBO_PRESS
            else -> base
        }
    }

    fun checkJob(spec: JobSpec, heat: HeatState, codec: BoardCodec): List<Violation> {
        val v = ArrayList<Violation>()
        if (spec.phases.isEmpty()) v += Violation("no_phase", tr("Programme vide"))
        if (spec.phases.all { it.setting.isRest }) v += Violation("only_rest", tr("Aucune phase active"))
        if (spec.totalMs < Limits.MIN_MS) v += Violation("too_short", tr("Durée trop courte"))
        val max = maxDurationMs(spec)
        if (spec.totalMs > max) v += Violation("too_long", tr("Durée maximale : %s", formatDuration(max)))
        for (p in spec.phases) {
            if (p.durationMs <= 0) v += Violation("phase_duration", tr("Phase de durée nulle"))
            for (x in checkSetting(p.setting, spec.kind, spec.accessory, heat, spec.hotBlendConfirmed, codec))
                if (v.none { it.code == x.code }) v += x
        }
        return v
    }

    const val HOT_BLEND = "hot_blend"
    const val DRY_HEAT = "dry_heat"

    /**
     * Chauffe à vide : refus de **démarrer** une chauffe sur un bol dont la mesure dit qu'il est vide.
     *
     * Règle de l'appareil, et non d'une origine : elle valait jusqu'ici pour la seule route `/api/warm`
     * de l'appli téléphone, si bien qu'une recette ou l'écran du robot pouvaient lancer la même chauffe
     * sur le même bol vide. Elle est ici au seul endroit que toutes les origines traversent.
     *
     * **Au démarrage seulement, et c'est délibéré.** Elle n'est pas dans [checkSetting], qui est rejoué
     * à chaque changement de phase et à chaque reprise : une sauce qui réduit pendant 40 minutes passe
     * sous les 150 g sans rien faire d'anormal, et couper la chauffe en pleine phase serait une panne
     * fabriquée — pire à gérer que la réduction elle-même, puisque l'utilisateur a les yeux sur une
     * cuisson qu'il a lancée. En revanche une chauffe qui *commence* à vide ne doit jamais commencer.
     * Les appels sont donc placés aux seuls instants où une chauffe démarre : `startJob`, et un réglage
     * qui **introduit** la chauffe en cours de route (`adjust`). **Pas à la reprise après pause** : ce
     * site est écarté exprès, la reprise la plus fréquente suivant une ouverture de couvercle, et un
     * refus y enfermerait précisément la réduction que la règle ne doit pas tuer. Ne pas « réparer »
     * cette absence : un essai l'interdit (`dryHeatGatesTheStartAndNeverInterruptsACook`).
     */
    fun checkDryHeatStart(load: LoadState): Violation? =
        if (!load.verifiedEmpty) null
        else Violation(DRY_HEAT, tr("Le bol est vide : il n'y a rien à chauffer."))


    fun formatDuration(ms: Long): String {
        val s = ms / 1000
        return when {
            s < 60 -> "${s} s"
            s % 60 == 0L -> "${s / 60} min"
            else -> "${s / 60} min ${s % 60} s"
        }
    }
}

/** Programmes prédéfinis, repris de l'appli d'origine (valeurs du build 292). */
object Programs {
    private val CCW = Direction.COUNTER_CLOCKWISE
    private val CW = Direction.CLOCKWISE

    fun manual(
        speed: Int, temperatureLevel: Int, direction: Direction, durationMs: Long,
        accessory: Accessory = Accessory.BLADE, hotBlendConfirmed: Boolean = false, label: String = JobKind.MANUAL.label,
    ) = JobSpec(
        kind = JobKind.MANUAL,
        label = label,
        phases = listOf(Phase(Setting(Operation.STANDARD, speed, temperatureLevel, direction), durationMs)),
        totalMs = durationMs,
        cyclic = false,
        accessory = accessory,
        hotBlendConfirmed = hotBlendConfirmed,
    )

    /** Pétrir : 15 s inverse, repos, puis sens normal, vitesse 4. 45 s par défaut, 2 min max. */
    fun knead(durationMs: Long = 45_000L) = JobSpec(
        kind = JobKind.KNEAD,
        label = JobKind.KNEAD.label,
        phases = listOf(
            Phase(Setting(Operation.KNEAD, 4, 0, CCW), 15_000L),
            Phase(Setting.rest(CCW), 1_000L),
            Phase(Setting(Operation.KNEAD, 4, 0, CW), 104_000L),
        ),
        totalMs = durationMs,
        cyclic = true,
    )

    /**
     * Vapeur à 120 °C. Vitesse 0 : la lame ne tourne pas (l'appli d'origine la faisait parfois
     * tourner en vapeur, ce que beaucoup d'utilisateurs signalent).
     */
    fun steam(durationMs: Long = 20 * 60_000L) = JobSpec(
        kind = JobKind.STEAM,
        label = JobKind.STEAM.label,
        phases = listOf(Phase(Setting(Operation.STEAM, 0, 17, CW), durationMs)),
        totalMs = durationMs,
        cyclic = false,
    )

    /** Rissoler : 5 s vitesse 1 / 30 s pause, sens inverse, 130 °C. 7 min par défaut, 14 min max. */
    fun toast(durationMs: Long = 420_000L) = JobSpec(
        kind = JobKind.TOAST,
        label = JobKind.TOAST.label,
        phases = listOf(
            Phase(Setting(Operation.TOAST, 1, 19, CCW), 5_000L),
            Phase(Setting(Operation.TOAST, 0, 19, CCW), 30_000L),
        ),
        totalMs = durationMs,
        cyclic = true,
    )

    fun turboSetting() = Setting(Operation.TURBO, 10, 0, CW)
}
