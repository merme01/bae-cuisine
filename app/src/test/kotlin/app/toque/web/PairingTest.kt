package app.toque.web

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * WEB-H1 / WEB-M2 : appairage ouvert seulement depuis l'écran du robot, code à 6 chiffres, délai croissant
 * plutôt que blocage, téléphones gardés après un redémarrage et retirables un par un.
 */
class PairingTest {
    // une heure crédible (après le plancher) : sous lui, aucune expiration n'est jamais calculée (W2-1)
    private var now = Pairing.SANE_MS + 1_000_000L
    private val limiter = RateLimiter { now }
    private val dir: File = Files.createTempDirectory("pairing").toFile()
    private val file = File(dir, "telephones.json")
    private val pairing = Pairing(limiter, { now }, file = file)
    private fun wrong() = ((pairing.code.toInt() + 1) % 1_000_000).toString().padStart(6, '0')

    @After fun clean() { dir.deleteRecursively() }

    @Test fun closedByDefaultEvenWithTheRightDigits() {
        assertEquals("", pairing.code)
        assertEquals(Pairing.Result.Closed, pairing.attempt("ip1", "123456", "iPhone"))
    }

    @Test fun openingShowsASixDigitCodeForAFewMinutes() {
        val code = pairing.open()
        assertTrue(code.matches(Regex("\\d{6}")))
        assertEquals(code, pairing.code)
        now += Pairing.OPEN_MS + 1
        assertEquals("", pairing.code)
        assertEquals(Pairing.Result.Closed, pairing.attempt("ip1", code, "iPhone"))
    }

    @Test fun goodCodeGivesATokenAndClosesTheWindow() {
        val code = pairing.open()
        val r = pairing.attempt("ip1", code, "iPhone") as Pairing.Result.Paired
        assertEquals(48, r.token.length)
        assertTrue(pairing.authorized("Bearer " + r.token))
        assertFalse(pairing.authorized(r.token))
        assertFalse(pairing.authorized("Bearer " + r.token.dropLast(1)))
        assertFalse(pairing.authorized("Bearer "))
        // un appairage par ouverture : le même code ne sert pas deux fois
        assertEquals(Pairing.Result.Closed, pairing.attempt("ip2", code, "iPad"))
        val r2 = pairing.attempt("ip2", pairing.open(), "iPad") as Pairing.Result.Paired
        assertNotEquals(r.token, r2.token)
    }

    @Test fun onlySixDigits() {
        pairing.open()
        for (bad in listOf(null, "", "12", "1234", "1234567", "abcdef", " 12345", pairing.code + " ", listOf(1)))
            assertTrue("$bad", pairing.attempt("ip-$bad", bad, "x") is Pairing.Result.Wrong)
    }

    /** Délai croissant : pas de blocage net de 10 minutes, ni pour l'appareil ni pour les autres. */
    @Test fun failuresSlowTheDeviceDownWithoutLockingOthers() {
        pairing.open()
        repeat(Pairing.FREE_FAILS) { assertTrue(pairing.attempt("ip1", wrong(), "x") is Pairing.Result.Wrong) }
        assertTrue(pairing.attempt("ip1", wrong(), "x") is Pairing.Result.Wrong)
        val w = pairing.attempt("ip1", pairing.code, "x") as Pairing.Result.Wait
        assertTrue(w.ms in 1..Pairing.MAX_DELAY_MS)
        assertTrue("un autre appareil passe", pairing.attempt("ip2", pairing.code, "x") is Pairing.Result.Paired)
        pairing.open()
        now += w.ms
        assertTrue(pairing.attempt("ip1", pairing.code, "x") is Pairing.Result.Paired)
    }

    /** Balayage depuis plusieurs adresses : nouveau code (affiché sur le robot), la fenêtre reste ouverte. */
    /**
     * **WEB-N3** : des échecs venus de plusieurs adresses ne font plus tourner le code pendant que la personne le
     * tape (tirer un nouveau code ne change rien aux chances d'un essai au hasard : 1 sur 1 000 000 dans les deux
     * cas). Ils sont comptés et montrés au robot ; la fenêtre ne se ferme qu'au-delà de [Pairing.MAX_FAILS_PER_OPENING],
     * ce qu'un appareil seul ne peut pas atteindre (délai croissant par adresse).
     */
    @Test fun failuresFromOtherDevicesDoNotChangeTheCodeBeingTyped() {
        val first = pairing.open()
        val bad = if (first == "000000") "000001" else "000000"
        for (i in 0 until 40) pairing.attempt("10.0.0.$i", bad, "x")
        assertEquals("le code affiché ne change pas sous les doigts", first, pairing.code)
        assertEquals(40, pairing.suspectAttempts)
        // la personne, elle, n'a encore rien raté : pas de délai
        assertTrue(pairing.attempt("10.0.1.2", first, "x") is Pairing.Result.Paired)
    }

