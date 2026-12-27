package app.toque.core

import app.toque.core.machine.Limits
import app.toque.core.machine.LoadState
import app.toque.core.machine.Accessory
import app.toque.core.machine.Clock
import app.toque.core.machine.ControllerConfig
import app.toque.core.machine.EventType
import app.toque.core.machine.FaultCode
import app.toque.core.machine.HeatState
import app.toque.core.machine.JobKind
import app.toque.core.machine.JobSpec
import app.toque.core.machine.JobState
import app.toque.core.machine.LinkState
import app.toque.core.machine.MachineController
import app.toque.core.machine.MachineEvent
import app.toque.core.machine.Phase
import app.toque.core.machine.Programs
import app.toque.core.machine.SafetyPolicy
import app.toque.core.machine.Setting
import app.toque.core.machine.SimBoard
import app.toque.core.protocol.BoardCodec
import app.toque.core.protocol.ConnectCodec
import app.toque.core.protocol.Direction
import app.toque.core.protocol.Mcc
import app.toque.core.protocol.Operation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FakeClock(var now: Long = 1_000_000L) : Clock {
    override fun nowMs() = now
}

/** Banc d'essai : contrôleur + base simulée, cadencés à 100 ms, sans fil d'exécution. */
class Bench(config: ControllerConfig = ControllerConfig()) {
    val clock = FakeClock()
    val board = SimBoard(clock)
    val c = MachineController(clock, config)
    val events = ArrayList<MachineEvent>()
    var lastTare = false
    /** Trames émises : (temps, opération, vitesse, temp, sens) */
    val tx = ArrayList<IntArray>()

    init {
        c.listener = { events += it }
        c.onTransportUp("banc")
    }

    fun step(ms: Long = 100) {
        var left = ms
        while (left > 0) {
            clock.now += 100
            left -= 100
            val frame = c.tick()
            lastTare = (frame[4].toInt() and 0xFF) == 0xA9
            tx += intArrayOf(
                (clock.now - 1_000_000L).toInt(), frame[3].toInt() and 0xFF, frame[5].toInt(),
                frame[6].toInt(), frame[11].toInt(),
            )
            for (r in board.feed(frame)) c.onBytes(r)
        }
    }

    fun ready(): Bench {
        step(600)
        assertEquals(LinkState.READY, c.link)
        return this
    }

    fun loaded(grams: Int = 600): Bench {
        board.contentWeightG = grams
        step(1_000)
        return this
    }
    val snap get() = c.snapshot()
    fun lastOp() = tx.last()[1]
}

class ControllerTest {

    /**
     * La faille que la première version laissait béante : peser deux ingrédients l'un après l'autre
     * — « Zéro », 300 g de farine, « Zéro » à nouveau pour le sucre — armait `tareMayHideContents`
     * et **rien ne le désarmait jamais**. Le bol ensuite réellement vidé et reposé, la chauffe à
     * vide n'était plus refusée du tout, jusqu'au redémarrage de l'appli.
     *
     * Maintenant l'appli tient le décalage qu'elle a elle-même demandé : la carte a taré, le net
     * redevient calculable, et la règle remord.
     */
    @Test fun aTareIsAccountedForSoTheGuardComesBack() {
        val b = Bench().ready().loaded(300)
        assertTrue("bol chargé", b.snap.weightG > Limits.EMPTY_BOWL_G)
        b.c.tare()
        b.step(5_000)
        assertEquals("la carte a taré : la lecture retombe à zéro", 0, b.snap.weightG)
        // le décalage est connu, donc le bol n'est PAS vu comme vide : il contient toujours 300 g
        assertTrue("un bol plein taré n'est pas vide",
            !b.c.startJob(Programs.manual(1, 13, Direction.CLOCKWISE, 60_000)).has(SafetyPolicy.DRY_HEAT))
        b.c.stop(); b.step(6_000); b.c.clearFinished()
        // bol réellement vidé : la lecture descend de 300 g sous le zéro taré, l'absolu revient à 0
        b.board.contentWeightG = 0
        b.step(3_000)
        assertTrue("bol vidé après une tare : la chauffe doit redevenir refusée",
            b.c.startJob(Programs.manual(1, 13, Direction.CLOCKWISE, 60_000)).has(SafetyPolicy.DRY_HEAT))
    }

