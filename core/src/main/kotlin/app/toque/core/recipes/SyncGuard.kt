package app.toque.core.recipes

import java.util.zip.CRC32

/**
 * Garde-fou de la synchronisation : une liste incomplète renvoyée par le site (panne, page
 * tronquée, changement de format) ne doit pas vider le catalogue local. Un vrai grand ménage du
 * site passe quand même : la même liste de recettes absentes vue [CONFIRMATIONS] synchros de suite.
 */
object SyncGuard {
    /** Suppressions toujours acceptées, quel que soit le catalogue. */
    const val SMALL = 25

    /** Synchros refusées de suite, avec la même liste d'absentes, avant d'accepter la suppression. */
    const val CONFIRMATIONS = 2

    /** Suppressions refusées de suite, pour la même liste d'absentes (empreinte), gardées dans l'index de synchro. */
    data class Refusals(val key: String = "", val count: Int = 0) {
        fun next(missing: Set<String>): Refusals {
            val k = keyOf(missing)
            return if (k == key) copy(count = count + 1) else Refusals(k, 1)
        }

        fun toMap(): Map<String, Any?> = linkedMapOf("key" to key, "count" to count)

        companion object {
            fun fromMap(m: Map<*, *>?): Refusals =
                if (m == null) Refusals() else Refusals(m["key"]?.toString().orEmpty(), (m["count"] as? Number)?.toInt() ?: 0)
        }
    }

    /** Accepte une petite suppression, au plus un cinquième des recettes synchronisées, ou une suppression confirmée. */
    fun mayRemove(synced: Int, toRemove: Int, missing: Set<String> = emptySet(), refusals: Refusals = Refusals()): Boolean =
        toRemove <= SMALL || toRemove.toLong() * 5 <= synced.toLong() ||
            (refusals.count >= CONFIRMATIONS && refusals.key == keyOf(missing))

    private fun keyOf(missing: Set<String>): String {
        val crc = CRC32()
        for (id in missing.sorted()) { crc.update(id.toByteArray(Charsets.UTF_8)); crc.update(0) }
        return missing.size.toString() + "-" + java.lang.Long.toHexString(crc.value)
    }
}
