package app.toque.core

import app.toque.core.protocol.BoardProgram
import app.toque.core.protocol.ConnectCodec
import app.toque.core.protocol.Direction
import app.toque.core.protocol.Mcc
import app.toque.core.protocol.MccProtocolException
import app.toque.core.protocol.Operation
import app.toque.core.protocol.hex
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * [ConnectCodec] n'est qu'une façade sur `Mcc` : elle doit produire exactement les mêmes
 * octets, sinon le Connect régresse sur le fil.
 */
class BoardCodecTest {
    private object UnProgramme : BoardProgram

    private class Reglage(
        val operation: Operation,
        val speed: Int,
        val level: Int,
        val direction: Direction,
        val tare: Boolean = false,
    ) {
        override fun toString() = "$operation v$speed t$level $direction tare=$tare"
    }

    /** Jeu représentatif : arrêt, vitesses extrêmes, chauffe, les deux sens, tare, Turbo, vapeur. */
    private val settings = listOf(
        Reglage(Operation.STOP, 0, 0, Direction.CLOCKWISE),
        Reglage(Operation.STOP, 0, 0, Direction.COUNTER_CLOCKWISE),
        Reglage(Operation.STANDARD, 1, 0, Direction.CLOCKWISE),
        Reglage(Operation.STANDARD, 10, 0, Direction.CLOCKWISE),
        Reglage(Operation.STANDARD, 0, 19, Direction.CLOCKWISE),
        Reglage(Operation.STANDARD, 4, 11, Direction.COUNTER_CLOCKWISE),
        Reglage(Operation.STANDARD, 0, 0, Direction.CLOCKWISE, tare = true),
        Reglage(Operation.KNEAD, 4, 0, Direction.COUNTER_CLOCKWISE),
        Reglage(Operation.STEAM, 1, 17, Direction.CLOCKWISE),
        Reglage(Operation.TOAST, 1, 19, Direction.COUNTER_CLOCKWISE),
        Reglage(Operation.TURBO, 10, 0, Direction.CLOCKWISE),
        Reglage(Operation.SLEEP, 0, 0, Direction.CLOCKWISE),
    )

    private fun resource(name: String): List<String> =
        javaClass.getResourceAsStream("/mcc/$name")!!.bufferedReader().use { r ->
            r.readLines().filter { it.isNotBlank() && !it.startsWith("#") }
        }

    /** Première trame d'état des vecteurs de référence du build 292. */
    private fun sampleRx(): ByteArray = Mcc.parseHex(resource("golden_rx_292.tsv").first().substringBefore('\t'))

    private fun mccFrame(s: Reglage) = Mcc.encodeTx(s.operation, s.speed, s.level, s.direction, s.tare)

    @Test fun encodeTxEmitsTheSameBytesAsMcc() {
        for (s in settings) {
            val viaCodec = ConnectCodec.encodeTx(s.operation, s.speed, s.level, s.direction, s.tare)
            assertEquals("réglage $s", hex(mccFrame(s)), hex(viaCodec))
        }
    }

    /** La durée n'existe pas sur le fil du Connect : la passer ne doit rien changer. */
    @Test fun durationIsIgnoredByTheConnect() {
        for (s in settings) {
            val withDuration = ConnectCodec.encodeTx(
                s.operation, s.speed, s.level, s.direction, s.tare, durationSeconds = 3_600,
            )
            assertArrayEquals("réglage $s", mccFrame(s), withDuration)
        }
    }

    /** Mêmes vecteurs de référence que `ProtocolTest.goldenTxVectors`, mais passés par le codec. */
    @Test fun goldenTxVectorsThroughTheCodec() {
        val lines = resource("golden_tx_292.tsv")
        assertTrue(lines.size >= 8)
        for (line in lines) {
            val c = line.split('\t')
            val raw = ConnectCodec.encodeTx(
                Operation.values().single { it.wire == c[0].toInt() }, c[1].toInt(), c[2].toInt(),
                Direction.values().single { it.androidValue == c[3].toInt() }, c[4] == "1",
            )
            assertEquals(c[5], hex(raw))
        }
    }

    @Test fun stopFrameMatchesMcc() {
        for (d in Direction.values()) {
            assertArrayEquals(Mcc.encodeTx(Operation.STOP, 0, 0, d, false), ConnectCodec.stopFrame(d))
        }
    }

    @Test fun decodeRxMatchesMcc() {
        for (line in resource("golden_rx_292.tsv").take(50)) {
            val frame = Mcc.parseHex(line.substringBefore('\t'))
            val expected = Mcc.decodeRx(frame)
            val actual = ConnectCodec.decodeRx(frame)
            assertEquals(expected.hex, actual.hex)
            assertEquals(expected.status, actual.status)
            assertEquals(expected.actualRpm, actual.actualRpm)
            assertEquals(expected.actualTemperature, actual.actualTemperature)
            assertEquals(expected.weight, actual.weight)
            assertEquals(expected.actualSpeedLevel, actual.actualSpeedLevel)
            assertEquals(expected.warnings, actual.warnings)
        }
    }

