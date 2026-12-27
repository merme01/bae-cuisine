package app.toque.core

import app.toque.core.update.ApkArchive
import app.toque.core.update.ApkFacts
import app.toque.core.update.ApkUpload
import app.toque.core.update.JarCertificates
import app.toque.core.update.UploadSlot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Envoi d'un APK depuis l'interface web : règles de décision (sans Android). */
class ApkUploadTest {
    private val cert = "a".repeat(64)
    private val installed = ApkFacts("app.toque", 13, "1.4.0", setOf(cert))
    private fun candidate(pkg: String = "app.toque", code: Int = 14, certs: Set<String> = setOf(cert)) = ApkFacts(pkg, code, "1.5.0", certs)

    // ------------------------------------------------------------------ taille et type

    @Test fun longueurAbsenteRefuseeAvec411() {
        val r = ApkUpload.checkLength(null) as ApkUpload.Length.Refused
        assertEquals(411, r.status)
    }

    @Test fun longueurIllisibleOuNulleRefuseeAvec400() {
        for (v in listOf("", "abc", "-5", "12a", "0", "1".repeat(12))) {
            val r = ApkUpload.checkLength(v)
            assertTrue("« $v » doit être refusé", r is ApkUpload.Length.Refused && r.status == 400)
        }
    }

    @Test fun auDelaDuPlafondRefuseAvec413() {
        val r = ApkUpload.checkLength((ApkUpload.MAX_BYTES + 1).toString()) as ApkUpload.Length.Refused
        assertEquals(413, r.status)
        assertTrue(r.message.contains("64"))
    }

    @Test fun longueurValideAcceptee() {
        assertEquals(ApkUpload.MAX_BYTES, (ApkUpload.checkLength(ApkUpload.MAX_BYTES.toString()) as ApkUpload.Length.Ok).bytes)
        assertEquals(2_600_000L, (ApkUpload.checkLength(" 2600000 ") as ApkUpload.Length.Ok).bytes)
    }

    @Test fun seulLeTypeApkEstAccepte() {
        assertTrue(ApkUpload.typeAccepted("application/vnd.android.package-archive"))
        assertTrue(ApkUpload.typeAccepted("Application/VND.Android.Package-Archive; charset=binary"))
        // types « simples » (envoyables par un formulaire d'un autre site sans pré-vol CORS) refusés
        for (t in listOf("", "text/plain", "application/x-www-form-urlencoded", "multipart/form-data; boundary=x", "application/octet-stream", "application/json"))
            assertFalse(t, ApkUpload.typeAccepted(t))
    }

    @Test fun delaiTotalProportionnelALaTaille() {
        assertEquals(ApkUpload.GRACE_MS, ApkUpload.deadlineMs(0))
        assertTrue("64 Mo : au plus quelques minutes", ApkUpload.deadlineMs(ApkUpload.MAX_BYTES) in 200_000L..600_000L)
        assertTrue(ApkUpload.deadlineMs(10_000_000) > ApkUpload.deadlineMs(1_000_000))
    }

    // ------------------------------------------------------------------ paquet, certificat, version

    @Test fun versionPlusRecenteMemePaquetMemeCertificatAcceptee() {
        assertNull(ApkUpload.decide(candidate(), installed))
    }

    @Test fun fichierIllisibleRefuse() {
        assertTrue(ApkUpload.decide(null, installed)!!.contains("APK"))
    }

    @Test fun autrePaquetRefuse() {
        assertTrue(ApkUpload.decide(candidate(pkg = "com.evil"), installed)!!.contains("com.evil"))
    }

    @Test fun autreCertificatRefuse() {
        val why = ApkUpload.decide(candidate(certs = setOf("b".repeat(64))), installed)!!
        assertTrue(why, why.contains("signé"))
    }

