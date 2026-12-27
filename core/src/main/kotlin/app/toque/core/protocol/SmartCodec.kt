/*
 * Codec de la base moteur du Monsieur Cuisine Smart (SKMS 1200) : encodage des commandes,
 * décodage des états, suivi d'écho et règles de refus.
 *
 * Calqué sur la décompilation de Toque 0.15.0 (SmartCodec.java), qui fait
 * autorité pour la spécification, et recoupé avec les trames mesurées sur un vrai robot
 * (cf. `SmartCodecTest`). Les primitives sans état sont dans [Smart] et [SmartProgram].
 *
 * Contrairement à [ConnectCodec], ce codec a un état : numéros de séquence, dernière trame active
 * et anneau des 8 dernières trames émises. [MachineController] en garde une seule instance, qui
 * sert à la fois à l'émission et à la réception : c'est ce qui permet le suivi d'écho.
 */
package app.toque.core.protocol

import app.toque.core.i18n.tr

class SmartCodec : BoardCodec {

    /** Séquence des commandes ordinaires, et celle du Turbo, qui a la sienne. */
    private var seq = 0
    private var turboSeq = 0

    /** Dernière trame active réémise à l'identique tant que le réglage ne change pas ; nulle à l'arrêt. */
    private var lastActive: ByteArray? = null

    /** Anneau des 8 dernières trames émises, pour apparier les états reçus. */
    private val sent = arrayOfNulls<ByteArray>(ECHO_RING)
    private var sentNext = 0
    private var sentCount = 0

    /** Nombre d'états consécutifs qui ne répondent à aucune de nos trames. */
    private var unknownInARow = 0

    // ------------------------------------------------------------------ émission

    @Synchronized
    override fun encodeTx(
        operation: Operation,
        speed: Int,
        temperatureLevel: Int,
        direction: Direction,
        tare: Boolean,
        durationSeconds: Int,
        program: BoardProgram?,
        smartTemperatureLevel: Int?,
        exactCelsius: Int?,
    ): ByteArray {
        // Le refus passe toujours en premier : au-delà, un `require` qui saute est une erreur de
        // programmation, pas un réglage utilisateur.
        refusal(operation, speed, temperatureLevel, direction, program, smartTemperatureLevel, exactCelsius)
            ?.let { throw IllegalArgumentException(it) }

        if (operation == Operation.STOP) {
            // L'arrêt annule la réémission : la commande suivante repart d'une trame neuve.
            lastActive = null
            seq = Smart.nextSeq(seq)
            // La tare se demande avec la commande 3, et seulement à l'arrêt.
            return remember(Smart.buildTx(seq, command = if (tare) 3 else 2, tare = tare))
        }
        require(!tare) { "tare seulement au repos" }

        if (operation == Operation.TURBO) {
            lastActive?.let { if (it.size == Smart.TURBO_SIZE) return remember(it.copyOf()) }
            turboSeq = Smart.nextSeq(turboSeq)
            val turbo = Smart.buildTurbo(turboSeq)
            lastActive = turbo.copyOf()
            return remember(turbo)
        }

        // 99 h 59 min 59 s au plus : la base ne porte la durée que sur trois octets.
        val duration = durationSeconds.coerceIn(0, 359_999)
        val smartProgram = program as SmartProgram?
        val frame = if (smartProgram != null) {
            Smart.buildTx(
                sequence = 0,
                temperatureLevel = smartProgram.level,
                speedHalfSteps = smartProgram.speedHalfSteps,
                reverse = smartProgram.reverse,
                function = smartProgram.function,
                hours = duration / 3600,
                minutes = (duration / 60) % 60,
                seconds = duration % 60,
                celsius = exactCelsius ?: smartProgram.celsius,
            )
        } else {
            val level = smartTemperatureLevel ?: smartLevelForToqueLevel(temperatureLevel)
            Smart.buildTx(
                sequence = 0,
                temperatureLevel = level,
                speedHalfSteps = speed * 2,
                reverse = direction == Direction.COUNTER_CLOCKWISE,
                // Les fonctions du fil et celles de l'application coïncident pour les opérations
                // prises en charge hors STOP et TURBO (STANDARD 1, STEAM 3, TOAST 4, KNEAD 5).
                function = operation.wire,
                hours = duration / 3600,
                minutes = (duration / 60) % 60,
                seconds = duration % 60,
            )
        }

        // Réglage inchangé : la base veut la trame à l'identique, séquence comprise. La comparaison
        // saute l'octet 7 (séquence) et l'octet 37 (somme de contrôle), qui en dépendent.
        val last = lastActive
        if (last != null && last.size == Smart.TX_SIZE && (8 until Smart.TX_SIZE - 1).all { last[it] == frame[it] }) {
            return remember(last.copyOf())
        }

        seq = Smart.nextSeq(seq)
        frame[7] = seq.toByte()
        frame[Smart.TX_SIZE - 1] = Smart.checksum(frame, Smart.TX_SIZE - 1).toByte()
        lastActive = frame.copyOf()
        return remember(frame)
    }

