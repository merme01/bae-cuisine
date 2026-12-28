package app.toque

import android.content.Context
import android.content.pm.PackageManager
import app.toque.core.machine.RootShell

/**
 * Certificat de Bae enregistré pour `bae-root.sh` (APP-N5).
 *
 * `bae-root.sh` donne le root à l'UID de `/data/data/app.toque` à chaque démarrage. Sans contrôle, une
 * autre appli installée sous ce nom (après une désinstallation par adb) le recevrait sans question.
 * Le script compare donc le certificat du paquet installé, lu dans `/data/system/packages.xml`, à
 * celui que Bae a enregistré dans `/data/adb/bae-cert` (dossier de root seul).
 *
 * Bae n'enregistre son certificat **que si le script le lit à l'identique sur ce robot**
 * (`sh bae-root.sh cert`) : un lecteur qui se tromperait sur une version d'Android (format du
 * fichier, `grep -o` absent…) ne peut pas priver la vraie Bae du root au démarrage suivant ; dans ce
 * cas l'enregistrement est effacé et le script retombe sur le comportement d'avant.
 */
object RootCert {
    const val FILE = "/data/adb/bae-cert"
    private const val SCRIPT = "/data/adb/service.d/bae-root.sh"

    enum class Action { WRITE, CLEAR }

    /** [own] : certificat de Bae (hex) ; [parsed] : ce que le script lit pour app.toque sur ce robot. */
    fun decide(own: String, parsed: String): Action {
        val hex = Regex("[0-9a-f]{64,}")
        return if (hex.matches(own) && parsed.trim() == own) Action.WRITE else Action.CLEAR
    }

    /** Lancé en tâche de fond, après la mise à jour des scripts de démarrage (mode Machine réelle). */
    fun record(context: Context, log: Logbook) {
        try {
            @Suppress("DEPRECATION")
            val sigs = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES).signatures
            val own = if (sigs != null && sigs.size == 1) sigs[0].toCharsString() else ""
            val parsed = RootShell.run("[ -f $SCRIPT ] && sh $SCRIPT cert", 15_000)
            if (!parsed.ok && parsed.out.isBlank()) return // pas de root ou pas de script : rien à décider
            when (decide(own, parsed.out)) {
                // own est fait de chiffres hexadécimaux seulement (decide l'a vérifié) : rien à citer dans la commande
                Action.WRITE -> {
                    val r = RootShell.run("[ \"$(cat $FILE 2>/dev/null)\" = $own ] || { echo $own > $FILE.new && chmod 600 $FILE.new && mv $FILE.new $FILE && echo maj; }")
                    if (r.out.contains("maj")) log.write("root", "certificat de Bae enregistré pour bae-root.sh")
                }
                Action.CLEAR -> {
                    val r = RootShell.run("[ -f $FILE ] && rm -f $FILE && echo efface")
                    if (r.out.contains("efface")) log.write("root", "bae-root.sh ne lit pas le certificat de Bae à l'identique : contrôle désactivé")
                }
            }
        } catch (e: Throwable) {
            log.write("root", "certificat : $e")
        }
    }
}
