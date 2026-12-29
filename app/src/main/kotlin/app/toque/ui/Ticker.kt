package app.toque.ui

/**
 * Boucle de rafraîchissement d'un écran (UI-M1, UI-M2, UI-B13), sans dépendance à Android pour être testée.
 *
 * - [stop] l'arrête pour de bon, même appelé depuis le tour en cours (un `a.back()` dans `refresh()`) ;
 * - un nouveau [start] remplace la boucle précédente : jamais deux boucles pour le même écran ;
 * - [pause] / [resume] suivent la visibilité de l'appli (onStop / onStart de l'activité).
 *
 * [post] et [cancel] : `Handler.postDelayed` et `Handler.removeCallbacks` du fil principal.
 */
class Ticker(private val post: (Runnable, Long) -> Unit, private val cancel: (Runnable) -> Unit) {
    private var body: (() -> Unit)? = null
    private var every = 0L
    private var paused = false
    /** Change à chaque start/stop/pause : un tour commencé avant ne se reprogramme pas. */
    private var generation = 0

    private val runner = object : Runnable {
        override fun run() {
            val b = body ?: return
            if (paused) return
            val g = generation
            b()
            if (g == generation) post(this, every)
        }
    }

    val running: Boolean get() = body != null

    fun start(every: Long, firstAfter: Long = every, body: () -> Unit) {
        cancel(runner)
        generation++
        this.body = body
        this.every = every
        if (!paused) post(runner, firstAfter)
    }

    /** Écran caché : la pause est oubliée aussi, pour qu'il reparte normalement s'il est réaffiché plus tard. */
    fun stop() {
        cancel(runner)
        generation++
        body = null
        paused = false
    }

    fun pause() {
        if (paused) return
        cancel(runner)
        generation++
        paused = true
    }

    /** Un tour tout de suite si une boucle attendait, puis au rythme habituel. */
    fun resume() {
        if (!paused) return
        paused = false
        generation++
        if (body != null) { cancel(runner); post(runner, 0) }
    }
}
