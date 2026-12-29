package app.toque.core.recipes

import app.toque.core.machine.Accessory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Réglages importés vérifiés, retenus par recette (id + empreinte du réglage), gardés dans un fichier à part. */
class ReviewedSettingsTest {
    private fun manual(sec: Int, speed: Int, tempC: Int = 0) = StepMachine(StepProgram.MANUAL, seconds = sec, speed = speed, tempC = tempC)

    private val lidl = Recipe(
        id = "mc-42", title = "Soupe Lidl",
        steps = listOf(
            Step("Mettre les carottes."),
            Step("Mixer 10 s vitesse 5.", manual(10, 5), needsReview = true),
            Step("Cuire 20 min à 100 °C.", manual(1200, 1, 100), needsReview = true),
            Step("Rectifier l'assaisonnement.", manual(5, 2)),
            Step("Servir."),
        ),
    )

    @Test fun theFingerprintCoversEverythingThatGoesToTheMotor() {
        val base = StepMachine(StepProgram.MANUAL, seconds = 60, speed = 3, tempC = 100, reverse = false, accessory = Accessory.BLADE, pulses = 0)
        val changed = listOf(
            base.copy(program = StepProgram.KNEAD), base.copy(seconds = 61), base.copy(speed = 2), base.copy(tempC = 90),
            base.copy(reverse = true), base.copy(accessory = Accessory.WHISK), base.copy(pulses = 3),
        )
        val p = ReviewedSettings.print(base)
        assertEquals(p, ReviewedSettings.print(base.copy()))
        for (m in changed) assertTrue("$m", ReviewedSettings.print(m) != p)
        assertEquals(changed.size, changed.map { ReviewedSettings.print(it) }.toSet().size)
    }

    @Test fun onlyMarkedSettingsThatAreNotYetVerifiedArePending() {
        val v0 = ReviewedSettings()
        assertEquals(listOf(1, 2), v0.pending(lidl).map { it.index })
        assertEquals("Mixer 10 s vitesse 5.", v0.pending(lidl)[0].text)
        // la fenêtre de lancement a montré le premier seulement : seul lui est vérifié
        val v1 = v0.with(lidl.id, listOf(ReviewedSettings.print(manual(10, 5))))
        assertEquals(listOf(2), v1.pending(lidl).map { it.index })
        assertTrue(v1.isVerified(lidl.id, manual(10, 5)))
        assertFalse(v1.isVerified("mc-43", manual(10, 5)))     // par recette : une autre recette n'en profite pas
        val v2 = v1.with(lidl.id, v1.pending(lidl).map { it.print })
        assertTrue(v2.pending(lidl).isEmpty())
    }

    @Test fun aChangedSettingIsPendingAgainButAMovedOneIsNot() {
        val v = ReviewedSettings().with(lidl.id, ReviewedSettings().pending(lidl).map { it.print })
        // synchro : la durée de cuisson change → à vérifier de nouveau, l'autre réglage reste vérifié
        val synced = lidl.copy(steps = lidl.steps.map { if (it.machine == manual(1200, 1, 100)) it.copy(machine = manual(1500, 1, 100)) else it })
        assertEquals(listOf("Cuire 20 min à 100 °C."), v.pending(synced).map { it.text })
        // étapes réordonnées (une étape insérée devant) : les réglages sont les mêmes, rien à revérifier
        val moved = lidl.copy(steps = listOf(Step("Laver les carottes.")) + lidl.steps.reversed())
        assertTrue(v.pending(moved).isEmpty())
        // réordonnées ET modifiées : le réglage modifié redevient à vérifier, à sa nouvelle place
        val movedChanged = lidl.copy(steps = listOf(lidl.steps[2].copy(machine = manual(1200, 2, 100)), lidl.steps[1]))
        assertEquals(listOf(0), v.pending(movedChanged).map { it.index })
    }

    @Test fun forgettingARecipeOrEverything() {
        val v = ReviewedSettings().with("a", listOf("x")).with("b", listOf("y"))
        assertEquals(setOf("b"), v.without("a").byRecipe.keys)
        assertEquals(v, v.without("rien"))
        assertTrue(ReviewedSettings().byRecipe.isEmpty())
    }

    @Test fun theStoreIsBoundedAndKeepsTheMostRecent() {
        var v = ReviewedSettings()
        for (i in 1..ReviewedSettings.MAX_RECIPES + 5) v = v.with("r$i", listOf("p"))
        assertEquals(ReviewedSettings.MAX_RECIPES, v.byRecipe.size)
        assertFalse("r1" in v.byRecipe)
        // une recette revérifiée redevient la plus récente : elle n'est pas la prochaine retirée
        v = v.with("r6", listOf("q"))
        for (i in 1..5) v = v.with("n$i", listOf("p"))
        assertTrue("r6" in v.byRecipe)
        assertFalse("r7" in v.byRecipe)
        val many = (1..ReviewedSettings.MAX_PER_RECIPE + 10).map { "p$it" }
        val w = ReviewedSettings().with("x", many)
        assertEquals(ReviewedSettings.MAX_PER_RECIPE, w.byRecipe.getValue("x").size)
        assertTrue("p${ReviewedSettings.MAX_PER_RECIPE + 10}" in w.byRecipe.getValue("x"))
    }

    @Test fun theBookSurvivesARestartAndNeverThrowsOnABadFile() {
        val dir: File = Files.createTempDirectory("toque-verif").toFile()
        val f = File(dir, "reglages-verifies.json")
        val log = ArrayList<String>()
        val book = ReviewBook(f) { log += it }
        assertEquals(2, book.pending(lidl).size)
        assertEquals(2, book.record(lidl.id, lidl.title, book.pending(lidl).map { it.print }, "téléphone"))
        assertTrue(log.toString(), log.any { "« Soupe Lidl »" in it && "2 réglages" in it && "téléphone" in it })
        // redémarrage : relu du fichier
        val again = ReviewBook(f)
        assertTrue(again.pending(lidl).isEmpty())
        assertTrue(again.hasAny(lidl.id))
        // « Revérifier les réglages » : la recette redevient à vérifier, sur le disque aussi
        assertTrue(again.forget(lidl.id, "robot"))
        assertEquals(2, ReviewBook(f).pending(lidl).size)
        again.record("a", "A", listOf("x"), "robot"); again.record("b", "B", listOf("y"), "robot")
        assertEquals(2, again.clear("robot"))
        assertTrue(ReviewBook(f).state.byRecipe.isEmpty())
        // fichier abîmé, ou valeurs bizarres : lu comme vide ou en partie, jamais d'exception
        f.writeText("{pas du json")
        File(f.path + ".bak").delete()
        assertTrue(ReviewBook(f).state.byRecipe.isEmpty())
        f.writeText("{\"recipes\":[{\"id\":\"ok\",\"prints\":[\"p\",3,null]},{\"id\":5},\"x\",{\"id\":\"\",\"prints\":[\"q\"]}]}")
        assertEquals(mapOf("ok" to setOf("p")), ReviewBook(f).state.byRecipe)
        // sans fichier (tests, simulateur) : en mémoire seulement
        val mem = ReviewBook(null)
        mem.record("a", "A", listOf("x"), "robot")
        assertTrue(mem.state.byRecipe.containsKey("a"))
    }

    @Test fun recordingNothingWritesNothing() {
        val log = ArrayList<String>()
        val book = ReviewBook(null) { log += it }
        assertEquals(0, book.record("a", "A", emptyList(), "robot"))
        assertTrue(log.isEmpty())
        assertFalse(book.forget("a", "robot"))
    }
}
