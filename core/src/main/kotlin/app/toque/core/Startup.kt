package app.toque.core

/**
 * Enchaînement d'étapes **indépendantes** de démarrage.
 *
 * Pourquoi ce détour pour trois appels alignés : au démarrage du robot, `BootReceiver` arme la
 * synchro nocturne, démarre le service de pilotage, puis ouvre Bae. Écrites à la file, une
 * exception sur la première emporte toutes les suivantes — et c'est exactement ce qui s'est
 * produit sur le Smart : `startService` interdit en arrière-plan depuis Android 8 a fait sauter
 * le receveur entier, donc aussi l'ouverture automatique de Bae, demandée par le propriétaire.
 * Le défaut est resté invisible pendant tout le portage parce que rien ne distinguait « l'étape 3
 * n'a pas eu lieu » de « l'étape 3 n'était pas demandée ».
 *
 * La règle tenue ici : chaque étape est tentée, **aucun échec n'est tu**. On ne rattrape pas
 * l'exception pour la faire disparaître, on la rattrape pour que les étapes suivantes aient lieu
 * et on la rapporte nommément à [report].
 *
 * Les échecs sont rapportés **après** que toutes les étapes ont été tentées, et non au moment où
 * ils surviennent : si c'est le journal lui-même qui est en panne (disque plein, processus sans
 * droit d'écriture), un rapport immédiat redeviendrait ce qu'on cherche à supprimer, une
 * exception qui emporte la suite du démarrage.
 */
object Startup {

    /** Une étape qui a échoué : son nom, tel qu'il sera lu dans le journal, et sa cause. */
    data class Failure(val name: String, val error: Throwable)

    /**
     * Exécute [steps] dans l'ordre, chacune isolée de l'échec des autres, puis passe chaque échec
     * à [report]. Renvoie la liste des échecs, dans l'ordre des étapes (vide = démarrage complet).
     */
    fun runSteps(steps: List<Pair<String, () -> Unit>>, report: (Failure) -> Unit = {}): List<Failure> {
        val failures = ArrayList<Failure>()
        for ((name, body) in steps) {
            try {
                body()
            } catch (t: Throwable) {
                failures += Failure(name, t)
            }
        }
        for (f in failures) report(f)
        return failures
    }
}
