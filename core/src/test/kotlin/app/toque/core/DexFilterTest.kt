package app.toque.core

import app.toque.core.update.DexFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Contrôle du filtre de compilation ART au démarrage. Sous `quicken`, l'interpréteur de ce robot rend
 * `null` pour des constantes de texte présentes dans le dex (mesuré : même APK, `Réglages` plante sous
 * `quicken`, s'ouvre sous `speed`) : la seule valeur acceptable est `speed`.
 */
class DexFilterTest {
    /** Relevé réel sur le SKMS 1200 A1 (`dumpsys package app.toque | grep compilation_filter`). */
    private val speed = "      arm: /data/app/app.toque-nwaIflCMmIYNd5MF0cwZlg==/oat/arm/" +
        "base.odex[status=kOatUpToDate, compilation_filter=speed]"
    private val quicken = speed.replace("compilation_filter=speed", "compilation_filter=quicken")

    @Test fun lectureFiltreeSurLAppareilEtNomDePaquetCite() {
        assertEquals("dumpsys package 'app.toque' | grep compilation_filter", DexFilter.read("app.toque"))
        assertTrue("nom de paquet cité", DexFilter.read("a'b").contains("'a'\\''b'"))
    }

    @Test fun seulSpeedEstAccepte() {
        assertEquals(listOf("speed"), DexFilter.filters(speed))
        assertFalse("rien à faire quand c'est déjà speed", DexFilter.needsCompile(speed))
        assertTrue("quicken est le filtre qui plante", DexFilter.needsCompile(quicken))
        // speed-profile laisse quickené tout ce qui n'est pas dans le profil : ce n'est pas speed
        assertTrue("speed-profile n'est pas speed", DexFilter.needsCompile(speed.replace("=speed]", "=speed-profile]")))
        assertTrue("verify est tout interprété", DexFilter.needsCompile(speed.replace("=speed]", "=verify]")))
    }

    @Test fun unSeulJeuDInstructionsEnRetardSuffit() {
        assertEquals(listOf("speed", "quicken"), DexFilter.filters(speed + "\n" + quicken.replace("arm:", "arm64:")))
        assertTrue("un seul jeu en retard suffit", DexFilter.needsCompile(speed + "\n" + quicken.replace("arm:", "arm64:")))
    }

    /**
     * Rien lu, rien fait : une lecture vide vient d'un `su` refusé bien plus souvent que d'un robot en
     * retard, et recompiler sans root est de toute façon impossible.
     */
    @Test fun lectureVideNeDeclencheRien() {
        assertEquals(emptyList<String>(), DexFilter.filters(""))
        assertFalse("lecture vide : rien à recompiler", DexFilter.needsCompile(""))
        assertFalse("su refusé : rien à recompiler", DexFilter.needsCompile("su: not found"))
    }

    /** Un essai par démarrage du robot, jamais une boucle de reprise. */
    @Test fun unSeulEssaiParDemarrage() {
        val boot = 1_766_600_000_000L
        assertTrue("même démarrage : déjà essayé", DexFilter.sameBoot(boot, boot))
        assertTrue("dérive de l'horloge absorbée", DexFilter.sameBoot(boot, boot + 30_000))
        assertFalse("robot redémarré : un nouvel essai", DexFilter.sameBoot(boot, boot + 3_600_000))
        assertFalse("jamais essayé", DexFilter.sameBoot(0, boot))
    }
}