    /**
     * **Un zéro fabriqué par une tare n'est pas une mesure de bol vide.** Sur le Connect la carte pèse
     * net et garde elle-même le décalage : 800 g de soupe, un appui sur « Zéro » pour peser un ajout, et
     * le net retombe à 0 g sur un bol plein. La règle se tait alors, comme devant n'importe quel poids
     * inconnu — refuser enfermerait l'utilisateur, ce refus n'ayant aucun chemin de confirmation.
     */
    @Test fun aTareDoesNotTurnAFullBowlIntoAnEmptyOne() {
        val b = Bench().ready().loaded(800)
        assertTrue("bol plein : ${b.snap.weightG} g", b.snap.weightG > Limits.MIN_HEAT_LOAD_G)
        b.c.tare()
        b.step(5_000)
        assertEquals("la carte a taré : le net retombe à zéro, bol plein", 0, b.snap.weightG)
        val v = b.c.startJob(Programs.manual(1, 13, Direction.CLOCKWISE, 60_000))
        assertFalse("un bol plein taré n'est pas un bol vide", v.has(SafetyPolicy.DRY_HEAT))
        assertTrue(v.message, v.ok)
        // Et le verdict est **publié**, pour que la route distante s'y range au lieu de le refaire sur
        // `weightG` : les deux questions sont distinctes, le poids reste annoncé, il ne prouve plus rien.
        // Et le net absolu est publié : la lecture affichée repart de zéro pour peser l'ajout, mais
        // le bol contient toujours ses 800 g, et c'est ce chiffre-là que la règle consulte.
        // À la tolérance de la balance près : le décalage retenu est la lecture **réelle** à
        // l'instant de la tare, pas la consigne du banc d'essai.
        val net = b.snap.netLoadG
        assertTrue("le net absolu survit à la tare : $net", net != null && Math.abs(net - 800) <= 15)
    }

    /**
     * La protection n'est pas perdue pour autant : tarer un bol **déjà vide** n'efface rien, et la
     * séquence qui compte — « Zéro » sur un bol vide, puis chauffe sans rien verser — reste refusée.
     */
    @Test fun aTareOnAnEmptyBowlStillLeavesTheGuardArmed() {
        val b = Bench().ready()
        assertEquals(0, b.snap.weightG)
        b.c.tare()
        b.step(5_000)
        assertTrue(b.c.startJob(Programs.manual(1, 13, Direction.CLOCKWISE, 60_000)).has(SafetyPolicy.DRY_HEAT))
    }

    /**
     * Bol chargé : de quoi absorber une chauffe. Sans cela la règle de chauffe à vide refuse tout
     * démarrage chauffant (`SafetyPolicy.checkDryHeatStart`), le Connect annonçant un poids net
     * **connu** dès la première trame. Les essais qui veulent chauffer versent donc d'abord.
     */
    /** Un réglage chauffant pour chaque origine : écran manuel, programmes, étape de recette. */
    private fun heatingSpecs() = listOf(
        // écran du robot / ManualScreen / mode manuel du téléphone
        Programs.manual(1, 13, Direction.CLOCKWISE, 60_000),
        // programmes prédéfinis
        Programs.steam(60_000),
        Programs.toast(70_000),
        // étape de recette : plusieurs phases, la chauffe n'étant pas forcément la première
        JobSpec(
            JobKind.MANUAL, "étape de recette",
            listOf(
                Phase(Setting(Operation.STANDARD, 2, 0, Direction.CLOCKWISE), 5_000),
                Phase(Setting(Operation.STANDARD, 1, 13, Direction.CLOCKWISE), 55_000),
            ),
            60_000, cyclic = false,
        ),
    )

    /**
     * Bol mesuré vide : **aucune** origine ne démarre une chauffe. Le Connect annonce un poids net dès
     * la première trame, la règle y a donc toujours de quoi juger.
     */
    @Test fun dryHeatIsRefusedFromEveryOrigin() {
        val b = Bench().ready()
        assertEquals(0, b.snap.weightG)
        for (spec in heatingSpecs()) {
            val v = b.c.startJob(spec)
            assertTrue("${spec.label} : " + v.message, v.has(SafetyPolicy.DRY_HEAT))
        }
        // et le même robot, bol chargé, les accepte toutes
        b.loaded()
        for (spec in heatingSpecs()) {
            val v = b.c.startJob(spec)
            assertTrue("${spec.label} : " + v.message, v.ok)
            b.c.stop(); b.step(6_000); b.c.clearFinished()
        }
    }

    /** La règle ne vise que la chauffe : un mixage à froid sur un bol vide reste permis. */
    @Test fun dryHeatLeavesColdWorkAlone() {
        val b = Bench().ready()
        assertEquals(0, b.snap.weightG)
        assertTrue(b.c.startJob(Programs.manual(4, 0, Direction.CLOCKWISE, 10_000)).ok)
        b.c.stop(); b.step(6_000); b.c.clearFinished()
        assertTrue(b.c.startJob(Programs.knead(45_000)).ok)
    }

