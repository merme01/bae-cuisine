package app.toque.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * L'enchaînement des étapes de démarrage du robot. Ce qui est vérifié ici n'est pas théorique :
 * sur le Smart, l'étape « service de pilotage » levait une exception et emportait l'étape
 * « ouverture de Bae », si bien que l'ouverture automatique n'a jamais pu fonctionner et que
 * personne ne pouvait le voir.
 */
class StartupTest {

    @Test fun `l'echec d'une etape n'empeche pas les suivantes`() {
        val done = ArrayList<String>()
        val failures = Startup.runSteps(
            listOf(
                "synchro" to { done += "synchro" },
                "pilotage" to { throw IllegalStateException("Not allowed to start service") },
                "ouverture" to { done += "ouverture" },
            ),
        )
        assertEquals(listOf("synchro", "ouverture"), done)
        assertEquals(1, failures.size)
        assertEquals("pilotage", failures[0].name)
    }

    @Test fun `aucun echec n'est tu`() {
        val reported = ArrayList<String>()
        val failures = Startup.runSteps(
            listOf(
                "une" to { throw IllegalStateException("x") },
                "deux" to { throw RuntimeException("y") },
            ),
        ) { reported += "${it.name}:${it.error.message}" }
        assertEquals(listOf("une:x", "deux:y"), reported)
        assertEquals(listOf("une", "deux"), failures.map { it.name })
    }

    @Test fun `un demarrage complet ne rapporte rien`() {
        var reported = 0
        val failures = Startup.runSteps(listOf("une" to {}, "deux" to {})) { reported++ }
        assertEquals(0, reported)
        assertTrue(failures.isEmpty())
    }

    /**
     * Un journal en panne (disque plein, processus sans droit d'écriture) ne doit pas ramener le
     * défaut qu'on corrige : les étapes ont toutes eu lieu avant qu'on tente d'écrire quoi que ce
     * soit, donc le démarrage est déjà complet quand le rapport échoue.
     */
    @Test fun `un rapport en panne n'a plus rien a emporter`() {
        val done = ArrayList<String>()
        try {
            Startup.runSteps(
                listOf("une" to { done += "une" }, "deux" to { throw RuntimeException("y") }, "trois" to { done += "trois" }),
            ) { throw RuntimeException("journal illisible") }
        } catch (_: RuntimeException) {
        }
        assertEquals(listOf("une", "trois"), done)
    }

    /** Une erreur grave (OutOfMemory…) est rattrapée comme les autres : le robot doit démarrer. */
    @Test fun `une erreur grave est rattrapee aussi`() {
        val done = ArrayList<String>()
        val failures = Startup.runSteps(
            listOf("une" to { throw OutOfMemoryError("bol") }, "deux" to { done += "deux" }),
        )
        assertEquals(listOf("deux"), done)
        assertEquals(1, failures.size)
    }
}
