package app.toque.core

import app.toque.core.machine.BoardModel
import app.toque.core.machine.MachineLoop
import app.toque.core.machine.MonotonicClock
import app.toque.core.machine.RootSerialTransport
import app.toque.core.machine.SimBoard
import app.toque.core.machine.SimTransport
import app.toque.core.machine.UnknownBoardTransport
import app.toque.core.protocol.BoardCodec
import app.toque.core.protocol.ConnectCodec
import app.toque.core.protocol.SmartCodec
import app.toque.core.protocol.Mcc
import app.toque.core.protocol.Operation
import app.toque.core.protocol.Smart
import app.toque.core.machine.FaultCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

class MachineLoopTest {

    private fun loopOn(board: SimBoard, opens: AtomicInteger) = MachineLoop(
        transportFactory = { opens.incrementAndGet(); SimTransport(board) },
        periodMs = 50,
        silentCloseMs = 500,
        reopenDelayMs = 200,
    )

    /** MAC-M3 : une base muette alors que la liaison reste ouverte est refermée puis rouverte. */
    @Test fun silentBoardIsClosedAndReopened() {
        val board = SimBoard(MonotonicClock)
        board.silent = true
        val opens = AtomicInteger()
        val loop = loopOn(board, opens)
        loop.start()
        Thread.sleep(2_000)
        val seen = opens.get()
        loop.shutdown()
        assertTrue("ouvertures : $seen", seen >= 2)
    }

    /** MAC-M3 : une base qui répond n'est jamais refermée. */
    @Test fun healthyBoardStaysOpen() {
        val board = SimBoard(MonotonicClock)
        val opens = AtomicInteger()
        val loop = loopOn(board, opens)
        loop.start()
        Thread.sleep(1_500)
        val seen = opens.get()
        loop.shutdown()
        assertEquals(1, seen)
    }

    /** L'arrêt ne doit jamais rouvrir la liaison (sur le robot : nouveau pont su, appli Lidl arrêtée). */
    @Test fun shutdownNeverReopensTheLink() {
        val board = SimBoard(MonotonicClock)
        val opens = AtomicInteger()
        val loop = loopOn(board, opens)
        loop.start()
        Thread.sleep(500)
        assertEquals(1, opens.get())
        loop.shutdown()
        Thread.sleep(300)
        assertEquals(1, opens.get())
    }

    /** Base toujours muette : les réouvertures s'espacent (chaque ouverture réelle coûte des appels su et un force-stop). */
    @Test fun silentReconnectBacksOff() {
        val board = SimBoard(MonotonicClock)
        board.silent = true
        val times = Collections.synchronizedList(ArrayList<Long>())
        val loop = MachineLoop(
            transportFactory = { times += System.nanoTime() / 1_000_000; SimTransport(board) },
            periodMs = 20,
            silentCloseMs = 300,
            reopenDelayMs = 100,
        )
        loop.start()
        Thread.sleep(3_500)
        loop.shutdown()
        val t = synchronized(times) { times.toList() }
        assertTrue("ouvertures : ${t.size}", t.size >= 4)
        val gaps = t.zipWithNext { a, b -> b - a }
        assertTrue("écarts : $gaps", gaps.last() >= gaps.first() * 3 / 2)
    }

    /** MAC-H2 : une exception dans une commande (ou à la réception) laisse un état douteux : alerte et abandon. */
    @Test fun exceptionInACommandRaisesAnInternalFault() {
        val board = SimBoard(MonotonicClock)
        val loop = loopOn(board, AtomicInteger())
        loop.start()
        try {
            Thread.sleep(300)
            loop.post { throw IllegalStateException("panne simulée") }
            Thread.sleep(200)
            assertEquals(FaultCode.INTERNAL_ERROR.name, loop.call { it.snapshot().faultCode })
        } finally {
            loop.shutdown()
        }
    }

    /** Robot non reconnu : rien n'est ouvert, et l'alerte est visible et ne s'acquitte pas. */
    @Test fun unknownBoardRaisesAReadableFaultAndStaysClosed() {
        val loop = MachineLoop(transportFactory = { UnknownBoardTransport("zuma") }, periodMs = 20, reopenDelayMs = 50)
        loop.start()
        try {
            Thread.sleep(400)
            val s = loop.call { it.snapshot() }
            assertEquals(FaultCode.UNKNOWN_BOARD.name, s.faultCode)
            assertTrue(s.faultMessage, s.faultMessage.contains("zuma"))
            assertTrue(!s.transportUp)
            assertEquals(0L, s.rxFrames)
            assertTrue(!loop.call { it.acknowledgeFault() }.ok)
        } finally {
            loop.shutdown()
        }
    }