    /** Chauffe ajoutée en cours de route : c'est un démarrage de chauffe, donc la règle s'applique. */
    @Test fun dryHeatIsRefusedWhenHeatIsAddedMidJob() {
        val b = Bench().ready()
        assertTrue(b.c.startJob(Programs.manual(2, 0, Direction.CLOCKWISE, 300_000)).ok)
        b.step(2_000)
        assertTrue(b.c.adjust(temperatureLevel = 13).has(SafetyPolicy.DRY_HEAT))
        b.loaded()
        assertTrue(b.c.adjust(temperatureLevel = 13).ok)
    }

    /**
     * La règle garde le **démarrage**, pas la cuisson : une sauce qui réduit sous les 150 g ne doit pas
     * voir sa chauffe coupée, ni au changement de phase, ni au réglage, ni à la reprise après couvercle.
     */
    @Test fun dryHeatGatesTheStartAndNeverInterruptsACook() {
        val b = Bench().ready().loaded()
        assertTrue(b.c.startJob(Programs.toast(120_000)).ok)   // cyclique : les phases s'enchaînent
        b.step(3_000)
        b.board.contentWeightG = 0                              // tout s'est évaporé
        b.step(40_000)
        assertEquals("la cuisson continue", JobState.RUNNING.name, b.snap.jobState)
        assertEquals(0, b.snap.weightG)
        // couvercle ouvert puis refermé : la reprise ne doit pas enfermer l'utilisateur
        b.board.lidOpen = true
        b.step(500)
        assertEquals(JobState.PAUSED.name, b.snap.jobState)
        b.board.lidOpen = false
        b.step(500)
        val v = b.c.resume()
        assertTrue(v.message, v.ok)
        b.step(2_000)
        assertEquals(JobState.RUNNING.name, b.snap.jobState)
        // en revanche, repartir de zéro sur ce bol-là est refusé
        b.c.stop(); b.step(6_000); b.c.clearFinished()
        assertTrue(b.c.startJob(Programs.toast(120_000)).has(SafetyPolicy.DRY_HEAT))
    }

    /**
     * La règle elle-même, hors contrôleur : « le bol est-il vide » se juge sur un zéro, pas sur un
     * seuil de recette. Un bol vide pèse zéro ; 80 g de beurre à fondre, ce n'est pas un bol vide.
     */
    @Test fun dryHeatRuleIsAZeroAndNotARecipeThreshold() {
        assertEquals(15, Limits.EMPTY_BOWL_G)
        assertTrue(SafetyPolicy.checkDryHeatStart(LoadState.net(0)) != null)
        assertTrue(SafetyPolicy.checkDryHeatStart(LoadState.net(15)) != null)
        assertEquals(SafetyPolicy.DRY_HEAT, SafetyPolicy.checkDryHeatStart(LoadState.net(0))!!.code)
        assertEquals(null, SafetyPolicy.checkDryHeatStart(LoadState.net(16)))
        assertEquals(null, SafetyPolicy.checkDryHeatStart(LoadState.UNKNOWN))
    }

    /**
     * La régression que cette règle avait introduite, et qui ne doit pas revenir : fondre 80 g de
     * beurre, 100 g de chocolat, rissoler un oignon dans deux cuillères d'huile. Le seuil de 150 g
     * refusait tout cela **depuis l'écran du robot**, sans aucune porte de sortie, alors que rien de
     * tout cela n'est une chauffe à vide. Il reste en vigueur pour les commandes à distance, où
     * personne ne regarde le bol (`WebService`).
     */
    @Test fun dryHeatAllowsASmallButRealLoad() {
        val b = Bench().ready()
        // 25 g et non 16 : la balance simulée converge de façon asymptotique, et 16 g se lit encore
        // 15 g après une seconde. La frontière exacte est éprouvée sur la règle elle-même, ci-dessus.
        for (grams in listOf(25, 80, 100, 149)) {
            b.board.contentWeightG = grams
            b.step(2_000)
            val v = b.c.startJob(Programs.manual(1, 13, Direction.CLOCKWISE, 60_000))
            assertTrue("$grams g refusés : " + v.message, v.ok)
            b.c.stop(); b.step(6_000); b.c.clearFinished()
        }
    }

