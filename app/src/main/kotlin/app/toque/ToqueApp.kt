package app.toque

import android.app.ActivityManager
import android.app.AlarmManager
import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Process
import app.toque.core.i18n.I18n
import app.toque.machine.MachineClient
import app.toque.recipes.RecipeRepo
import app.toque.ui.MainActivity
import app.toque.web.WebControl
import java.util.Locale

class ToqueApp : Application() {
    lateinit var prefs: Prefs
        private set
    lateinit var log: Logbook
        private set
    val machine: MachineClient by lazy { MachineClient(this) }
    val recipes: RecipeRepo by lazy { RecipeRepo(this, prefs) }
    /** Recettes commencées, à reprendre. */
    val sessions: Sessions by lazy { Sessions(prefs) }
    val led: LedRing by lazy { LedRing(this) }
    val sounds: app.toque.ui.Sounds by lazy { app.toque.ui.Sounds(this, prefs) }

    /** Plantages de l'interface à la suite (lus par le filet anti-enfermement `bae-home.sh`). */
    val crashes: CrashStreak by lazy { CrashStreak(java.io.File(filesDir, CrashStreak.FILE)) }

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        log = Logbook(this)
        LanguageFiles.install(this, log)
        I18n.select(I18n.resolve(prefs.language, Locale.getDefault().language).code)
        if (!isMainProcess()) return
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                // d'abord le compteur (lu par le filet bae-home.sh), puis le journal ; horloge monotone : la mise à
                // l'heure (1970 → aujourd'hui) ne fausse ni la fenêtre anti-boucle ni le compte
                val loop = crashes.record(android.os.SystemClock.elapsedRealtime())
                log.crash("interface", error)
                if (loop) throw error // évite une boucle de relances
                // Relance discrète de l'interface ; le processus machine, lui, continue.
                val intent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                val pi = PendingIntent.getActivity(this, 1, intent, PendingIntent.FLAG_ONE_SHOT)
                (getSystemService(Context.ALARM_SERVICE) as AlarmManager)
                    .set(AlarmManager.ELAPSED_REALTIME, android.os.SystemClock.elapsedRealtime() + 800, pi)
                Process.killProcess(Process.myPid())
                System.exit(10)
            } catch (_: Throwable) {
                previous?.uncaughtException(thread, error)
            }
        }
        // Plantages de nuit, écran éteint : sans écran, MainActivity ne remet jamais le compteur à zéro, et trois
        // plantages dispersés sur des heures rendraient l'accueil sous une Bae qui marche. Une vie de processus de
        // HEALTHY_AFTER_MS sans plantage le remet à zéro aussi ; une Bae qui plante en boucle ne vit jamais si longtemps.
        android.os.Handler(mainLooper).postDelayed({ crashes.healthy() }, CrashStreak.HEALTHY_AFTER_MS)
        log.write("interface", "démarrage")
        try { Tls.install(this) } catch (e: Throwable) { log.write("réseau", "certificats : $e") }
        TimeSync.start(this, prefs, log)
        // envoi d'APK d'avant un redémarrage : jamais repris, effacé sans condition (même si le serveur web est coupé)
        try { app.toque.update.RobotUpdateHost(this).clear() } catch (e: Throwable) { log.write("maj", "dossier d'envoi : $e") }
        // serveur de l'appli téléphone (Réglages › Appli téléphone) : une erreur ne doit jamais empêcher l'interface de démarrer
        try { WebControl.apply(this) } catch (e: Throwable) { log.error("web", "démarrage impossible : $e") }
        app.toque.recipes.VendorGuard.start(this)
        try { led.start() } catch (e: Throwable) { log.write("anneau", "$e") }
        // bae-root.sh à jour sur le robot (root dès le démarrage, ouverture après un « forcer l'arrêt ») : une mise à jour
        // depuis les réglages ne passe pas par l'assistant, c'est donc l'appli qui remplace le script s'il a changé.
        // Pareil pour adbd-veilleur.sh (ADB par le Wi-Fi bloqué par un client disparu), actif au redémarrage suivant
        Thread({
            try {
                Thread.sleep(20_000)
                if (prefs.mode == Prefs.Mode.HARDWARE) for (name in listOf("bae-root.sh", "adbd-veilleur.sh")) {
                    val tmp = java.io.File(cacheDir, name)
                    assets.open("robot/$name").use { i -> tmp.outputStream().use { i.copyTo(it) } }
                    tmp.setReadable(true, false)
                    val dst = "/data/adb/service.d/$name"
                    val r = app.toque.core.machine.RootShell.run("[ -d /data/adb ] && { cmp -s ${tmp.path} $dst || { mkdir -p /data/adb/service.d && cp ${tmp.path} $dst && chmod 755 $dst && echo maj; }; }")
                    if (r.out.contains("maj")) log.write("root", "$name mis à jour")
                }
                // Bae accueil sans filet entier (Magisk réinstallé, coupure pendant l'écriture) : réparé
                if (prefs.mode == Prefs.Mode.HARDWARE) app.toque.ui.HomeScreenSetting.repairGuard(this, prefs)?.let { log.write("accueil", it) }
            } catch (e: Throwable) {
                log.write("root", "scripts de démarrage : $e")
            }
        }, "bae-root").apply { isDaemon = true }.start()
        // photos des recettes Bae gardées sur le robot : 1 min après le démarrage, en priorité minimale, une seule
        // fois (rien à faire ensuite tant que le catalogue ne change pas) ; sans réseau, abandon après 5 échecs
        Thread({
            try {
                Thread.sleep(60_000)
                app.toque.recipes.OnlineSync(this, prefs, recipes, log).baePhotos()
            } catch (e: Throwable) {
                log.write("synchro", "photos Bae : $e")
            }
        }, "toque-photos").apply { priority = Thread.MIN_PRIORITY; isDaemon = true }.start()
    }

    private fun isMainProcess(): Boolean {
        val pid = Process.myPid()
        val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val name = am.runningAppProcesses?.firstOrNull { it.pid == pid }?.processName ?: return true
        return name == packageName
    }

    companion object {
        fun of(c: Context): ToqueApp = c.applicationContext as ToqueApp
    }
}
