package app.toque.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * UI-M1, UI-M2, UI-B13 : boucle de rafraîchissement commune aux écrans. Elle s'arrête pour de bon quand
 * l'écran est caché, même depuis son propre tour (RunScreen fait `a.back()` dans `refresh()`), ne se
 * dédouble jamais, et se met en pause tant que l'appli n'est pas visible (appli Lidl, réglages Android).
 */
class TickerTest {
    /** Horloge et file d'attente simulées, à la place du Handler du fil principal. */
    private class FakeLoop {
        var now = 0L
        val queue = ArrayList<Pair<Runnable, Long>>()
        val post: (Runnable, Long) -> Unit = { r, ms -> queue += r to now + ms }
        val cancel: (Runnable) -> Unit = { r -> queue.removeAll { it.first === r } }
        fun advance(ms: Long) {
            val end = now + ms
            while (true) {
                val next = queue.filter { it.second <= end }.minByOrNull { it.second } ?: break
                queue.remove(next)
                now = next.second
                next.first.run()
            }
            now = end
        }
    }

    private val loop = FakeLoop()
    private val ticker = Ticker(loop.post, loop.cancel)

    @Test fun tourneAIntervalleRegulier() {
        var n = 0
        ticker.start(300) { n++ }
        loop.advance(299)
        assertEquals(0, n)
        loop.advance(601)
        assertEquals(3, n)
        assertEquals(1, loop.queue.size)
    }

    @Test fun premierTourImmediatSiDemande() {
        var n = 0
        ticker.start(500, firstAfter = 0) { n++ }
        loop.advance(0)
        assertEquals(1, n)
        loop.advance(500)
        assertEquals(2, n)
    }

    /** UI-M1 : le tour cache l'écran (retour arrière) : plus aucun tour ensuite. */
    @Test fun unTourQuiArreteLaBoucleNeLaRelancePas() {
        var n = 0
        ticker.start(300) { n++; ticker.stop() }
        loop.advance(3_000)
        assertEquals(1, n)
        assertTrue(loop.queue.isEmpty())
        assertFalse(ticker.running)
    }

    /** UI-M1 : caché puis réaffiché pendant le même tour : une seule boucle, pas deux. */
    @Test fun arretPuisRelanceDansLeTourNeDedoublePas() {
        var n = 0
        lateinit var body: () -> Unit
        body = { n++; if (n == 1) { ticker.stop(); ticker.start(300, body = body) } }
        ticker.start(300, body = body)
        loop.advance(300)
        assertEquals(1, loop.queue.size)
        loop.advance(3_000)
        assertEquals(11, n)
        assertEquals(1, loop.queue.size)
    }

    @Test fun deuxDemarragesNeFontQuUneBoucle() {
        var n = 0
        ticker.start(300) { n++ }
        ticker.start(300) { n++ }
        loop.advance(900)
        assertEquals(3, n)
        assertEquals(1, loop.queue.size)
    }

    /** UI-M2 : appli cachée (onStop) : plus de tour ; revenue (onStart) : un tour tout de suite, puis au rythme. */
    @Test fun pauseQuandLAppliEstCacheePuisReprise() {
        var n = 0
        ticker.start(10_000) { n++ }
        ticker.pause()
        assertTrue(loop.queue.isEmpty())
        loop.advance(60_000)
        assertEquals(0, n)
        ticker.resume()
        loop.advance(0)
        assertEquals(1, n)
        loop.advance(10_000)
        assertEquals(2, n)
        assertEquals(1, loop.queue.size)
    }

    @Test fun repriseSansPauseNeDedoublePas() {
        var n = 0
        ticker.start(300) { n++ }
        ticker.resume()
        loop.advance(900)
        assertEquals(3, n)
        assertEquals(1, loop.queue.size)
    }

    @Test fun repriseDUneBoucleArreteeNeFaitRien() {
        var n = 0
        ticker.start(300) { n++ }
        ticker.pause()
        ticker.stop()
        ticker.resume()
        loop.advance(3_000)
        assertEquals(0, n)
        assertTrue(loop.queue.isEmpty())
    }

    /** Écran affiché pendant que l'appli est cachée : il attendra la reprise. */
    @Test fun demarrageEnPauseAttendLaReprise() {
        var n = 0
        ticker.pause()
        ticker.start(300) { n++ }
        loop.advance(3_000)
        assertEquals(0, n)
        ticker.resume()
        loop.advance(0)
        assertEquals(1, n)
    }

    /** Écran caché pendant la pause (un autre est passé devant) : réaffiché plus tard, il repart normalement. */
    @Test fun arretPendantLaPauseOublieLaPause() {
        var n = 0
        ticker.start(300) { n++ }
        ticker.pause()
        ticker.stop()
        ticker.start(300) { n++ }
        loop.advance(300)
        assertEquals(1, n)
    }

    /** Une exception dans un tour ne doit pas laisser une boucle à moitié arrêtée : elle remonte, sans relance. */
    @Test fun exceptionDansUnTourRemonteSansRelance() {
        ticker.start(300) { throw IllegalStateException("panne") }
        try { loop.advance(300) } catch (_: IllegalStateException) {}
        assertTrue(loop.queue.isEmpty())
    }
}
