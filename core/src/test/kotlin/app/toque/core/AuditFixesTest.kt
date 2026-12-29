package app.toque.core

import app.toque.core.cook.StepAnalysis
import app.toque.core.io.SafeFile
import app.toque.core.json.Json
import app.toque.core.recipes.Cookomix
import app.toque.core.recipes.Ingredient
import app.toque.core.recipes.IngredientGroup
import app.toque.core.recipes.Recipe
import app.toque.core.recipes.SearchIndex
import app.toque.core.recipes.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Corrections reprises de l'audit de merme01 (décembre 2026). */
class AuditFixesTest {
    @Test fun jsonDepthIsBounded() {
        val deep = "[".repeat(100_000) + "]".repeat(100_000)
        try { Json.parse(deep); fail("imbrication non bornée") } catch (_: Json.ParseException) {}
        try { Json.parse("[".repeat(40) + "]".repeat(40), maxDepth = 32); fail() } catch (_: Json.ParseException) {}
        assertEquals(listOf(listOf(1L)), Json.parse("[[1]]", maxDepth = 32))
    }

    @Test fun jsonNeverWritesNaN() {
        val text = Json.write(mapOf("a" to Double.NaN, "b" to Double.POSITIVE_INFINITY, "c" to 1.5))
        assertEquals(mapOf("a" to null, "b" to null, "c" to 1.5), Json.parse(text))
        assertEquals(mapOf("x" to 1L), Json.parse("\uFEFF{\"x\":1}"))
        try { Json.parse("\"\\uZZZZ\""); fail() } catch (_: Json.ParseException) {}
    }

    @Test fun decimalHours() {
        assertEquals(90, StepAnalysis.minutesIn("Laisser reposer 1,5 h au frais."))
        assertEquals(90, StepAnalysis.minutesIn("Cuire au four 1 h 30."))
        assertEquals(120, StepAnalysis.minutesIn("Laisser lever 2 heures."))
        assertEquals(0, StepAnalysis.minutesIn("Cuire avec 5 hachées d'oignons."))
    }

    @Test fun cookomixHours() {
        assertEquals(90 * 60, Cookomix.setting("Mijoter 1 h 30 min/90°C/vitesse 1.")!!.seconds)
        assertEquals(30 * 60 + 15, Cookomix.setting("Cuire 30 min 15 sec/100°C/vitesse 1.")!!.seconds)
    }

    @Test fun ingredientIsAWholeWord() {
        fun r(id: String, ing: String) = Recipe(id, id, ingredients = listOf(IngredientGroup(items = listOf(Ingredient(name = ing)))), steps = listOf(Step("x")))
        val idx = SearchIndex(listOf(r("salade", "laitue"), r("flan", "lait"), r("tarte", "oignons")))
        val ids = idx.withIngredients(listOf("lait")).map { it.entry.id }
        assertEquals(listOf("flan"), ids)
        assertEquals(listOf("tarte"), idx.withIngredients(listOf("oignon")).map { it.entry.id })
    }

    @Test fun safeFileKeepsData() {
        val dir = Files.createTempDirectory("safefile").toFile()
        val f = File(dir, "data.json")
        // read rend un Loaded et ne lève jamais (l'ancienne API rendait T? et levait).
        assertTrue(SafeFile.read(f) { it } is SafeFile.Loaded.Missing)
        SafeFile.writeText(f, "{\"v\":1}")
        SafeFile.writeText(f, "{\"v\":2}")
        assertTrue(SafeFile.backupOf(f).isFile)
        // fichier abîmé par une coupure : mis de côté, la version précédente est relue
        f.writeText("{\"v\":")
        val back = SafeFile.read(f) { Json.parse(String(it, Charsets.UTF_8)) }
        assertEquals(mapOf("v" to 1L), (back as SafeFile.Loaded.Ok).value)
        assertTrue(back.fromBackup)
        assertTrue(dir.listFiles()!!.any { it.name.startsWith("data.json.bad-") })
        // rien de lisible : Broken, et surtout le fichier abîmé a quitté sa place (pas écrasé)
        f.writeText("x"); SafeFile.backupOf(f).writeText("y")
        assertTrue(SafeFile.read(f) { Json.parse(String(it, Charsets.UTF_8)) } is SafeFile.Loaded.Broken)
        assertFalse(f.isFile && f.readText() == "x")
        dir.deleteRecursively()
    }
}
