package app.toque.recipes

import app.toque.core.io.SafeFile
import app.toque.core.json.Json
import app.toque.core.json.obj
import app.toque.core.recipes.Novelties
import app.toque.core.recipes.SearchIndex
import java.io.File

/**
 * Nouveautés Lidl gardées sur le robot : règles dans core ([Novelties]), état dans files/nouveautes.json (SafeFile,
 * résistant aux coupures). Écrit par la synchro de nuit (OnlineSync), lu par l'accueil et l'API web : petit fichier
 * lu une fois, puis état en mémoire ; aucune requête SQLite à l'affichage.
 */
class NewRecipes(private val file: File) {
    private val lock = Any()

    @Volatile var state: Novelties = load()
        private set

    private fun load(): Novelties {
        val r = try {
            SafeFile.read(file) { b ->
                val m = Json.parse(String(b, Charsets.UTF_8)) as? Map<*, *> ?: throw IllegalArgumentException("pas un objet JSON")
                Novelties.fromMap(m.obj())
            }
        } catch (e: Exception) {
            null
        }
        return (r as? SafeFile.Loaded.Ok)?.value ?: Novelties()
    }

    fun update(change: (Novelties) -> Novelties) = synchronized(lock) { state = change(state) }

    /** Enregistre l'état (avant l'index de la synchro : une nouveauté n'est jamais perdue par une coupure). */
    fun save(): Exception? = synchronized(lock) {
        try {
            SafeFile.writeText(file, Json.write(state.toMap()))
            null
        } catch (e: Exception) {
            e
        }
    }

    /** Nouveautés à montrer parmi [shown] (catalogue moins ce que le profil écarte), les plus récentes d'abord. */
    fun pick(shown: List<SearchIndex.Entry>, max: Int = Novelties.MAX_SHOWN, now: Long = System.currentTimeMillis()): List<SearchIndex.Entry> =
        state.pick(now, shown, { it.id }, max)
}
