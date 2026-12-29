package app.toque.ui

/**
 * Accord donné à une question posée **pendant** un appui maintenu (« Turbo quand même ») : il ne lance rien,
 * puisque le doigt a quitté le bouton pour répondre et qu'un geste parti sans appui tenu ne s'arrêterait plus
 * en relâchant (homme mort). Il vaut pour le **prochain** appui maintenu seulement, dans les [validMs] qui
 * suivent ; [take] le consomme, qu'il serve ou non.
 */
class HoldConsent(private val validMs: Long = 30_000, private val clock: () -> Long) {
    private var givenAt: Long? = null

    fun give() { givenAt = clock() }

    fun clear() { givenAt = null }

    fun take(): Boolean {
        val g = givenAt ?: return false
        givenAt = null
        return clock() - g in 0..validMs
    }
}
