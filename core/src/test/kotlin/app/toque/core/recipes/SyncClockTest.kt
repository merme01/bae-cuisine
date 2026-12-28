package app.toque.core.recipes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * L'horloge de la synchro nocturne. Ce qui s'éprouve ici est une suite d'évènements qui s'étale sur
 * des nuits et que personne ne peut observer sur le robot : une synchro coupée, sa reprise, et le
 * refus qui fait que la reprise n'a jamais lieu.
 */
class SyncClockTest {

    private val nuit = 1_700_000_000_000L   // un 3 h 30 quelconque

    @Test fun `une synchro coupee ne bloque pas sa reprise`() {
        // Première nuit : rien n'a jamais été synchronisé, on y va.
        assertEquals(SyncClock.Due.RUN, SyncClock.due(autoSync = true, busy = false, lastSyncMs = 0, now = nuit))

        // Coupée au bout de dix minutes par le plafond de JobScheduler : l'horloge ne bouge pas.
        val apres = SyncClock.stampAfter(complete = false, now = nuit + 600_000)
        assertNull("une synchro coupée ne doit pas armer le garde-fou des six heures", apres)

        // La reprise, déposée aussitôt, travaille vraiment. C'est tout l'enjeu : si la coupure avait
        // armé l'horloge, la reprise se serait refusée six heures durant.
        val enregistre = apres ?: 0L
        assertEquals(
            SyncClock.Due.RUN,
            SyncClock.due(autoSync = true, busy = false, lastSyncMs = enregistre, now = nuit + 660_000),
        )
    }

    @Test fun `une synchro complete arme bien l'horloge`() {
        val stamp = SyncClock.stampAfter(complete = true, now = nuit)
        assertEquals(nuit, stamp)
        // Une heure plus tard, inutile de recommencer…
        assertEquals(SyncClock.Due.SKIP, SyncClock.due(true, busy = false, lastSyncMs = stamp!!, now = nuit + 3600_000))
        // …et six heures plus tard, c'est permis.
        assertEquals(SyncClock.Due.RUN, SyncClock.due(true, busy = false, lastSyncMs = stamp, now = nuit + SyncClock.FRESH_MS))
    }

    /**
     * Le cas que le travail de nuit perdait en silence : l'utilisateur a lancé une synchro à la main
     * juste avant 3 h 30. Le travail ne doit ni s'empiler dessus, ni se croire fait.
     */
    @Test fun `une synchro deja en cours fait revenir, pas abandonner`() {
        assertEquals(SyncClock.Due.RETRY, SyncClock.due(autoSync = true, busy = true, lastSyncMs = 0, now = nuit))
        // Même avec un catalogue frais : tant qu'une synchro tourne, on ne conclut rien de l'horloge.
        assertEquals(SyncClock.Due.RETRY, SyncClock.due(true, busy = true, lastSyncMs = nuit, now = nuit + 60_000))
    }

    @Test fun `synchro automatique desactivee, on ne revient pas`() {
        // SKIP et non RETRY : redéposer un travail que l'utilisateur a désactivé serait de
        // l'acharnement, et le travail reviendrait indéfiniment.
        assertEquals(SyncClock.Due.SKIP, SyncClock.due(autoSync = false, busy = false, lastSyncMs = 0, now = nuit))
        assertEquals(SyncClock.Due.SKIP, SyncClock.due(autoSync = false, busy = true, lastSyncMs = 0, now = nuit))
    }

    /**
     * Les essais ci-dessus éprouvent la décision ; celui-ci éprouve qu'elle est **branchée**. Sans
     * lui, remettre `prefs.lastSyncMs = System.currentTimeMillis()` dans `OnlineSync.finish()` —
     * l'écriture inconditionnelle qui faisait qu'une coupure refusait sa propre reprise —
     * laisserait tous les essais verts.
     *
     * Affirmation sur le texte des sources, faute de mieux et sans faire semblant : `OnlineSync`
     * exige un `Context` Android et ce dépôt n'a pas Robolectric, donc `finish()` ne peut pas être
     * appelé dans un essai unitaire. Le portée est limitée à `OnlineSync.kt` : `LidlSync` a sa
     * propre synchro, hors de ce chemin.
     */
    @Test fun `l'horloge n'est ecrite qu'a travers SyncClock`() {
        val source = java.io.File("../app/src/main/kotlin/app/toque/recipes/OnlineSync.kt")
        assertTrue("introuvable : ${source.absolutePath}", source.isFile)
        val writes = source.readLines().withIndex().filter { it.value.contains("lastSyncMs =") }
        assertEquals("OnlineSync doit écrire l'horloge exactement une fois", 1, writes.size)
        assertTrue(
            "OnlineSync.kt:${writes[0].index + 1} écrit lastSyncMs sans passer par SyncClock.stampAfter : " +
                "une synchro coupée armerait le garde-fou des six heures et refuserait sa propre reprise — " +
                writes[0].value.trim(),
            writes[0].value.contains("SyncClock.stampAfter"),
        )
    }

