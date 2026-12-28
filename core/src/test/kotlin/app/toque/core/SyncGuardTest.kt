package app.toque.core

import app.toque.core.recipes.SyncGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** APP-M3 : une liste incomplète renvoyée par le site ne doit pas vider le catalogue. */
class SyncGuardTest {
    @Test fun usualRemovalsGoThrough() {
        assertTrue(SyncGuard.mayRemove(synced = 2000, toRemove = 0))
        assertTrue(SyncGuard.mayRemove(synced = 2000, toRemove = 25))
        assertTrue(SyncGuard.mayRemove(synced = 2000, toRemove = 300))
        assertTrue(SyncGuard.mayRemove(synced = 10, toRemove = 8))
    }

    @Test fun massRemovalIsRefused() {
        assertFalse(SyncGuard.mayRemove(synced = 2000, toRemove = 1990))
        assertFalse(SyncGuard.mayRemove(synced = 2000, toRemove = 401))
        assertFalse(SyncGuard.mayRemove(synced = 200, toRemove = 200))
        assertTrue(SyncGuard.mayRemove(synced = 2000, toRemove = 400))
    }

    /** Un vrai grand ménage du site finit par passer : la même suppression vue plusieurs synchros de suite. */
    @Test fun sameLargeRemovalSeenSeveralTimesGoesThrough() {
        val missing = setOf("a", "b")
        var refusals = SyncGuard.Refusals()
        repeat(SyncGuard.CONFIRMATIONS) {
            assertFalse(SyncGuard.mayRemove(synced = 200, toRemove = 199, missing = missing, refusals = refusals))
            refusals = refusals.next(missing)
        }
        assertTrue(SyncGuard.mayRemove(synced = 200, toRemove = 199, missing = missing, refusals = refusals))
        assertFalse("une autre liste repart de zéro", SyncGuard.mayRemove(synced = 200, toRemove = 199, missing = setOf("c"), refusals = refusals))
        assertEquals(1, refusals.next(setOf("c")).count)
    }

    @Test fun refusalsSurviveTheIndexFile() {
        val r = SyncGuard.Refusals().next(setOf("x", "y")).next(setOf("y", "x"))
        assertEquals(r, SyncGuard.Refusals.fromMap(r.toMap()))
        assertEquals(2, r.count)
        assertEquals(SyncGuard.Refusals(), SyncGuard.Refusals.fromMap(null))
    }
}
