/*
 * Abstraction du protocole série de la base moteur : le pilotage (MachineController,
 * MachineLoop) ne connaît qu'une interface, et le protocole du Monsieur Cuisine Connect
 * vit derrière elle, dans ConnectCodec.
 *
 * L'interface est volontairement réduite à ce que le pilotage consomme réellement. Une base
 * qui aurait besoin de plus — une durée portée sur le fil, une table de températures qui lui
 * est propre, un programme imposé par la carte — ajoutera ce qu'il lui faut avec le code qui
 * l'utilise : une interface dont des membres n'ont aucun appelant ne peut pas se vérifier.
 */
package app.toque.core.protocol

/**
 * Codec d'une base moteur : encode les commandes, décode les états.
 *
 * Toute exception de refus est levée par l'implémentation, jamais corrigée en silence :
 * un réglage hors plage doit s'entendre, pas s'arrondir.
 */
interface BoardCodec {

    // ------------------------------------------------------------------ émission

    /**
     * Encode une trame de commande. Lève [IllegalArgumentException] avec un motif lisible
     * quand le réglage est hors plage ou refusé par la base, jamais de correction silencieuse.
     */
    fun encodeTx(
        operation: Operation = Operation.STOP,
        speed: Int = 0,
        temperatureLevel: Int = 0,
        direction: Direction = Direction.CLOCKWISE,
        tare: Boolean = false,
    ): ByteArray

    /** Trame d'arrêt immédiate (fermeture, plantage), sans rien changer d'autre. */
    fun stopFrame(direction: Direction): ByteArray

    // ------------------------------------------------------------------ réception

    /** Décode une trame d'état. Lève [MccProtocolException] si la trame est invalide. */
    fun decodeRx(raw: ByteArray): Telemetry

    /**
     * Découpeur de flux pour les trames reçues de cette base.
     *
     * **Contrat du validateur** : il ne doit lever que [MccProtocolException] pour refuser une
     * trame. [MccStreamParser] ne rattrape qu'elle ; toute autre exception traverse `feed` en
     * laissant le tampon plein, et chaque appel suivant le fait déborder jusqu'à `reset()`.
     */
    fun newRxParser(): MccStreamParser

    /** Message lisible pour un code d'erreur remonté par cette base. */
    fun errorMessage(code: Int): String
}
