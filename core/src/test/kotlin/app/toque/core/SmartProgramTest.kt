package app.toque.core

import app.toque.core.protocol.Direction
import app.toque.core.protocol.Operation
import app.toque.core.protocol.Smart
import app.toque.core.protocol.SmartProgram
import app.toque.core.protocol.SmartProgram.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartProgramTest {

    private data class Reglages(
        val fonction: Int,
        val niveau: Int,
        val celsius: Int,
        val demiPas: Int,
        val inverse: Boolean,
        val durees: Triple<Int, Int, Int>, // proposée, minimale, maximale
        val operation: Operation,
        val plage: IntRange,
    )

    private fun r(
        fonction: Int, niveau: Int, celsius: Int, demiPas: Int, inverse: Boolean,
        defaut: Int, min: Int, max: Int,
        operation: Operation = Operation.STANDARD,
        plage: IntRange = celsius..celsius,
    ) = Reglages(fonction, niveau, celsius, demiPas, inverse, Triple(defaut, min, max), operation, plage)

    private val attendu: Map<SmartProgram, Reglages> = mapOf(
        MIXER to r(12, 0, 0, 16, false, 30, 30, 120),
        SMOOTHIE to r(13, 0, 0, 20, false, 60, 30, 120),
        EGGS to r(8, 1, 130, 2, false, 480, 60, 1200),
        SOUS_VIDE to r(9, 1, 60, 2, true, 21600, 900, 43200, plage = 40..85),
        RICE to r(1, 14, 100, 2, true, 1800, 1200, 2400),
        KETTLE to r(3, 14, 100, 2, true, 600, 60, 1200),
        MIJOTER_BRASSE to r(10, 1, 90, 2, true, 14400, 900, 28800, plage = 60..100),
        MIJOTER_REPOS to r(10, 1, 90, 0, true, 14400, 900, 28800, plage = 60..100),
        FERMENTER_BRASSE to r(11, 1, 40, 2, true, 28800, 1800, 43200, plage = 30..50),
        FERMENTER_REPOS to r(11, 1, 40, 0, true, 28800, 1800, 43200, plage = 30..50),
        SAISIR_BRASSE to r(4, 20, 0, 2, true, 420, 60, 840, Operation.TOAST),
        SAISIR_REPOS to r(4, 20, 0, 0, true, 420, 60, 840, Operation.TOAST),
        MALAXER_V4 to r(5, 0, 0, 8, false, 120, 30, 120, Operation.KNEAD),
        MALAXER_V4_INVERSE to r(5, 0, 0, 8, true, 120, 30, 120, Operation.KNEAD),
        MALAXER_REPOS to r(5, 0, 0, 0, false, 120, 30, 120, Operation.KNEAD),
        MALAXER_REPOS_INVERSE to r(5, 0, 0, 0, true, 120, 30, 120, Operation.KNEAD),
        PRELAVAGE_V10 to r(6, 1, 0, 20, false, 90, 90, 90),
        PRELAVAGE_V4_INVERSE to r(6, 1, 0, 8, true, 90, 90, 90),
        NETTOYAGE_V10 to r(7, 1, 0, 20, false, 1035, 1035, 1035),
        NETTOYAGE_CHAUFFE to r(7, 2, 0, 2, false, 1035, 1035, 1035),
        NETTOYAGE_V4_INVERSE to r(7, 1, 0, 8, true, 1035, 1035, 1035),
        NETTOYAGE_FIN to r(7, 0, 0, 20, false, 1035, 1035, 1035),
    )

    @Test
    fun `chaque programme a les réglages de l'appli d'origine`() {
        assertEquals(SmartProgram.values().toList(), attendu.keys.toList())
        for ((p, a) in attendu) {
            val lu = Reglages(p.function, p.level, p.celsius, p.speedHalfSteps, p.reverse,
                Triple(p.defaultS, p.minS, p.maxS), p.operation, p.minCelsius..p.maxCelsius)
            assertEquals(p.name, a, lu)
        }
    }

    @Test
    fun `vitesse, sens et nettoyage se déduisent des réglages`() {
        for ((p, a) in attendu) {
            assertEquals(p.name, a.demiPas / 2, p.speed)
            assertEquals(p.name, if (a.inverse) Direction.COUNTER_CLOCKWISE else Direction.CLOCKWISE, p.direction)
        }
        assertEquals(
            listOf(PRELAVAGE_V10, PRELAVAGE_V4_INVERSE, NETTOYAGE_V10, NETTOYAGE_CHAUFFE, NETTOYAGE_V4_INVERSE, NETTOYAGE_FIN),
            SmartProgram.values().filter { it.nettoyage },
        )
    }

    @Test
    fun `la température visée est la température exacte, sinon celle du niveau`() {
        val attendues = mapOf(
            EGGS to 130, SOUS_VIDE to 60, RICE to 100, KETTLE to 100, MIJOTER_BRASSE to 90, MIJOTER_REPOS to 90,
            FERMENTER_BRASSE to 40, FERMENTER_REPOS to 40, SAISIR_BRASSE to 130, SAISIR_REPOS to 130,
            PRELAVAGE_V10 to 37, PRELAVAGE_V4_INVERSE to 37, NETTOYAGE_V10 to 37, NETTOYAGE_CHAUFFE to 40,
            NETTOYAGE_V4_INVERSE to 37,
        )
        for (p in SmartProgram.values()) assertEquals(p.name, attendues[p] ?: 0, p.targetCelsius)
    }

    @Test
    fun `allowsCelsius accepte les bornes et refuse au-delà`() {
        for ((p, a) in attendu) {
            if (a.celsius == 0) {
                for (c in 0..130) assertFalse("${p.name} $c", p.allowsCelsius(c))
                continue
            }
            assertTrue(p.name, p.allowsCelsius(a.plage.first))
            assertTrue(p.name, p.allowsCelsius(a.plage.last))
            assertFalse(p.name, p.allowsCelsius(a.plage.first - 1))
            assertFalse(p.name, p.allowsCelsius(a.plage.last + 1))
        }
    }

    @Test
    fun `toqueLevelFor donne le niveau exact, sinon celui du dessous`() {
        assertEquals(0, SmartProgram.toqueLevelFor(0))
        assertEquals(1, SmartProgram.toqueLevelFor(37))
        assertEquals(1, SmartProgram.toqueLevelFor(40)) // absent de la table du Connect
        assertEquals(2, SmartProgram.toqueLevelFor(45))
        assertEquals(11, SmartProgram.toqueLevelFor(92)) // table du Connect, pas celle du Smart
        assertEquals(19, SmartProgram.toqueLevelFor(130))
    }

    @Test
    fun `sous 37 degrés il n'y a aucun niveau, même dans la plage de fermentation`() {
        assertTrue(FERMENTER_REPOS.allowsCelsius(30))
        for (c in listOf(1, 30, 36)) {
            assertThrows(IllegalStateException::class.java) { SmartProgram.toqueLevelFor(c) }
        }
    }

    @Test
    fun `les réglages de chaque programme passent les contrôles de la trame`() {
        for (p in SmartProgram.values()) {
            for (s in listOf(p.minS, p.defaultS, p.maxS)) {
                Smart.buildTx(
                    sequence = 1, temperatureLevel = p.level, speedHalfSteps = p.speedHalfSteps,
                    reverse = p.reverse, function = p.function, celsius = p.celsius,
                    hours = s / 3600, minutes = s / 60 % 60, seconds = s % 60,
                )
            }
            assertTrue(p.name, p.defaultS in p.minS..p.maxS)
        }
    }
}
