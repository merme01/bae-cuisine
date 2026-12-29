package app.toque.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * `tools/robot/set-home.sh` : le filet anti-enfermement s'écrit à côté, se vérifie, se synchronise et se
 * renomme **avant** que l'accueil soit écrit. Écrit en place, une coupure secteur juste après la bascule
 * pouvait laisser Bae accueil au-dessus d'un fichier vide.
 */
class SetHomeScriptTest {
    private val script = File("../tools/robot/set-home.sh").readText()

    @Test fun theNetIsWrittenNextToItsPlaceThenRenamedBeforeTheHomeIsSet() {
        assertFalse("jamais d'écriture en place", script.contains("cat > \"\$GUARD\""))
        val write = script.indexOf("cat > \"\$GUARD_NEW\"")
        val check = script.indexOf("grep -q \"\$GUARD_MARK\" \"\$GUARD_NEW\"")
        val move = script.indexOf("mv -f \"\$GUARD_NEW\" \"\$GUARD\"")
        val home = script.indexOf("cmd package set-home-activity \"\$T\"")
        assertTrue(write in 0 until check && check < move && move < home)
        // un sync avant et un après le renommage, tous deux avant l'accueil
        assertTrue(script.substring(check, move).contains("sync"))
        assertTrue(script.substring(move, home).contains("sync"))
        // la copie à côté est hors de service.d : Magisk ne lance jamais une copie à moitié écrite
        assertTrue(script.contains("GUARD_NEW=/data/adb/bae-home.sh.new"))
    }

    @Test fun anOrphanNetIsRemovedOnlyWhenTheStockAppIsReadBack() {
        val failed = script.substring(script.indexOf("A switch to Bae that reads the STOCK app back"))
        assertTrue(failed.contains("\"\$F_PKG\"|\"\$F_PKG\"/*) rm -f \"\$GUARD\""))
    }

    @Test fun theNetWatchesCrashesForAsLongAsItIsInstalledAndEndsWithItsMark() {
        val net = script.substring(script.indexOf("cat > \"\$GUARD_NEW\" <<EOF"), script.indexOf("\nEOF\n"))
        assertTrue(net.contains("LIMIT=3"))
        assertTrue(net.contains("while [ -f \"\\\$GUARD\" ]; do"))
        assertTrue("dernière ligne : la marque", net.trimEnd().lines().last().startsWith("# BAE_HOME_V3"))
        assertTrue(script.contains("GUARD_MARK=BAE_HOME_V3"))
        // lancé tout de suite après une bascule réussie, et arrêté (pid vérifié par /proc) quand on rend l'accueil
        val ok = script.indexOf("sh \"\$GUARD\" now")
        assertTrue(ok > script.indexOf("cmd package set-home-activity \"\$T\""))
        assertTrue(script.contains("grep -q bae-home \"/proc/\$OLD/cmdline\""))
    }
}
