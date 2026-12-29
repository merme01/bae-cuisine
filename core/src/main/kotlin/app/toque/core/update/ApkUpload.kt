package app.toque.core.update

import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.jar.JarFile
import java.util.zip.ZipFile

/** Ce qu'on sait d'un APK (envoyé ou installé) : paquet, version, empreintes SHA-256 des certificats de signature. */
data class ApkFacts(val packageName: String, val versionCode: Int, val versionName: String, val certSha256: Set<String>)

/**
 * Envoi d'un APK depuis l'interface web (mise à jour depuis le PC) : règles de décision, sans Android.
 * Voir docs/SECURITE.md, « Envoi d'une mise à jour depuis le PC ». Les messages vont au navigateur (en français,
 * comme les autres réponses de l'API).
 */
object ApkUpload {
    const val PATH = "/api/update"
    const val TYPE = "application/vnd.android.package-archive"
    /** Plafond de l'envoi : l'APK release fait ~2,6 Mo (1,8 Mo avec R8) ; 64 Mo laisse de la marge sans remplir la tablette. */
    const val MAX_BYTES = 64L * 1024 * 1024
    /** Sans appui sur le robot pendant ce délai, l'envoi est oublié et le fichier effacé. */
    const val EXPIRY_MS = 5 * 60_000L
    /** Délai d'attente de chaque lecture sur le réseau (un client muet libère vite son fil). */
    const val READ_TIMEOUT_MS = 15_000
    /** Délai total : [GRACE_MS] + la taille au débit minimal [MIN_BYTES_PER_S] (un Wi-Fi de maison va 10 à 100 fois plus vite). */
    const val GRACE_MS = 30_000L
    const val MIN_BYTES_PER_S = 256L * 1024

    fun deadlineMs(bytes: Long): Long = GRACE_MS + bytes * 1000 / MIN_BYTES_PER_S

    /** Marge ajoutée à l'échéance de sécurité de la réception (fil lent, PackageManager). */
    const val RECEIVE_MARGIN_MS = 60_000L

    /**
     * Échéance de sécurité de l'état « réception » : envoi au débit minimal + contrôle d'archive + marge. Au-delà,
     * la place est rendue même si le fil de réception est resté bloqué (il ne peut plus rien faire ensuite).
     */
    fun receiveLimitMs(bytes: Long): Long = deadlineMs(bytes) + ApkArchive.Limits().maxMs + RECEIVE_MARGIN_MS

    /**
     * Nom de version tel qu'il est montré (écran du robot, navigateur) : sans caractère de contrôle ni de mise en
     * forme invisible (retours à la ligne, inversion de sens d'écriture…), 40 caractères au plus. Un nom forgé ne
     * peut ainsi pas ajouter de lignes à la fenêtre de confirmation.
     */
    fun cleanVersion(name: String): String {
        val sb = StringBuilder()
        for (ch in name) {
            val t = Character.getType(ch)
            when {
                ch == '\n' || ch == '\r' -> if (sb.isNotEmpty() && sb.last() != ' ') sb.append(' ')
                Character.isISOControl(ch) || t == Character.FORMAT.toInt() || t == Character.LINE_SEPARATOR.toInt() ||
                    t == Character.PARAGRAPH_SEPARATOR.toInt() || t == Character.SURROGATE.toInt() || t == Character.PRIVATE_USE.toInt() -> {}
                else -> sb.append(ch)
            }
        }
        val out = sb.toString().trim().take(40).trim()
        return out.ifEmpty { "?" }
    }

    sealed class Length {
        data class Ok(val bytes: Long) : Length()
        data class Refused(val status: Int, val message: String) : Length()
    }

    /** En-tête Content-Length : obligatoire (411), numérique et non nul (400), au plus [MAX_BYTES] (413). */
    fun checkLength(header: String?): Length {
        if (header == null) return Length.Refused(411, "Taille du fichier inconnue : envoi refusé.")
        val t = header.trim()
        if (t.isEmpty() || t.length > 11 || !t.all { it in '0'..'9' }) return Length.Refused(400, "Taille du fichier invalide.")
        val n = t.toLong()
        if (n == 0L) return Length.Refused(400, "Fichier vide.")
        if (n > MAX_BYTES) return Length.Refused(413, "Fichier trop gros (${MAX_BYTES / (1024 * 1024)} Mo au maximum).")
        return Length.Ok(n)
    }

