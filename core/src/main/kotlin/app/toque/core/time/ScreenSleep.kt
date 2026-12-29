package app.toque.core.time

/**
 * Mise en veille automatique de l'écran du robot : le délai d'Android (`screen_off_timeout`), choisi
 * dans une courte liste. Bae garde de toute façon l'écran allumé pendant un programme, une recette ou
 * sur un bol chaud (`keepScreenOn`) : la veille ne coupe jamais une cuisson.
 */
object ScreenSleep {
    /** Minutes proposées ; 0 = jamais. */
    val CHOICES_MIN = listOf(0, 1, 2, 5, 10, 15, 30)

    /** Valeur à écrire dans `screen_off_timeout` ; « jamais » = la plus grande qu'Android accepte. */
    fun timeoutMs(minutes: Int): Int = if (minutes <= 0) Int.MAX_VALUE else minutes * 60_000

    /** Minutes affichées pour une valeur lue dans Android ; null si la lecture a échoué. */
    fun minutesOf(timeoutMs: Int): Int? = when {
        timeoutMs < 0 -> null
        timeoutMs >= 24 * 3_600_000 -> 0
        else -> ((timeoutMs + 59_999) / 60_000).coerceAtLeast(1)
    }

    /** Choix suivant ([delta] > 0) ou précédent dans la liste ; une valeur hors liste rejoint son voisin. */
    fun step(current: Int, delta: Int): Int =
        if (delta > 0) CHOICES_MIN.firstOrNull { it > current } ?: CHOICES_MIN.last()
        else CHOICES_MIN.lastOrNull { it < current } ?: CHOICES_MIN.first()
}
