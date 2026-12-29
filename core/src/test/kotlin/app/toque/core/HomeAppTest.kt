package app.toque.core

import app.toque.core.machine.HomeApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Écran d'accueil du robot. Ce qui est vérifié ici n'est pas cosmétique : un robot sans bouton
 * matériel dont l'accueil est mal désigné ne se rattrape qu'en ADB.
 */
class HomeAppTest {

    // Paquets d'applis d'origine, écrits ici parce que HomeApp ne les connaît pas : il les reçoit.
    private val smart = "com.tecpal.device.mc30"
    private val connect = "de.silpion.mc2"

    @Test fun `Bae est reconnue comme accueil`() {
        assertEquals(HomeApp.Home.BAE, HomeApp.read("app.toque/.ui.MainActivity", smart))
        assertEquals(HomeApp.Home.BAE, HomeApp.read("app.toque/app.toque.ui.MainActivity\n", smart))
    }

    @Test fun `le selecteur n'est jamais pris pour une reussite`() {
        // C'est l'état réel du robot tant qu'aucun accueil n'est choisi : deux applis déclarent HOME.
        assertEquals(HomeApp.Home.CHOOSER, HomeApp.read("com.android.internal.app.ResolverActivity", smart))
        assertEquals(HomeApp.Home.CHOOSER, HomeApp.read("com.android.internal.app/.ResolverActivity", smart))
    }

    @Test fun `l'appli d'origine du robot reconnu, et seulement celle-la`() {
        assertEquals(HomeApp.Home.STOCK, HomeApp.read("com.tecpal.device.mc30/com.tecpal.device.activity.MainActivity", smart))
        // le même accueil, lu avec l'appli d'origine de l'autre robot, n'est pas « l'appli d'origine »
        assertEquals(HomeApp.Home.OTHER, HomeApp.read("com.tecpal.device.mc30/com.tecpal.device.activity.MainActivity", connect))
        assertEquals(HomeApp.Home.STOCK, HomeApp.read("de.silpion.mc2/.MainActivity", connect))
    }

    @Test fun `une sortie illisible ne conclut rien`() {
        assertEquals(HomeApp.Home.UNKNOWN, HomeApp.read("", smart))
        assertEquals(HomeApp.Home.UNKNOWN, HomeApp.read("No activity found\n", smart))
        assertEquals(HomeApp.Home.UNKNOWN, HomeApp.read("Error: Unknown command: resolve-activity", smart))
    }

    @Test fun `la ligne priority= qui precede le composant ne gene pas`() {
        val out = "priority=0 preferredOrder=0 match=0x108000 specificIndex=-1 isDefault=true\napp.toque/.ui.MainActivity\n"
        assertEquals(HomeApp.Home.BAE, HomeApp.read(out, smart))
    }

    @Test fun `une cible douteuse ne produit aucune commande`() {
        assertNull(HomeApp.target(""))
        assertNull(HomeApp.target("   "))
        assertNull(HomeApp.target("com.exemple appli"))
        assertNull(HomeApp.target("com.exemple/.Main"))          // un composant déjà formé n'est pas un paquet
        assertNull(HomeApp.target("com.exemple", "a b"))
        assertNull(HomeApp.target("com.exemple", ".Main/x"))
    }

    /** La cible finit dans une commande root : seuls des noms Java stricts passent. */
    @Test fun `une cible qui pourrait sortir de la commande est refusee`() {
        for (bad in listOf("com.ex;reboot", "com.ex'x", "com.ex\$(id)", "com.ex`id`", "com.ex&&id", "com.ex|id",
            "com.ex>x", "com.ex\"", "com.ex\\x", "1com.ex", "com..ex", ".com.ex", "com.ex.", "com", "com.ex\nid")) {
            assertNull(bad, HomeApp.target(bad))
        }
        for (bad in listOf("Main;reboot", "Main'x", "Main\$(id)", "Main`id`", "Main&&id", "Main|id", "Main\nid", "1Main", "Main.", "Main..X"))
            assertNull(bad, HomeApp.target("com.ex", bad))
        assertNull(HomeApp.target("com.ex", "Main\$Inner"))
        assertEquals("com.ex_1.app/.ui.Main_2", HomeApp.target("com.ex_1.app", ".ui.Main_2"))
        assertEquals("com.ex/Main", HomeApp.target("com.ex", "Main"))
    }