    /**
     * Seul le type APK est accepté. Ce n'est pas un type « simple » : un autre site ouvert dans le navigateur ne peut
     * pas l'envoyer sans pré-vol CORS (refusé, le robot n'en répond aucun), en plus du jeton d'appairage exigé.
     */
    fun typeAccepted(contentType: String): Boolean =
        contentType.substringBefore(';').trim().lowercase(Locale.ROOT) == TYPE

    /**
     * Décision avant toute proposition sur l'écran du robot ; null : on peut proposer l'installation.
     * versionCode égal refusé : une mise à jour doit avoir un numéro plus grand (Android lui-même accepterait
     * une réinstallation, mais elle n'apporte rien et masquerait un oubli d'incrément).
     */
    fun decide(candidate: ApkFacts?, installed: ApkFacts): String? {
        if (candidate == null) return "Ce fichier n'est pas un APK lisible."
        if (candidate.packageName != installed.packageName)
            return "Ce fichier n'est pas Bae Cuisine (paquet ${candidate.packageName.take(80)}, attendu ${installed.packageName})."
        val mine = normalize(installed.certSha256)
        val theirs = normalize(candidate.certSha256)
        if (mine.isEmpty()) return "Certificat de l'appli installée illisible : installation refusée."
        if (theirs.isEmpty()) return "APK non signé ou signature illisible."
        if (mine != theirs) return "APK signé par une autre clé que l'appli installée (certificat ${shortSha(theirs.first())}…)."
        if (candidate.versionCode <= installed.versionCode)
            return "Version ${candidate.versionName.take(40)} (versionCode ${candidate.versionCode}) : pas plus récente que celle installée " +
                "(${installed.versionName}, versionCode ${installed.versionCode}). Augmente versionCode dans app/build.gradle.kts."
        return null
    }

    private fun normalize(s: Set<String>): Set<String> =
        s.map { it.replace(":", "").trim().lowercase(Locale.ROOT) }.filter { it.isNotEmpty() }.toSet()

    /** « 0123 4567 89ab cdef » : début de l'empreinte, lisible à l'écran. */
    fun shortSha(hex: String): String = hex.take(16).chunked(4).joinToString(" ")

    fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    fun sha256(bytes: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(bytes))
}

/**
 * Contrôle d'archive AVANT PackageManager : sur l'API 23, `getPackageArchiveInfo(GET_SIGNATURES)` (et le repli
 * [JarCertificates]) décompresse toute l'archive ; une « bombe ZIP » de 64 Mo occuperait un cœur pendant des heures.
 * Ici, en Kotlin pur et sans rien garder en mémoire :
 * - fin de l'archive (EOCD) lue à la main : au plus [Limits.maxEntries] entrées, pas de ZIP64, AVANT d'ouvrir le ZIP ;
 * - somme des tailles compressées ≤ taille du fichier (des entrées qui se chevauchent la dépassent) ;
 * - somme des tailles annoncées ≤ [Limits.maxBytes], fichiers de signature (META-INF) ≤ [Limits.maxMetaInfBytes] ;
 * - chaque entrée est décompressée avec un compteur qui s'arrête dès qu'elle dépasse sa taille annoncée, dans un
 *   budget global de [Limits.maxBytes] et une limite de temps de [Limits.maxMs].
 * Résultat : null si l'archive peut être confiée à PackageManager, sinon la raison du refus (montrée au navigateur).
 */
object ApkArchive {
    class Limits(
        val maxEntries: Int = 5000,
        /** Budget de décompression : l'APK de Bae en décompresse ~10 Mo. */
        val maxBytes: Long = 256L * 1024 * 1024,
        /** MANIFEST.MF, CERT.SF… sont lus en mémoire par java.util.jar : bornés à part. */
        val maxMetaInfBytes: Long = 8L * 1024 * 1024,
        val maxMs: Long = 60_000L,
        /** Horloge monotone en ms (injectée dans les tests). */
        val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    )

    private const val NOT_APK = "Ce fichier n'est pas un APK lisible."

    /** Dépassement d'une borne pendant la lecture. */
    class Refused(message: String) : Exception(message)

    fun check(file: File, limits: Limits = Limits()): String? = try {
        verify(file, limits)
        null
    } catch (e: Refused) {
        e.message
    } catch (_: Exception) {
        NOT_APK
    } catch (_: OutOfMemoryError) {
        "Vérification impossible : mémoire insuffisante."
    } catch (_: StackOverflowError) {
        NOT_APK
    }

    private fun mib(n: Long) = n / (1024 * 1024)

