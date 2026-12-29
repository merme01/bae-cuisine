package app.toque.core.recipes

/**
 * Nouveautés Lidl (lot R0 de docs/ETUDE-RSS.md) : date de première vue, sur ce robot, des recettes que la synchro de
 * nuit de monsieur-cuisine.com reçoit pour la première fois. Pur (sans Android) ; gardé dans un petit fichier à part,
 * le catalogue préparé n'est pas touché (pas de nouvelle préparation complète).
 *
 * Règles :
 * - [since] : mise en place. Tant qu'elle n'a pas eu lieu, ou si le catalogue était vide avant la synchro (robot neuf,
 *   base effacée), la synchro ne marque rien : le catalogue déjà là n'est pas « nouveau » ([quiet]) ;
 * - une recette n'est nouvelle que si elle n'était ni dans l'index de la synchro ni au catalogue ; une recette modifiée
 *   ou re-téléchargée ne l'est pas, et sa date de première vue ne bouge jamais ;
 * - elle le reste [TTL_MS] (30 jours), puis disparaît ; une date loin dans le futur (horloge fausse) est ignorée ;
 * - au plus [MAX_SHOWN] montrées, les plus récentes d'abord, parmi les recettes que le profil laisse voir.
 */
data class Novelties(val since: Long = 0L, val seen: Map<String, Long> = emptyMap()) {

    /** La synchro qui commence ne doit rien marquer : mise en place, ou premier remplissage d'un catalogue vide. */
    fun quiet(catalogueBefore: Int): Boolean = since <= 0L || catalogueBefore == 0

    /** Début d'une synchro : la mise en place est datée la première fois. */
    fun started(now: Long): Novelties = if (since > 0L) this else copy(since = now)

    /** Fiche reçue pendant la synchro ; [known] : déjà dans l'index ou au catalogue avant la synchro. */
    fun arrived(id: String, known: Boolean, quiet: Boolean, now: Long): Novelties {
        if (known || quiet || id in seen || now <= 0L) return this
        val next = LinkedHashMap(seen)
        next[id] = now
        return copy(seen = bounded(next))
    }

    private fun fresh(t: Long, now: Long): Boolean = t <= now + FUTURE_MS && now - t < TTL_MS

    fun isNew(id: String, now: Long): Boolean = seen[id]?.let { fresh(it, now) } ?: false

    /** Fin de synchro : retire les nouveautés expirées, datées dans le futur, ou qui ont quitté le catalogue. */
    fun purged(now: Long, exists: (String) -> Boolean): Novelties {
        val keep = seen.filter { (id, t) -> fresh(t, now) && exists(id) }
        return if (keep.size == seen.size) this else copy(seen = keep)
    }

    /**
     * Les nouveautés à montrer parmi [candidates] (déjà filtrées par le profil : régime, allergies, enfant), de la plus
     * récente à la plus ancienne, au plus [max]. Une recette absente des candidats n'apparaît pas.
     */
    fun <E> pick(now: Long, candidates: Iterable<E>, id: (E) -> String, max: Int = MAX_SHOWN): List<E> {
        if (seen.isEmpty() || max <= 0) return emptyList()
        val out = ArrayList<Pair<E, Long>>()
        for (c in candidates) {
            val t = seen[id(c)] ?: continue
            if (fresh(t, now)) out += c to t
        }
        return out.sortedWith(compareByDescending<Pair<E, Long>> { it.second }.thenBy { id(it.first) }).take(max).map { it.first }
    }

    fun toMap(): Map<String, Any?> = linkedMapOf("since" to since, "seen" to seen)

    companion object {
        const val TTL_MS = 30L * 86_400_000L
        /** Tolérance d'horloge : au-delà, une date de première vue est dans le futur, donc fausse. */
        const val FUTURE_MS = 86_400_000L
        const val MAX_SHOWN = 12
        /** Plafond du fichier : une synchro exceptionnelle (des centaines d'ajouts d'un coup) ne le fait pas grossir. */
        const val MAX_KEPT = 300

        private fun bounded(m: Map<String, Long>): Map<String, Long> =
            if (m.size <= MAX_KEPT) m
            else m.entries.sortedWith(compareByDescending<Map.Entry<String, Long>> { it.value }.thenBy { it.key }).take(MAX_KEPT)
                .associateTo(LinkedHashMap()) { it.key to it.value }

        private fun time(v: Any?): Long? = when (v) {
            is Long -> v
            is Int -> v.toLong()
            is Double -> if (v.isFinite() && v == Math.floor(v)) v.toLong() else null
            else -> null
        }?.takeIf { it > 0L }

        /** Relecture tolérante : valeurs illisibles ignorées, jamais d'exception. */
        fun fromMap(m: Map<String, Any?>): Novelties {
            val seen = LinkedHashMap<String, Long>()
            (m["seen"] as? Map<*, *>)?.forEach { (k, v) -> val t = time(v); if (k is String && k.isNotEmpty() && t != null) seen[k] = t }
            return Novelties(time(m["since"]) ?: 0L, bounded(seen))
        }
    }
}