    @Test fun certificatAbsentRefuse() {
        assertNotNull(ApkUpload.decide(candidate(certs = emptySet()), installed))
        assertNotNull("appli installée sans certificat lisible : refus", ApkUpload.decide(candidate(), installed.copy(certSha256 = emptySet())))
    }

    @Test fun certificatsComparesSansTenirCompteDeLaCasseNiDesDeuxPoints() {
        val colons = cert.uppercase().chunked(2).joinToString(":")
        assertNull(ApkUpload.decide(candidate(certs = setOf(colons)), installed))
    }

    @Test fun unCertificatEnPlusRefuse() {
        assertNotNull(ApkUpload.decide(candidate(certs = setOf(cert, "c".repeat(64))), installed))
    }

    @Test fun memeVersionOuPlusAncienneRefusee() {
        val same = ApkUpload.decide(candidate(code = 13), installed)!!
        assertTrue(same, same.contains("versionCode"))
        assertNotNull(ApkUpload.decide(candidate(code = 2), installed))
    }

    @Test fun debutDuShaLisible() {
        assertEquals("0123 4567 89ab cdef", ApkUpload.shortSha("0123456789abcdef0011223344"))
    }

    // ------------------------------------------------------------------ envoi en attente

    private var now = 1_000_000L
    private val dir = File(System.getProperty("java.io.tmpdir"), "bae-envoi-test-" + System.nanoTime()).apply { mkdirs() }
    private fun file(): File = File(dir, "envoi.apk").apply { writeBytes(byteArrayOf(1, 2, 3)) }
    private fun slot() = UploadSlot(clock = { now })

    private fun waiting(s: UploadSlot): UploadSlot.Pending {
        val t = s.begin("Ordinateur")!!
        return s.received(t, file(), "ab".repeat(32), 3, candidate(), installed)!!
    }

    @Test fun unSeulEnvoiALaFois() {
        val s = slot()
        val t = s.begin("Ordinateur")
        assertNotNull(t)
        assertNull("réception en cours : second envoi refusé", s.begin("iPhone"))
        s.aborted(t!!)
        assertNotNull("réception abandonnée : place libre", s.begin("iPhone"))
    }

    @Test fun envoiEnAttenteBloqueUnSecondEnvoi() {
        val s = slot()
        waiting(s)
        assertEquals(UploadSlot.State.WAITING, s.state)
        assertNull(s.begin("iPhone"))
    }

    @Test fun envoiRefuseLibereLaPlaceEtEffaceLeFichier() {
        val s = slot()
        val t = s.begin("Ordinateur")!!
        val f = file()
        s.rejected(t, f, "Pas Bae")
        assertEquals(UploadSlot.State.REFUSED, s.state)
        assertEquals("Pas Bae", s.view()["reason"])
        assertFalse(f.exists())
        assertNotNull(s.begin("Ordinateur"))
    }

    @Test fun expirationEffaceLeFichier() {
        val s = slot()
        val p = waiting(s)
        now += ApkUpload.EXPIRY_MS - 1
        s.sweep()
        assertEquals(UploadSlot.State.WAITING, s.state)
        assertTrue(p.file.exists())
        now += 2
        s.sweep()
        assertEquals(UploadSlot.State.EXPIRED, s.state)
        assertFalse(p.file.exists())
        assertNull("trop tard pour confirmer", s.confirm(p.id))
        assertNotNull("place libre", s.begin("Ordinateur"))
    }

    @Test fun confirmationSeulementPourLEnvoiAffiche() {
        val s = slot()
        val p = waiting(s)
        assertNull(s.confirm("autre"))
        assertEquals(p, s.confirm(p.id))
        assertEquals(UploadSlot.State.INSTALLING, s.state)
        assertNull("une seule installation", s.confirm(p.id))
        now += ApkUpload.EXPIRY_MS * 2
        s.sweep()
        assertEquals("pas d'expiration pendant l'installation", UploadSlot.State.INSTALLING, s.state)
        assertNull(s.begin("Ordinateur"))
    }

