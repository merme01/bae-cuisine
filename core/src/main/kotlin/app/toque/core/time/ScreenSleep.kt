package app.toque.core.time

/**
 * Mise en veille automatique de l'écran du robot : le délai d'Android (`screen_off_timeout`), choisi
 * dans une courte liste. Bae garde de toute façon l'écran allumé pendant un programme, une recette ou
 * sur un bol chaud (`keepScreenOn`) : la veille ne coupe jamais une cuisson.
 *
 * Tout est en secondes, parce qu'Android l'est presque : sur le Smart de référence le réglage valait
 * `0`, qu'Android applique comme son minimum de 10 s (`mMinimumScreenOffTimeoutConfig`). L'afficher
 * en minutes aurait menti.
 */
object ScreenSleep {
    /** Plancher qu'Android impose à tout délai (`config_minimumScreenOffTimeout`, 10 s par défaut). */
    const val ANDROID_MIN_S = 10

    /** Délai posé tant que la personne n'a rien choisi dans Bae (le Smart de référence était à 10 s). */
    const val DEFAULT_S = 300

    /** Délais proposés, du plus court au plus long, en secondes ; 0 = jamais, en dernier. */
    val CHOICES_S = listOf(30, 60, 120, 300, 600, 900, 1800, 0)

    /** Valeur à écrire dans `screen_off_timeout` ; « jamais » = la plus grande qu'Android accepte. */
    fun timeoutMs(seconds: Int): Int = if (seconds <= 0) Int.MAX_VALUE else seconds * 1000

    /** Délai réellement appliqué, en secondes, pour une valeur lue dans Android ; null si la lecture a échoué. */
    fun secondsOf(timeoutMs: Int): Int? = when {
        timeoutMs < 0 -> null
        timeoutMs >= 24 * 3_600_000 -> 0
        else -> maxOf(timeoutMs / 1000, ANDROID_MIN_S)
    }

    /** Durée comparable : « jamais » vaut l'infini. */
    private fun length(seconds: Int): Long = if (seconds <= 0) Long.MAX_VALUE else seconds.toLong()

    /**
     * Choix suivant ([delta] > 0 : plus long) ou précédent (plus court), bornés aux deux bouts de la liste.
     * Une valeur hors liste (réglée hors de Bae, ou le plancher de 10 s d'Android) rejoint son voisin.
     */
    fun step(current: Int, delta: Int): Int {
        val now = length(current)
        return if (delta > 0) CHOICES_S.firstOrNull { length(it) > now } ?: current
        else CHOICES_S.lastOrNull { length(it) < now } ?: current
    }
}
