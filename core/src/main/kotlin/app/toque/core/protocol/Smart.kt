/*
 * Primitives du protocole série de la base moteur du Monsieur Cuisine Smart (SKMS 1200) :
 * construction et contrôle des trames, sans aucun état.
 *
 * Calquées sur la décompilation de Toque 0.15.0 (Smart.java), recoupées avec
 * des trames relevées sur un vrai robot (firmware de base 3090) : cf. `SmartProtocolTest`.
 *
 * Trames : début 0xAA, longueur gros-boutiste sur 2 octets (taille - 1), en-tête de 4 octets,
 * somme de contrôle en dernier octet (octets 1 à taille - 2, le début n'est pas compté).
 */
package app.toque.core.protocol

object Smart {
    const val TX_SIZE = 38
    const val TURBO_SIZE = 35
    const val RX_SIZE = 53

    /** Premier octet de toute trame, dans les deux sens. */
    const val START = 0xAA

    /** Octet 8, identique dans les commandes et les états. */
    private const val FRAME_TYPE = 0x08

    /** Numéro de séquence que l'appli d'origine n'émet jamais (raison inconnue). */
    private const val SKIPPED_SEQUENCE = 102

    /** Octets 3 à 6 d'une commande. */
    val TX_HEADER: IntArray = intArrayOf(0x02, 0x4F, 0x42, 0x00)

    /** Octets 3 à 6 d'un état. */
    val RX_HEADER: IntArray = intArrayOf(0x01, 0x0F, 0x00, 0x00)

    /** Niveau de température (0..20) -> °C. Un cran de plus que le Connect : 40 °C. */
    val TEMPERATURE_LEVELS: IntArray = intArrayOf(
        0, 37, 40, 45, 50, 55, 60, 65, 70, 75, 80,
        85, 90, 95, 100, 105, 110, 115, 120, 125, 130,
    )

    /** Somme sur 8 bits des octets 1 à [end] - 1. */
    fun checksum(bytes: ByteArray, end: Int): Int {
        var total = 0
        for (i in 1 until end) total = (total + (bytes[i].toInt() and 0xFF)) and 0xFF
        return total
    }

    /**
     * Commande de 38 octets. Refuse les valeurs hors plage au lieu de les remplacer.
     *
     * [speedHalfSteps] est la vitesse en demi-pas (niveau x 2). [celsius] est la température exacte
     * des programmes de la base, à 0 en cuisson manuelle où seul [temperatureLevel] compte.
     */
    fun buildTx(
        sequence: Int,
        command: Int = 2,
        temperatureLevel: Int = 0,
        speedHalfSteps: Int = 0,
        reverse: Boolean = false,
        function: Int = 0,
        tare: Boolean = false,
        hours: Int = 0,
        minutes: Int = 0,
        seconds: Int = 0,
        celsius: Int = 0,
    ): ByteArray {
        require(sequence in 0..255) { "séquence hors plage" }
        require(command in 1..3) { "commande non autorisée" }
        require(temperatureLevel in 0..20) { "niveau de température hors plage 0..20" }
        require(celsius in 0..130) { "température en °C hors plage 0..130" }
        require(speedHalfSteps in 0..20) { "vitesse hors plage 0..20 (demi-pas)" }
        require(function in 0..15) { "fonction hors plage" }
        require(hours in 0..99 && minutes in 0..59 && seconds in 0..59) { "durée hors plage" }
        val raw = emptyTx(TX_SIZE, sequence, command)
        raw[10] = temperatureLevel.toByte()
        raw[12] = celsius.toByte()
        raw[16] = speedHalfSteps.toByte()
        raw[17] = (if (reverse) 1 else 0).toByte()
        raw[19] = function.toByte()
        raw[21] = (if (tare) 1 else 0).toByte()
        raw[25] = hours.toByte()
        raw[26] = minutes.toByte()
        raw[27] = seconds.toByte()
        return seal(raw)
    }

    /**
     * Commande Turbo : une trame à part, plus courte (35 octets), aux valeurs fixes reprises telles
     * quelles de l'appli d'origine.
     */
    fun buildTurbo(sequence: Int): ByteArray {
        require(sequence in 0..255) { "séquence hors plage" }
        val raw = emptyTx(TURBO_SIZE, sequence, 2)
        raw[18] = 10
        raw[19] = 0xC6.toByte()
        raw[27] = 5
        raw[33] = 6
        return seal(raw)
    }

    /** Début, longueur, en-tête, séquence, type et commande ; le reste à zéro. */
    private fun emptyTx(size: Int, sequence: Int, command: Int): ByteArray {
        val raw = ByteArray(size)
        raw[0] = START.toByte()
        raw[2] = (size - 1).toByte() // octet 1 (poids fort) à zéro
        for (i in TX_HEADER.indices) raw[3 + i] = TX_HEADER[i].toByte()
        raw[7] = sequence.toByte()
        raw[8] = FRAME_TYPE.toByte()
        raw[9] = command.toByte()
        return raw
    }

    private fun seal(raw: ByteArray): ByteArray {
        raw[raw.size - 1] = checksum(raw, raw.size - 1).toByte()
        return raw
    }

    /**
     * Contrôle un état reçu de la base. Ne lève que [MccProtocolException], quelle que soit
     * l'entrée : c'est le contrat du validateur de [MccStreamParser].
     */
    fun validate(raw: ByteArray) {
        // La longueur d'abord : tous les accès suivants en dépendent.
        if (raw.size != RX_SIZE) throw MccProtocolException("longueur de trame")
        fun u(i: Int) = raw[i].toInt() and 0xFF
        if (u(0) != START) throw MccProtocolException("octet de début")
        if ((u(1) shl 8) or u(2) != RX_SIZE - 1) throw MccProtocolException("octet de longueur")
        for (i in RX_HEADER.indices) if (u(3 + i) != RX_HEADER[i]) throw MccProtocolException("en-tête")
        if (u(8) != FRAME_TYPE) throw MccProtocolException("commande inconnue")
        if (u(RX_SIZE - 1) != checksum(raw, RX_SIZE - 1)) throw MccProtocolException("somme de contrôle")
    }

    /**
     * L'état [received] montre-t-il que la base applique la commande [sent] (issue de [buildTx] ou
     * [buildTurbo]). La séquence n'est pas comparée ici : c'est à l'appelant d'apparier les trames.
     */
    fun echoes(sent: ByteArray, received: ByteArray): Boolean {
        fun tx(i: Int) = sent[i].toInt() and 0xFF
        fun rx(i: Int) = received[i].toInt() and 0xFF
        if (rx(9) != tx(9)) return false
        // Turbo : touche turbo active, sans vitesse ni consigne de température.
        if (sent.size == TURBO_SIZE) return rx(27) == 10 && rx(25) == 0 && rx(17) == 0 && rx(28) != 0
        if (rx(17) != tx(10) || rx(25) != tx(16)) return false
        if ((rx(28) != 0) != (tx(19) != 0)) return false
        // Le sens n'a de signification que si le moteur tourne.
        return tx(16) == 0 || rx(26) == tx(17)
    }

    /** Numéro de séquence suivant : 0..255 en boucle, sans jamais passer par 102. */
    fun nextSeq(sequence: Int): Int {
        val next = (sequence + 1) and 0xFF
        return if (next == SKIPPED_SEQUENCE) next + 1 else next
    }
}