    @Synchronized
    override fun stopFrame(direction: Direction): ByteArray {
        lastActive = null
        seq = Smart.nextSeq(seq)
        return remember(Smart.buildTx(seq))
    }

    /** Range [frame] dans l'anneau des trames émises et la renvoie telle quelle. */
    private fun remember(frame: ByteArray): ByteArray {
        sent[sentNext] = frame
        sentNext = (sentNext + 1) % ECHO_RING
        if (sentCount < ECHO_RING) sentCount++
        return frame
    }

    // ------------------------------------------------------------------ réception

    override fun decodeRx(raw: ByteArray): Telemetry {
        Smart.validate(raw)
        fun u(i: Int) = raw[i].toInt() and 0xFF

        val status = u(12)
        val echoCode = echoCode(raw, status)

        val errorBit = status and 0x10 != 0
        val returnCode = u(15)
        // Un code retour de la base l'emporte sur le diagnostic d'écho : il vient de la base elle-même.
        val errorCode = if (returnCode != 0) returnCode else echoCode

        val targetLevel = u(17)
        val halfSteps = u(25)
        val turboKey = u(27)
        val active = u(28)
        val command = u(9)

        val warnings = ArrayList<String>(0)
        if (status and 0x0F != 0) warnings += "Bits d'état 0-3 inattendus"
        if (errorBit) warnings += "Bit d'erreur"
        if (targetLevel !in Smart.TEMPERATURE_LEVELS.indices) warnings += "Niveau de température hors table"
        if (halfSteps > 20) warnings += "Vitesse hors 0..20"
        if (turboKey != 0 && turboKey != 10) warnings += "Touche turbo inattendue"
        if (command !in 1..3) warnings += "Commande répondue inconnue"
        if ((47 until 52).any { raw[it].toInt() != 0 }) warnings += "Octets 47-51 non nuls"

        val speedLevel = if (turboKey != 0) 10 else halfSteps / 2
        return Telemetry(
            raw = raw.copyOf(),
            status = status,
            motorOn = active != 0 && (halfSteps > 0 || turboKey > 0),
            heaterOn = active != 0 && targetLevel > 0,
            direction = if (u(26) == 1) Direction.COUNTER_CLOCKWISE else Direction.CLOCKWISE,
            errorDetected = errorCode != 0 || errorBit,
            errorCode = errorCode,
            aboveTargetTemperature = status and 0x20 != 0,
            // Le bit 0x40 vaut 1 quand le bol est RETIRÉ, comme sur le Connect : à 0 le bol est en
            // place, ce que confirment la trame mesurée (bol posé, 2465 g) et le tableau du portage.
            bowlNtcDetected = status and 0x40 != 0,
            lidOpen = status and 0x80 != 0,
            targetSpeedLevel = speedLevel,
            targetTemperatureLevel = targetLevel,
            targetTemperature = Smart.TEMPERATURE_LEVELS.getOrElse(targetLevel) { 0 },
            // Température mesurée : entier 16 bits SIGNÉ.
            actualTemperature = ((u(20) shl 8) or u(21)).toShort().toInt(),
            weight = (u(30) shl 24) or (u(31) shl 16) or (u(32) shl 8) or u(33),
            firmwareVersion = (u(10) shl 8) or u(11),
            // La base Smart n'expose aucun état de balance : son poids est toujours exploitable.
            scaleState = "normal",
            warnings = warnings,
            reportedSpeedLevel = speedLevel,
        )
    }

