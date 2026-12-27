package app.toque.update

import android.content.Context
import android.content.pm.PackageManager
import app.toque.core.update.ApkFacts
import app.toque.core.update.ApkUpload
import app.toque.core.update.JarCertificates
import app.toque.web.UpdateHost
import java.io.File

/**
 * Envoi d'un APK depuis l'interface web, côté Android : lecture de l'appli installée et de l'APK reçu par
 * PackageManager. Les certificats de l'archive passent d'abord par `GET_SIGNATURES` ; si Android 6 n'en rend aucun
 * pour une archive, ils sont relus avec java.util.jar ([JarCertificates], signature v1 : l'APK de Bae en a une,
 * minSdk 23, mêmes bornes que [app.toque.core.update.ApkArchive]). Le contrôle d'archive (bombe ZIP) est fait AVANT
 * par la route ; la décision elle-même est dans core ([ApkUpload.decide]).
 */
class RobotUpdateHost(private val context: Context) : UpdateHost {
    override val dir: File = File(context.cacheDir, "envoi")

    @Suppress("DEPRECATION")
    override fun installed(): ApkFacts {
        val pi = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
        val certs = pi.signatures?.map { ApkUpload.sha256(it.toByteArray()) }?.toSet() ?: emptySet()
        return ApkFacts(pi.packageName, pi.versionCode, pi.versionName ?: "?", certs)
    }

    @Suppress("DEPRECATION")
    override fun inspect(file: File): ApkFacts? {
        val pi = context.packageManager.getPackageArchiveInfo(file.path, PackageManager.GET_SIGNATURES) ?: return null
        val fromPm = pi.signatures?.map { ApkUpload.sha256(it.toByteArray()) }?.toSet() ?: emptySet()
        val certs = if (fromPm.isNotEmpty()) fromPm else JarCertificates.sha256(file)
        return ApkFacts(pi.packageName ?: "", pi.versionCode, pi.versionName ?: "?", certs)
    }

    /** Vide le dossier d'envoi (au démarrage : un envoi d'avant un redémarrage n'est jamais repris). */
    fun clear() {
        dir.listFiles()?.forEach { it.delete() }
    }
}