    /**
     * MAC-H1, exécuté pour de vrai par un shell : flux fermé => 3 trames STOP après les octets envoyés.
     * Faux busybox : stty sans effet, `cat $D` (lecteur) remplacé par une attente ; $D = un fichier ordinaire.
     */
    @Test fun serialBridgeReallyWritesStopFramesWhenTheAppGoesAway() {
        val stop = Mcc.encodeTx(Operation.STOP, 0, 0)
        val payload = Mcc.encodeTx(Operation.STANDARD, 3, 0)
        assertBridgeAppendsStop(ConnectCodec, BoardModel.CONNECT.baud, payload, stop)
    }

    /**
     * Même essai pour le Smart : la trame STOP écrite est la sienne (38 octets, commande 2 sans réglage),
     * et ses octets nuls comme son 0x25 (« % » pour printf) passent intacts.
     */
    @Test fun serialBridgeWritesTheSmartStopFrameOnASmart() {
        // Un codec neuf donne à sa première trame d'arrêt la séquence 1.
        val stop = Smart.buildTx(1)
        val payload = SmartCodec().encodeTx(Operation.STANDARD, 3, 0)
        assertBridgeAppendsStop(SmartCodec(), BoardModel.SMART.baud, payload, stop)
    }

    /** Comment l'application s'en va, pour l'essai du pont. */
    private enum class End { EOF, SIGNAL_DURING_STOPS, CLOSE }

    /**
     * Des signaux reçus entre deux STOP espacés ne doivent pas écourter la série : sans la garde de S,
     * `trap 'exit 1'` ne laisserait passer que la première trame.
     */
    @Test fun signalsDuringTheSmartStopsDoNotCutThemShort() {
        val payload = SmartCodec().encodeTx(Operation.STANDARD, 3, 0)
        assertBridgeAppendsStop(SmartCodec(), BoardModel.SMART.baud, payload, Smart.buildTx(1), End.SIGNAL_DURING_STOPS)
    }

    /** La fermeture par l'application laisse au pont le temps d'écrire ses trois STOP avant de le détruire. */
    @Test fun closingTheBridgeWaitsForTheSpacedStops() {
        val payload = SmartCodec().encodeTx(Operation.STANDARD, 3, 0)
        assertBridgeAppendsStop(SmartCodec(), BoardModel.SMART.baud, payload, Smart.buildTx(1), End.CLOSE)
    }

    /** Connect : le script du pont est inchangé à l'octet près, sans pause ni garde. */
    @Test fun connectBridgeScriptIsUnchanged() {
        val stop = Mcc.encodeTx(Operation.STOP, 0, 0).joinToString("") { "\\%03o".format(it.toInt() and 0xFF) }
        assertEquals(
            "D=/dev/ttyMT0; B=/bb; " +
                "S() { for i in 1 2 3; do \$B printf '$stop' >> \$D; done; }; " +
                "\$B stty -F \$D 4800 raw -echo cs8 -cstopb -parenb -crtscts clocal cread || exit 3; " +
                "\$B cat \$D & R=\$!; trap 'S; kill \$R 2>/dev/null' EXIT; trap 'exit 1' INT TERM HUP; " +
                "\$B cat > \$D",
            RootSerialTransport.bridgeScript("/dev/ttyMT0", "/bb", 4800, ConnectCodec),
        )
    }

