package app.toque.core.machine

import app.toque.core.i18n.tr
import app.toque.core.protocol.BoardCodec
import app.toque.core.protocol.Direction
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

/** Exécution de commandes via `su` (Magisk). */
object RootShell {
    class Result(val code: Int, val out: String, val err: String) {
        val ok: Boolean get() = code == 0
    }

    private fun drain(input: InputStream): Thread {
        val buffer = ByteArrayOutputStream()
        val t = Thread {
            try {
                val b = ByteArray(4096)
                while (true) {
                    val n = input.read(b)
                    if (n < 0) break
                    synchronized(buffer) { buffer.write(b, 0, n) }
                }
            } catch (_: IOException) {
            }
        }
        t.isDaemon = true
        t.start()
        drained[t] = buffer
        return t
    }

    /** Partagée par tous les fils qui lancent une commande root (MAC-M8) : une `WeakHashMap` nue ne l'est pas. */
    private val drained: MutableMap<Thread, ByteArrayOutputStream> =
        java.util.Collections.synchronizedMap(java.util.WeakHashMap<Thread, ByteArrayOutputStream>())

    fun run(command: String, timeoutMs: Long = 10_000): Result {
        val p = try {
            ProcessBuilder("su", "-c", command).start()
        } catch (e: IOException) {
            return Result(-1, "", "su introuvable : ${e.message}")
        }
        try {
            p.outputStream.close()
        } catch (_: IOException) {
        }
        val to = drain(p.inputStream)
        val te = drain(p.errorStream)
        var code = -1
        val waiter = Thread {
            try {
                code = p.waitFor()
            } catch (_: InterruptedException) {
            }
        }
        waiter.start()
        waiter.join(timeoutMs)
        if (waiter.isAlive) {
            p.destroy()
            waiter.interrupt()
            return Result(-2, text(to), "délai dépassé")
        }
        to.join(500)
        te.join(500)
        return Result(code, text(to), text(te))
    }

    private fun text(t: Thread): String {
        val b = drained[t] ?: return ""
        synchronized(b) { return b.toString("UTF-8") }
    }

    fun available(): Boolean = run("id -u", 8_000).out.trim() == "0"
}

/**
 * Liaison série réelle avec la base moteur (port et débit selon [BoardModel]), via un petit pont
 * shell exécuté en root. Exige un accès exclusif : l'appli d'origine doit être arrêtée.
 *
 * [codec] doit être celui de la boucle de pilotage : sa trame STOP est celle que le pont écrit
 * si l'application disparaît.
 */
