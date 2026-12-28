package app.toque.update

import android.os.Build
import android.os.SystemClock
import app.toque.ToqueApp
import app.toque.core.machine.RootShell
import app.toque.core.update.DexFilter
import app.toque.core.update.RootInstall

/**
 * Au démarrage : vérifie que l'appli est bien compilée en natif, et la recompile sinon.
 *
 * Le pourquoi est dans [DexFilter] — sous le filtre `quicken` d'Android 8.1, n'importe quelle constante
 * de texte peut se lire `null` sur ce robot. `tools\install-robot.ps1` et le script root de la mise à
 * jour forcent `speed`, mais seulement sur nos deux chemins ; ce contrôle couvre les autres.
 *
 * Ce que ce code ne fait jamais :
 * - **bloquer l'interface** : tout se passe sur un fil de priorité minimale, après [DELAY_MS], et toute
 *   erreur est journalisée puis abandonnée. Un robot qui ne sait pas se recompiler cuisine quand même ;
 * - **tourner sur le Connect** : [DexFilter.SDK_MIN] est la version d'Android à partir de laquelle `pm` a un
 *   filtre par opération et `cmd package compile` existe. En deçà (le Connect, Android 6) rien n'est lu ni
 *   exécuté — pas même un appel à `su` — et tout y est déjà compilé en natif à l'installation ;
 * - **réessayer en boucle** : un essai par démarrage du robot (`Prefs.dexCheckBootMs`), même raté.
 *
 * Recompiler pendant que l'appli tourne est sans danger : `pm` écrit un nouvel odex et le renomme, ce qui
 * ne touche pas la projection déjà ouverte du processus. C'est aussi ce que fait `bg-dexopt` d'Android ;
 * observé sur le robot, l'appli ne bronche ni pendant un `cmd package compile` ni pendant un
 * `bg-dexopt-job`. La nouvelle compilation vaut pour le démarrage suivant.
 */
object DexCheck {
    /** Laisse l'interface et la liaison moteur s'établir avant d'occuper le processeur. */
    const val DELAY_MS = 30_000L

    fun start(app: ToqueApp) {
        if (Build.VERSION.SDK_INT < DexFilter.SDK_MIN) return
        Thread({ runCheck(app) }, "toque-dexopt")
            .apply { priority = Thread.MIN_PRIORITY; isDaemon = true }
            .start()
    }

    private fun runCheck(app: ToqueApp) {
        val log = app.log
        try {
            Thread.sleep(DELAY_MS)
            val boot = System.currentTimeMillis() - SystemClock.elapsedRealtime()
            if (DexFilter.sameBoot(app.prefs.dexCheckBootMs, boot)) return
            val dump = RootShell.run(DexFilter.read(app.packageName), 20_000).out
            val filters = DexFilter.filters(dump)
            if (filters.isEmpty()) {
                log.write("dexopt", "filtre de compilation illisible (root ?) : rien de changé")
                return
            }
            if (!DexFilter.needsCompile(dump)) {
                log.write("dexopt", "compilation native déjà en place (${filters.joinToString(", ")})")
                return
            }
            // Marqué avant l'essai, pas après : marqué après, un essai qui n'en finit pas serait repris à
            // chaque démarrage de l'interface, ce qui est précisément la boucle à éviter.
            app.prefs.dexCheckBootMs = boot
            val t0 = SystemClock.elapsedRealtime()
            val r = RootShell.run(RootInstall.compile(app.packageName), 300_000)
            val seconds = (SystemClock.elapsedRealtime() - t0) / 1000
            val after = DexFilter.filters(RootShell.run(DexFilter.read(app.packageName), 20_000).out)
            log.write(
                "dexopt",
                "filtre ${filters.joinToString(", ")} : recompilation en natif, ${seconds} s, " +
                    if (after.isNotEmpty() && after.all { it == DexFilter.SPEED }) "faite (vaut au prochain démarrage)"
                    else "sans effet (${r.code}) : ${after.joinToString(", ").ifEmpty { r.err.trim() }}",
            )
        } catch (e: Throwable) {
            try { log.write("dexopt", "contrôle abandonné : $e") } catch (_: Throwable) {}
        }
    }
}