    @Test fun armsThenAcceptsAManualJobAndFinishes() {
        val b = Bench()
        b.step(100)
        assertEquals(LinkState.ARMING, b.c.link)
        b.ready()
        val v = b.c.startJob(Programs.manual(5, 0, Direction.CLOCKWISE, 10_000))
        assertTrue(v.message, v.ok)
        b.step(300)
        assertEquals(JobState.RUNNING.name, b.snap.jobState)
        b.step(2_000)
        assertEquals(Operation.STANDARD.wire, b.lastOp())
        assertEquals(5, b.tx.last()[2])
        b.step(9_000)
        assertTrue(b.snap.jobState == JobState.STOPPING.name || b.snap.jobState == JobState.FINISHED.name)
        b.step(5_000)
        assertEquals(JobState.FINISHED.name, b.snap.jobState)
        assertEquals(Operation.STOP.wire, b.lastOp())
        assertTrue(b.events.any { it.type == EventType.JOB_FINISHED })
        // le temps de travail ne dépasse pas la consigne
        val running = b.tx.count { it[1] == Operation.STANDARD.wire }
        assertTrue("trames actives : $running", running in 95..102)
    }

    @Test fun coldGoesStraightToTheRequestedSpeed() {
        val b = Bench().ready()
        b.c.startJob(Programs.manual(10, 0, Direction.CLOCKWISE, 20_000))
        b.step(4_000)
        val speeds = b.tx.filter { it[1] == Operation.STANDARD.wire }.map { it[2] }
        assertTrue(speeds.isNotEmpty())
        assertTrue("vitesses : $speeds", speeds.all { it == 10 })
    }

    @Test fun refusesToStartWithLidOpen() {
        val b = Bench().ready()
        b.board.lidOpen = true
        b.step(200)
        val v = b.c.startJob(Programs.manual(3, 0, Direction.CLOCKWISE, 5_000))
        assertFalse(v.ok)
        assertTrue(v.has("lid"))
    }

    @Test fun lidOpeningPausesAndNothingRestartsAlone() {
        val b = Bench().ready().loaded()
        b.c.startJob(Programs.manual(3, 13, Direction.CLOCKWISE, 60_000))
        b.step(5_000)
        val before = b.snap.elapsedMs
        b.board.lidOpen = true
        b.step(300)
        assertEquals(JobState.PAUSED.name, b.snap.jobState)
        assertEquals("LID", b.snap.pauseReason)
        assertEquals(Operation.STOP.wire, b.lastOp())
        b.board.lidOpen = false
        b.step(3_000)
        assertEquals("ne doit pas repartir seul", JobState.PAUSED.name, b.snap.jobState)
        assertTrue(b.snap.elapsedMs - before < 600)
        assertTrue(b.c.resume().ok)
        b.step(3_000)
        assertEquals(JobState.RUNNING.name, b.snap.jobState)
        assertEquals(Operation.STANDARD.wire, b.lastOp())
    }

    @Test fun boardErrorAbortsAndLatches() {
        val b = Bench().ready()
        b.c.startJob(Programs.manual(4, 0, Direction.CLOCKWISE, 60_000))
        b.step(2_000)
        b.board.errorCode = 7
        b.step(300)
        assertEquals(FaultCode.BOARD_ERROR.name, b.snap.faultCode)
        assertEquals(JobState.ABORTED.name, b.snap.jobState)
        assertEquals(Operation.STOP.wire, b.lastOp())
        assertFalse(b.c.acknowledgeFault().ok)
        b.board.errorCode = 0
        b.step(300)
        assertTrue(b.c.acknowledgeFault().ok)
        assertEquals("", b.snap.faultCode)
        b.c.clearFinished()
        assertTrue(b.c.startJob(Programs.manual(4, 0, Direction.CLOCKWISE, 5_000)).ok)
    }

    @Test fun silentBoardStopsEverything() {
        val b = Bench().ready()
        b.c.startJob(Programs.manual(4, 0, Direction.CLOCKWISE, 60_000))
        b.step(2_000)
        b.board.silent = true
        b.step(2_000)
        assertEquals(LinkState.LOST, b.c.link)
        assertEquals(FaultCode.COMM_LOST.name, b.snap.faultCode)
        assertEquals(Operation.STOP.wire, b.lastOp())
        b.board.silent = false
        b.step(1_000)
        assertEquals(LinkState.READY, b.c.link)
        assertTrue(b.c.acknowledgeFault().ok)
    }

