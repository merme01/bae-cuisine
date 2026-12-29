/*
 * Abstraction du protocole série de la base moteur : le Monsieur Cuisine Connect et le
 * Monsieur Cuisine Smart ne parlent pas la même langue sur le fil, mais le pilotage
 * (MachineController, MachineLoop) ne doit connaître qu'une seule interface.
 *
 * Calquée sur la décompilation de Toque 0.15.0, qui fait autorité
 * pour la forme de l'interface.
 */
package app.toque.core.protocol

/**
 * Programme imposé par la base, avec ses réglages figés (vitesse, sens, température).
 * Seul le Smart en a ; la table est fournie par `SmartProgram`. Marqueur ici pour que
 * l'interface reste indépendante du protocole : le Connect ignore ce paramètre.
 */
interface BoardProgram

/**
 * Codec d'une base moteur : encode les commandes, décode les états, et décrit ce que la
 * base sait faire.
 *
 * Les paramètres `program`, `smartTemperatureLevel` et `exactCelsius` sont optionnels et
 * propres au Smart ; un codec qui ne les connaît pas les refuse au lieu de les ignorer en
 * silence (cf. [ConnectCodec]).
 */
interface BoardCodec {

    // ------------------------------------------------------------------ émission

    /**
     * Encode une trame de commande. Lève [IllegalArgumentException] avec un motif lisible
     * quand le réglage est hors plage ou refusé par la base, jamais de correction silencieuse.
     *
     * [durationSeconds] n'est utile qu'aux bases qui portent la durée sur le fil (le Smart) ;
     * le Connect la laisse au minuteur de l'application.
     */
    fun encodeTx(
        operation: Operation = Operation.STOP,
        speed: Int = 0,
        temperatureLevel: Int = 0,
        direction: Direction = Direction.CLOCKWISE,
        tare: Boolean = false,
        durationSeconds: Int = 0,
        program: BoardProgram? = null,
        smartTemperatureLevel: Int? = null,
        exactCelsius: Int? = null,
    ): ByteArray

    /** Trame d'arrêt immédiate (fermeture, plantage), sans rien changer d'autre. */
    fun stopFrame(direction: Direction): ByteArray

    // ------------------------------------------------------------------ réception

    /**
     * Décode une trame d'état. Lève [MccProtocolException] si la trame est invalide.
     */
    fun decodeRx(raw: ByteArray): Telemetry

    /**
     * Découpeur de flux pour les trames reçues de cette base.
     *
     * **Contrat du validateur** : il ne doit lever que [MccProtocolException] pour refuser une
     * trame. [MccStreamParser] ne rattrape qu'elle ; toute autre exception traverse `feed` en
     * laissant le tampon plein, et chaque appel suivant le fait déborder jusqu'à `reset()`.
     */
    fun newRxParser(): MccStreamParser

    // ------------------------------------------------------------------ capacités

    /** L'opération existe-t-elle sur cette base. */
    fun supports(operation: Operation): Boolean

    /** Le réglage serait-il accepté par [encodeTx] (même règles, sans encoder). */
    fun accepts(
        operation: Operation,
        speed: Int,
        temperatureLevel: Int,
        direction: Direction,
        program: BoardProgram? = null,
        smartTemperatureLevel: Int? = null,
        exactCelsius: Int? = null,
    ): Boolean

    /**
     * Programmes imposés que cette base propose pour [operation], dans l'ordre de sa table.
     *
     * C'est par là que passe une phase que la base n'accepte pas en réglage libre : sa table de
     * programmes en fige la vitesse, le sens et la température, et [accepts] n'accorde cette phase
     * qu'avec le programme qui la décrit (cf. `BoardOffer.forBoard`). Vide sur une base sans table de
     * programmes ; [accepts] y reste seul juge, comme partout ailleurs.
     */
    fun programsFor(operation: Operation): List<BoardProgram>

    /** Message lisible pour un code d'erreur remonté par cette base. */
    fun errorMessage(code: Int): String

    /** Vitesse maximale, en niveaux de l'application (le Smart la double en demi-pas sur le fil). */
    val maxSpeed: Int

    /**
     * Nombre de niveaux de la table de température **vue de l'application**, c'est-à-dire des valeurs
     * admises par `Setting.temperatureLevel` : [celsiusForLevel] accepte `0 until` cette valeur.
     * La table propre au fil peut en compter davantage (le Smart ajoute 40 °C) sans que
     * l'application sache la désigner : cela passe par `smartTemperatureLevel`.
     */
    val temperatureLevelCount: Int

    /**
     * Degrés que la base sait tenir, dans l'ordre croissant, 0 (sans chauffe) compris : la table
     * **du fil**, qui peut compter un cran de plus que celle de l'application (le Smart ajoute
     * 40 °C). [temperatureLevelCount] indexe la table de l'application, celle-ci celle de la base ;
     * c'est `BoardOffer.withTemperature` qui fait le pont entre les deux.
     *
     * Une **liste**, et non le tableau des constantes : `ConnectCodec` et `SmartCodec` le rendent
     * depuis `Mcc.TEMPERATURE_LEVELS` / `Smart.TEMPERATURE_LEVELS`, et un `IntArray` rendu tel quel
     * laissait n'importe quel appelant réécrire la table de température de la base elle-même.
     */
    val boardTemperaturesC: List<Int>

    /**
     * La température mesurée est-elle exploitable. Le Smart renvoie 0 °C quand il ne chauffe
     * pas, même avec un contenu brûlant : à faux, une température inconnue ou nulle ne vaut
     * jamais « froid » (cf. `Safety`).
     */
    val temperatureReliable: Boolean

    /** La base n'accepte la remise à zéro de la balance qu'à l'arrêt complet. */
    val tareOnlyAtRest: Boolean

    /**
     * La balance renvoie un poids **brut**, bol compris, et non un poids déjà taré bol posé.
     *
     * Le Connect est taré par sa base (bol posé ≈ 0 g, et le poids part à −1600/−1700 g quand on le
     * retire) ; le Smart annonce le bol lui-même (relevé sur le robot : bol vide ≈ 2 kg). À vrai, tous
     * les seuils absolus de l'application (chauffe à vide, surcharge) seraient faussés : le contrôleur
     * retranche donc une **référence de bol vide**, et tant qu'elle est inconnue le poids net n'est pas
     * annoncé (cf. `Snapshot.weightKnown`).
     */
    val scaleIsGross: Boolean

    /** Temps à laisser à la base après un arrêt avant de considérer son état comme établi. */
    val stopSettleMs: Long

    /**
     * Pause après chaque trame STOP écrite par le pont série quand l'application disparaît, ou 0 pour
     * les enchaîner (cf. `RootSerialTransport.bridgeScript`).
     */
    val stopGapMs: Long

    // ------------------------------------------------------------------ températures

    /** Niveau de température -> °C, selon la table de cette base. */
    fun celsiusForLevel(level: Int): Int

    /** Niveau exact pour une température de la table, sinon -1. */
    fun levelForCelsius(celsius: Int): Int

    /** Niveau le plus proche sans dépasser la température demandée. */
    fun levelAtMost(celsius: Int): Int
}
