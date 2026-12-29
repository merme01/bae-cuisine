package app.toque.core.recipes

/**
 * Marque « réglage à vérifier » ([Step.needsReview]) d'une recette perso enregistrée depuis un brouillon (écran
 * Créer du robot, appli web, `/api/recipes`).
 *
 * Règle : un réglage importé (Cookomix, recette collée, recette Lidl copiée…) reste à vérifier tant que l'utilisateur
 * ne l'a pas explicitement validé ou modifié à la main ; un réglage saisi à la main est vérifié. Un simple
 * ré-enregistrement ne retire jamais une marque : sans indication, une étape garde celle d'un réglage identique de la
 * version précédente (le réglage compte, pas la place de l'étape ni son texte).
 */
object ReviewMarks {
    /**
     * Étape reçue d'un brouillon : [asked] le brouillon la marque à vérifier (réglage importé) ; [reviewed]
     * l'utilisateur l'a validée explicitement (« J'ai vérifié ce réglage ») ou en a modifié le réglage.
     */
    class Incoming(val step: Step, val asked: Boolean = false, val reviewed: Boolean = false)

    fun resolve(previous: Recipe?, incoming: List<Incoming>): List<Step> {
        // réglages marqués de la version précédente, consommés un par un (deux étapes identiques, une seule marquée)
        val pool = previous?.steps?.filter { it.needsReview && it.machine != null }?.mapNotNull { it.machine }?.toMutableList() ?: ArrayList()
        return incoming.map { x ->
            val m = x.step.machine
            val inherited = m != null && pool.remove(m)
            x.step.copy(needsReview = m != null && !x.reviewed && (x.asked || inherited))
        }
    }

    /**
     * Brouillon du robot : marque d'une étape après sa fenêtre d'édition. [marked] avant ; [before] et [after] le
     * réglage avant et après ; [validated] « J'ai vérifié ce réglage ». Modifier ou retirer le réglage le vérifie.
     */
    fun afterEdit(marked: Boolean, before: StepMachine?, after: StepMachine?, validated: Boolean): Boolean =
        marked && !validated && after != null && after == before
}