    /**
     * W2-3 : au-delà de [Pairing.MAX_FAILS_PER_OPENING] la fenêtre ne se ferme plus — une dizaine d'adresses
     * suffisaient à fermer l'appairage à la personne. Elle **ralentit** : un code jugé au plus toutes les
     * [Pairing.SLOW_MS], toutes adresses confondues ; la force brute reste bornée par [Pairing.MAX_FAILS_HARD],
     * où la fenêtre se ferme (un geste sur le robot la rouvre, compteur à zéro).
     */
    @Test fun aFloodFromManyAddressesSlowsTheWindowDownBeforeClosingIt() {
        val first = pairing.open()
        val bad = if (first == "000000") "000001" else "000000"
        for (i in 0 until Pairing.MAX_FAILS_PER_OPENING) pairing.attempt("10.0.${i / 200}.${i % 200}", bad, "x")
        assertEquals("la fenêtre reste ouverte", first, pairing.code)
        // ralenti global : même une adresse neuve attend son tour
        val w = pairing.attempt("10.9.9.9", first, "x") as Pairing.Result.Wait
        assertTrue(w.ms in 1..Pairing.SLOW_MS)
        now += w.ms
        assertTrue("la personne finit par passer", pairing.attempt("10.9.9.9", first, "x") is Pairing.Result.Paired)
    }

    @Test fun theBruteForceBoundStillClosesTheWindow() {
        val first = pairing.open()
        val bad = if (first == "000000") "000001" else "000000"
        var i = 0
        while (pairing.code.isNotEmpty() && i < 10_000) {
            if (pairing.attempt("10.1.${i / 200}.${i % 200}", bad, "x") is Pairing.Result.Wait) now += Pairing.SLOW_MS
            i++
        }
        assertEquals(Pairing.MAX_FAILS_HARD, pairing.suspectAttempts)
        assertEquals("", pairing.code)
        assertEquals(Pairing.Result.Closed, pairing.attempt("10.9.9.9", first, "x"))
        // une nouvelle ouverture sur le robot repart de zéro
        pairing.open()
        assertEquals(0, pairing.suspectAttempts)
    }

    /** W2-3 : un hôte IPv6 tire ses adresses dans son /64 ; elles comptent pour une seule. */
    @Test fun ipv6AddressesOfOneSlash64ShareTheirDelay() {
        pairing.open()
        repeat(Pairing.FREE_FAILS + 1) { pairing.attempt("fd00:1:2:3::${it + 1}", wrong(), "x") }
        assertTrue(pairing.attempt("fd00:1:2:3:abcd:ef01:2345:6789", pairing.code, "x") is Pairing.Result.Wait)
        assertTrue(pairing.attempt("fd00:1:2:3:0:0:0:99%wlan0", pairing.code, "x") is Pairing.Result.Wait)
        assertTrue("un autre /64 passe", pairing.attempt("fd00:1:2:4::1", pairing.code, "x") is Pairing.Result.Paired)
        assertEquals("fd00:1:2:3::/64", Pairing.addressKey("fd00:1:2:3::1"))
        assertEquals("10.0.0.7", Pairing.addressKey("::ffff:10.0.0.7"))
        assertEquals("10.0.0.7", Pairing.addressKey("10.0.0.7"))
    }

    /** W2-3 : mille adresses jetables n'effacent plus les délais des autres (éviction de la plus ancienne). */
    @Test fun manyThrowawayAddressesDoNotWipeTheOthersDelays() {
        pairing.open()
        for (i in 0 until 1000) { if (i % 50 == 0) pairing.open(); pairing.attempt("10.2.${i / 200}.${i % 200}", wrong(), "x") }
        pairing.open()
        repeat(Pairing.FREE_FAILS + 1) { pairing.attempt("10.0.0.1", wrong(), "x") }
        assertTrue(pairing.attempt("10.0.0.1", pairing.code, "x") is Pairing.Result.Wait)
        // une adresse jetable de plus : l'ancien `clear()` remettait tout le monde à zéro
        pairing.attempt("10.3.0.1", wrong(), "x")
        assertTrue("le délai d'une adresse récente survit", pairing.attempt("10.0.0.1", pairing.code, "x") is Pairing.Result.Wait)
    }

