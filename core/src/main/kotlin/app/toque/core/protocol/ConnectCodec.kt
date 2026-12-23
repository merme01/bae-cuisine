/*
 * Codec du Monsieur Cuisine Connect : simple façade sur [Mcc], sans changer un octet.
 * Cf. `.reference-toque-smart/ConnectCodec.java`.
 */
package app.toque.core.protocol

object ConnectCodec : BoardCodec {

    /** Le Connect n'a aucun réglage propre au Smart : les lui passer est une erreur de programmation. */
    private fun requireConnectOnly(program: BoardProgram?, smartTemperatureLevel: Int?, exactCelsius: Int?) {
        require(program == null && smartTemperatureLevel == null && exactCelsius == null) {
            "réglage propre au Monsieur Cuisine Smart"
        }
    }

    override fun encodeTx(
        operation: Operation,
        speed: Int,
        temperatureLevel: Int,
        direction: Direction,
        tare: Boolean,
        // Le Connect ne porte pas la durée sur le fil : le minuteur reste dans l'application.
        durationSeconds: Int,
        program: BoardProgram?,
        smartTemperatureLevel: Int?,
        exactCelsius: Int?,
    ): ByteArray {
        requireConnectOnly(program, smartTemperatureLevel, exactCelsius)
        return Mcc.encodeTx(operation, speed, temperatureLevel, direction, tare)
    }

    override fun stopFrame(direction: Direction): ByteArray =
        Mcc.encodeTx(Operation.STOP, 0, 0, direction, false)

    override fun decodeRx(raw: ByteArray): Telemetry = Mcc.decodeRx(raw)

    /** `Mcc.validate` ne lève que [MccProtocolException] : le contrat du validateur est tenu. */
    override fun newRxParser(): MccStreamParser = MccStreamParser(Mcc.RX_SIZE)

    /** Toutes les opérations du protocole viennent du Connect. */
    override fun supports(operation: Operation): Boolean = true

    override fun accepts(
        operation: Operation,
        speed: Int,
        temperatureLevel: Int,
        direction: Direction,
        program: BoardProgram?,
        smartTemperatureLevel: Int?,
        exactCelsius: Int?,
    ): Boolean = supports(operation) &&
        speed in 0..10 &&
        temperatureLevel in 0..19 &&
        program == null && smartTemperatureLevel == null && exactCelsius == null

    override fun errorMessage(code: Int): String = Mcc.boardErrorMessage(code)

    override val temperatureReliable: Boolean get() = true
    override val tareOnlyAtRest: Boolean get() = false
    override val stopSettleMs: Long get() = 0

    override fun celsiusForLevel(level: Int): Int = Mcc.celsiusForLevel(level)
    override fun levelForCelsius(celsius: Int): Int = Mcc.levelForCelsius(celsius)
    override fun levelAtMost(celsius: Int): Int = Mcc.levelAtMost(celsius)
}