class RootSerialTransport(
    model: BoardModel,
    private val codec: BoardCodec,
    private val vendorPackage: String? = model.stockPackage,
) : Transport {
    private val device = model.device
    private val baud = model.baud
    override val name: String get() = tr("Base moteur (%s)", device)

    @Volatile private var process: Process? = null

    override fun open() {
        val probe = RootShell.run(
            "id -u; for b in /data/adb/magisk/busybox /sbin/.magisk/busybox/busybox /data/app/com.topjohnwu.magisk*/lib/arm*/libbusybox.so " +
                "/system/xbin/busybox /system/bin/busybox; " +
                "do if [ -x \$b ]; then echo BB=\$b; break; fi; done; [ -e $device ] && echo DEV=ok",
            10_000,
        )
        val lines = probe.out.lines().map { it.trim() }
        if (lines.firstOrNull() != "0") throw IOException(tr("Accès root refusé (Magisk installé et autorisé ?)"))
        val bb = lines.firstOrNull { it.startsWith("BB=") }?.substring(3)
            ?: throw IOException(tr("busybox introuvable (fourni par Magisk)"))
        if (lines.none { it == "DEV=ok" }) throw IOException(tr("%s absent", device))

        if (vendorPackage != null) RootShell.run("am force-stop $vendorPackage", 8_000)

        val holders = RootShell.run(
            "B=$bb; for p in /proc/[0-9]*; do for f in \$p/fd/*; do " +
                "if [ \"\$(\$B readlink \$f 2>/dev/null)\" = \"$device\" ]; then " +
                "echo \"\${p#/proc/} \$(\$B tr '\\000' ' ' < \$p/cmdline)\"; break; fi; done; done",
            20_000,
        )
        val foreign = ArrayList<String>()
        for (line in holders.out.lines()) {
            val l = line.trim()
            if (l.isEmpty()) continue
            val pid = l.substringBefore(' ')
            val cmd = l.substringAfter(' ', "")
            if (cmd.contains("cat") && cmd.contains(device) || cmd.trim() == "cat" || cmd.contains("busybox cat")) {
                RootShell.run("kill $pid", 5_000) // ancien pont de cette appli
            } else {
                foreign += "$pid $cmd".trim()
            }
        }
        if (foreign.isNotEmpty())
            throw IOException(tr("Le port série est déjà utilisé par : %s", foreign.joinToString()))

        val script = bridgeScript(device, bb, baud, codec)
        val p = ProcessBuilder("su", "-c", script).start()
        process = p
        try {
            Thread.sleep(400)
        } catch (_: InterruptedException) {
        }
        val exited = try {
            p.exitValue()
        } catch (_: IllegalThreadStateException) {
            null
        }
        if (exited != null) {
            val err = try {
                p.errorStream.bufferedReader().readText().trim()
            } catch (_: IOException) {
                ""
            }
            process = null
            throw IOException(tr("Pont série arrêté (code %d) %s", exited, err))
        }
    }

    /**
     * Les trames s'écrivent **entières, une à la fois** (MAC-B6) : `MachineLoop.emergencyStop` écrit depuis
     * un autre fil que la boucle, et deux trames entrelacées dans le tube n'en feraient aucune — le STOP de
     * dernier recours compris.
     */
    private val writeLock = Any()

    override fun write(frame: ByteArray) {
        synchronized(writeLock) {
            val p = process ?: throw IOException(tr("port fermé"))
            p.outputStream.write(frame)
            p.outputStream.flush()
        }
    }

    override fun read(buffer: ByteArray): Int {
        val p = process ?: return -1
        return p.inputStream.read(buffer)
    }

    override fun close() {
        val p = process ?: return
        process = null
        closeBridge(p, closeGraceMs(codec))
    }

    companion object {
        /**
         * Temps laissé au pont pour écrire ses STOP avant d'être détruit. `destroy()` ne s'intercepte
         * pas : des trames espacées seraient coupées en route. C'est un plafond, on repart dès que le
         * pont s'est terminé.
         */
        internal fun closeGraceMs(codec: BoardCodec): Long =
            if (codec.stopGapMs == 0L) 150L else 900L + 3 * codec.stopGapMs

        /** Ferme le tube du pont (ce qui déclenche ses STOP), attend sa fin, puis le détruit. */
        internal fun closeBridge(p: Process, graceMs: Long) {
            try {
                p.outputStream.close()
            } catch (_: IOException) {
            }
            val end = System.nanoTime() + graceMs * 1_000_000
            try {
                while (System.nanoTime() < end) {
                    try {
                        p.exitValue()
                        break
                    } catch (_: IllegalThreadStateException) {
                        Thread.sleep(10)
                    }
                }
            } catch (_: InterruptedException) {
            }
            p.destroy()
        }

        /**
         * Pont shell : `cat` lit le port en tâche de fond, `cat > $D` y écrit ce que l'appli envoie.
         * Quand l'appli disparaît sans prévenir (processus tué, plantage natif), son tube se ferme :
         * le pont écrit alors lui-même trois trames STOP (fonction S, appelée par le trap EXIT, donc aussi
         * après un signal), car rien ne dit que la base s'arrête d'elle-même quand elle ne reçoit plus rien.
         * La trame STOP est celle de [codec] : celle d'un autre modèle n'arrêterait rien.
         * Si [BoardCodec.stopGapMs] n'est pas nul (Smart), chaque trame est suivie de cette pause, pour
         * qu'une trame coupée en pleine émission n'avale pas les STOP, et S ignore alors les signaux
         * pour ne pas être interrompue à la première trame. Le script du Connect n'a ni l'un ni l'autre.
         * `>>` : identique à `>` sur le port série, et vérifiable avec un fichier ordinaire (MachineLoopTest).
         */
        fun bridgeScript(device: String, busybox: String, baud: Int, codec: BoardCodec): String {
            val stop = codec.stopFrame(Direction.CLOCKWISE).joinToString("") { "\\%03o".format(it.toInt() and 0xFF) }
            val gap = codec.stopGapMs
            val guard = if (gap > 0) "trap '' INT TERM HUP; " else ""
            val pause = if (gap > 0) " \$B usleep ${gap * 1000};" else ""
            return "D=$device; B=$busybox; " +
                "S() { ${guard}for i in 1 2 3; do \$B printf '$stop' >> \$D;$pause done; }; " +
                "\$B stty -F \$D $baud raw -echo cs8 -cstopb -parenb -crtscts clocal cread || exit 3; " +
                "\$B cat \$D & R=\$!; trap 'S; kill \$R 2>/dev/null' EXIT; trap 'exit 1' INT TERM HUP; " +
                "\$B cat > \$D"
        }
    }
}
