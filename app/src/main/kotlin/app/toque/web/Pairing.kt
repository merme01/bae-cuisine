package app.toque.web

import app.toque.core.i18n.tr
import app.toque.core.i18n.trKey
import app.toque.core.io.SafeFile
import app.toque.core.json.Json
import app.toque.core.json.list
import app.toque.core.json.obj
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Appairage d'un téléphone. La personne ouvre l'appairage sur l'écran du robot ([open]) : un code à
 * 6 chiffres y est affiché quelques minutes, pour un seul téléphone. Le téléphone qui donne le bon code
 * reçoit un jeton aléatoire ; seule son empreinte SHA-256 est gardée (fichier [file]), avec le nom de
 * l'appareil, pour survivre aux redémarrages et pouvoir le retirer ([revoke]).
 *
 * Contre la force brute : délai croissant par appareil après [FREE_FAILS] échecs (jamais de blocage net
 * qui gênerait les autres), et un nouveau code est tiré après [MAX_FAILS_PER_OPENING] échecs (la fenêtre reste
 * ouverte : un appareil hostile ne peut pas la fermer à distance).
 */
class Pairing(
    @Suppress("UNUSED_PARAMETER") limiter: RateLimiter? = null,
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom(),
    private val file: File? = null,
) {
    sealed class Result {
        data class Paired(val token: String) : Result()
        object Wrong : Result()
        /** Trop d'échecs récents depuis cet appareil : réessayer dans [ms]. */
        data class Wait(val ms: Long) : Result()
        /** Appairage fermé : à ouvrir sur l'écran du robot. */
        object Closed : Result()
    }

    /** Téléphone appairé : [id] sert à le retirer ; le jeton lui-même n'est jamais gardé. */
    data class Device(val id: String, val name: String, val createdAt: Long)

    private class Entry(val hash: String, val name: String, val createdAt: Long)
    private class Fails(var n: Int, var until: Long, var last: Long)

    private var openCode = ""
    private var openUntil = 0L
    private var failsThisOpening = 0
    private val fails = HashMap<String, Fails>()
    private val entries = LinkedHashMap<String, Entry>()   // empreinte → appareil

    /** Prévenu (sur le fil appelant) quand le code, la fenêtre ou la liste des téléphones change. */
    @Volatile var onChanged: (() -> Unit)? = null

    init { load() }

    /** Code à afficher sur le robot, ou "" si l'appairage est fermé. */
    val code: String
        @Synchronized get() = if (isOpen()) openCode else ""

    /** Fin de la fenêtre d'appairage (0 si fermée). */
    val openUntilMs: Long
        @Synchronized get() = if (isOpen()) openUntil else 0L

    /** Ouvre l'appairage pour [OPEN_MS] avec un nouveau code ; retourne ce code. */
    fun open(): String {
        val c = synchronized(this) {
            openCode = random.nextInt(1_000_000).toString().padStart(6, '0')
            openUntil = clock() + OPEN_MS
            failsThisOpening = 0
            openCode
        }
        changed()
        return c
    }

    fun close() {
        synchronized(this) { openCode = ""; openUntil = 0L }
        changed()
    }

    private fun isOpen() = openCode.isNotEmpty() && clock() <= openUntil

    fun attempt(ip: String, given: Any?, device: String?): Result {
        var notify = false
        val r = synchronized(this) {
            val now = clock()
            if (!isOpen()) return Result.Closed
            val f = fails[ip]
            if (f != null && now < f.until) return Result.Wait(f.until - now)
            val text = (given as? String) ?: (given as? Number)?.toLong()?.toString() ?: ""
            val ok = text.length == 6 && text.all { it in '0'..'9' } &&
                MessageDigest.isEqual(text.toByteArray(Charsets.US_ASCII), openCode.toByteArray(Charsets.US_ASCII))
            if (!ok) {
                val g = f ?: Fails(0, 0L, 0L).also { if (fails.size > 1000) fails.clear(); fails[ip] = it }
                if (now - g.last > FORGET_MS) g.n = 0
                g.n++
                g.last = now
                if (g.n > FREE_FAILS) g.until = now + minOf(1000L shl (g.n - FREE_FAILS - 1).coerceAtMost(20), MAX_DELAY_MS)
                if (++failsThisOpening >= MAX_FAILS_PER_OPENING) {
                    openCode = random.nextInt(1_000_000).toString().padStart(6, '0')
                    failsThisOpening = 0
                    notify = true
                }
                Result.Wrong
            } else {
                fails.remove(ip)
                val token = ByteArray(24).also { random.nextBytes(it) }.joinToString("") { "%02x".format(it.toInt() and 0xff) }
                entries[sha256(token)] = Entry(sha256(token), deviceName(device ?: ""), now)
                while (entries.size > MAX_DEVICES) entries.remove(entries.keys.first())
                openCode = ""   // un appairage par ouverture
                openUntil = 0L
                save()
                notify = true
                Result.Paired(token)
            }
        }
        if (notify) changed()
        return r
    }

    /** « Authorization: Bearer <jeton> » d'un téléphone appairé. Recherche par empreinte : rien à comparer en clair. */
    @Synchronized
    fun authorized(header: String): Boolean {
        if (!header.startsWith("Bearer ")) return false
        val t = header.substring(7)
        return t.isNotEmpty() && sha256(t) in entries
    }

    @Synchronized
    fun devices(): List<Device> = entries.values.map { Device(it.hash.take(12), displayName(it.name), it.createdAt) }

    fun revoke(id: String) {
        val removed = synchronized(this) {
            val k = entries.keys.firstOrNull { it.startsWith(id) && id.length >= 12 } ?: return
            entries.remove(k)
            save()
            true
        }
        if (removed) changed()
    }

    private fun changed() { try { onChanged?.invoke() } catch (_: Throwable) {} }

    private fun load() {
        val f = file ?: return
        val r = try {
            SafeFile.read(f) { t -> Json.parse(t) as? Map<*, *> ?: throw IllegalArgumentException("pas un objet JSON") }
        } catch (_: Exception) {
            null   // fichier illisible et sauvegarde illisible : on repart sans appareil, chacun se réappaire
        }
        val m = r?.obj() ?: return
        for (d in m["devices"].list()) {
            val o = (d as? Map<*, *>)?.obj() ?: continue
            val h = o["hash"] as? String ?: continue
            if (h.length != 64) continue
            entries[h] = Entry(h, o["name"] as? String ?: "", (o["created"] as? Number)?.toLong() ?: 0L)
        }
    }

    private fun save() {
        val f = file ?: return
        val list = entries.values.map { linkedMapOf("hash" to it.hash, "name" to it.name, "created" to it.createdAt) }
        try { SafeFile.write(f, Json.write(linkedMapOf("devices" to list))) } catch (_: Exception) {}
    }

    companion object {
        const val OPEN_MS = 180_000L
        const val FREE_FAILS = 3
        const val MAX_DELAY_MS = 300_000L
        const val MAX_FAILS_PER_OPENING = 20
        const val MAX_DEVICES = 32
        /** Échecs oubliés après ce délai sans essai. */
        private const val FORGET_MS = 3_600_000L

        fun sha256(s: String): String =
            MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 0xff) }

        private val COMPUTER = trKey("Ordinateur")
        private val UNKNOWN = trKey("Appareil inconnu")

        /** Nom gardé (en français pour les noms génériques) → nom affiché dans la langue de l'interface. */
        fun displayName(stored: String): String = if (stored == COMPUTER || stored == UNKNOWN || stored.isEmpty()) tr(stored.ifEmpty { UNKNOWN }) else stored

        /** Nom tiré de l'en-tête User-Agent du navigateur du téléphone (gardé tel quel, traduit à l'affichage). */
        fun deviceName(ua: String): String {
            if (ua.contains("iPhone")) return "iPhone"
            if (ua.contains("iPad")) return "iPad"
            val android = Regex("Android [^;)]*;\\s*([^;)]+?)(?:\\s+Build/[^;)]*)?\\)").find(ua)
            if (android != null) {
                val model = android.groupValues[1].trim()
                return if (model.isEmpty() || model == "K" || model.startsWith("wv")) "Android" else "Android · " + model.take(30)
            }
            if (ua.contains("Android")) return "Android"
            if (ua.contains("Windows") || ua.contains("Macintosh") || ua.contains("Linux") || ua.contains("CrOS")) return COMPUTER
            return UNKNOWN
        }
    }
}