    /** Le Connect n'annonce pas sa vitesse : le niveau reste déduit du régime mesuré. */
    @Test fun connectReportsNoSpeedLevel() {
        val t = ConnectCodec.decodeRx(sampleRx())
        assertEquals(-1, t.reportedSpeedLevel)
        assertEquals(Mcc.actualSpeedLevel(t.actualRpm), t.actualSpeedLevel)
    }

    @Test fun rxParserReadsConnectFrames() {
        val frame = sampleRx()
        val parser = ConnectCodec.newRxParser()
        val out = parser.feed(frame)
        assertEquals(1, out.size)
        assertArrayEquals(frame, out[0])
        assertEquals(0L, parser.invalidFrames)
    }

    /**
     * Contrat du validateur : une trame fausse est refusée par [MccProtocolException] seule, donc
     * le tampon se vide et la trame suivante passe sans `reset()`.
     */
    @Test fun rxParserRejectsABadChecksumWithoutJamming() {
        val frame = sampleRx()
        val broken = frame.copyOf().also { it[frame.size - 2] = (it[frame.size - 2].toInt() xor 1).toByte() }
        val parser = ConnectCodec.newRxParser()
        assertTrue(parser.feed(broken).isEmpty())
        assertTrue(parser.invalidFrames >= 1)
        assertArrayEquals(frame, parser.feed(frame).single())
    }

    @Test fun smartOnlySettingsAreRefused() {
        val refused = listOf<() -> ByteArray>(
            { ConnectCodec.encodeTx(Operation.STANDARD, 1, 0, Direction.CLOCKWISE, program = UnProgramme) },
            { ConnectCodec.encodeTx(Operation.STANDARD, 1, 0, Direction.CLOCKWISE, smartTemperatureLevel = 2) },
            { ConnectCodec.encodeTx(Operation.STANDARD, 1, 0, Direction.CLOCKWISE, exactCelsius = 40) },
        )
        for (call in refused) {
            try {
                call()
                fail("réglage propre au Smart accepté par le Connect")
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    @Test fun acceptsFollowsTheSameRulesAsEncodeTx() {
        assertTrue(ConnectCodec.accepts(Operation.STANDARD, 10, 19, Direction.CLOCKWISE))
        assertTrue(ConnectCodec.accepts(Operation.STOP, 0, 0, Direction.COUNTER_CLOCKWISE))
        assertFalse(ConnectCodec.accepts(Operation.STANDARD, 1, 0, Direction.CLOCKWISE, program = UnProgramme))
        assertFalse(ConnectCodec.accepts(Operation.STANDARD, 1, 0, Direction.CLOCKWISE, smartTemperatureLevel = 0))
        assertFalse(ConnectCodec.accepts(Operation.STANDARD, 1, 0, Direction.CLOCKWISE, exactCelsius = 40))
        // Hors plage : accepts et encodeTx doivent dire la même chose.
        for (speed in -1..11) for (level in -1..20) {
            val ok = ConnectCodec.accepts(Operation.STANDARD, speed, level, Direction.CLOCKWISE)
            val encoded = try {
                ConnectCodec.encodeTx(Operation.STANDARD, speed, level, Direction.CLOCKWISE)
                true
            } catch (_: IllegalArgumentException) {
                false
            }
            assertEquals("vitesse $speed niveau $level", ok, encoded)
        }
    }

    @Test fun capabilitiesDescribeTheConnect() {
        for (op in Operation.values()) assertTrue(ConnectCodec.supports(op))
        assertTrue(ConnectCodec.temperatureReliable)
        assertFalse(ConnectCodec.tareOnlyAtRest)
        assertEquals(0L, ConnectCodec.stopSettleMs)
        for (code in 0..9) assertEquals(Mcc.boardErrorMessage(code), ConnectCodec.errorMessage(code))
        assertEquals(Mcc.boardErrorMessage(99), ConnectCodec.errorMessage(99))
    }

    @Test fun temperatureTableIsTheConnectOne() {
        for (level in 0..19) assertEquals(Mcc.celsiusForLevel(level), ConnectCodec.celsiusForLevel(level))
        assertEquals(11, ConnectCodec.levelForCelsius(90))
        assertEquals(-1, ConnectCodec.levelForCelsius(91))
        assertEquals(11, ConnectCodec.levelAtMost(94))
        assertEquals(0, ConnectCodec.levelAtMost(20))
    }
}