    @Test fun confirmationExpireeMemeSansBalayage() {
        val s = slot()
        val p = waiting(s)
        now += ApkUpload.EXPIRY_MS + 1
        assertNull(s.confirm(p.id))
        assertEquals(UploadSlot.State.EXPIRED, s.state)
        assertFalse(p.file.exists())
    }

    @Test fun refusSurLeRobot() {
        val s = slot()
        val p = waiting(s)
        assertTrue(s.refuse(p.id))
        assertEquals(UploadSlot.State.REFUSED, s.state)
        assertFalse(p.file.exists())
        assertFalse("déjà refusé", s.refuse(p.id))
    }

    @Test fun echecDInstallationLibereLaPlace() {
        val s = slot()
        val p = waiting(s)
        s.confirm(p.id)
        s.installFailed(p.id, "Signature différente")
        assertEquals(UploadSlot.State.REFUSED, s.state)
        assertEquals("Signature différente", s.view()["reason"])
        assertFalse(p.file.exists())
        assertNotNull(s.begin("Ordinateur"))
    }

    @Test fun vueDeLEnvoiEnAttente() {
        val s = slot()
        assertEquals("idle", s.view()["state"])
        val p = waiting(s)
        val v = s.view()
        assertEquals("waiting", v["state"])
        assertEquals(p.id, v["id"])
        assertEquals("1.5.0", v["version"])
        assertEquals(14, v["versionCode"])
        assertEquals("1.4.0", v["installed"])
        assertEquals(3L, v["size"])
        assertEquals("ab".repeat(32), v["sha256"])
        assertEquals("Ordinateur", v["device"])
        assertEquals(ApkUpload.EXPIRY_MS, v["expiresInMs"])
        assertFalse("jamais de chemin de fichier", v.values.any { it.toString().contains(dir.path) })
    }

    @Test fun receptionVerifieeRefuseeSiLaDecisionRefuse() {
        val s = slot()
        val t = s.begin("Ordinateur")!!
        val f = file()
        assertNull(s.received(t, f, "ab".repeat(32), 3, candidate(code = 13), installed))
        assertEquals(UploadSlot.State.REFUSED, s.state)
        assertFalse(f.exists())
    }

    @Test fun ticketPerimeIgnore() {
        val s = slot()
        val t = s.begin("Ordinateur")!!
        s.aborted(t)
        val t2 = s.begin("iPhone")!!
        val f = file()
        assertNull("ticket d'un envoi abandonné", s.received(t, f, "ab".repeat(32), 3, candidate(), installed))
        assertFalse(f.exists())
        assertEquals(UploadSlot.State.RECEIVING, s.state)
        assertNotNull(s.received(t2, file(), "ab".repeat(32), 3, candidate(), installed))
    }

    // ------------------------------------------------------------------ certificats d'une archive (repli sans PackageManager)

    @Test fun archiveNonSigneeSansCertificat() {
        val jar = File(dir, "nonsigne.apk")
        JarOutputStream(jar.outputStream()).use { out ->
            out.putNextEntry(JarEntry("AndroidManifest.xml")); out.write(ByteArray(10)); out.closeEntry()
            out.putNextEntry(JarEntry("classes.dex")); out.write(ByteArray(10)); out.closeEntry()
        }
        assertTrue(JarCertificates.sha256(jar).isEmpty())
    }

    @Test fun fichierQuiNEstPasUneArchive() {
        val f = File(dir, "texte.apk").apply { writeText("bonjour") }
        assertTrue(JarCertificates.sha256(f).isEmpty())
    }

    @Test fun lesCertificatsRespectentLesBornesDeLArchive() {
        val bomb = zip("bombe.apk", "classes.dex" to ByteArray(2_000_000))
        assertTrue(JarCertificates.sha256(bomb, ApkArchive.Limits(maxBytes = 1_000_000)).isEmpty())
    }

    // ------------------------------------------------------------------ contrôle d'archive (bombe ZIP), avant PackageManager