    private fun verify(file: File, limits: Limits) {
        val size = file.length()
        if (size < 22) throw Refused(NOT_APK)
        // 1. fin de l'archive, avant que ZipFile n'indexe un répertoire central de taille quelconque
        val tail = ByteArray(minOf(size, 22L + 65_535).toInt())
        RandomAccessFile(file, "r").use { it.seek(size - tail.size); it.readFully(tail) }
        var at = -1
        for (i in tail.size - 22 downTo 0) {
            if (tail[i] == 0x50.toByte() && tail[i + 1] == 0x4b.toByte() && tail[i + 2] == 5.toByte() && tail[i + 3] == 6.toByte()) { at = i; break }
        }
        if (at < 0) throw Refused(NOT_APK)
        fun u16(o: Int) = (tail[at + o].toInt() and 0xff) or ((tail[at + o + 1].toInt() and 0xff) shl 8)
        fun u32(o: Int) = u16(o).toLong() or (u16(o + 2).toLong() shl 16)
        val total = u16(10)
        if (total == 0xffff || u32(12) == 0xffffffffL || u32(16) == 0xffffffffL)
            throw Refused("Archive refusée : format ZIP64 (un APK n'en a pas besoin).")
        if (u16(4) != 0 || u16(6) != 0 || u16(8) != total) throw Refused(NOT_APK)
        if (total > limits.maxEntries) throw Refused("Archive refusée : trop d'entrées ($total, ${limits.maxEntries} au maximum).")
        if (total == 0) throw Refused(NOT_APK)
        ZipFile(file).use { zip ->
            // 2. tailles annoncées par le répertoire central
            var count = 0
            var packed = 0L
            var declared = 0L
            for (e in zip.entries()) {
                if (++count > limits.maxEntries) throw Refused("Archive refusée : trop d'entrées (${limits.maxEntries} au maximum).")
                if (e.compressedSize < 0 || e.size < 0) throw Refused(NOT_APK)
                packed += e.compressedSize
                declared += e.size
                if (packed > size) throw Refused("Archive refusée : entrées qui se chevauchent ou tailles fausses (bombe ZIP ?).")
                if (declared > limits.maxBytes) throw Refused(budgetMessage(limits))
                if (metaInf(e.name) && e.size > limits.maxMetaInfBytes)
                    throw Refused("Archive refusée : fichier de signature trop gros (${e.name.take(60)}).")
            }
            // 3. décompression réelle, bornée
            val budget = Budget(limits)
            for (e in zip.entries()) zip.getInputStream(e).use { budget.drain(it, e.size) }
        }
    }

    internal fun metaInf(name: String) = name.startsWith("META-INF/", ignoreCase = true)

    internal fun budgetMessage(l: Limits) = "Archive refusée : plus de ${mib(l.maxBytes)} Mo une fois décompressée (bombe ZIP ?)."

    /** Compteur partagé par toutes les lectures d'une même vérification (lève [Refused] au premier dépassement). */
    class Budget(private val limits: Limits) {
        private val end = limits.clock() + limits.maxMs
        private var left = limits.maxBytes
        private val buf = ByteArray(16 * 1024)

        /** Lit [input] jusqu'au bout ; refus dès que l'entrée dépasse [declared] (si connue), le budget ou le temps. */
        fun drain(input: InputStream, declared: Long) {
            var got = 0L
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                got += n
                left -= n
                if (declared >= 0 && got > declared) throw Refused("Archive refusée : une entrée est plus grosse que sa taille annoncée.")
                if (left < 0) throw Refused(budgetMessage(limits))
                if (limits.clock() > end) throw Refused("Archive refusée : vérification trop longue.")
            }
        }
    }
}

/**
 * Certificats d'une archive signée en v1 (JAR), lus avec java.util.jar : repli quand PackageManager ne donne pas
 * les signatures d'une archive (possible sur l'API 23). Toutes les entrées hors META-INF doivent être signées par
 * le même ensemble de certificats ; sinon (ou archive illisible) : ensemble vide, donc refus.
 * Mêmes bornes que [ApkArchive] : contrôle complet d'abord, puis lecture avec le même compteur (taille annoncée,
 * budget, temps).
 */
