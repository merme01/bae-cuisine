package app.toque.core.update

/**
 * Filtre de compilation ART de l'appli : lecture, décision, et garde d'un seul essai par démarrage.
 * Sans Android, pour être testable ; l'appelant Android est `app.toque.update.DexCheck`.
 *
 * Pourquoi ce contrôle existe : Android 8.1 installe avec le filtre `quicken` (propriété
 * `pm.dexopt.install`) et, sous ce filtre, l'interpréteur du MT8167 rend `null` pour des constantes de
 * texte pourtant présentes dans le dex — mesuré sur le robot, même APK, `Réglages` plante sous
 * `quicken` et s'ouvre sous `speed`. Le défaut ne tient à aucun site d'appel : il est apparu dans une
 * méthode de 2 893 unités de code comme dans une de 63, à deux instructions du `const-string`. **Tout
 * texte constant de l'appli est donc concerné**, et aucune forme de code ne s'en protège.
 * `tools\install-robot.ps1` et le script root de la mise à jour forcent déjà `speed`, mais ils ne
 * couvrent que nos deux chemins : un robot réinstallé autrement repart en `quicken`. D'où ce contrôle.
 */
object DexFilter {
    /** Le seul filtre sûr. `speed-profile` ne compte pas : il laisse quickené tout ce qui n'est pas profilé. */
    const val SPEED = "speed"

    /**
     * Android à partir duquel il y a quelque chose à contrôler : `cmd package compile` et le filtre par
     * opération (`pm.dexopt.install`) datent d'Android 7 (API 24). En deçà — le Connect, Android 6, API 23 —
     * tout est compilé en natif à l'installation : il n'y a ni filtre à lire, ni commande pour le changer.
     * Ici plutôt que dans `DexCheck` pour qu'un essai de `:core` puisse lire la valeur elle-même ; c'est sur
     * cette constante que repose la contrainte globale 3 (aucun changement de comportement sur le Connect).
     */
    const val SDK_MIN = 24

    /** Lit l'état dexopt de [pkg]. Filtré sur l'appareil : le vidage entier fait des milliers de lignes. */
    fun read(pkg: String): String = "dumpsys package ${quote(pkg)} | grep compilation_filter"

    private fun quote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    private val FILTER = Regex("""compilation_filter=([A-Za-z0-9-]+)""")

    /** Les filtres cités par [dump], un par jeu d'instructions (`arm`, `arm64`…). */
    fun filters(dump: String): List<String> = FILTER.findAll(dump).map { it.groupValues[1] }.toList()

    /**
     * Faut-il recompiler ? Oui dès qu'un jeu d'instructions n'est pas en [SPEED].
     * Non quand [dump] ne cite aucun filtre — `any` sur une liste vide est faux. Ce n'est pas ce qui protège
     * la production : `DexCheck` teste [filters] vide avant d'appeler cette fonction, parce qu'il a une ligne
     * de journal à écrire dans ce cas (« filtre illisible »). C'est ici une cohérence de la décision pure,
     * pas une garde ; la garde de production est la sortie anticipée de `DexCheck`.
     */
    fun needsCompile(dump: String): Boolean = filters(dump).any { it != SPEED }

    /**
     * Même démarrage du robot que l'essai enregistré ? [bootInstant] est l'instant du démarrage vu par
     * l'appelant (`System.currentTimeMillis() - SystemClock.elapsedRealtime()`) : constant à la dérive près
     * tant que le robot ne redémarre pas, donc un essai par démarrage et jamais de boucle de reprise.
     * La tolérance absorbe cette dérive. Une mise à l'heure (TimeSync) déplace l'instant, dans les deux sens :
     * elle peut valoir un essai de plus (13 s, et seulement tant que le filtre n'est pas [SPEED]) comme faire
     * passer un démarrage neuf pour celui déjà essayé et sauter son contrôle — de même qu'un redémarrage
     * survenu moins de [toleranceMs] après le précédent essai. Les deux écarts sont sans danger : au pire un
     * démarrage de plus en `quicken`, que le démarrage suivant rattrape.
     */
    fun sameBoot(stored: Long, bootInstant: Long, toleranceMs: Long = 60_000): Boolean =
        stored != 0L && Math.abs(stored - bootInstant) < toleranceMs
}