    /**
     * Diagnostic d'écho d'un état : 0 si rien à signaler, [ECHO_MISMATCH] si la base répond à une de
     * nos trames sans en reprendre le réglage, [ECHO_FOREIGN] après [FOREIGN_LIMIT] états d'affilée
     * qui ne répondent à aucune trame de Bae, ou le code d'erreur de l'octet 16 décalé de 256.
     *
     * **Portée réelle du contrôle, à ne pas surestimer.** [Smart.echoes] ne compare pas la
     * température exacte (octet 12), ne vérifie de la fonction que son caractère non nul, et hors
     * Turbo ignore l'octet 27. Un écho positif ne prouve donc **pas** que la base exécute bien le
     * programme envoyé : c'est un signal faible, et rien de plus. Aucune comparaison n'est ajoutée
     * ici : les octets que nous n'avons pas mesurés ne se devinent pas.
     */
    @Synchronized
    private fun echoCode(raw: ByteArray, status: Int): Int {
        // Le code d'erreur de la base se lit en toutes circonstances : la référence le laissait tomber
        // quand le bol était retiré ou le couvercle ouvert, alors que c'est justement là qu'il importe.
        val boardError = raw[16].toInt() and 0xFF
        if (boardError != 0) return boardError + 256
        // Bol retiré ou couvercle ouvert : la base ne reprend plus nos réglages, le suivi n'a plus de sens.
        if (status and 0xC0 != 0) {
            unknownInARow = 0
            return 0
        }

        val sequence = raw[7]
        var mismatch = false
        for (i in 1..sentCount) {
            val candidate = sent[(sentNext - i + ECHO_RING) % ECHO_RING] ?: continue
            if (candidate[7] != sequence) continue
            if (Smart.echoes(candidate, raw)) {
                unknownInARow = 0
                return 0
            }
            mismatch = true
        }
        if (mismatch) {
            unknownInARow = 0
            return ECHO_MISMATCH
        }
        if (sentCount == 0) return 0 // rien d'envoyé encore : tout état est forcément étranger.
        unknownInARow++
        return if (unknownInARow >= FOREIGN_LIMIT) ECHO_FOREIGN else 0
    }

    /** [Smart.validate] ne lève que [MccProtocolException] : le contrat du validateur est tenu. */
    override fun newRxParser(): MccStreamParser =
        MccStreamParser(Smart.RX_SIZE, intArrayOf(Smart.START, 0, Smart.RX_SIZE - 1), Smart::validate)

    // ------------------------------------------------------------------ capacités

    override fun supports(operation: Operation): Boolean = operation in SUPPORTED

    /**
     * Programmes de [SmartProgram] portant cette opération.
     *
     * La cuisson manuelle (`STANDARD`) n'en reçoit aucun : les programmes rangés sous cette opération
     * sont les programmes de recettes de l'appli d'origine (`KETTLE`, `RICE`, `MIJOTER_*`,
     * `FERMENTER_*`, `PRELAVAGE_*`, `NETTOYAGE_*`), chacun avec sa propre fonction sur le fil
     * (octet 19), et Bae ne les expose pas. Restent les deux opérations qu'elle nomme : `KNEAD`
     * (`MALAXER_*`) et `TOAST` (`SAISIR_*`).
     *
     * Cette exclusion borne l'avenir plus que le présent : aucun réglage manuel que `refusal` refuse
     * aujourd'hui n'est décrit par un de ces programmes, un réglage manuel n'étant refusé en propre
     * que sans vitesse ni chauffe, ce qu'aucun d'eux n'est.
     */
    override fun programsFor(operation: Operation): List<BoardProgram> =
        if (operation == Operation.STANDARD) emptyList()
        else SmartProgram.values().filter { it.operation == operation }