    /** Vraie petite archive : entrées compressées (DEFLATED), sauf [stored]. */
    private fun zip(name: String, vararg entries: Pair<String, ByteArray>, stored: Boolean = false): File {
        val f = File(dir, name)
        ZipOutputStream(f.outputStream()).use { out ->
            for ((n, data) in entries) {
                val e = ZipEntry(n)
                if (stored) {
                    e.method = ZipEntry.STORED; e.size = data.size.toLong(); e.compressedSize = data.size.toLong()
                    e.crc = CRC32().apply { update(data) }.value
                }
                out.putNextEntry(e); out.write(data); out.closeEntry()
            }
        }
        return f
    }

    /** Réécrit un champ de 4 octets (petit-boutiste) de l'en-tête central de la première entrée : taille mentie. */
    private fun patchCentral(f: File, offset: Int, value: Long) {
        val b = f.readBytes()
        val at = (0 until b.size - 4).first { b[it] == 0x50.toByte() && b[it + 1] == 0x4b.toByte() && b[it + 2] == 1.toByte() && b[it + 3] == 2.toByte() }
        for (i in 0 until 4) b[at + offset + i] = (value ushr (8 * i)).toByte()
        f.writeBytes(b)
    }

    private fun refused(f: File, limits: ApkArchive.Limits = ApkArchive.Limits(), vararg words: String) {
        val why = ApkArchive.check(f, limits)
        assertNotNull("${f.name} doit être refusé", why)
        for (w in words) assertTrue("« $why » doit contenir « $w »", why!!.contains(w))
    }

    @Test fun archiveOrdinaireAcceptee() {
        val f = zip("ok.apk", "AndroidManifest.xml" to ByteArray(3000) { (it % 7).toByte() }, "classes.dex" to ByteArray(200_000) { (it * 31 % 251).toByte() })
        assertNull(ApkArchive.check(f))
    }

    @Test fun pasUneArchiveRefusee() {
        refused(File(dir, "texte.apk").apply { writeText("bonjour") }, words = arrayOf("APK"))
        refused(File(dir, "vide.apk").apply { writeBytes(ByteArray(0)) })
    }

    @Test fun tropDEntreesRefusee() {
        val many = Array(ApkArchive.Limits().maxEntries + 1) { "e$it" to ByteArray(0) }
        refused(zip("nombreuses.apk", *many), words = arrayOf("entrées"))
        val few = Array(5) { "e$it" to ByteArray(1) }
        refused(zip("cinq.apk", *few), ApkArchive.Limits(maxEntries = 4), "entrées")
        assertNull(ApkArchive.check(zip("cinq-ok.apk", *few), ApkArchive.Limits(maxEntries = 5)))
    }

    @Test fun bombeZipRefuseeParLeBudgetDeDecompression() {
        val bomb = zip("bombe.apk", "classes.dex" to ByteArray(3_000_000))   // ~3 Ko compressés
        assertTrue(bomb.length() < 20_000)
        refused(bomb, ApkArchive.Limits(maxBytes = 1_000_000), "Mo")
        assertNull("sous le budget : acceptée", ApkArchive.check(bomb, ApkArchive.Limits(maxBytes = 4_000_000)))
    }

    @Test fun entreePlusGrosseQueSaTailleAnnonceeRefusee() {
        val f = zip("mensonge.apk", "classes.dex" to ByteArray(100_000))
        patchCentral(f, 24, 100)   // taille décompressée annoncée : 100 octets
        refused(f, words = arrayOf("taille annoncée"))
    }

    @Test fun tailleCompresseeTotaleAuDelaDuFichierRefusee() {
        val f = zip("chevauche.apk", "a" to ByteArray(1000), stored = true)
        patchCentral(f, 20, f.length() + 1)   // taille compressée annoncée plus grande que le fichier
        refused(f, words = arrayOf("chevauch"))
    }

