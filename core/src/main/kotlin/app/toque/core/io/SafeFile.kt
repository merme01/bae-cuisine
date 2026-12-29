package app.toque.core.io

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.zip.CRC32

/**
 * Écriture et lecture de fichiers qui résistent à une coupure secteur (le robot s'éteint à
 * l'interrupteur) et à un fichier abîmé.
 *
 * Écriture : fichier temporaire, vidé sur le disque (fsync), puis renommé. Avec [keepBackup],
 * la version précédente devient `nom.bak` juste avant.
 * Lecture : si le fichier ne se lit pas, il est mis de côté (`nom.bad-…`, une seule copie par
 * contenu) et la version précédente est relue. Rien n'est jamais écrasé sans copie.
 */
object SafeFile {
    sealed class Loaded<out T> {
        object Missing : Loaded<Nothing>()
        class Ok<T>(val value: T, val fromBackup: Boolean) : Loaded<T>()
        /** Ni le fichier ni sa copie ne se lisent ; l'original a été mis de côté. */
        class Broken(val cause: Throwable) : Loaded<Nothing>()
    }

    fun backupOf(f: File) = File(f.path + ".bak")

    private fun tmpOf(f: File) = File(f.path + ".tmp")

    fun writeText(f: File, text: String, keepBackup: Boolean = true) =
        write(f, keepBackup) { it.write(text.toByteArray(Charsets.UTF_8)) }

    /** [sync] = false pour un cache qu'on sait refaire (miniatures) : pas d'attente du disque à chaque fichier. */
    fun write(f: File, keepBackup: Boolean = true, sync: Boolean = true, block: (OutputStream) -> Unit) {
        f.parentFile?.mkdirs()
        val tmp = tmpOf(f)
        try {
            FileOutputStream(tmp).use { out ->
                val b = BufferedOutputStream(out)
                block(b)
                b.flush()
                if (sync) out.fd.sync()
            }
        } catch (e: Throwable) {
            tmp.delete()
            throw e
        }
        if (keepBackup && f.exists()) {
            val bak = backupOf(f)
            bak.delete()
            if (!f.renameTo(bak)) { tmp.delete(); throw IOException("copie de sauvegarde impossible : $bak") }
        }
        if (!tmp.renameTo(f)) {
            // Sous Linux renameTo remplace ; ailleurs (Windows, tests) la cible doit d'abord disparaître.
            if (!(f.delete() && tmp.renameTo(f))) { tmp.delete(); throw IOException("enregistrement impossible : $f") }
        }
    }

    /** Ne lève jamais : un fichier qui fait planter le décodage (même StackOverflowError) est traité comme abîmé. */
    fun <T> read(f: File, decode: (ByteArray) -> T): Loaded<T> {
        var error: Throwable? = null
        val tmp = tmpOf(f)
        if (!f.exists() && tmp.isFile) {
            // Coupure entre les deux renommages de write() : le temporaire, vidé sur le disque avant, est la dernière version.
            try {
                val v = decode(tmp.readBytes())
                tmp.renameTo(f)
                return Loaded.Ok(v, fromBackup = false)
            } catch (_: Throwable) {
                tmp.delete()   // écriture interrompue en cours : incomplet, et refait à la prochaine écriture
            }
        }
        if (f.exists()) {
            try {
                return Loaded.Ok(decode(f.readBytes()), fromBackup = false)
            } catch (e: Throwable) {
                error = e
                quarantine(f)
            }
        }
        val bak = backupOf(f)
        if (bak.exists()) {
            try {
                return Loaded.Ok(decode(bak.readBytes()), fromBackup = true)
            } catch (e: Throwable) {
                if (error == null) error = e
                keepCopy(bak)   // remplacée deux écritures plus tard : une copie reste
            }
        }
        return if (error == null) Loaded.Missing else Loaded.Broken(error)
    }

    /**
     * Met le fichier abîmé de côté sous un nom tiré de son contenu : relu à chaque démarrage, il
     * n'empile pas de copies (taille + CRC32 : une collision ne coûterait qu'un doublon d'abîmé).
     * Il quitte toujours sa place, même illisible, pour que la prochaine écriture ne le prenne pas
     * pour la version précédente (et n'écrase pas une bonne copie de sauvegarde).
     */
    fun quarantine(f: File) {
        try {
            val bytes = try { f.readBytes() } catch (_: IOException) {
                f.renameTo(File(f.path + ".bad-illisible-" + System.currentTimeMillis()))
                return
            }
            val bad = badCopyOf(f, bytes)
            if (bad.exists()) f.delete() else if (!f.renameTo(bad)) { writeSynced(bad, bytes); f.delete() }
        } catch (_: Exception) {
        }
    }

    /** Garde une copie du fichier tel quel (lu en partie seulement : la prochaine écriture perdrait le reste). */
    fun keepCopy(f: File) {
        try {
            val bytes = f.readBytes()
            val bad = badCopyOf(f, bytes)
            if (!bad.exists()) writeSynced(bad, bytes)
        } catch (_: Exception) {
        }
    }

    private fun writeSynced(f: File, bytes: ByteArray) =
        FileOutputStream(f).use { it.write(bytes); it.fd.sync() }

    private fun badCopyOf(f: File, bytes: ByteArray): File {
        val crc = CRC32().apply { update(bytes) }.value
        return File(f.path + ".bad-" + bytes.size + "-" + java.lang.Long.toHexString(crc))
    }
}