object JarCertificates {
    fun sha256(file: File, limits: ApkArchive.Limits = ApkArchive.Limits()): Set<String> = try {
        if (ApkArchive.check(file, limits) != null) emptySet()
        else JarFile(file, true).use { jar ->
            val budget = ApkArchive.Budget(limits)
            var found: Set<String>? = null
            for (e in jar.entries()) {
                if (e.isDirectory || ApkArchive.metaInf(e.name)) continue
                jar.getInputStream(e).use { budget.drain(it, e.size) }   // les certificats ne sont connus qu'après lecture complète
                val certs = e.certificates?.map { ApkUpload.sha256(it.encoded) }?.toSet()
                if (certs.isNullOrEmpty()) return emptySet()
                if (found == null) found = certs else if (found != certs) return emptySet()
            }
            found ?: emptySet()
        }
    } catch (_: Exception) {
        emptySet()
    } catch (_: OutOfMemoryError) {
        emptySet()
    } catch (_: StackOverflowError) {
        emptySet()
    }
}

/**
 * Un seul envoi à la fois : un second envoi est REFUSÉ (409) tant que le premier est en réception, attend la
 * confirmation ou s'installe ; il ne le remplace jamais. Ainsi la fenêtre affichée sur le robot correspond toujours
 * au fichier qui sera installé. Une fois refusé, expiré ou abandonné, la place est libre.
 * Thread-safe. [clock] : horloge MONOTONE en ms (jamais l'heure murale, qui saute quand l'heure du robot est réglée
 * depuis Internet) ; `SystemClock.elapsedRealtime` sur le robot, injectée dans les tests.
 */
class UploadSlot(private val clock: () -> Long = { System.nanoTime() / 1_000_000 }, private val random: SecureRandom = SecureRandom()) {
    enum class State { IDLE, RECEIVING, WAITING, INSTALLING, REFUSED, EXPIRED }

    /**
     * Réception en cours (rendu par [begin]). [name] : fichier propre à cette réception (nom choisi ici, jamais par le
     * navigateur) ; un fil de réception resté bloqué n'efface ainsi jamais le fichier d'un envoi suivant.
     */
    class Ticket internal constructor(val device: String, internal val n: Long, internal val dir: File?, internal val until: Long) {
        val name: String get() = "envoi-$n.apk"
    }

    /** Envoi vérifié, en attente d'un appui sur le robot. */
    data class Pending(
        val id: String, val file: File, val sha256: String, val size: Long, val device: String,
        val candidate: ApkFacts, val installed: ApkFacts, val expiresAt: Long,
    )

    var state = State.IDLE
        @Synchronized get
        private set
    private var serial = 0L
    private var ticket: Ticket? = null
    private var pending: Pending? = null
    private var reason = ""
    private var lastDevice = ""

    /** Prévenu (sur le fil appelant) à chaque changement d'état. */
    @Volatile var onChanged: (() -> Unit)? = null

    /**
     * Réserve la place pour un envoi de [bytes] octets écrit dans [dir] ; null si un envoi est déjà en réception, en
     * attente ou en installation. La réception a une échéance de sécurité ([ApkUpload.receiveLimitMs]) : passée, la
     * place est rendue et le fichier effacé, même si le fil de réception est bloqué.
     */
    fun begin(device: String, bytes: Long = ApkUpload.MAX_BYTES, dir: File? = null): Ticket? {
        val t = synchronized(this) {
            expireIfDue()
            if (state == State.RECEIVING || state == State.WAITING || state == State.INSTALLING) return null
            Ticket(device, ++serial, dir, clock() + ApkUpload.receiveLimitMs(bytes))
                .also { ticket = it; state = State.RECEIVING; reason = ""; lastDevice = device; pending = null }
        }
        changed()
        return t
    }

    /** Réception interrompue (réseau, délai, taille) : place libérée, rien à montrer. */
    fun aborted(t: Ticket, why: String = "") {
        synchronized(this) {
            if (ticket !== t) return
            ticket = null
            state = if (why.isEmpty()) State.IDLE else State.REFUSED
            reason = why
        }
        changed()
    }

    /** Fichier reçu mais refusé par les vérifications : effacé. */
    fun rejected(t: Ticket, file: File, why: String) {
        file.delete()
        aborted(t, why)
    }