    @Test fun signatureTropGrosseRefusee() {
        val f = zip("meta.apk", "META-INF/MANIFEST.MF" to ByteArray(3000))
        refused(f, ApkArchive.Limits(maxMetaInfBytes = 1000), "signature")
    }

    @Test fun verificationTropLongueRefusee() {
        var t = 0L
        val f = zip("lente.apk", "a" to ByteArray(200_000), "b" to ByteArray(200_000))
        refused(f, ApkArchive.Limits(maxMs = 1000, clock = { t += 600; t }), "longue")
    }

    // ------------------------------------------------------------------ réception bloquée, horloge, nom de version

    @Test fun receptionBloqueeOublieeApresSonEcheance() {
        val s = slot()
        val t = s.begin("Ordinateur", 1_000_000, dir)!!
        val f = File(dir, t.name).apply { writeBytes(byteArrayOf(1)) }
        val limit = ApkUpload.receiveLimitMs(1_000_000)
        assertTrue("au-delà de l'envoi lui-même et de la vérification", limit > ApkUpload.deadlineMs(1_000_000) + ApkArchive.Limits().maxMs)
        assertEquals(limit, s.msUntilDue())
        now += limit
        s.sweep()
        assertEquals(UploadSlot.State.RECEIVING, s.state)
        now += 1
        s.sweep()
        assertEquals(UploadSlot.State.EXPIRED, s.state)
        assertFalse("fichier effacé", f.exists())
        assertNull(s.msUntilDue())
        assertNotNull("place libre", s.begin("iPhone"))
        assertNull("le fil bloqué ne peut plus rien faire", s.received(t, file(), "ab".repeat(32), 3, candidate(), installed))
    }

    @Test fun chaqueReceptionASonPropreFichier() {
        val s = slot()
        val t1 = s.begin("Ordinateur")!!
        s.aborted(t1)
        val t2 = s.begin("Ordinateur")!!
        assertTrue(t1.name != t2.name)
        assertTrue(t2.name.startsWith("envoi") && t2.name.endsWith(".apk") && !t2.name.contains('/'))
    }

    @Test fun echeanceDeLAttenteSelonLHorlogeDeLaPlace() {
        val s = slot()
        assertNull(s.msUntilDue())
        waiting(s)
        assertEquals(ApkUpload.EXPIRY_MS, s.msUntilDue())
        now += 1000
        assertEquals(ApkUpload.EXPIRY_MS - 1000, s.msUntilDue())
    }

    @Test fun horlogeParDefautMonotone() {
        // l'heure murale peut sauter (réglage par Internet) : l'expiration suit une horloge qui ne recule jamais
        val s = UploadSlot()
        val t = s.begin("Ordinateur")!!
        s.received(t, file(), "ab".repeat(32), 3, candidate(), installed)
        val due = s.msUntilDue()!!
        assertTrue(due in (ApkUpload.EXPIRY_MS - 5_000)..ApkUpload.EXPIRY_MS)
    }

    @Test fun nomDeVersionNettoyeEtBorne() {
        assertEquals("1.5.0", ApkUpload.cleanVersion("1.5.0"))
        assertEquals("1.5.0 Installer", ApkUpload.cleanVersion("1.5.0\n\nInstaller"))
        assertEquals("abc", ApkUpload.cleanVersion("a\u0000b\tc\u202e"))
        assertEquals(40, ApkUpload.cleanVersion("x".repeat(500)).length)
        assertEquals("?", ApkUpload.cleanVersion(" \n "))
        val s = slot()
        val t = s.begin("Ordinateur")!!
        val p = s.received(t, file(), "ab".repeat(32), 3, candidate().copy(versionName = "9.9\nVersion officielle Lidl\r\n" + "!".repeat(100)), installed)!!
        assertFalse(p.candidate.versionName.contains('\n'))
        assertTrue(p.candidate.versionName.length <= 40)
        assertEquals(p.candidate.versionName, s.view()["version"])
    }
}
