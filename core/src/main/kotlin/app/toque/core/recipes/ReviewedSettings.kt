package app.toque.core.recipes

import app.toque.core.io.SafeFile
import app.toque.core.json.Json
import app.toque.core.json.list
import app.toque.core.json.obj
import java.io.File

/** Réglage marqué « à vérifier » ([Step.needsReview]) et pas encore vérifié : place dans la recette, texte, réglage, empreinte. */
class ToCheck(val index: Int, val text: String, val machine: StepMachine, val print: String)

/**
 * Réglages importés que l'utilisateur a vérifiés, retenus PAR RECETTE (les recettes Lidl sont écrites pour le
 * Monsieur Cuisine Connect : chaque réglage est marqué, et le robot du propriétaire est un Smart).
 *
 * Clé d'une vérification : id de la recette + [print] du réglage (tout ce qui part au moteur). L'index de l'étape n'en
 * fait PAS partie : la synchro Lidl insère ou retire des étapes sans réglage (astuces, texte), ce qui décale les index
 * sans rien changer à ce que fait le moteur ; un réglage modifié change d'empreinte et redevient à vérifier, où qu'il
 * soit. Deux étapes au réglage identique de la même recette sont vérifiées ensemble : c'est la même commande moteur.
 *
 * Gardé à part de la recette (la synchro de nuit et le catalogue préparé réécrivent les recettes Lidl). Borné :
 * [MAX_RECIPES] recettes, les plus récemment vérifiées, et [MAX_PER_RECIPE] réglages chacune. Les vérifications d'une
 * recette supprimée restent jusqu'à ce que la borne les pousse dehors : sans effet (l'id ne revient pas, ou revient avec
 * les mêmes réglages déjà vus), et la fiche Lidl qui revient au catalogue n'a pas à être revérifiée.
 */
data class ReviewedSettings(
    /** Recette → empreintes vérifiées ; ordre = de la vérification la plus ancienne à la plus récente. */
    val byRecipe: Map<String, Set<String>> = emptyMap(),
) {
    fun isVerified(id: String, m: StepMachine): Boolean = byRecipe[id]?.contains(print(m)) == true

    /** Réglages marqués de [steps] (dans l'ordre de la recette) qui restent à vérifier. */
    fun <S> pending(id: String, steps: List<S>, text: (S) -> String, machine: (S) -> StepMachine?, marked: (S) -> Boolean): List<ToCheck> {
        val done = byRecipe[id] ?: emptySet()
        val out = ArrayList<ToCheck>()
        steps.forEachIndexed { i, s ->
            val m = machine(s)
            if (m != null && marked(s)) {
                val p = print(m)
                if (p !in done) out += ToCheck(i, text(s), m, p)
            }
        }
        return out
    }

    fun pending(r: Recipe): List<ToCheck> = pending(r.id, r.steps, { it.text }, { it.machine }, { it.needsReview })

    /** [prints] vérifiés pour la recette [id] : elle devient la plus récente ; bornes appliquées. */
    fun with(id: String, prints: Collection<String>): ReviewedSettings {
        val add = prints.filter { it.isNotEmpty() && it.length <= MAX_PRINT }
        if (id.isEmpty() || add.isEmpty()) return this
        val set = LinkedHashSet(byRecipe[id] ?: emptySet())
        for (p in add) { set.remove(p); set.add(p) }
        val next = LinkedHashMap(byRecipe)
        next.remove(id)
        next[id] = set.toList().takeLast(MAX_PER_RECIPE).toCollection(LinkedHashSet())
        return ReviewedSettings(bounded(next))
    }

    fun without(id: String): ReviewedSettings = if (id !in byRecipe) this else ReviewedSettings(LinkedHashMap(byRecipe).apply { remove(id) })

    fun toMap(): Map<String, Any?> = linkedMapOf(
        "v" to 1,
        "recipes" to byRecipe.map { (id, p) -> linkedMapOf("id" to id, "prints" to p.toList()) },
    )

    companion object {
        const val MAX_RECIPES = 400
        /** Plus que les étapes d'une recette (40 pour une recette créée, une trentaine pour les plus longues de Lidl). */
        const val MAX_PER_RECIPE = 80
        const val MAX_PRINT = 80

        /**
         * Empreinte d'un réglage : programme, durée, vitesse, température, sens inverse, accessoire, impulsions — tout
         * ce que [StepMachine.toJob] et le Turbo envoient au moteur, même ce qu'un programme ignore (plus strict).
         * Même forme dans tools/web-dev/autonomie.js (settingPrint).
         */
        fun print(m: StepMachine): String = listOf(
            m.program.key, m.seconds, m.speed, m.tempC, if (m.reverse) 1 else 0, m.accessory.name.lowercase(), m.pulses,
        ).joinToString("/")

        private fun bounded(m: LinkedHashMap<String, Set<String>>): Map<String, Set<String>> {
            val it = m.keys.iterator()
            while (m.size > MAX_RECIPES && it.hasNext()) { it.next(); it.remove() }
            return m
        }

        /** Relecture tolérante : entrées illisibles ignorées, jamais d'exception. */
        fun fromMap(m: Map<String, Any?>): ReviewedSettings {
            val out = LinkedHashMap<String, Set<String>>()
            for (x in m["recipes"].list()) {
                val e = (x as? Map<*, *>)?.obj() ?: continue
                val id = e["id"] as? String ?: continue
                if (id.isEmpty()) continue
                val prints = e["prints"].list().filterIsInstance<String>().filter { it.isNotEmpty() && it.length <= MAX_PRINT }
                if (prints.isEmpty()) continue
                out.remove(id)
                out[id] = prints.takeLast(MAX_PER_RECIPE).toCollection(LinkedHashSet())
            }
            return ReviewedSettings(bounded(out))
        }
    }
}

