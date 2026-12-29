package app.toque.core

import app.toque.core.time.ScreenSleep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScreenSleepTest {
    @Test fun choicesGoFromNeverToHalfAnHour() {
        assertEquals(listOf(0, 1, 2, 5, 10, 15, 30), ScreenSleep.CHOICES_MIN)
    }

    @Test fun androidTimeoutOfEachChoice() {
        assertEquals(60_000, ScreenSleep.timeoutMs(1))
        assertEquals(30 * 60_000, ScreenSleep.timeoutMs(30))
        // « Jamais » : la plus grande valeur qu'Android accepte
        assertEquals(Int.MAX_VALUE, ScreenSleep.timeoutMs(0))
    }

    @Test fun stepsWalkTheListAndStopAtItsEnds() {
        assertEquals(10, ScreenSleep.step(5, +1))
        assertEquals(2, ScreenSleep.step(5, -1))
        assertEquals(30, ScreenSleep.step(30, +1))
        assertEquals(0, ScreenSleep.step(0, -1))
        // une valeur hors liste (réglée par Android, pas par Bae) repart du choix le plus proche au-dessus
        assertEquals(5, ScreenSleep.step(3, +1))
        assertEquals(2, ScreenSleep.step(3, -1))
    }

    @Test fun androidValueReadBack() {
        assertEquals(10, ScreenSleep.minutesOf(600_000))
        assertEquals(0, ScreenSleep.minutesOf(Int.MAX_VALUE))
        // 30 s ou 45 s, réglés hors de Bae : arrondis à la minute du dessus pour l'affichage
        assertEquals(1, ScreenSleep.minutesOf(30_000))
        assertNull(ScreenSleep.minutesOf(-1))
    }
}
