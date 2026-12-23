/*
 * Abstraction du protocole série de la base moteur : le Monsieur Cuisine Connect et le
 * Monsieur Cuisine Smart ne parlent pas la même langue sur le fil, mais le pilotage
 * (MachineController, MachineLoop) ne doit connaître qu'une seule interface.
 *
 * Calquée sur `.reference-toque-smart/BoardCodec.java` (décompilation de Toque 0.15.0),
 * qui fait autorité pour la forme de l'interface.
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

    /** Message lisible pour un code d'erreur remonté par cette base. */
    fun errorMessage(code: Int): String

    /**
     * La température mesurée est-elle exploitable. Le Smart renvoie 0 °C quand il ne chauffe
     * pas, même avec un contenu brûlant : à faux, une température inconnue ou nulle ne vaut
     * jamais « froid » (cf. `Safety`).
     */
    val temperatureReliable: Boolean

    /** La base n'accepte la remise à zéro de la balance qu'à l'arrêt complet. */
    val tareOnlyAtRest: Boolean

    /** Temps à laisser à la base après un arrêt avant de considérer son état comme établi. */
    val stopSettleMs: Long

    // ------------------------------------------------------------------ températures

    /** Niveau de température -> °C, selon la table de cette base. */
    fun celsiusForLevel(level: Int): Int

    /** Niveau exact pour une température de la table, sinon -1. */
    fun levelForCelsius(celsius: Int): Int

    /** Niveau le plus proche sans dépasser la température demandée. */
    fun levelAtMost(celsius: Int): Int
}