    /**
     * W2-1 : le robot n'a pas de pile d'horloge, il démarre en 1970. Un appareil ne doit jamais expirer à cause
     * d'une heure pas crédible : fichier d'avant la date d'usage chargé avant NTP, ou appairage fait avant NTP.
     */
    @Test fun aClockStillIn1970NeverExpiresAPhone() {
        // fichier d'une version sans « used », chargé au démarrage, horloge à 0
        file.writeText("{\"devices\":[{\"hash\":\"${Pairing.sha256("jeton")}\",\"name\":\"iPhone\",\"created\":${Pairing.SANE_MS + 5}}]}")
        now = 0L
        val boot = Pairing(limiter, { now }, file = file)
        assertTrue(boot.authorized("Bearer jeton"))
        // NTP : l'heure saute en 2026, bien après created + EXPIRE_MS d'une date « 0 »
        now = Pairing.SANE_MS + 400L * 86_400_000L
        assertTrue("l'appareil reste", boot.authorized("Bearer jeton"))
        assertEquals("date d'usage remplacée par l'heure crédible", now, boot.devices().single().lastUsedAt)
        // et l'expiration repart de là
        now += Pairing.EXPIRE_MS + 1
        assertFalse(boot.authorized("Bearer jeton"))
    }

    @Test fun aPhonePairedBeforeTheClockWasSetIsKeptAndRedated() {
        now = 5_000L
        val t = (pairing.attempt("ip1", pairing.open(), "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X)") as Pairing.Result.Paired).token
        now = 60_000L
        assertTrue(pairing.authorized("Bearer $t"))
        // redémarrage, puis mise à l'heure
        now = 1_000L
        val again = Pairing(limiter, { now }, file = file)
        now = Pairing.SANE_MS + 900L * 86_400_000L
        assertTrue(again.authorized("Bearer $t"))
        val d = again.devices().single()
        assertEquals(now, d.lastUsedAt)
        assertEquals("date d'appairage elle aussi remplacée", now, d.createdAt)
        // une liste lue avant la mise à l'heure ne retire rien
        now = 2_000L
        assertEquals(1, again.devices().size)
        // la nouvelle date est écrite : un redémarrage suivi d'une mise à l'heure plus tard ne l'expire pas
        now = Pairing.SANE_MS + 900L * 86_400_000L + 10 * 86_400_000L
        assertTrue(Pairing(limiter, { now }, file = file).authorized("Bearer $t"))
    }

    @Test fun pairingNotifiesTheScreen() {
        var changes = 0
        pairing.onChanged = { changes++ }
        pairing.attempt("ip1", pairing.open(), "x")
        assertEquals("ouverture puis appairage", 2, changes)
    }

    @Test fun phonesAreKeptAcrossRestartsAndCanBeRevoked() {
        val t1 = (pairing.attempt("ip1", pairing.open(), "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X)") as Pairing.Result.Paired).token
        now += 1000
        val t2 = (pairing.attempt("ip2", pairing.open(), "Mozilla/5.0 (Linux; Android 14; Pixel 7) Chrome/120") as Pairing.Result.Paired).token
        assertFalse("le jeton n'est pas écrit en clair", file.readText().contains(t1))

        val again = Pairing(limiter, { now }, file = file)
        assertTrue(again.authorized("Bearer $t1"))
        assertTrue(again.authorized("Bearer $t2"))
        val list = again.devices()
        assertEquals(listOf("iPhone", "Android · Pixel 7"), list.map { it.name })
        again.revoke(list[0].id)
        assertFalse(again.authorized("Bearer $t1"))
        assertTrue(again.authorized("Bearer $t2"))
        assertFalse(Pairing(limiter, { now }, file = file).authorized("Bearer $t1"))
    }

    @Test fun deviceNames() {
        assertEquals("iPhone", Pairing.deviceName("Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit"))
        assertEquals("Android · SM-G991B", Pairing.deviceName("Mozilla/5.0 (Linux; Android 13; SM-G991B) AppleWebKit/537.36"))
        assertEquals("Android", Pairing.deviceName("Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36"))
        assertEquals("Ordinateur", Pairing.deviceName("Mozilla/5.0 (Windows NT 10.0; Win64; x64)"))
        assertEquals("Appareil inconnu", Pairing.deviceName(""))
    }
}