    @Test fun stopThenStartAlwaysEmitsStopAndWaitsForStoppedMotor() {
        val b = Bench().ready()
        b.c.startJob(Programs.manual(8, 0, Direction.CLOCKWISE, 60_000))
        b.step(3_000)
        b.c.stop()
        b.c.clearFinished()
        val mark = b.tx.size
        assertTrue(b.c.startJob(Programs.manual(8, 0, Direction.CLOCKWISE, 10_000)).ok)
        b.step(5_000)
        val after = b.tx.subList(mark, b.tx.size)
        val firstStart = after.indexOfFirst { it[1] == Operation.STANDARD.wire }
        assertTrue(firstStart > 0)
        assertTrue(after.take(firstStart).all { it[1] == Operation.STOP.wire })
        // la base simulée met plusieurs centaines de ms à s'arrêter depuis la vitesse 8
        assertTrue("redémarrage trop tôt : $firstStart trames", firstStart >= 5)
    }

    @Test fun kneadChangesDirectionOnlyAfterConfirmedStop() {
        val b = Bench().ready()
        assertTrue(b.c.startJob(Programs.knead(45_000)).ok)
        b.step(50_000)
        val knead = b.tx.filter { it[1] == Operation.KNEAD.wire }
        assertTrue(knead.any { it[4] == Direction.COUNTER_CLOCKWISE.wire })
        assertTrue(knead.any { it[4] == Direction.CLOCKWISE.wire })
        assertTrue(knead.all { it[2] <= 4 })
        for (i in 1 until b.tx.size) {
            val a = b.tx[i - 1]
            val c = b.tx[i]
            if (a[1] == Operation.KNEAD.wire && c[1] == Operation.KNEAD.wire) assertEquals("sens changé sans arrêt", a[4], c[4])
        }
        assertEquals(JobState.FINISHED.name, b.snap.jobState)
    }

    @Test fun toastAlternatesWithoutStopping() {
        val b = Bench().ready().loaded()
        assertTrue(b.c.startJob(Programs.toast(70_000)).ok)
        b.step(40_000)
        val toast = b.tx.filter { it[1] == Operation.TOAST.wire }
        assertTrue(toast.any { it[2] == 1 })
        assertTrue(toast.any { it[2] == 0 })
        assertTrue(toast.all { it[3] == 19 && it[4] == Direction.COUNTER_CLOCKWISE.wire })
    }

    @Test fun hotContentNeedsConfirmationAndRampsSlowly() {
        val b = Bench().ready().loaded()
        b.c.startJob(Programs.manual(1, 13, Direction.CLOCKWISE, 300_000))
        b.step(200_000)
        assertTrue(b.snap.actualTempC >= 60)
        b.c.stop()
        b.step(3_000)
        b.c.clearFinished()
        val v = b.c.startJob(Programs.manual(7, 0, Direction.CLOCKWISE, 30_000))
        assertFalse(v.ok)
        assertTrue(v.has(SafetyPolicy.HOT_BLEND))
        assertTrue(b.c.startJob(Programs.manual(7, 0, Direction.CLOCKWISE, 30_000, hotBlendConfirmed = true)).ok)
        val mark = b.tx.size
        b.step(10_000)
        val speeds = b.tx.subList(mark, b.tx.size).filter { it[1] == Operation.STANDARD.wire }.map { it[2] }
        val firstTop = speeds.indexOf(7)
        assertEquals(1, speeds.first())
        for (i in 1 until speeds.size) assertTrue(speeds[i] - speeds[i - 1] <= 1)
        assertTrue("montée à chaud : $firstTop", firstTop in 12..20)
    }

    /** Étapes de recette enchaînées en un seul programme : pas d'arrêt entre deux réglages de même sens. */
    @Test fun chainedSettingsFollowEachOtherWithoutStopping() {
        val b = Bench().ready()
        val phases = listOf(
            Phase(Setting(Operation.STANDARD, 5, 0, Direction.CLOCKWISE), 3_000),
            Phase(Setting(Operation.STANDARD, 8, 0, Direction.CLOCKWISE), 3_000),
            Phase(Setting(Operation.STANDARD, 2, 0, Direction.CLOCKWISE), 2_000),
        )
        assertTrue(b.c.startJob(JobSpec(JobKind.MANUAL, "série", phases, 8_000, cyclic = false)).ok)
        b.step(9_500)
        val ops = b.tx.map { it[1] }
        val first = ops.indexOf(Operation.STANDARD.wire)
        val last = ops.lastIndexOf(Operation.STANDARD.wire)
        assertTrue(first >= 0)
        assertTrue("arrêt entre deux réglages", ops.subList(first, last + 1).all { it == Operation.STANDARD.wire })
        val speeds = b.tx.subList(first, last + 1).map { it[2] }
        assertEquals(listOf(5, 8, 2), speeds.distinct())
        assertEquals(JobState.FINISHED.name, b.snap.jobState)
    }

