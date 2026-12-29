package app.toque.core

import app.toque.core.update.DexFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Le câblage du contrôle de compilation native, jugé sur le **texte des sources**.
 *
 * Pourquoi sur le texte : `DexCheck` appelle `su` et lit `Build.VERSION.SDK_INT`, et ce dépôt n'a ni
 * Robolectric ni AndroidX — il n'y a rien à instancier dans un essai unitaire, et le défaut dont il
 * protège vient de l'interpréteur du robot, pas de notre code. Ce qui se vérifie ici, et que
 * [DexFilterTest] ne couvre pas parce que la décision pure ignore où elle est appelée, ce sont les
 * quatre propriétés du câblage dont la perte serait silencieuse. Chacune est fausse sur une
 * implémentation cassée : l'essai a été contre-prouvé en les cassant une par une.
 */
class DexCheckWiringTest {
    private fun source(path: String): List<String> {
        val f = File("../app/src/main/kotlin/$path")
        assertTrue("introuvable : ${f.absolutePath}", f.isFile)
        return f.readLines()
    }

    private fun firstIndex(lines: List<String>, needle: String): Int {
        val i = lines.indexOfFirst { it.contains(needle) }
        assertTrue("« $needle » a disparu des sources", i >= 0)
        return i
    }

    /**
     * Le contrôle doit être lancé, et seulement par le processus de l'interface : le processus
     * `app.toque:machine` tourne pendant les cuissons, et deux `cmd package compile` en parallèle
     * feraient travailler dex2oat deux fois pour rien pendant qu'une casserole chauffe.
     */
    @Test fun `le controle est lance par le seul processus de l'interface`() {
        val app = source("app/toque/ToqueApp.kt")
        assertTrue(
            "DexCheck.start doit suivre la sortie anticipée des autres processus",
            firstIndex(app, "DexCheck.start(this)") > firstIndex(app, "if (!isMainProcess()) return"),
        )
    }

    /**
     * Contrainte globale 3 : aucun changement de comportement sur le Connect. La garde de version doit
     * précéder **tout** appel à `su`, sinon un Connect en Android 6 demanderait le root et ferait
     * apparaître une ligne de journal là où il n'y a rien à corriger.
     */
    @Test fun `la garde de version precede tout appel a su`() {
        // Le sens compte autant que la présence : chercher le seul texte « SDK_INT < SDK_MIN » laisserait
        // passer une comparaison inversée, un `return` supprimé, ou un `runCheck(app)` mis à sa place.
        // La forme entière est donc exigée sur une seule et même ligne.
        val check = source("app/toque/update/DexCheck.kt")
        val gate = check.indexOfFirst {
            Regex("""^\s*if \(Build\.VERSION\.SDK_INT < DexFilter\.SDK_MIN\) return\s*$""").containsMatchIn(it)
        }
        assertTrue(
            "la garde du Connect doit être exactement « if (Build.VERSION.SDK_INT < DexFilter.SDK_MIN) return » : " +
                "elle seule tient la contrainte globale 3, sur un robot sans retour arrière vérifié",
            gate >= 0,
        )
        // « la garde est plus haut dans le fichier que le premier RootShell.run » ne dit rien : ce premier
        // appel vit dans runCheck, bien plus bas. Déplacer la garde sous `Thread(…).start()` la laisserait
        // passer, et un Connect démarrerait le fil puis appellerait `su` 30 s après. La garde doit donc être
        // la **première instruction** de start : tout le reste est alors en aval, par construction.
        assertEquals(
            "la garde du Connect doit être la première instruction de start",
            firstIndex(check, "fun start(") + 1, gate,
        )
        // Sans ceci l'essai deviendrait vide le jour où plus rien n'appellerait su : il ne garderait plus rien.
        assertTrue(
            "plus aucun appel à su : le contrôle ne contrôle plus rien",
            check.any { it.contains("RootShell.run") },
        )
    }

    /** Le Connect est en API 23 : la borne doit rester 24, et elle est lue ici, pas devinée. */
    @Test fun `la borne de version est bien Android 7`() {
        assertEquals(24, DexFilter.SDK_MIN)
    }

    /**
     * Jamais sur le fil de l'interface : `start` ne fait que démarrer un fil. Si un `RootShell.run`
     * remontait dans `start`, l'appli attendrait `su` puis `dumpsys` au démarrage, écran figé.
     */
    @Test fun `start ne fait que demarrer un fil`() {
        val check = source("app/toque/update/DexCheck.kt")
        val start = firstIndex(check, "fun start(")
        val body = check.subList(start, firstIndex(check, "private fun runCheck("))
        // Ni « il y a un Thread( quelque part », ni « la ligne du runCheck porte aussi un Thread( » ne
        // suffisent : `Thread({}).start(); runCheck(app)` écrit sur **une seule ligne** satisfait les deux, et
        // le travail repart sur le fil de l'interface. La forme exacte est donc exigée, ancrée.
        // Volontairement strict : une lambda réécrite sur plusieurs lignes ferait échouer cet essai alors que
        // le code serait correct. C'est le sens sûr de l'échec — il oblige à relire, là où une tolérance
        // laisserait passer la réécriture d'à côté qui, elle, fige l'écran au démarrage.
        val threadLine = Regex("""^\s*Thread\(\{ runCheck\(app\) \}, "toque-dexopt"\)\s*$""")
        assertTrue(
            "start doit lancer le fil par « Thread({ runCheck(app) }, \"toque-dexopt\") » seul sur sa ligne : " +
                body.filter { it.contains("runCheck(") },
            body.any { threadLine.containsMatchIn(it) },
        )
        val calls = body.filter { it.contains("runCheck(") }
        assertEquals("runCheck doit être appelé une fois et une seule depuis start", 1, calls.size)
        // `.run()` au lieu de `.start()` exécute runCheck — ses 30 s d'attente comprises — sur le fil de
        // l'interface : un ANR à chaque démarrage, et rien d'autre dans le fichier ne le verrait.
        assertTrue("le fil doit être démarré, pas exécuté", body.any { it.contains(".start()") })
        for (forbidden in listOf(".run()", "RootShell", "ProcessBuilder", "exec(", "dumpsys")) {
            assertTrue(
                "start ne doit rien exécuter lui-même ($forbidden) : il tourne sur le fil de l'interface",
                body.none { it.contains(forbidden) },
            )
        }
    }

    /**
     * Un essai par démarrage, même raté : l'essai est **marqué avant** d'être tenté. Marqué après, une
     * recompilation qui n'aboutit pas serait retentée à chaque démarrage de l'interface — la boucle
     * même que la règle interdit, et 13 s de processeur à chaque fois.
     */
    @Test fun `l'essai est marque avant d'etre tente`() {
        val check = source("app/toque/update/DexCheck.kt")
        assertTrue(
            "le marquage doit précéder la recompilation",
            firstIndex(check, "dexCheckBootMs = boot") < firstIndex(check, "RootInstall.compile("),
        )
        assertTrue(
            "la garde de démarrage doit être consultée avant tout",
            firstIndex(check, "DexFilter.sameBoot(") < firstIndex(check, "RootShell.run"),
        )
    }
}