    override fun accepts(
        operation: Operation,
        speed: Int,
        temperatureLevel: Int,
        direction: Direction,
        program: BoardProgram?,
        smartTemperatureLevel: Int?,
        exactCelsius: Int?,
    ): Boolean =
        refusal(operation, speed, temperatureLevel, direction, program, smartTemperatureLevel, exactCelsius) == null

    /**
     * Messages des codes propres au suivi d'écho. Le 512 dit seulement que la base n'a pas repris le
     * peu que [Smart.echoes] sait comparer ; son absence ne garantit pas l'inverse (cf. [echoCode]).
     */
    override fun errorMessage(code: Int): String = when {
        code == ECHO_MISMATCH -> tr("La base n'a pas repris la commande envoyée : tout est arrêté")
        code == ECHO_FOREIGN -> tr("La base répond à des commandes qui ne viennent pas de Bae : tout est arrêté")
        code in 256..511 -> tr("La base a refusé la commande (code retour %d) : tout est arrêté", code - 256)
        else -> tr("Erreur de la base (code %d)", code)
    }

    override val maxSpeed: Int get() = 10

    /**
     * Table vue de l'application : celle du Connect, puisque [celsiusForLevel] délègue à [Mcc]. Le
     * cran supplémentaire du Smart (40 °C, niveau 2 de [Smart.TEMPERATURE_LEVELS]) ne se désigne que
     * par `smartTemperatureLevel`, que `Setting` porte à côté du niveau de l'application.
     */
    override val temperatureLevelCount: Int get() = Mcc.TEMPERATURE_LEVELS.size

    /** Table du fil : 21 crans, dont les 40 °C que la table de l'application n'a pas. */
    override val boardTemperaturesC: List<Int> = Smart.TEMPERATURE_LEVELS.toList()

    /** La base renvoie 0 °C quand elle ne chauffe pas, contenu brûlant compris. */
    override val temperatureReliable: Boolean get() = false
    override val tareOnlyAtRest: Boolean get() = true
    /** Relevé sur le robot : bol vide ≈ 2 kg, bol + eau 2465 g. La base n'ôte pas le bol. */
    override val scaleIsGross: Boolean get() = true
    override val stopSettleMs: Long get() = 2000
    /** Comme la référence : `usleep 200000` entre les trois STOP (`RootSerialTransport.java`). */
    override val stopGapMs: Long get() = 200

    // ------------------------------------------------------------------ températures

    override fun celsiusForLevel(level: Int): Int = Mcc.celsiusForLevel(level)
    override fun levelForCelsius(celsius: Int): Int = Mcc.levelForCelsius(celsius)
    override fun levelAtMost(celsius: Int): Int = Mcc.levelAtMost(celsius)

