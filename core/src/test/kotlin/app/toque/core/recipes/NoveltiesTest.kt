package app.toque.core.recipes

import app.toque.core.json.Json
import app.toque.core.json.obj
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Nouveautés Lidl : date de première vue des recettes arrivées par la synchro de nuit (lot R0 de l'étude RSS). */
class NoveltiesTest {
    private val day = 86_400_000L
    private val t0 = 1_766_000_000_000L   // décembre 2025, une date quelconque

    /** Une synchro : [before] le catalogue avant, [indexed] les fiches déjà connues de l'index, [arrived] les fiches reçues. */
    private fun sync(n: Novelties, now: Long, before: Set<String>, indexed: Set<String>, arrived: List<String>): Novelties {
        val quiet = n.quiet(before.size)
        var x = n.started(now)
        for (id in arrived) x = x.arrived(id, known = id in indexed || id in before, quiet = quiet, now = now)
        return x
    }

    @Test fun theFirstSyncAfterSetupMarksNothing() {
        // mise en place : le catalogue existant (2 000 recettes) n'est pas « nouveau »
        val catalogue = (1..2000).map { "mc-$it" }.toSet()
        val n = sync(Novelties(), t0, catalogue, emptySet(), listOf("mc-1", "mc-2", "mc-2001"))
        assertEquals(t0, n.since)
        assertTrue(n.seen.isEmpty())
        assertTrue(n.pick(t0, catalogue.map { it }, { it }).isEmpty())
    }

    @Test fun anEmptyCatalogueIsAFirstFillNotNews() {
        // robot neuf ou base effacée : la première synchro complète remplit le catalogue sans rien marquer
        val n = sync(Novelties(since = t0), t0 + day, emptySet(), emptySet(), (1..2000).map { "mc-$it" })
        assertTrue(n.seen.isEmpty())
    }

    @Test fun onlyRecipesNeverSeenBeforeAreNew() {
        val before = setOf("mc-1", "mc-2", "mc-3")
        // mc-2 modifiée sur le site (re-téléchargée) ; mc-3 absente de l'index (langue changée) mais au catalogue ; mc-9 nouvelle
        val n = sync(Novelties(since = t0), t0 + day, before, setOf("mc-1", "mc-2"), listOf("mc-2", "mc-3", "mc-9"))
        assertEquals(mapOf("mc-9" to t0 + day), n.seen)
        // revue à la synchro suivante (modifiée, ou fiche re-téléchargée) : la date de première vue ne bouge pas
        val again = n.arrived("mc-9", known = false, quiet = false, now = t0 + 3 * day)
        assertEquals(t0 + day, again.seen["mc-9"])
    }

    @Test fun newsLastThirtyDaysThenDisappear() {
        val n = Novelties(since = t0, seen = mapOf("a" to t0, "b" to t0 + 10 * day))
        val ids = listOf("a", "b", "c")
        assertEquals(listOf("b", "a"), n.pick(t0 + 29 * day, ids, { it }))
        assertEquals(listOf("b"), n.pick(t0 + 31 * day, ids, { it }))
        assertTrue(n.pick(t0 + 41 * day, ids, { it }).isEmpty())
        assertTrue(n.isNew("b", t0 + 39 * day))
        assertFalse(n.isNew("a", t0 + 30 * day))
        // la purge (fin de synchro) retire les expirées et celles qui ont quitté le catalogue
        val p = n.purged(t0 + 31 * day) { it != "zz" }
        assertEquals(setOf("b"), p.seen.keys)
        assertEquals(emptySet<String>(), n.purged(t0 + 12 * day) { it == "zz" }.seen.keys)
    }

    @Test fun aClockFarAheadDoesNotPinARecipeForever() {
        // horloge du robot fausse au moment de la synchro (an 2030), corrigée ensuite : la date est ignorée
        val n = Novelties(since = t0, seen = mapOf("a" to t0 + 1500 * day, "b" to t0))
        assertEquals(listOf("b"), n.pick(t0 + day, listOf("a", "b"), { it }))
        assertEquals(setOf("b"), n.purged(t0 + day) { true }.seen.keys)
    }

    @Test fun pickKeepsTheProfileFilterAndTheMaximum() {
        val seen = (1..20).associate { "mc-$it" to t0 + it * 60_000L }
        val n = Novelties(since = t0, seen = seen)
        // le profil (régime, allergies, enfant) a déjà retiré mc-20 et mc-19 de la liste montrée
        val shown = (1..18).map { "mc-$it" } + listOf("bae-1")
        val p = n.pick(t0 + day, shown, { it }, max = 5)
        assertEquals(listOf("mc-18", "mc-17", "mc-16", "mc-15", "mc-14"), p)
        assertEquals(Novelties.MAX_SHOWN, n.pick(t0 + day, shown, { it }).size)
        // ordre stable à date égale
        val tie = Novelties(since = t0, seen = mapOf("b" to t0, "a" to t0))
        assertEquals(listOf("a", "b"), tie.pick(t0, listOf("b", "a"), { it }))
    }

    @Test fun storedAndReadBackSafely() {
        val n = Novelties(since = t0, seen = mapOf("mc-1" to t0 + day))
        val back = Novelties.fromMap(Json.parse(Json.write(n.toMap())).obj())
        assertEquals(n, back)
        // fichier abîmé ou d'une autre version : valeurs illisibles ignorées, jamais d'exception
        val odd = Novelties.fromMap(Json.parse("""{"since":"x","seen":{"a":"hier","b":-5,"c":12.0,"d":${t0}}}""").obj())
        assertEquals(0L, odd.since)
        assertEquals(mapOf("c" to 12L, "d" to t0), odd.seen)
        // taille bornée : les plus récentes sont gardées
        var big = Novelties(since = t0)
        for (i in 1..(Novelties.MAX_KEPT + 50)) big = big.arrived("mc-$i", known = false, quiet = false, now = t0 + i)
        assertEquals(Novelties.MAX_KEPT, big.seen.size)
        assertTrue("mc-${Novelties.MAX_KEPT + 50}" in big.seen)
        assertFalse("mc-1" in big.seen)
    }
}
