package app.toque.core.io

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Le robot s'éteint à l'interrupteur : aucune écriture ne doit pouvoir faire perdre les données déjà enregistrées. */
class SafeFileTest {
    private val dir: File = Files.createTempDirectory("safefile").toFile()
    private val f = File(dir, "donnees.json")

    @After fun clean() { dir.deleteRecursively() }

    private fun decodeText(b: ByteArray): String {
        val s = String(b, Charsets.UTF_8)
        require(s.startsWith("{") && s.endsWith("}")) { "illisible" }
        return s
    }

    private fun bads() = dir.listFiles()!!.filter { it.name.startsWith("donnees.json.") && it.name.contains(".bad-") }

    @Test fun writeThenReadKeepsThePreviousVersionAsBackup() {
        SafeFile.writeText(f, "{1}")
        SafeFile.writeText(f, "{2}")
        val r = SafeFile.read(f, ::decodeText)
        assertEquals("{2}", (r as SafeFile.Loaded.Ok).value)
        assertFalse(r.fromBackup)
        assertEquals("{1}", SafeFile.backupOf(f).readText())
        assertFalse("pas de fichier temporaire laissé", File(dir, "donnees.json.tmp").exists())
    }

    @Test fun missingFileIsMissing() {
        assertTrue(SafeFile.read(f, ::decodeText) is SafeFile.Loaded.Missing)
    }

    /** Fichier tronqué (coupure) : la version précédente est relue, l'abîmé est mis de côté, rien n'est perdu. */
    @Test fun brokenFileFallsBackToTheBackupAndIsQuarantined() {
        SafeFile.writeText(f, "{1}")
        SafeFile.writeText(f, "{2}")
        f.writeText("{2")
        val r = SafeFile.read(f, ::decodeText)
        assertEquals("{1}", (r as SafeFile.Loaded.Ok).value)
        assertTrue(r.fromBackup)
        assertEquals(1, bads().size)
        assertEquals("{2", bads()[0].readText())
    }

    /** Ni le fichier ni sa copie ne se lisent : signalé, et l'original est conservé à part avant toute réécriture. */
    @Test fun brokenWithoutBackupIsReportedAndKeptAside() {
        f.writeBytes(byteArrayOf(1, 2, 3))
        val r = SafeFile.read(f, ::decodeText)
        assertTrue(r is SafeFile.Loaded.Broken)
        SafeFile.writeText(f, "{neuf}")
        assertEquals(1, bads().size)
        assertArrayEquals(byteArrayOf(1, 2, 3), bads()[0].readBytes())
    }

    /** Coupure entre les deux renommages : le fichier principal manque, la copie est relue. */
    @Test fun crashBetweenRenamesReadsTheBackup() {
        SafeFile.writeText(f, "{1}")
        SafeFile.writeText(f, "{2}")
        f.delete()
        val r = SafeFile.read(f, ::decodeText)
        assertEquals("{1}", (r as SafeFile.Loaded.Ok).value)
    }

    /** Le même fichier abîmé relu à chaque démarrage n'empile pas de copies. */
    @Test fun sameBrokenContentIsQuarantinedOnce() {
        f.writeText("{x")
        SafeFile.read(f, ::decodeText)
        SafeFile.read(f, ::decodeText)
        assertEquals(1, bads().size)
    }

    /** Fichier abîmé puis nouvelle écriture : la bonne copie de sauvegarde n'est pas remplacée par l'abîmé. */
    @Test fun writeAfterABrokenFileKeepsTheGoodBackup() {
        SafeFile.writeText(f, "{1}")
        SafeFile.writeText(f, "{2}")
        f.writeText("{2")
        SafeFile.read(f, ::decodeText)
        SafeFile.writeText(f, "{3}")
        assertEquals("{1}", SafeFile.backupOf(f).readText())
    }

    /** Fichier et copie abîmés : la copie est gardée à part avant d'être remplacée deux écritures plus tard. */
    @Test fun brokenBackupIsKeptAside() {
        f.writeText("{a")
        SafeFile.backupOf(f).writeText("{b")
        assertTrue(SafeFile.read(f, ::decodeText) is SafeFile.Loaded.Broken)
        SafeFile.writeText(f, "{1}")
        SafeFile.writeText(f, "{2}")
        assertTrue(bads().any { it.readText() == "{b" })
    }

    /** Coupure entre les deux renommages : le fichier temporaire, complet (vidé sur disque avant), est la dernière version. */
    @Test fun completeTemporaryFileIsTheLatestVersion() {
        SafeFile.writeText(f, "{1}")
        SafeFile.writeText(f, "{2}")
        f.delete()
        File(dir, "donnees.json.tmp").writeText("{3}")
        assertEquals("{3}", (SafeFile.read(f, ::decodeText) as SafeFile.Loaded.Ok).value)
        SafeFile.writeText(f, "{4}")
        assertEquals("{4}", f.readText())
        assertFalse(File(dir, "donnees.json.tmp").exists())
    }

    /** Fichier qu'on ne peut même pas lire : il quitte quand même sa place, la bonne copie survit à l'écriture suivante. */
    @Test fun unreadableFileIsMovedAsideAnyway() {
        SafeFile.writeText(f, "{1}")
        SafeFile.writeText(f, "{2}")
        f.delete(); f.mkdir()                         // readBytes() échoue
        assertEquals("{1}", (SafeFile.read(f, ::decodeText) as SafeFile.Loaded.Ok).value)
        assertFalse(f.exists())
        SafeFile.writeText(f, "{3}")
        assertEquals("{1}", SafeFile.backupOf(f).readText())
    }

    /** Un décodeur qui s'effondre (JSON trop imbriqué) ne fait pas planter l'appli à chaque démarrage. */
    @Test fun decoderErrorsAreReportedNotThrown() {
        f.writeText("{x}")
        val r = SafeFile.read(f) { throw StackOverflowError() }
        assertTrue(r is SafeFile.Loaded.Broken)
    }

    @Test fun cacheWritesNeedNoBackup() {
        SafeFile.write(f, keepBackup = false) { it.write(byteArrayOf(9)) }
        SafeFile.write(f, keepBackup = false) { it.write(byteArrayOf(8)) }
        assertArrayEquals(byteArrayOf(8), f.readBytes())
        assertFalse(SafeFile.backupOf(f).exists())
    }
}
