package app.toque.core

import app.toque.core.time.ScreenSleep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScreenSleepTest {
    @Test fun choicesGoFromHalfAMinuteToNever() {
        assertEquals(listOf(30, 60, 120, 300, 600, 900, 1800, 0), ScreenSleep.CHOICES_S)
    }

    @Test fun androidTimeoutOfEachChoice() {
        assertEquals(30_000, ScreenSleep.timeoutMs(30))
        assertEquals(30 * 60_000, ScreenSleep.timeoutMs(1800))
        // « Jamais » : la plus grande valeur qu'Android accepte
        assertEquals(Int.MAX_VALUE, ScreenSleep.timeoutMs(0))
    }

    @Test fun androidValueReadBackAsWhatAndroidApplies() {
        assertEquals(600, ScreenSleep.secondsOf(600_000))
        assertEquals(0, ScreenSleep.secondsOf(Int.MAX_VALUE))
        // mesuré sur le Smart de référence : 0, qu'Android applique comme son minimum de 10 s
        assertEquals(10, ScreenSleep.secondsOf(0))
        assertEquals(15, ScreenSleep.secondsOf(15_000))
        assertNull(ScreenSleep.secondsOf(-1))
    }

    @Test fun stepsWalkFromShortToLongAndStopAtTheEnds() {
        assertEquals(600, ScreenSleep.step(300, +1))
        assertEquals(120, ScreenSleep.step(300, -1))
        assertEquals(0, ScreenSleep.step(1800, +1))
        assertEquals(1800, ScreenSleep.step(0, -1))
        assertEquals(0, ScreenSleep.step(0, +1))
        assertEquals(30, ScreenSleep.step(30, -1))
        // hors liste : le plancher de 10 s d'Android, puis une valeur réglée ailleurs
        assertEquals(30, ScreenSleep.step(10, +1))
        assertEquals(10, ScreenSleep.step(10, -1))
        assertEquals(300, ScreenSleep.step(180, +1))
        assertEquals(120, ScreenSleep.step(180, -1))
    }

    @Test fun theDefaultIsFiveMinutesAndOneOfTheChoices() {
        assertEquals(300, ScreenSleep.DEFAULT_S)
        assertEquals(true, ScreenSleep.DEFAULT_S in ScreenSleep.CHOICES_S)
    }
}
