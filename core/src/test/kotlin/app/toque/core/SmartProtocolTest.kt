package app.toque.core

import app.toque.core.protocol.Mcc
import app.toque.core.protocol.MccProtocolException
import app.toque.core.protocol.MccStreamParser
import app.toque.core.protocol.Smart
import app.toque.core.protocol.hex
import app.toque.core.protocol.parseHex
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * Vecteurs de référence MESURÉS sur un Monsieur Cuisine Smart SKMS 1200 A1 (firmware de base 3090),
 * pendant une même cuisson manuelle : 3 min, vitesse 2, consigne 90 °C, eau à 45 °C, bol à 2465 g.
 * La somme de contrôle de chacun tombe juste et chaque champ concordait avec l'écran du robot.
 */

/** Commande : séquence 0x2F, commande 2, niveau 12 (90 °C), 4 demi-pas, fonction 1, 0 h 3 min 0 s. */
private const val TX_CHAUFFE =
    "AA 00 25 02 4F 42 00 2F 08 02 0C 00 00 00 00 00 04 00 00 01 00 00 00 00 00 00 " +
        "03 00 00 00 00 00 00 00 00 00 00 05"

/** État correspondant : firmware 3090, 45 °C mesurés, 2465 g, vitesse 2, consigne 90 °C. */
private const val RX_CHAUFFE =
    "AA 00 34 01 0F 00 00 2F 08 02 0C 12 00 00 00 00 00 0C 00 00 00 2D 00 00 00 04 " +
        "00 00 01 00 00 00 09 A1 02 00 00 00 00 00 03 00 00 00 00 00 00 00 00 00 00 00 88"

class SmartProtocolTest {

    private val tx = parseHex(TX_CHAUFFE)
    private val rx = parseHex(RX_CHAUFFE)

    /** Copie de [frame] avec des octets remplacés, somme de contrôle recalculée. */
    private fun altered(frame: ByteArray, vararg changes: Pair<Int, Int>): ByteArray {
        val copy = frame.copyOf()
        for ((i, v) in changes) copy[i] = v.toByte()
        copy[copy.size - 1] = Smart.checksum(copy, copy.size - 1).toByte()
        return copy
    }

    @Test
    fun `la commande de chauffe mesurée est reconstruite à l'octet près`() {
        val built = Smart.buildTx(
            sequence = 0x2F, command = 2, temperatureLevel = 12, speedHalfSteps = 4,
            reverse = false, function = 1, tare = false, hours = 0, minutes = 3, seconds = 0, celsius = 0,
        )
        assertEquals(hex(tx), hex(built))
    }

    @Test
    fun `la somme de contrôle ignore l'octet de début et tombe juste sur les trames mesurées`() {
        assertEquals(0x05, Smart.checksum(tx, Smart.TX_SIZE - 1))
        assertEquals(0x88, Smart.checksum(rx, Smart.RX_SIZE - 1))
    }

    @Test
    fun `chaque champ de la commande est à sa place`() {
        val raw = Smart.buildTx(
            sequence = 255, command = 3, temperatureLevel = 20, speedHalfSteps = 19, reverse = true,
            function = 15, tare = true, hours = 99, minutes = 58, seconds = 57, celsius = 130,
        )
        val attendu = mapOf(7 to 255, 9 to 3, 10 to 20, 12 to 130, 16 to 19, 17 to 1, 19 to 15, 21 to 1,
            25 to 99, 26 to 58, 27 to 57)
        for ((i, v) in attendu) assertEquals("octet $i", v, raw[i].toInt() and 0xFF)
        assertEquals(Smart.checksum(raw, 37), raw[37].toInt() and 0xFF)
    }

    @Test
    fun `sans réglage la commande est une trame de repos de commande 2`() {
        val raw = Smart.buildTx(1)
        val attendu = ByteArray(38)
        parseHex("AA 00 25 02 4F 42 00 01 08 02").copyInto(attendu)
        attendu[37] = 0xC3.toByte() // 25+02+4F+42+01+08+02 = 0xC3
        assertArrayEquals(attendu, raw)
    }

