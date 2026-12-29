package app.toque.core.machine

import app.toque.core.i18n.tr
import app.toque.core.protocol.BoardCodec
import app.toque.core.protocol.ConnectCodec
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Boucle de pilotage : un fil unique émet une trame toutes les 100 ms, reçoit les états,
 * rouvre la liaison si elle tombe. Toute interaction avec le contrôleur passe par [call].
 */
class MachineLoop(
    private val transportFactory: () -> Transport,
    private val clock: Clock = MonotonicClock,
    config: ControllerConfig = ControllerConfig(),
    private val periodMs: Long = 100,
    private val onSnapshot: (Snapshot) -> Unit = {},
    private val onEvent: (MachineEvent) -> Unit = {},
    private val log: (String) -> Unit = {},
    /** Liaison ouverte mais base muette depuis ce délai : on la referme pour la rouvrir (pont à moitié mort). */
    private val silentCloseMs: Long = 5_000,
    private val reopenDelayMs: Long = 2_000,
    /** Protocole de la base pilotée, transmis au contrôleur. Le Connect reste le défaut. */
    codec: BoardCodec = ConnectCodec,
) {
    private val exec: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "toque-machine").apply { priority = Thread.MAX_PRIORITY }
    }
    private val controller = MachineController(clock, config, codec)
    @Volatile private var transport: Transport? = null
    private var nextOpenAt = 0L
    private var openedAt = 0L
    /** Fermetures consécutives pour silence : la réouverture s'espace (chacune coûte des appels su et un force-stop). */
    private var silentCloses = 0
    private var openFailures = 0
    @Volatile private var running = false
    @Volatile var suspended = false
        private set

    init {
        controller.listener = { e -> onEvent(e) }
    }

    fun start() {
        if (running) return
        running = true
        exec.scheduleWithFixedDelay({ safeTick() }, 0, periodMs, TimeUnit.MILLISECONDS)
    }

    /**
     * Exécute [block] sur le fil machine et renvoie son résultat, ou lève [TimeoutException] au bout de 3 s.
     *
     * **Un appel expiré est annulé** (MAC-M5) : l'appelant a déjà rendu un refus, la commande ne doit pas
     * s'exécuter plus tard dans son dos — un démarrage refusé à l'écran qui part 4 s après, ou un port cédé
     * à l'appli d'origine que rien ne reprend. Une commande déjà commencée va au bout : c'est à l'appelant
     * d'en défaire l'effet s'il le faut (cf. [suspendPort]).
     */
    fun <T> call(block: (MachineController) -> T): T {
        val f = exec.submit(Callable { block(controller) })
        try {
            return f.get(3, TimeUnit.SECONDS)
        } catch (e: TimeoutException) {
            f.cancel(false)
            throw e
        }
    }

    fun post(block: (MachineController) -> Unit) {
        exec.execute { guarded("commande en échec") { block(controller) } }
    }

    /**
     * Toute exception sur le fil machine peut laisser le contrôleur à moitié modifié : alerte, programme
     * abandonné. (Sans ce garde, l'exécuteur l'avalerait sans rien dire, y compris à la réception des trames.)
     */
    private inline fun guarded(what: String, block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            if (!running) return
            log("$what : $t")
            try {
                controller.failSafe(t)
            } catch (_: Throwable) {
            }
        }
    }

    private fun safeTick() {
        try {
            tick()
        } catch (t: Throwable) {
            if (!running) return
            log("erreur de boucle : $t")
            // état peut-être à moitié modifié : alerte et programme abandonné, puis STOP
            try {
                controller.failSafe(t)
            } catch (_: Throwable) {
            }
            try {
                transport?.write(controller.stopFrame())
            } catch (_: Throwable) {
            }
            // l'écran doit voir l'alerte même si tick() échoue à chaque fois
            try {
                onSnapshot(controller.snapshot())
            } catch (_: Throwable) {
            }
        }
    }

    private fun tick() {
        val now = clock.nowMs()
        if (!running) return
        if (transport == null && !suspended && now >= nextOpenAt) openTransport(now)
        val open = transport
        if (open != null) {
            if (controller.lastSampleAtMs > openedAt) silentCloses = 0
            if (now - maxOf(openedAt, controller.lastSampleAtMs) > silentCloseMs) {
                closeTransport(open, tr("la base ne répond plus"))
                nextOpenAt = now + minOf(reopenDelayMs shl silentCloses.coerceAtMost(5), 60_000L)
                silentCloses++
            }
        }
        val frame = controller.tick()
        val t = transport
        if (t != null) {
            try {
                t.write(frame)
            } catch (e: IOException) {
                controller.onWriteFailed(e.message ?: tr("erreur d'écriture"))
                closeTransport(t, tr("écriture impossible"))
            }
        }
        onSnapshot(controller.snapshot())
    }

    private fun openTransport(now: Long) {
        val t = try {
            transportFactory()
        } catch (e: Throwable) {
            nextOpenAt = now + retryDelayMs(++openFailures)
            log("transport indisponible : $e")
            return
        }
        try {
            t.open()
        } catch (e: Throwable) {
            nextOpenAt = now + retryDelayMs(++openFailures)
            controller.transportName = t.name
            log("ouverture impossible (${t.name}) : ${e.message}")
            lastOpenError = e.message ?: e.toString()
            if (e is UnsupportedBoardException) controller.onUnsupportedBoard(lastOpenError)
            return
        }
        lastOpenError = ""
        openFailures = 0
        openedAt = clock.nowMs()
        transport = t
        controller.onTransportUp(t.name)
        log("liaison ouverte : ${t.name}")
        val reader = Thread({ readLoop(t) }, "toque-rx")
        reader.isDaemon = true
        reader.priority = Thread.MAX_PRIORITY
        reader.start()
    }

    @Volatile var lastOpenError: String = ""
        private set

    private fun readLoop(t: Transport) {
        val buffer = ByteArray(256)
        var reason = tr("fin de flux")
        try {
            while (true) {
                val n = t.read(buffer)
                if (n < 0) break
                if (n == 0) continue
                val copy = buffer.copyOf(n)
                exec.execute {
                    guarded("réception en échec") { if (transport === t) controller.onBytes(copy, n) }
                }
            }
        } catch (e: IOException) {
            reason = e.message ?: tr("erreur de lecture")
        } catch (e: Throwable) {
            reason = e.toString()
        }
        if (running) exec.execute { if (transport === t) closeTransport(t, reason) }
    }

    private fun closeTransport(t: Transport, reason: String) {
        if (transport !== t) return
        transport = null
        try {
            t.close()
        } catch (_: Throwable) {
        }
        controller.onTransportDown(reason)
        nextOpenAt = clock.nowMs() + reopenDelayMs
        log("liaison fermée : $reason")
    }

    /**
     * Libère le port série (pour laisser l'appli d'origine se synchroniser). Refusé si un
     * programme est en cours. Renvoie vrai si le port est libéré.
     */
    fun suspendPort(): Boolean = suspendPortVerdict().ok

    /** [suspendPort] avec le motif d'un refus (cf. `MachineController.handoverVerdict`). */
    fun suspendPortVerdict(): Verdict = try {
        suspendNow()
    } catch (_: TimeoutException) {
        // Refus rendu faute de réponse : si la libération a tout de même commencé, elle est défaite à la
        // suite, dans l'ordre du fil machine (MAC-M5). Sans cela Toque restait hors ligne pour toujours.
        resumePort()
        Verdict.refuse("timeout", tr("La base moteur ne répond pas : réessaie dans un instant"))
    }

    private fun suspendNow(): Verdict = call { c ->
        val v = c.handoverVerdict()
        if (!v.ok) return@call v
        suspended = true
        val t = transport
        if (t != null) {
            repeat(3) {
                try {
                    t.write(c.stopFrame())
                    Thread.sleep(60)
                } catch (_: Throwable) {
                }
            }
            transport = null
            try {
                t.close()
            } catch (_: Throwable) {
            }
            c.onTransportDown(tr("port libéré"))
        }
        Verdict.OK
    }

    fun resumePort() {
        post {
            suspended = false
            nextOpenAt = 0
            openFailures = 0
        }
    }

    /** Arrête proprement : envoie plusieurs STOP puis ferme la liaison. */
    fun shutdown() {
        if (!running) return
        running = false
        try {
            exec.submit {
                val t = transport
                if (t != null) {
                    repeat(3) {
                        try {
                            t.write(controller.stopFrame())
                            Thread.sleep(60)
                        } catch (_: Throwable) {
                        }
                    }
                    transport = null
                    try {
                        t.close()
                    } catch (_: Throwable) {
                    }
                }
            }.get(2, TimeUnit.SECONDS)
        } catch (_: Throwable) {
        } finally {
            exec.shutdownNow()
        }
    }

    /** Dernier recours (plantage du processus) : écrit un STOP depuis n'importe quel fil. */
    fun emergencyStop() {
        val t = transport ?: return
        try {
            t.write(controller.stopFrame())
        } catch (_: Throwable) {
        }
    }

    companion object {
        /**
         * Délai avant de retenter d'ouvrir la liaison : 3 s, puis de plus en plus espacé jusqu'à
         * 1 min (évite, par exemple, une demande root toutes les 3 s quand Magisk refuse).
         */
        fun retryDelayMs(failures: Int): Long = minOf(3_000L shl (failures - 1).coerceIn(0, 5), 60_000L)
    }
}