/**
 * Les vérifications du robot : état en mémoire, gardé dans [file] (SafeFile : résiste aux coupures, un fichier abîmé
 * est mis de côté et lu comme vide). [file] null : en mémoire seulement (tests). Chaque enregistrement est noté au
 * journal par [journal] (recette, nombre de réglages, origine). Partagé par le moteur de cuisson (`/api/cook`, bouton
 * Lancer, reprise) et le pas à pas (« J'ai vérifié ce réglage »).
 */
class ReviewBook(private val file: File?, private val journal: (String) -> Unit = {}) {
    private val lock = Any()

    @Volatile var state: ReviewedSettings = load()
        private set

    private fun load(): ReviewedSettings {
        val f = file ?: return ReviewedSettings()
        val r = try {
            SafeFile.read(f) { b ->
                val m = Json.parse(String(b, Charsets.UTF_8)) as? Map<*, *> ?: throw IllegalArgumentException("pas un objet JSON")
                ReviewedSettings.fromMap(m.obj())
            }
        } catch (e: Exception) {
            SafeFile.Loaded.Broken(e)
        }
        return when (r) {
            is SafeFile.Loaded.Ok -> r.value
            is SafeFile.Loaded.Broken -> { journal("vérifications : fichier illisible (${r.cause}), reparties de zéro"); ReviewedSettings() }
            else -> ReviewedSettings()
        }
    }

    fun pending(r: Recipe): List<ToCheck> = state.pending(r)

    fun isVerified(id: String, m: StepMachine): Boolean = state.isVerified(id, m)

    fun hasAny(id: String): Boolean = state.byRecipe.containsKey(id)

    /** Enregistre la vérification de [prints] (ceux que l'utilisateur a vus) ; nombre de réglages enregistrés. [from] : robot, téléphone. */
    fun record(id: String, title: String, prints: Collection<String>, from: String): Int = synchronized(lock) {
        val valid = prints.filter { it.isNotEmpty() && it.length <= ReviewedSettings.MAX_PRINT }.toSet()
        if (id.isEmpty() || valid.isEmpty()) return 0
        state = state.with(id, valid)
        save()
        val n = valid.size
        val x = if (n > 1) "s" else ""
        journal("réglage$x vérifié$x : « ${title.take(80)} » ($id), $n réglage$x, depuis le $from")
        n
    }

    /** « Revérifier les réglages » : la recette redevient à vérifier. */
    fun forget(id: String, from: String): Boolean = synchronized(lock) {
        if (id !in state.byRecipe) return false
        state = state.without(id)
        save()
        journal("vérifications oubliées : $id (depuis le $from)")
        true
    }

    /** Efface toutes les vérifications ; nombre de recettes concernées. */
    fun clear(from: String): Int = synchronized(lock) {
        val n = state.byRecipe.size
        if (n == 0) return 0
        state = ReviewedSettings()
        save()
        journal("toutes les vérifications oubliées : $n recette${if (n > 1) "s" else ""} (depuis le $from)")
        n
    }

    private fun save() {
        val f = file ?: return
        try {
            SafeFile.writeText(f, Json.write(state.toMap()))
        } catch (e: Exception) {
            journal("vérifications : enregistrement impossible ($e), gardées en mémoire")
        }
    }
}