    /**
     * Le pendant pour la reprise : un travail de nuit qui se termine sur `jobFinished(params, false)`
     * en toutes circonstances abandonne la nuit où une synchro tenait déjà la place. La valeur doit
     * donc venir de la décision, jamais d'une constante.
     */
    @Test fun `le travail de nuit ne se termine jamais sur un faux constant`() {
        val calls = syncService().withIndex().filter { it.value.contains("jobFinished(") }
        assertEquals("un seul jobFinished attendu", 1, calls.size)
        // `contains("Due.RETRY")` ne suffirait pas : `due != SyncClock.Due.RETRY` le contient aussi.
        assertEquals(
            "SyncService.kt:${calls[0].index + 1} : jobFinished doit décider de la reprise, pas la constante",
            "jobFinished(params, due == SyncClock.Due.RETRY)", calls[0].value.trim(),
        )
    }

    /**
     * Le trou que les essais précédents laissaient : ils éprouvent la décision et l'usage de sa
     * sortie, mais rien ne disait que ses **entrées** sont les vraies. Remplacer `OnlineSync.busy()`
     * par `false` dans l'appel à `due` les laissait tous verts et ramenait le défaut de la nuit
     * perdue — exactement la cécité reprochée au garde-fou de `startService`, qui était aveugle dans
     * les deux fichiers qu'il corrigeait. Même remède, donc : on affirme sur l'appel lui-même.
     */
    @Test fun `la decision est prise sur l'etat reel de la synchro`() {
        val calls = syncService().withIndex().filter { it.value.contains("SyncClock.due(") }
        assertEquals("un seul appel à SyncClock.due attendu", 1, calls.size)
        val call = calls[0].value
        assertTrue(
            "SyncService.kt:${calls[0].index + 1} : le « déjà en cours » doit venir du verrou de " +
                "OnlineSync, pas d'une constante ni d'une préférence — ${call.trim()}",
            call.contains("OnlineSync.busy()"),
        )
        // Les trois autres entrées, tant qu'on y est : désactivation et fraîcheur réelles.
        assertTrue("autoSync doit venir des préférences — ${call.trim()}", call.contains("prefs.autoSync"))
        assertTrue("l'horloge doit venir des préférences — ${call.trim()}", call.contains("prefs.lastSyncMs"))
    }

    /**
     * Ce qui échappe à `OnlineSync.sync` (il ne rattrape que les `Exception`) laisse la synchro dans
     * un état inconnu : le travail doit se redéposer, pas se déclarer fait. Sans cette affirmation,
     * supprimer le `due = SyncClock.Due.RETRY` du `catch` passait inaperçu.
     */
    @Test fun `un echec non rattrape fait redeposer le travail`() {
        val lines = syncService()
        val catchAt = lines.indexOfFirst { it.contains("catch (t: Throwable)") }
        assertTrue("le filet du fil de synchro a disparu", catchAt >= 0)
        val end = (catchAt + 1 until lines.size).firstOrNull { it -> lines[it].contains("} finally {") } ?: lines.size
        assertTrue(
            "le catch du fil de synchro ne force plus la reprise : le travail se déclarerait fait",
            lines.subList(catchAt, end).any { it.contains("= SyncClock.Due.RETRY") },
        )
    }

    private fun syncService(): List<String> {
        val source = java.io.File("../app/src/main/kotlin/app/toque/recipes/SyncService.kt")
        assertTrue("introuvable : ${source.absolutePath}", source.isFile)
        return source.readLines()
    }
}
