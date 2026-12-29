package app.toque.ui

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import app.toque.Prefs
import app.toque.core.i18n.tr

/**
 * Ce qu'il faut faire d'un minuteur retrouvé au démarrage de l'interface (fonction pure, testée).
 * Les instants sont sur l'horloge `elapsedRealtime`, remise à zéro au démarrage du robot.
 */
object TimerRestore {
    enum class Action { NONE, FIRE, ARM }

    /** Identifiant de ce démarrage du robot (change à chaque démarrage), vide s'il est illisible. */
    fun bootId(): String = try {
        java.io.File("/proc/sys/kernel/random/boot_id").readText().trim()
    } catch (_: Throwable) {
        ""
    }

    /**
     * [savedBoot] / [currentBoot] : identifiant du démarrage au lancement du minuteur et maintenant
     * ([bootId]). Différents ⇒ minuteur d'un autre démarrage, oublié, même si les instants paraissent
     * cohérents (lancé tôt après un démarrage, Bae rouverte plus tard après le suivant). Vide (illisible,
     * ou réglage d'une version qui ne le gardait pas) : la règle des instants seule.
     */
    fun decide(startAt: Long, endAt: Long, now: Long, savedBoot: String = "", currentBoot: String = ""): Action = when {
        endAt <= 0L || startAt < 0L || endAt <= startAt -> Action.NONE
        savedBoot.isNotEmpty() && currentBoot.isNotEmpty() && savedBoot != currentBoot -> Action.NONE
        // lancé « dans le futur » : c'était avant un redémarrage du robot, l'échéance ne veut plus rien dire
        startAt > now -> Action.NONE
        endAt <= now -> Action.FIRE
        else -> Action.ARM
    }
}

/**
 * Minuteur de cuisine du robot (indépendant de la cuisson) : continue quand on change d'écran.
 *
 * UI-N1 : l'échéance est sur `elapsedRealtime` (qui avance en veille) et une alarme
 * `ELAPSED_REALTIME_WAKEUP` réveille la tablette à l'heure, écran éteint compris (le `Handler`, lui,
 * suit `uptimeMillis`, arrêté pendant le sommeil profond). L'échéance est gardée dans les réglages :
 * une interface relancée (plantage, mise à jour) retrouve le minuteur, ou sonne s'il est passé.
 */
object KitchenTimer {
    private val main = Handler(Looper.getMainLooper())
    private var endAt = 0L
    private var minutes = 0
    private var restored = false
    /** Fin arrivée sans interface pour la montrer : la prochaine activité l'affiche. */
    var pendingMessage: String? = null
    var onEnd: ((String) -> Unit)? = null
    private var appContext: Context? = null
    private val fire = Runnable { appContext?.let { fired(it) } }

    val running: Boolean get() = endAt > 0L

    fun remainingMs(): Long = if (endAt == 0L) 0L else (endAt - SystemClock.elapsedRealtime()).coerceAtLeast(0L)

    /** À l'ouverture de l'interface : reprend un minuteur d'avant une relance. */
    fun restore(context: Context) {
        appContext = context.applicationContext
        if (restored) return
        restored = true
        val prefs = Prefs(context)
        val now = SystemClock.elapsedRealtime()
        when (TimerRestore.decide(prefs.timerStartAt, prefs.timerEndAt, now, prefs.timerBootId, TimerRestore.bootId())) {
            TimerRestore.Action.NONE -> if (prefs.timerEndAt != 0L) clear(prefs)
            TimerRestore.Action.FIRE -> { endAt = prefs.timerEndAt; minutes = prefs.timerMinutes; fired(context) }
            TimerRestore.Action.ARM -> {
                endAt = prefs.timerEndAt
                minutes = prefs.timerMinutes
                main.postDelayed(fire, endAt - now)
                alarm(context, endAt)
            }
        }
    }

    fun start(context: Context, min: Int) {
        cancel(context)
        appContext = context.applicationContext
        minutes = min
        val now = SystemClock.elapsedRealtime()
        endAt = now + min * 60_000L
        Prefs(context).apply { timerBootId = TimerRestore.bootId(); timerStartAt = now; timerEndAt = endAt; timerMinutes = min }
        main.postDelayed(fire, min * 60_000L)
        alarm(context, endAt)
    }

    fun cancel(context: Context) {
        main.removeCallbacks(fire)
        endAt = 0L
        (context.getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(pending(context))
        clear(Prefs(context))
    }

    /** Fin du minuteur, par le `Handler` ou par l'alarme : la première arrivée sonne, l'autre ne fait rien. */
    fun fired(context: Context) {
        if (endAt == 0L) {
            // alarme reçue par un processus neuf (interface tuée) : l'état est dans les réglages
            val p = Prefs(context)
            if (TimerRestore.decide(p.timerStartAt, p.timerEndAt, SystemClock.elapsedRealtime(), p.timerBootId, TimerRestore.bootId()) != TimerRestore.Action.FIRE) return
            minutes = p.timerMinutes
        }
        main.removeCallbacks(fire)
        endAt = 0L
        (context.getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(pending(context))
        clear(Prefs(context))
        wakeScreen(context)
        val msg = tr("Minuteur %s terminé", Parts.minutes(minutes))
        val show = onEnd
        if (show != null) show(msg)
        else {
            pendingMessage = msg
            try {
                context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: Throwable) {
            }
        }
    }

    private fun clear(p: Prefs) {
        p.timerStartAt = 0L
        p.timerEndAt = 0L
    }

    private fun pending(context: Context): PendingIntent =
        PendingIntent.getBroadcast(context, 7, Intent(context, TimerAlarm::class.java), PendingIntent.FLAG_UPDATE_CURRENT)

    private fun alarm(context: Context, at: Long) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pending(context))
    }

    /** Écran éteint (veille, ou /api/sleep) : on le rallume quelques secondes pour que la fin se voie. */
    @Suppress("DEPRECATION")
    private fun wakeScreen(context: Context) {
        try {
            val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            if (pm.isInteractive) return
            pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "bae:minuteur").acquire(15_000L)
        } catch (_: Throwable) {
        }
    }
}

/** L'alarme du minuteur de cuisine (non exportée). */
class TimerAlarm : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        KitchenTimer.fired(c.applicationContext)
    }
}
