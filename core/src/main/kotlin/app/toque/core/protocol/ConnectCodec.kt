/*
 * Codec du Monsieur Cuisine Connect : simple façade sur [Mcc], sans changer un octet.
 * Chaque membre délègue à la fonction que le pilotage appelait directement avant, aux
 * mêmes arguments — c'est la condition pour que ce refactor ne change aucun comportement.
 */
package app.toque.core.protocol

object ConnectCodec : BoardCodec {

    override fun encodeTx(
        operation: Operation,
        speed: Int,
        temperatureLevel: Int,
        direction: Direction,
        tare: Boolean,
    ): ByteArray = Mcc.encodeTx(operation, speed, temperatureLevel, direction, tare)

    override fun stopFrame(direction: Direction): ByteArray =
        Mcc.encodeTx(Operation.STOP, 0, 0, direction, false)

    override fun decodeRx(raw: ByteArray): Telemetry = Mcc.decodeRx(raw)

    /** `Mcc.validate` ne lève que [MccProtocolException] : le contrat du validateur est tenu. */
    override fun newRxParser(): MccStreamParser = MccStreamParser(Mcc.RX_SIZE)

    override fun errorMessage(code: Int): String = Mcc.boardErrorMessage(code)
}
