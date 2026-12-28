package app.toque.core.recipes

import app.toque.core.recipes.ReviewMarks.Incoming
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Marque « réglage à vérifier » (Step.needsReview) à l'enregistrement d'une recette perso. */
class ReviewMarksTest {
    private val mixer = StepMachine(StepProgram.MANUAL, 20, 5)
    private val cuire = StepMachine(StepProgram.MANUAL, 600, 1, 100)

    private fun marks(previous: Recipe?, vararg x: Incoming) = ReviewMarks.resolve(previous, x.toList()).map { it.needsReview }

    @Test fun anImportedSettingStaysMarkedAndAHandTypedOneIsNot() {
        assertEquals(listOf(true, false, false), marks(null,
            Incoming(Step("Mixer", mixer), asked = true),
            Incoming(Step("Cuire", cuire)),
            Incoming(Step("Servir"), asked = true)))           // pas de réglage : rien à vérifier
    }

    @Test fun resavingWithoutMarksKeepsThoseOfThePreviousVersion() {
        val before = Recipe("user-a", "A", steps = listOf(Step("Mixer", mixer, needsReview = true), Step("Cuire", cuire)))
        // texte changé, ordre changé, étape ajoutée : la marque suit le réglage identique, pas la place
        assertEquals(listOf(false, false, true), marks(before,
            Incoming(Step("Cuire", cuire)),
            Incoming(Step("Ajouter le sel")),
            Incoming(Step("Mixer finement", mixer))))
        // deux étapes au même réglage, une seule marquée avant : une seule le reste
        assertEquals(listOf(true, false), marks(before, Incoming(Step("Mixer", mixer)), Incoming(Step("Mixer encore", mixer))))
    }

    @Test fun anExplicitValidationOrAHandChangeClearsTheMark() {
        val before = Recipe("user-a", "A", steps = listOf(Step("Mixer", mixer, needsReview = true), Step("Cuire", cuire, needsReview = true)))
        assertEquals(listOf(false, false), marks(before,
            Incoming(Step("Mixer", mixer), reviewed = true),
            Incoming(Step("Cuire", cuire.copy(seconds = 900)))))
        // une validation explicite l'emporte même si le brouillon redemande la marque
        assertEquals(listOf(false), marks(null, Incoming(Step("Mixer", mixer), asked = true, reviewed = true)))
    }

    @Test fun draftRuleOnTheRobot() {
        // non marqué : jamais marqué par une modification
        assertFalse(ReviewMarks.afterEdit(false, mixer, mixer, validated = false))
        // marqué, ouvert puis OK sans rien changer : reste à vérifier
        assertTrue(ReviewMarks.afterEdit(true, mixer, mixer, validated = false))
        // marqué puis « J'ai vérifié ce réglage »
        assertFalse(ReviewMarks.afterEdit(true, mixer, mixer, validated = true))
        // marqué puis réglage modifié à la main, ou retiré
        assertFalse(ReviewMarks.afterEdit(true, mixer, mixer.copy(speed = 4), validated = false))
        assertFalse(ReviewMarks.afterEdit(true, mixer, null, validated = false))
    }

    @Test fun theMarkSurvivesStorageAndFiles() {
        val r = Recipe("user-a", "A", source = RecipeSource.USER, steps = listOf(Step("Mixer", mixer, needsReview = true), Step("Cuire", cuire)))
        assertEquals(listOf(true, false), RecipeCodec.decode(RecipeCodec.encode(r))!!.steps.map { it.needsReview })
        val (back, bad) = RecipeCodec.decodeFile(RecipeCodec.encodeFile(listOf(r)), RecipeSource.USER)
        assertEquals(0, bad)
        assertEquals(listOf(true, false), back.single().steps.map { it.needsReview })
        // une marque sur une étape sans réglage n'a pas de sens : ignorée à la lecture
        val odd = RecipeCodec.decode("""{"title":"B","steps":[{"text":"Servir","needsReview":true}]}""")!!
        assertFalse(odd.steps.single().needsReview)
    }
}