    /** Un réglage rapide qui suit une chauffe dans la même série redemande la confirmation « contenu chaud ». */
    @Test fun chainPausesBeforeBlendingHotContents() {
        val b = Bench().ready().loaded()
        val phases = listOf(
            Phase(Setting(Operation.STANDARD, 1, 13, Direction.CLOCKWISE), 250_000),
            Phase(Setting(Operation.STANDARD, 7, 0, Direction.CLOCKWISE), 10_000),
        )
        assertTrue(b.c.startJob(JobSpec(JobKind.MANUAL, "série", phases, 260_000, cyclic = false)).ok)
        b.step(252_000)
        assertEquals(JobState.PAUSED.name, b.snap.jobState)
        assertTrue(b.events.any { it.type == EventType.JOB_PAUSED })
        assertTrue(b.tx.takeLast(5).all { it[2] == 0 })
        assertFalse(b.c.resume().ok)
        assertTrue(b.c.resume(hotBlendConfirmed = true).ok)
        b.step(3_000)
        assertEquals(JobState.RUNNING.name, b.snap.jobState)
        assertEquals(7, b.tx.last()[2])
    }

    @Test fun hotRampCanBeTurnedOff() {
        val b = Bench(ControllerConfig(hotRamp = false)).ready()
        b.c.startJob(Programs.manual(1, 13, Direction.CLOCKWISE, 300_000))
        b.step(200_000)
        b.c.stop(); b.step(3_000); b.c.clearFinished()
        assertTrue(b.c.startJob(Programs.manual(7, 0, Direction.CLOCKWISE, 30_000, hotBlendConfirmed = true)).ok)
        val mark = b.tx.size
        b.step(3_000)
        val speeds = b.tx.subList(mark, b.tx.size).filter { it[1] == Operation.STANDARD.wire }.map { it[2] }
        assertTrue("vitesses : $speeds", speeds.isNotEmpty() && speeds.all { it == 7 })
    }

    @Test fun turboRules() {
        val b = Bench().ready().loaded()
        assertTrue(b.c.turboPress().ok)
        b.step(5_000)
        val turbo = b.tx.count { it[1] == Operation.TURBO.wire }
        assertTrue("turbo limité à 3 s : $turbo", turbo in 28..31)
        assertTrue(b.events.any { it.type == EventType.TURBO_END })
        assertFalse(b.c.turboPress(Accessory.WHISK).ok)
        b.c.startJob(Programs.manual(1, 13, Direction.CLOCKWISE, 300_000))
        b.step(200_000)
        b.c.stop(); b.step(3_000); b.c.clearFinished()
        val v = b.c.turboPress()
        assertFalse(v.ok)
        assertTrue(v.has("turbo_hot"))
    }

    @Test fun policyLimits() {
        fun refused(speed: Int, temp: Int, dir: Direction) =
            !SafetyPolicy.checkJob(Programs.manual(speed, temp, dir, 60_000), HeatState(), ConnectCodec).isEmpty()
        assertTrue(refused(4, 13, Direction.CLOCKWISE))
        assertFalse(refused(3, 13, Direction.CLOCKWISE))
        assertTrue(refused(4, 0, Direction.COUNTER_CLOCKWISE))
        assertFalse(refused(10, 0, Direction.CLOCKWISE))
        assertTrue(refused(0, 0, Direction.CLOCKWISE))
        assertTrue(SafetyPolicy.checkJob(Programs.manual(7, 0, Direction.CLOCKWISE, 16 * 60_000), HeatState(), ConnectCodec).isNotEmpty())
        assertTrue(SafetyPolicy.checkJob(Programs.manual(5, 0, Direction.CLOCKWISE, 60_000, Accessory.WHISK), HeatState(), ConnectCodec).isNotEmpty())
        assertTrue(SafetyPolicy.checkJob(Programs.knead(121_000), HeatState(), ConnectCodec).isNotEmpty())
        assertTrue(SafetyPolicy.checkJob(Programs.toast(841_000), HeatState(), ConnectCodec).isNotEmpty())
        assertTrue(SafetyPolicy.checkJob(Programs.steam(), HeatState(), ConnectCodec).isEmpty())
    }

