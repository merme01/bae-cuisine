package app.toque.core.machine

/**
 * Écran d'accueil du robot : quelle application Android s'ouvre au démarrage.
 *
 * Les deux robots n'ont **aucun bouton matériel** (ni Accueil, ni Retour, ni Récents). Désigner une
 * application d'accueil est donc à la fois ce que demande l'utilisateur (démarrer sur Bae) et le
 * réglage le plus dangereux de l'appareil : une application d'accueil qui ne démarre pas laisse un
 * robot sur lequel on ne peut plus rien toucher.
 *
 * Tout ce qui est décidable sans Android est ici, en fonctions pures et testées :
 * - quelle commande lire / écrire (`cmd package resolve-activity` / `set-home-activity`) ;
 * - comment **lire la réponse** : on ne suppose jamais qu'un `set-home-activity` muet a réussi ;
 * - comment fabriquer une cible, sans jamais écrire un nom de paquet en dur dans le code appelant.
 *
 * Le paquet de l'appli d'origine n'est pas écrit ici : il vient de [BoardModel.stockPackage], donc
 * du robot reconnu, jamais d'une supposition (même discipline que `restore.sh`, tâche 9).
 */
object HomeApp {

    /** Le paquet de Bae, et son activité principale (son manifeste déclare `category.HOME`). */
    const val BAE_PACKAGE = "app.toque"
    const val BAE_COMPONENT = "app.toque/.ui.MainActivity"

    /** Fichier que Bae touche quand son écran est réellement affiché (voir `bae-home.sh`). */
    const val ALIVE_FILE = "bae-alive"

    /** Ce vers quoi HOME se résout en ce moment. */
    enum class Home {
        /** Bae : le robot démarrera sur Bae. */
        BAE,

        /** L'appli de cuisson d'origine : comportement d'usine. */
        STOCK,

        /** `com.android.internal.app.ResolverActivity` : le robot demandera « quelle appli d'accueil ? ». */
        CHOOSER,

        /** Une troisième application : ni Bae, ni l'appli d'origine, ni le sélecteur. */
        OTHER,

        /** Rien de lisible : la commande a échoué, ou l'appareil ne la connaît pas. On ne conclut rien. */
        UNKNOWN,
    }

    /** Ce qu'on peut conclure d'une tentative de changement d'accueil ([verdict]). */
    enum class Verdict {
        /** Accueil demandé, relu, et filet en place quand il le faut. */
        DONE,

        /** L'accueil relu n'est pas celui demandé. */
        HOME_UNCHANGED,

        /** Bae est l'accueil mais le filet anti-enfermement n'est pas là : l'état à ne jamais laisser. */
        NO_GUARD,

        /** Accueil et filet conformes, mais le script a rendu un code d'erreur : on le dit. */
        SCRIPT_ERROR,
    }

    /**
     * Ce qu'on a le droit de conclure. Les trois conditions sont **constatées**, jamais supposées :
     * code de retour du script, accueil relu, présence du filet.
     *
     * Le cas qui justifie cette fonction : un script qui ne dit rien, un accueil qui lit bien `BAE`,
     * et **pas de filet** (dossier `service.d` non inscriptible, `su` d'un autre fournisseur, délai
     * dépassé entre l'écriture de l'accueil et l'installation du filet). Juger sur le seul accueil
     * relu annoncerait une réussite au-dessus du seul état que tout ce dispositif existe pour
     * interdire : Bae accueil sans aucun chemin de retour.
     */
    fun verdict(scriptOk: Boolean, home: Home, wantBae: Boolean, guardInstalled: Boolean): Verdict {
        val wanted = if (wantBae) Home.BAE else Home.STOCK
        if (home != wanted) return Verdict.HOME_UNCHANGED
        if (wantBae && !guardInstalled) return Verdict.NO_GUARD
        if (!scriptOk) return Verdict.SCRIPT_ERROR
        return Verdict.DONE
    }

    /** Commande qui dit quelle application est l'accueil (sortie à passer à [read]). */
    const val RESOLVE_COMMAND =
        "cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME"

    /**
     * Cible pour `set-home-activity` : `paquet/activité`, ou le paquet seul quand l'activité d'accueil
     * n'est pas connue de façon sûre (`set-home-activity` sait alors la chercher lui-même).
     *
     * Renvoie `null` plutôt qu'une cible douteuse : un paquet vide, avec des espaces, ou une activité
     * donnée sans paquet ne produisent **jamais** de commande. Désigner un accueil inexistant, c'est
     * un robot qui démarre sur rien.
     */
    fun target(packageName: String, activity: String? = null): String? {
        val p = packageName.trim()
        if (!PACKAGE_RE.matches(p)) return null
        val a = activity?.trim().orEmpty()
        if (a.isEmpty()) return p
        if (!ACTIVITY_RE.matches(a)) return null
        return "$p/$a"
    }

    /**
     * Noms Java stricts, validés **avant** toute commande root : la cible finit dans
     * `sh set-home.sh … <cible>` et dans `FALLBACK='<cible>'` du filet. Rien qui puisse sortir d'un mot
     * shell (`'`, `;`, `$`, `` ` ``, guillemets, barre oblique inverse, saut de ligne…) ne passe.
     */
    private val PACKAGE_RE = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
    private val ACTIVITY_RE = Regex("\\.?[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)*")

    /**
     * Le filet doit-il être (ré)installé ? Jugé sur l'**état** : Bae est l'accueil et aucun filet entier
     * n'est en place — vide, tronqué ou supprimé (réinstallation de Magisk qui vide `service.d`, coupure
     * secteur). Un accueil illisible ne décide rien.
     */
    fun needsGuardRepair(home: Home, guardInstalled: Boolean): Boolean = home == Home.BAE && !guardInstalled

    /** Commande qui désigne [target] comme accueil. [target] vient de [target], jamais d'une saisie brute. */
    fun setCommand(target: String): String = "cmd package set-home-activity $target"

    /**
     * Lit la sortie de [RESOLVE_COMMAND]. On cherche la **dernière** ligne qui est un nom de
     * composant seul : `--brief` l'écrit seule, mais certaines versions ajoutent avant une ligne
     * `priority=… match=…`, et le sélecteur se présente tantôt `com.android.internal.app/.Resolver…`,
     * tantôt `com.android.internal.app.ResolverActivity`.
     *
     * Le sélecteur est reconnu **en premier** : `ResolverActivity` n'est pas une appli d'accueil, et
     * la prendre pour une réussite ferait croire que le robot démarre sur Bae alors qu'il s'arrêtera
     * sur une question.
     */
    fun read(output: String, stockPackage: String): Home {
        val line = output.lines().map { it.trim() }
            .lastOrNull { it.isNotEmpty() && '.' in it && '=' !in it && it.none { c -> c.isWhitespace() } }
            ?: return Home.UNKNOWN
        val pkg = line.substringBefore('/')
        return when {
            "ResolverActivity" in line -> Home.CHOOSER
            pkg == BAE_PACKAGE -> Home.BAE
            pkg.isNotEmpty() && pkg == stockPackage.trim() -> Home.STOCK
            else -> Home.OTHER
        }
    }
}
