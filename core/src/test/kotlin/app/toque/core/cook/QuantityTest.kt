package app.toque.core.cook

import app.toque.core.recipes.Ingredient
import app.toque.core.recipes.IngredientGroup
import app.toque.core.recipes.Recipe
import app.toque.core.recipes.Step
import app.toque.core.recipes.Weigh
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import app.toque.core.i18n.I18n
import app.toque.core.i18n.Language
import org.junit.Test

/** COOK-M5 (une seule lecture des quantités) et COOK-M4 (mise à l'échelle cohérente avec le texte). */
class QuantityTest {
    private fun low(s: String) = Quantity.parse(s)?.low

    @Test fun readsNumbersAndFractions() {
        assertEquals(200.0, low("200")!!, 0.0)
        assertEquals(1.5, low("1,5")!!, 0.0)
        assertEquals(1.5, low("1.5")!!, 0.0)
        assertEquals(0.5, low("½")!!, 0.0)
        assertEquals(1.5, low("1 ½")!!, 0.0)
        assertEquals(0.5, low("1/2")!!, 0.0)
        assertEquals(1.5, low("1 1/2")!!, 0.0)
    }

    @Test fun refusesWhatIsNotAQuantity() {
        assertNull(Quantity.parse("1 1/0"))
        assertNull(Quantity.parse("1/0"))
        assertNull(Quantity.parse(""))
        assertNull(Quantity.parse("une pincée"))
    }

    @Test fun readsRanges() {
        val r = Quantity.parse("2-3")!!
        assertEquals(2.0, r.low, 0.0); assertEquals(3.0, r.high, 0.0)
        assertEquals(3.0, Quantity.parse("2 à 3")!!.high, 0.0)
    }

    @Test fun scalesFractionsAndRanges() {
        assertEquals("1", Quantity.scale("1/2", 2.0))
        assertEquals("4-6", Quantity.scale("2-3", 2.0))
        assertEquals("380", Quantity.scale("200", 1.9))
        assertEquals("0,8", Quantity.scale("1,5", 0.5))
        assertEquals("une pincée", Quantity.scale("une pincée", 2.0))
        assertEquals("1 1/0", Quantity.scale("1 1/0", 2.0))
    }

    @Test fun halfALitreIsHalfAKiloInTheBowl() {
        val r = Recipe(id = "x", title = "x", ingredients = listOf(IngredientGroup("", listOf(Ingredient("1/2", "l", "lait")))))
        assertEquals(500.0, BowlLoad.grams(r), 0.0)
    }

    @Test fun halfAnOnionDoubledIsOne() {
        val r = Recipe(id = "x", title = "x", ingredients = listOf(IngredientGroup("", listOf(Ingredient("1/2", "", "oignon")))),
            steps = listOf(Step("Mettre l'oignon dans le bol.")))
        assertEquals(listOf("1 oignon"), StepDoses.of(r, 0, 2.0).map { it.text })
    }

    @Test fun scaledRecipeRewritesTheWeighedQuantityInTheText() {
        val r = Recipe(id = "x", title = "Pain", steps = listOf(
            Step("Ajouter 200 g de farine.", weigh = Weigh("200 g de farine", 200)),
            Step("Cuire 20 min à 100 °C, vitesse 2."),
        ))
        val s = BowlLoad.scaled(r, 1.9)
        assertEquals("Ajouter 380 g de farine.", s.steps[0].text)
        assertEquals(380, s.steps[0].weigh!!.grams)
        assertEquals("380 g de farine", s.steps[0].weigh!!.label)
        // pas de pesée : texte inchangé (temps, températures et vitesses restent ceux de la recette)
        assertEquals("Cuire 20 min à 100 °C, vitesse 2.", s.steps[1].text)
    }

    @Test fun metricTextReadsThousandsAndFractionsBeforeScaling() {
        assertEquals("Ajouter 2000 g d'eau.", Quantity.scaleMetric("Ajouter 1 000 g d'eau.", 2.0))
        assertEquals("Verser 1 l de lait.", Quantity.scaleMetric("Verser 1/2 l de lait.", 2.0))
        assertEquals("Verser 3 l de lait.", Quantity.scaleMetric("Verser 1 1/2 l de lait.", 2.0))
        assertEquals("Ajouter 400 g de farine et 1,5 kg de sucre.", Quantity.scaleMetric("Ajouter 200 g de farine et 0,75 kg de sucre.", 2.0))
    }

    /**
     * L'amont a localisé la mise à l'échelle des doses (tr(), I18n.locale) ; la nôtre délègue à
     * Quantity.format, qui écrivait Locale.FRANCE en dur. Un utilisateur anglais lisait « 0,8 ».
     */
    @Test fun formatSuitLaLangueDeLInterface() {
        val avant = I18n.current
        try {
            I18n.current = Language("en", "English", emptyMap())
            assertEquals("0.8", Quantity.format(0.8))
            assertEquals("1.5", Quantity.scale("3", 0.5))
            I18n.current = Language("fr", "Français", emptyMap())
            assertEquals("0,8", Quantity.format(0.8))
        } finally { I18n.current = avant }
    }
}