    @Test fun adjustDirectionGoesThroughStop() {
        val b = Bench().ready()
        b.c.startJob(Programs.manual(3, 0, Direction.CLOCKWISE, 60_000))
        b.step(3_000)
        assertTrue(b.c.adjust(direction = Direction.COUNTER_CLOCKWISE).ok)
        b.step(5_000)
        for (i in 1 until b.tx.size) {
            val a = b.tx[i - 1]
            val c = b.tx[i]
            if (a[1] == Operation.STANDARD.wire && c[1] == Operation.STANDARD.wire) assertEquals(a[4], c[4])
        }
        assertEquals(Direction.COUNTER_CLOCKWISE.wire, b.tx.last()[4])
        assertFalse(b.c.adjust(speed = 6).ok)
    }

    @Test fun longPauseCancels() {
        val b = Bench().ready()
        b.c.startJob(Programs.manual(2, 0, Direction.CLOCKWISE, 60_000))
        b.step(2_000)
        b.c.pause()
        b.step(10 * 60_000 + 1_000)
        assertEquals(JobState.ABORTED.name, b.snap.jobState)
    }

    @Test fun steamDoesNotSpinTheBlade() {
        val b = Bench().ready().loaded()
        assertTrue(b.c.startJob(Programs.steam(60_000)).ok)
        b.step(10_000)
        val steam = b.tx.filter { it[1] == Operation.STEAM.wire }
        assertTrue(steam.isNotEmpty())
        assertTrue(steam.all { it[2] == 0 && it[3] == 17 })
        assertEquals(0, b.snap.rpm)
    }

    /** Sans bol détecté : le moteur seul reste permis (réglage), jamais la chauffe. */
    @Test fun neverHeatsWithoutTheBowl() {
        val b = Bench().ready().loaded()
        b.board.bowlPresent = false
        b.step(500)
        val hot = Programs.manual(1, 5, Direction.CLOCKWISE, 30_000)
        assertTrue(b.c.startJob(hot).has("bowl"))
        assertTrue(b.c.startJob(Programs.manual(2, 0, Direction.CLOCKWISE, 30_000)).ok)
        b.step(1_000)
        assertTrue(b.c.adjust(temperatureLevel = 5).has("bowl"))
        b.c.stop()
        b.step(6_000)
        b.board.bowlPresent = true
        b.step(500)
        assertTrue(b.c.startJob(hot).ok)
        b.step(1_000)
        b.c.pause()
        b.step(6_000)
        b.board.bowlPresent = false
        b.step(500)
        assertTrue(b.c.resume().has("bowl"))
    }

    /** Trames relevées sur le robot : bol en place = 0x04 / 0x84, bol retiré = 0xC4. */
    @Test fun bowlBitIsInvertedOnTheRealRobot() {
        fun t(hex: String) = Mcc.decodeRx(Mcc.parseHex(hex))
        val on = t("55 1B B1 04 00 00 00 00 00 00 00 00 00 00 00 00 00 00 01 DB 13 3B 02 F6 00 47 AA")
        assertTrue(on.bowlPresent)
        assertEquals(475, on.weight)
        assertEquals(4923, on.firmwareVersion)
        val off = t("55 1B B1 C4 00 00 00 00 00 00 00 00 00 00 00 00 FF FF F9 70 13 3B 02 F6 00 92 AA")
        assertFalse(off.bowlPresent)
        assertTrue(off.lidOpen)
        assertEquals(-1680, off.weight)
    }

    /** Bol froid à 0 °C : pas de chauffe tant que la sonde n'a jamais répondu. */
    @Test fun probeMustHaveBeenSeenAliveOnce() {
        val b = Bench()
        b.board.coldReadsZero = true
        b.ready().loaded()
        val hot = Programs.manual(1, 5, Direction.CLOCKWISE, 30_000)
        assertTrue(b.c.startJob(hot).has("probe"))
        b.board.coldReadsZero = false   // eau chaude versée : la sonde répond
        b.step(500)
        b.board.coldReadsZero = true
        b.step(500)
        assertTrue(b.c.startJob(hot).ok)

        // Après redémarrage : si probeSeen vient des préférences persistées, la chauffe est autorisée même bol froid (0 °C).
        val rebooted = Bench(ControllerConfig(probeSeen = true))
        rebooted.board.coldReadsZero = true
        // `.loaded()` en plus : la garde « pas de chauffe à vide » refuserait la première et
        // masquerait ce que ce test veut montrer. La garde n'est pas relâchée pour autant.
        rebooted.ready().loaded()
        assertTrue(rebooted.c.startJob(hot).ok)
    }