    companion object {
        /** Opérations que la base Smart sait exécuter. */
        val SUPPORTED: Set<Operation> = setOf(
            Operation.STOP, Operation.STANDARD, Operation.KNEAD,
            Operation.STEAM, Operation.TOAST, Operation.TURBO,
        )

        /** La base répond à une de nos trames sans en reprendre le réglage. */
        const val ECHO_MISMATCH = 512

        /** La base répond à des commandes qui ne viennent pas de Bae. */
        const val ECHO_FOREIGN = 513

        private const val ECHO_RING = 8
        private const val FOREIGN_LIMIT = 3

        /** Niveau Smart correspondant au niveau de l'application (tables différentes, °C communs). */
        private fun smartLevelForToqueLevel(temperatureLevel: Int): Int {
            require(temperatureLevel in Mcc.TEMPERATURE_LEVELS.indices) {
                "niveau de température hors plage 0..${Mcc.TEMPERATURE_LEVELS.size - 1}"
            }
            val level = Smart.TEMPERATURE_LEVELS.indexOf(Mcc.celsiusForLevel(temperatureLevel))
            check(level >= 0) { "aucun niveau Smart pour le niveau $temperatureLevel" }
            return level
        }

        /**
         * Motif de refus du réglage, ou `null` s'il est acceptable. Jamais d'exception, quelle que
         * soit l'entrée : un prédicat de sécurité qui plante vaut une commande non vérifiée.
         */
        fun refusal(
            operation: Operation,
            speed: Int,
            temperatureLevel: Int,
            direction: Direction,
            program: BoardProgram?,
            smartTemperatureLevel: Int?,
            exactCelsius: Int?,
        ): String? {
            if (operation !in SUPPORTED) return "opération non prise en charge par le Smart : $operation"
            if (speed !in 0..10) return "vitesse hors plage 0..10"
            // Bornes lues sur la table de l'application, jamais écrites en dur : `Mcc.celsiusForLevel`
            // y indexe après un `coerceIn(0, 19)`, si bien qu'une table raccourcie ferait lever ce
            // prédicat au lieu de refuser (règle R-A). Croiser la table le rend impossible.
            if (temperatureLevel !in Mcc.TEMPERATURE_LEVELS.indices) {
                return "niveau de température hors plage 0..${Mcc.TEMPERATURE_LEVELS.size - 1}"
            }
            val normalDirection = direction == Direction.CLOCKWISE

            if (program != null) {
                if (program !is SmartProgram) return "programme inconnu du Smart : $program"
                if (operation != program.operation || smartTemperatureLevel != null) {
                    return "programme ${program.name} : réglage incohérent"
                }
                if (exactCelsius != null && !program.allowsCelsius(exactCelsius)) {
                    return "programme ${program.name} : $exactCelsius °C hors de la plage de l'appli d'origine"
                }
                val target = exactCelsius ?: program.targetCelsius
                // `SmartProgram.toqueLevelFor` lèverait ici : la fermentation accepte 30..36 °C, que
                // la table de l'application ne sait pas représenter. Un refus motivé, pas un plantage.
                if (target != 0 && Mcc.levelAtMost(target) == 0) {
                    return "programme ${program.name} : aucun niveau de température pour $target °C"
                }
                if (speed == program.speed && direction == program.direction &&
                    temperatureLevel == (if (target == 0) 0 else Mcc.levelAtMost(target))
                ) {
                    return null
                }
                return "programme ${program.name} : vitesse ${program.speed}, sens et température " +
                    "de l'appli d'origine seulement"
            }

            if (exactCelsius != null) return "température exacte seulement avec un programme"

            if (smartTemperatureLevel != null) {
                if (operation != Operation.STANDARD) return "niveau du Smart seulement en cuisson manuelle"
                if (smartTemperatureLevel !in Smart.TEMPERATURE_LEVELS.indices) {
                    return "niveau de température hors plage 0..20"
                }
                if (Mcc.levelAtMost(Smart.TEMPERATURE_LEVELS[smartTemperatureLevel]) != temperatureLevel) {
                    return "niveau du Smart incohérent avec le réglage"
                }
                return if (speed > 0 || smartTemperatureLevel > 0) null else "réglage sans effet"
            }

            return when (operation) {
                Operation.STOP -> null
                Operation.STANDARD ->
                    if (speed > 0 || temperatureLevel > 0) null else "réglage sans effet"
                Operation.KNEAD ->
                    if (speed == 4 && temperatureLevel == 0) null else "Malaxer : vitesse 4 sans chauffe seulement"
                Operation.STEAM ->
                    if (speed == 1 && temperatureLevel == 17 && normalDirection) null
                    else "Vapeur : 120 °C, vitesse 1, sens normal seulement"
                Operation.TOAST ->
                    if (speed == 1 && temperatureLevel == 19 && !normalDirection) null
                    else "Saisir : 130 °C, vitesse 1, sens inverse seulement"
                Operation.TURBO ->
                    if (speed == 10 && temperatureLevel == 0 && normalDirection) null
                    else "Turbo : vitesse 10, sans chauffe, sens normal seulement"
                else -> "opération non prise en charge par le Smart : $operation"
            }
        }
    }
}