    /** Bae accueil sans filet entier (vide, tronqué, supprimé) se répare, quelle qu'en soit la cause. */
    @Test fun `un filet absent sous une Bae accueil se repare`() {
        assertTrue(HomeApp.needsGuardRepair(HomeApp.Home.BAE, guardInstalled = false))
        assertFalse(HomeApp.needsGuardRepair(HomeApp.Home.BAE, guardInstalled = true))
        for (h in listOf(HomeApp.Home.STOCK, HomeApp.Home.CHOOSER, HomeApp.Home.OTHER, HomeApp.Home.UNKNOWN))
            assertFalse(h.name, HomeApp.needsGuardRepair(h, guardInstalled = false))
    }

    @Test fun `une cible sans activite reste le paquet seul`() {
        assertEquals("de.silpion.mc2", HomeApp.target("de.silpion.mc2"))
        assertEquals("de.silpion.mc2", HomeApp.target(" de.silpion.mc2 ", "  "))
        assertEquals(
            "com.tecpal.device.mc30/com.tecpal.device.activity.MainActivity",
            HomeApp.target("com.tecpal.device.mc30", "com.tecpal.device.activity.MainActivity"),
        )
    }

    @Test fun `un script muet et un accueil sur Bae ne suffisent pas sans le filet`() {
        // Le cas qui compte : set-home.sh n'a rien dit, l'accueil relu est bien Bae, et le filet
        // manque. Conclure « c'est fait » annoncerait une réussite au-dessus du seul état interdit.
        assertEquals(
            HomeApp.Verdict.NO_GUARD,
            HomeApp.verdict(scriptOk = true, home = HomeApp.Home.BAE, wantBae = true, guardInstalled = false),
        )
    }

    @Test fun `les trois conditions sont exigées ensemble`() {
        assertEquals(HomeApp.Verdict.DONE, HomeApp.verdict(true, HomeApp.Home.BAE, true, true))
        assertEquals(HomeApp.Verdict.SCRIPT_ERROR, HomeApp.verdict(false, HomeApp.Home.BAE, true, true))
        assertEquals(HomeApp.Verdict.HOME_UNCHANGED, HomeApp.verdict(true, HomeApp.Home.CHOOSER, true, true))
        assertEquals(HomeApp.Verdict.HOME_UNCHANGED, HomeApp.verdict(true, HomeApp.Home.STOCK, true, true))
        assertEquals(HomeApp.Verdict.HOME_UNCHANGED, HomeApp.verdict(true, HomeApp.Home.UNKNOWN, true, true))
        // un accueil introuvable ou inchangé prime sur l'absence de filet : on ne parle pas de filet
        // pour un robot qui n'est pas passé sur Bae
        assertEquals(HomeApp.Verdict.HOME_UNCHANGED, HomeApp.verdict(true, HomeApp.Home.STOCK, true, false))
    }

    @Test fun `revenir a l'appli d'origine n'exige aucun filet`() {
        assertEquals(HomeApp.Verdict.DONE, HomeApp.verdict(true, HomeApp.Home.STOCK, false, false))
        assertEquals(HomeApp.Verdict.HOME_UNCHANGED, HomeApp.verdict(true, HomeApp.Home.BAE, false, true))
    }

    @Test fun `les commandes sont celles de cet appareil`() {
        assertEquals("cmd package set-home-activity app.toque/.ui.MainActivity", HomeApp.setCommand(HomeApp.BAE_COMPONENT))
        assertEquals("app.toque", HomeApp.BAE_COMPONENT.substringBefore('/'))
    }
}