    @Test fun tareIsAOneFramePulse() {
        val b = Bench().ready()
        b.board.contentWeightG = 600
        b.step(3_000)
        assertTrue(b.snap.weightG in 590..610)
        // demandée du doigt : rien tant que le poids bouge (main sur le robot), une seule trame ensuite
        b.c.tare()
        assertEquals(0, b.c.tick()[4].toInt())
        b.board.contentWeightG = 2_600
        b.step(600)
        b.board.contentWeightG = 600
        var pulses = 0
        for (i in 0 until 60) {
            b.step(100)
            b.clock.now += 1
            if (b.lastTare) pulses++
        }
        assertEquals(1, pulses)
        val frame = b.c.tick()
        assertEquals(0, frame[4].toInt())
        assertEquals(Mcc.TX_SIZE, frame.size)
    }

    // ------------------------------------------------------------------ base qui ment au repos

    /**
     * Codec d'essai : une base qui exécute tout, mais dont la température mesurée ne vaut rien. C'est le
     * seul trait qui compte ici ; le protocole reste celui du Connect.
     */
    private object UnreliableTempCodec : BoardCodec by ConnectCodec {
        override val temperatureReliable: Boolean get() = false
    }

    /** Sur une telle base, une présomption sans mesure suffit à interdire le Turbo. */
    @Test fun aPresumptionWithoutAnyMeasurementRefusesTurbo() {
        val refus = SafetyPolicy.checkSetting(
            Programs.turboSetting(), JobKind.TURBO, Accessory.BLADE,
            HeatState(measuredC = 0, mayBeHot = true), false, UnreliableTempCodec,
        )
        assertTrue(refus.map { it.code }.contains("turbo_hot"))
        // Et le refus ne cite aucune température : il n'y en a pas d'exploitable à citer.
        assertFalse(refus.first { it.code == "turbo_hot" }.message.contains("°C ("))
    }

    /** La même base, présomption levée : le Turbo repart. Sans cela la garde serait un blocage, pas une règle. */
    @Test fun clearingThePresumptionGivesTurboBack() {
        val ok = SafetyPolicy.checkSetting(
            Programs.turboSetting(), JobKind.TURBO, Accessory.BLADE,
            HeatState(measuredC = 0, mayBeHot = false), false, UnreliableTempCodec,
        )
        assertTrue(ok.toString(), ok.isEmpty())
    }

    /** Un zéro mesuré sur une base fiable vaut « froid » : aucune régression pour le Connect. */
    @Test fun aMeasuredZeroStillMeansColdOnAReliableBoard() {
        val ok = SafetyPolicy.checkSetting(
            Programs.turboSetting(), JobKind.TURBO, Accessory.BLADE,
            HeatState.measured(0), false, ConnectCodec,
        )
        assertTrue(ok.toString(), ok.isEmpty())
    }

    /** Mixage rapide : la présomption seule exige la confirmation, et le message ne cite pas de degrés. */
    @Test fun aPresumptionAloneAsksToConfirmAFastBlend() {
        val setting = Setting(Operation.STANDARD, 7, 0, Direction.CLOCKWISE)
        val refus = SafetyPolicy.checkSetting(
            setting, JobKind.MANUAL, Accessory.BLADE,
            HeatState(measuredC = 0, mayBeHot = true), false, UnreliableTempCodec,
        )
        assertTrue(refus.map { it.code }.contains(SafetyPolicy.HOT_BLEND))
        val confirme = SafetyPolicy.checkSetting(
            setting, JobKind.MANUAL, Accessory.BLADE,
            HeatState(measuredC = 0, mayBeHot = true), true, UnreliableTempCodec,
        )
        assertTrue(confirme.toString(), confirme.isEmpty())
    }

    /** Le Connect ne présume jamais : la mesure fait foi de bout en bout. */
    @Test fun theConnectNeverPresumesHeat() {
        val b = Bench().ready().loaded()
        assertTrue(b.c.startJob(Programs.manual(1, 13, Direction.CLOCKWISE, 300_000)).ok)
        b.step(200_000)
        assertFalse("la sonde répond : rien à présumer", b.c.contentMayBeHot)
        assertTrue("et elle dit chaud", b.snap.hot)
    }

    /** Les bornes de réglage viennent de la base pilotée, et non du Connect écrit en dur. */
    @Test fun rangesComeFromTheDrivenBoard() {
        val refus = SafetyPolicy.checkSetting(
            Setting(Operation.STANDARD, ConnectCodec.maxSpeed + 1, 0, Direction.CLOCKWISE),
            JobKind.MANUAL, Accessory.BLADE, HeatState.measured(20), false, ConnectCodec,
        )
        assertTrue(refus.map { it.code }.contains("speed_range"))
        assertTrue(refus.first { it.code == "speed_range" }.message.contains("${ConnectCodec.maxSpeed}"))
    }
}