    private fun assertBridgeAppendsStop(
        codec: BoardCodec, baud: Int, payload: ByteArray, stop: ByteArray, end: End = End.EOF,
    ) {
        val sh = try { ProcessBuilder("sh", "-c", "exit 0").start().waitFor() == 0 } catch (_: Exception) { false }
        assumeTrue("pas de sh", sh)
        val dir = java.nio.file.Files.createTempDirectory("pont").toFile()
        val bb = File(dir, "bb")
        val port = File(dir, "port")
        val pauses = File(dir, "pauses")
        val path = { f: File -> f.absolutePath.replace('\\', '/') }
        // usleep note sa durée et la taille du port à cet instant : on voit ce qui était écrit à chaque pause.
        val signal = if (end == End.SIGNAL_DURING_STOPS) "kill -TERM \$PPID; kill -HUP \$PPID; kill -INT \$PPID; " else ""
        bb.writeText(
            "#!/bin/sh\ncmd=\$1; shift\ncase \$cmd in\n  stty) exit 0 ;;\n" +
                "  cat) if [ \$# -gt 0 ]; then exec sleep 3; else exec cat; fi ;;\n" +
                "  printf) exec printf \"\$@\" ;;\n" +
                "  usleep) echo \$1 \$(wc -c < '${path(port)}') >> '${path(pauses)}'; ${signal}exec sleep 0.2 ;;\n" +
                "esac\n",
        )
        bb.setExecutable(true)
        val script = RootSerialTransport.bridgeScript(port.absolutePath.replace('\\', '/'), bb.absolutePath.replace('\\', '/'), baud, codec)
        val p = ProcessBuilder("sh", "-c", script).start()
        p.outputStream.write(payload)
        p.outputStream.flush()
        val err: String
        if (end == End.CLOSE) {
            Thread.sleep(500) // le pont est en place : « cat > $D » lit le tube
            RootSerialTransport.closeBridge(p, RootSerialTransport.closeGraceMs(codec))
            err = ""
        } else {
            p.outputStream.close()
            err = p.errorStream.bufferedReader().readText()
            p.waitFor()
        }
        val out = port.readBytes()
        val noted = if (pauses.exists()) pauses.readLines().map { it.trim() } else emptyList()
        dir.deleteRecursively()
        val expected = payload + stop + stop + stop
        assertEquals("stderr : $err", Mcc.hex(expected), Mcc.hex(out))
        // Smart : une pause de 200 ms après chaque trame, la suivante n'étant écrite qu'ensuite. Connect : aucune.
        val expectedPauses =
            if (codec.stopGapMs == 0L) emptyList()
            else (1..3).map { "200000 ${payload.size + it * stop.size}" }
        assertEquals(expectedPauses, noted)
    }

    /** MAC-H1 : le pont série écrit lui-même des trames STOP quand l'appli disparaît (EOF ou signal). */
    @Test fun serialBridgeSendsStopFramesOnExit() {
        val script = RootSerialTransport.bridgeScript("/dev/ttyMT0", "/data/adb/magisk/busybox", 4800, ConnectCodec)
        val writer = script.indexOf("cat > \$D")
        assertTrue(script, writer > 0)
        assertTrue("STOP dans le trap : $script", Regex("""trap '[^']*\bS\b[^']*' EXIT""").containsMatchIn(script))
        val escaped = Regex("""printf '((?:\\[0-7]{3})+)'""").find(script)?.groupValues?.get(1)
        assertTrue("trame STOP introuvable : $script", escaped != null)
        val bytes = Regex("""\\([0-7]{3})""").findAll(escaped!!).map { it.groupValues[1].toInt(8).toByte() }.toList().toByteArray()
        Mcc.validate(bytes, Mcc.TX_SIZE)
        assertEquals(Operation.STOP.wire, bytes[3].toInt())
        assertEquals(0, bytes[5].toInt())
        assertEquals(0, bytes[6].toInt())
    }

    /**
     * MAC-M5 : un appel qui expire n'est plus exécuté plus tard. `suspendPort()` refusé faute de réponse
     * en 3 s cédait quand même le port ensuite, et rien ne le reprenait : Toque hors ligne pour toujours.
     */
    @Test fun aSuspendThatTimesOutNeverReleasesThePortLater() {
        val board = SimBoard(MonotonicClock)
        val loop = loopOn(board, AtomicInteger())
        loop.start()
        try {
            Thread.sleep(300)
            loop.post { Thread.sleep(3_500) }          // fil machine occupé au-delà du délai d'appel
            Thread.sleep(50)
            assertFalse("refusé faute de réponse", loop.suspendPort())
            Thread.sleep(1_500)
            assertFalse("et le port n'est pas cédé après coup", loop.suspended)
        } finally {
            loop.shutdown()
        }
    }

    /** Et un appel expiré, quel qu'il soit, ne s'exécute pas en retard (un démarrage refusé à l'écran, par ex.). */
    @Test fun aCallThatTimesOutIsCancelled() {
        val board = SimBoard(MonotonicClock)
        val loop = loopOn(board, AtomicInteger())
        loop.start()
        val ran = AtomicInteger()
        try {
            Thread.sleep(300)
            loop.post { Thread.sleep(3_500) }
            Thread.sleep(50)
            val timedOut = try { loop.call { ran.incrementAndGet() }; false } catch (_: java.util.concurrent.TimeoutException) { true }
            assertTrue(timedOut)
            Thread.sleep(1_500)
            assertEquals("l'appel expiré n'a pas été exécuté après coup", 0, ran.get())
        } finally {
            loop.shutdown()
        }
    }
}