    @Test
    fun `la trame turbo fait 35 octets aux valeurs fixes`() {
        // Aucune trame turbo n'a été capturée : ces valeurs viennent de l'appli décompilée.
        val attendu = "AA 00 22 02 4F 42 00 07 08 02 00 00 00 00 00 00 00 00 0A C6 00 00 00 00 00 00 00 05 " +
            "00 00 00 00 00 06 "
        val somme = (0x22 + 0x02 + 0x4F + 0x42 + 0x07 + 0x08 + 0x02 + 0x0A + 0xC6 + 0x05 + 0x06) and 0xFF
        assertArrayEquals(parseHex(attendu + "%02X".format(somme)), Smart.buildTurbo(7))
    }

    @Test
    fun `les valeurs hors plage lèvent au lieu d'être corrigées`() {
        val refus: List<() -> ByteArray> = listOf(
            { Smart.buildTx(-1) },
            { Smart.buildTx(256) },
            { Smart.buildTx(0, command = 0) },
            { Smart.buildTx(0, command = 4) },
            { Smart.buildTx(0, temperatureLevel = -1) },
            { Smart.buildTx(0, temperatureLevel = 21) },
            { Smart.buildTx(0, celsius = -1) },
            { Smart.buildTx(0, celsius = 131) },
            { Smart.buildTx(0, speedHalfSteps = -1) },
            { Smart.buildTx(0, speedHalfSteps = 21) },
            { Smart.buildTx(0, function = -1) },
            { Smart.buildTx(0, function = 16) },
            { Smart.buildTx(0, hours = -1) },
            { Smart.buildTx(0, hours = 100) },
            { Smart.buildTx(0, minutes = -1) },
            { Smart.buildTx(0, minutes = 60) },
            { Smart.buildTx(0, seconds = -1) },
            { Smart.buildTx(0, seconds = 60) },
            { Smart.buildTurbo(-1) },
            { Smart.buildTurbo(256) },
        )
        for (cas in refus) assertThrows(IllegalArgumentException::class.java) { cas() }
    }

    @Test
    fun `la table de températures a 21 niveaux avec 40 degrés en position 2`() {
        assertArrayEquals(
            intArrayOf(0, 37, 40, 45, 50, 55, 60, 65, 70, 75, 80, 85, 90, 95, 100, 105, 110, 115, 120, 125, 130),
            Smart.TEMPERATURE_LEVELS,
        )
        assertEquals(90, Smart.TEMPERATURE_LEVELS[tx[10].toInt()])
    }

    @Test
    fun `la trame d'état mesurée est acceptée`() {
        Smart.validate(rx)
    }

    @Test
    fun `un début, une longueur, un en-tête, un type ou une somme faux sont refusés`() {
        val fausses = listOf(
            altered(rx, 0 to 0x55),
            altered(rx, 1 to 0x01),
            altered(rx, 2 to 0x33),
            altered(rx, 3 to 0x02),
            altered(rx, 4 to 0x00),
            altered(rx, 5 to 0x01),
            altered(rx, 6 to 0x01),
            altered(rx, 8 to 0x09),
            rx.copyOf().also { it[52] = 0x89.toByte() },
            rx.copyOf().also { it[21] = 0x2E }, // donnée modifiée, somme inchangée
        )
        for (trame in fausses) {
            assertThrows(hex(trame), MccProtocolException::class.java) { Smart.validate(trame) }
        }
        assertThrows(MccProtocolException::class.java) { Smart.validate(tx) }
    }

    @Test
    fun `toute longueur anormale lève MccProtocolException et rien d'autre`() {
        for (taille in listOf(0, 1, 2, 3, 8, 38, 52, 54, 200)) {
            val trame = rx.copyOf(taille)
            assertThrows("taille $taille", MccProtocolException::class.java) { Smart.validate(trame) }
        }
    }