    /**
     * Fichier reçu : décision ([ApkUpload.decide]) ; en attente de confirmation si elle est bonne, sinon refusé
     * et effacé. null si refusé (ou ticket périmé).
     */
    fun received(t: Ticket, file: File, sha256: String, size: Long, candidate0: ApkFacts?, installed0: ApkFacts): Pending? {
        val candidate = candidate0?.let { it.copy(versionName = ApkUpload.cleanVersion(it.versionName)) }
        val installed = installed0.copy(versionName = ApkUpload.cleanVersion(installed0.versionName))
        val why = ApkUpload.decide(candidate, installed)
        val p = synchronized(this) {
            if (ticket !== t) { file.delete(); return null }
            ticket = null
            if (why != null || candidate == null) {
                file.delete()
                state = State.REFUSED
                reason = why ?: "Ce fichier n'est pas un APK lisible."
                null
            } else {
                val id = ByteArray(8).also { random.nextBytes(it) }.let { ApkUpload.hex(it) }
                Pending(id, file, sha256, size, t.device, candidate, installed, clock() + ApkUpload.EXPIRY_MS).also { pending = it; state = State.WAITING }
            }
        }
        changed()
        return p
    }

    /** L'envoi en attente, s'il l'est encore (sinon null). */
    @Synchronized
    fun waiting(): Pending? { expireIfDue(); return if (state == State.WAITING) pending else null }

    /** Appui sur « Installer » du robot : rend le fichier à installer, seulement pour l'envoi affiché et à temps. */
    fun confirm(id: String): Pending? {
        var expired = false
        val p = synchronized(this) {
            expired = expireIfDue()
            val p = pending
            if (state != State.WAITING || p == null || p.id != id) null else { state = State.INSTALLING; p }
        }
        if (p != null || expired) changed()
        return p
    }

    /** Appui sur « Refuser » du robot. */
    fun refuse(id: String, why: String = "Refusé sur l'écran du robot."): Boolean {
        synchronized(this) {
            val p = pending
            if (state != State.WAITING || p == null || p.id != id) return false
            p.file.delete()
            pending = null
            state = State.REFUSED
            reason = why
        }
        changed()
        return true
    }

    /** L'installation a échoué (Bae tourne encore) : fichier effacé, place libre. */
    fun installFailed(id: String, why: String) {
        synchronized(this) {
            val p = pending
            if (state != State.INSTALLING || p == null || p.id != id) return
            p.file.delete()
            pending = null
            state = State.REFUSED
            reason = why
        }
        changed()
    }

    /** Expire l'envoi en attente (ou la réception bloquée) si son délai est passé (fichier effacé). */
    fun sweep() {
        val e = synchronized(this) { expireIfDue() }
        if (e) changed()
    }

    /** Temps restant avant la prochaine échéance (réception ou attente), selon [clock] ; null : rien à surveiller. */
    @Synchronized
    fun msUntilDue(): Long? {
        expireIfDue()
        val t = ticket
        val p = pending
        return when {
            state == State.RECEIVING && t != null -> (t.until - clock()).coerceAtLeast(0)
            state == State.WAITING && p != null -> (p.expiresAt - clock()).coerceAtLeast(0)
            else -> null
        }
    }

    private fun expireIfDue(): Boolean {
        val t = ticket
        if (state == State.RECEIVING && t != null && clock() > t.until) {
            t.dir?.let { File(it, t.name).delete() }
            ticket = null
            state = State.EXPIRED
            reason = "Réception ou vérification trop longue : envoi oublié."
            return true
        }
        val p = pending
        if (state != State.WAITING || p == null || clock() <= p.expiresAt) return false
        p.file.delete()
        pending = null
        state = State.EXPIRED
        reason = "Pas de confirmation sur le robot en ${ApkUpload.EXPIRY_MS / 60_000} min : envoi oublié."
        return true
    }

    /** État pour GET /api/update (jamais de chemin de fichier). */
    @Synchronized
    fun view(): Map<String, Any?> {
        expireIfDue()
        val out = linkedMapOf<String, Any?>("state" to state.name.lowercase(Locale.ROOT))
        val p = pending
        if (p != null && (state == State.WAITING || state == State.INSTALLING)) {
            out["id"] = p.id
            out["version"] = p.candidate.versionName
            out["versionCode"] = p.candidate.versionCode
            out["installed"] = p.installed.versionName
            out["installedCode"] = p.installed.versionCode
            out["size"] = p.size
            out["sha256"] = p.sha256
            out["device"] = p.device
            if (state == State.WAITING) out["expiresInMs"] = (p.expiresAt - clock()).coerceAtLeast(0)
        } else if (state != State.IDLE) {
            out["device"] = lastDevice
            if (reason.isNotEmpty()) out["reason"] = reason
        }
        return out
    }

    private fun changed() { try { onChanged?.invoke() } catch (_: Throwable) {} }
}
