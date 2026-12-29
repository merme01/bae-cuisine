package app.toque.core.recipes

/**
 * L'horloge de la synchro nocturne : quand une synchro doit avoir lieu, et ce qu'elle a le droit
 * d'inscrire en partant.
 *
 * Pourquoi cette décision est sortie du code Android : elle enchaîne trois états (synchro
 * automatique active, synchro déjà en cours, fraîcheur de la dernière) et son erreur ne se voit
 * qu'une nuit plus tard, sur le robot. Ici elle s'éprouve en Kotlin pur.
 */
object SyncClock {

    /** En deçà de ce délai depuis la dernière synchro **complète**, une nouvelle est inutile. */
    const val FRESH_MS = 6 * 3600_000L

    /** Ce qu'un réveil de la synchro doit faire. */
    enum class Due {
        /** Synchroniser maintenant. */
        RUN,

        /** Rien à faire : synchro automatique désactivée, ou catalogue encore frais. */
        SKIP,

        /** Une autre synchro tient déjà la place : repasser plus tard, surtout ne pas abandonner. */
        RETRY,
    }

    /**
     * [busy] vient de la synchro elle-même (son verrou), pas d'une préférence : quand l'utilisateur
     * a lancé une synchro à la main peu avant 3 h 30, le travail de nuit ne doit ni s'empiler
     * dessus ni se considérer comme fait. Il doit **revenir**, d'où [Due.RETRY] et non [Due.SKIP] —
     * c'est la seule des trois branches dont l'oubli perd silencieusement une nuit de synchro.
     */
    fun due(autoSync: Boolean, busy: Boolean, lastSyncMs: Long, now: Long): Due = when {
        !autoSync -> Due.SKIP
        busy -> Due.RETRY
        now - lastSyncMs < FRESH_MS -> Due.SKIP
        else -> Due.RUN
    }

    /**
     * L'instant à inscrire dans l'horloge en fin de synchro, ou `null` si elle ne doit pas bouger.
     *
     * **Seule une synchro complète arme l'horloge.** Avant, `OnlineSync.finish` écrivait
     * `lastSyncMs` sur *tous* ses chemins de sortie, échecs compris (serveur injoignable, liste
     * vide, cinq échecs d'affilée, toute `Exception` rattrapée par `sync`). Un échec armait donc
     * [FRESH_MS], et toute reprise **dans les six heures** se refusait elle-même — celle que
     * `SyncJob.onStopJob` fait reprogrammer par `JobScheduler`, par exemple.
     *
     * Ce qui n'est pas conditionné : `lastSyncResult`. Le propriétaire doit continuer de lire
     * qu'une tentative a eu lieu et pourquoi elle a échoué.
     */
    fun stampAfter(complete: Boolean, now: Long): Long? = if (complete) now else null
}
