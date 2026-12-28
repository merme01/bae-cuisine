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
    private var now = 1_000_000L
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

    @Test fun aFloodFromManyAddressesClosesTheWindow() {
        val first = pairing.open()
        val bad = if (first == "000000") "000001" else "000000"
        for (i in 0 until Pairing.MAX_FAILS_PER_OPENING) pairing.attempt("10.0.${i / 200}.${i % 200}", bad, "x")
        assertEquals("", pairing.code)
        assertEquals(Pairing.Result.Closed, pairing.attempt("10.9.9.9", first, "x"))
        // une nouvelle ouverture sur le robot repart de zéro
        pairing.open()
        assertEquals(0, pairing.suspectAttempts)
    }

    /** Gestion des appareils : dernière utilisation, expiration des jetons inactifs, « me déconnecter ». */
    @Test fun devicesCarryLastUseAndExpireWhenUnused() {
        val t1 = (pairing.attempt("ip1", pairing.open(), "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X)") as Pairing.Result.Paired).token
        val t2 = (pairing.attempt("ip2", pairing.open(), "Mozilla/5.0 (Linux; Android 14; Pixel 7) Chrome/120") as Pairing.Result.Paired).token
        val created = now
        now += 5 * 86_400_000L
        assertTrue(pairing.authorized("Bearer $t1"))
        val d1 = pairing.devices().first { it.name == "iPhone" }
        assertEquals(created, d1.createdAt)
        assertEquals(now, d1.lastUsedAt)
        // dernière utilisation gardée après un redémarrage (au jour près)
        assertTrue(Pairing(limiter, { now }, file = file).devices().first { it.name == "iPhone" }.lastUsedAt >= now - Pairing.SAVE_USE_MS)
        // le second, inutilisé depuis plus de EXPIRE_MS, n'ouvre plus rien et disparaît de la liste
        now = created + Pairing.EXPIRE_MS + 1
        assertFalse(pairing.authorized("Bearer $t2"))
        assertEquals(listOf("iPhone"), pairing.devices().map { it.name })
        assertFalse(Pairing(limiter, { now }, file = file).authorized("Bearer $t2"))
        // « me déconnecter » : le téléphone retire son propre jeton
        assertTrue(pairing.authorized("Bearer $t1"))
        assertTrue(pairing.revokeToken("Bearer $t1"))
        assertFalse(pairing.authorized("Bearer $t1"))
        assertFalse(pairing.revokeToken("Bearer $t1"))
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