    @Test
    fun `le découpeur de flux retrouve l'état mesuré après du bruit et une trame corrompue`() {
        val parser = MccStreamParser(Smart.RX_SIZE, intArrayOf(Smart.START, 0, Smart.RX_SIZE - 1), Smart::validate)
        val corrompue = rx.copyOf().also { it[52] = 0 }
        val trames = parser.feed(byteArrayOf(0x00, 0x13) + corrompue + rx)
        assertEquals(1, trames.size)
        assertArrayEquals(rx, trames[0])
    }

    @Test
    fun `l'état mesuré est l'écho de la commande mesurée`() {
        assertTrue(Smart.echoes(tx, rx))
    }

    @Test
    fun `un réglage différent dans l'état n'est pas un écho`() {
        assertFalse("commande", Smart.echoes(tx, altered(rx, 9 to 1)))
        assertFalse("niveau", Smart.echoes(tx, altered(rx, 17 to 11)))
        assertFalse("vitesse", Smart.echoes(tx, altered(rx, 25 to 2)))
        assertFalse("inactif", Smart.echoes(tx, altered(rx, 28 to 0)))
        assertFalse("sens", Smart.echoes(tx, altered(rx, 26 to 1)))
    }

    @Test
    fun `le sens est ignoré moteur arrêté et l'inactivité est attendue sans fonction`() {
        val repos = Smart.buildTx(1)
        val etat = altered(rx, 17 to 0, 25 to 0, 28 to 0, 26 to 1)
        assertTrue(Smart.echoes(repos, etat))
        assertFalse(Smart.echoes(repos, altered(etat, 28 to 1)))
    }

    @Test
    fun `l'écho du turbo demande la touche turbo, sans vitesse ni consigne`() {
        val turbo = Smart.buildTurbo(1)
        val etat = altered(rx, 17 to 0, 25 to 0, 27 to 10, 28 to 1)
        assertTrue(Smart.echoes(turbo, etat))
        assertFalse(Smart.echoes(turbo, altered(etat, 9 to 1)))
        assertFalse(Smart.echoes(turbo, altered(etat, 27 to 0)))
        assertFalse(Smart.echoes(turbo, altered(etat, 25 to 4)))
        assertFalse(Smart.echoes(turbo, altered(etat, 17 to 12)))
        assertFalse(Smart.echoes(turbo, altered(etat, 28 to 0)))
    }

    @Test
    fun `la séquence boucle sur 8 bits en sautant 102`() {
        assertEquals(1, Smart.nextSeq(0))
        assertEquals(101, Smart.nextSeq(100))
        assertEquals(103, Smart.nextSeq(101))
        assertEquals(103, Smart.nextSeq(102))
        assertEquals(0, Smart.nextSeq(255))
        var seq = 0
        repeat(600) {
            seq = Smart.nextSeq(seq)
            assertTrue(seq in 0..255 && seq != 102)
        }
    }

    /**
     * Garde-fou de la règle R-A (un refus ne devient jamais une exception) : `SmartCodec.refusal`
     * borne le niveau de température à 0..19, la plage de l'application, sans consulter la table du
     * fil. `SmartCodec.smartLevelForToqueLevel` lèverait donc pour un niveau de l'application absent
     * de la table du Smart — un refus motivé qui tournerait en plantage. C'est aujourd'hui
     * inatteignable **parce que** la table du Smart contient toute celle du Connect : ce test fixe
     * cette raison, pour que modifier l'une des deux tables échoue ici et pas sur un robot.
     */
    @Test
    fun `la table du Smart contient toute celle du Connect`() {
        for (celsius in Mcc.TEMPERATURE_LEVELS) {
            assertTrue("$celsius °C absent de la table du Smart", celsius in Smart.TEMPERATURE_LEVELS)
        }
        assertEquals(Mcc.TEMPERATURE_LEVELS.size + 1, Smart.TEMPERATURE_LEVELS.size)
        assertTrue("le cran en plus est 40 °C", 40 in Smart.TEMPERATURE_LEVELS)
        assertFalse(40 in Mcc.TEMPERATURE_LEVELS)
    }
}
