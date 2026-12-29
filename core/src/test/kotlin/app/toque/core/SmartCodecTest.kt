package app.toque.core

import app.toque.core.protocol.BoardProgram
import app.toque.core.protocol.ConnectCodec
import app.toque.core.protocol.Direction
import app.toque.core.protocol.Mcc
import app.toque.core.protocol.MccProtocolException
import app.toque.core.protocol.Operation
import app.toque.core.protocol.Smart
import app.toque.core.protocol.SmartCodec
import app.toque.core.protocol.SmartProgram
import app.toque.core.protocol.hex
import app.toque.core.protocol.parseHex
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * Vecteurs de référence MESURÉS sur un Monsieur Cuisine Smart SKMS 1200 A1 (firmware de base 3090),
 * pendant une même cuisson : manuel, 3 min, vitesse 2, consigne 90 °C, eau à 45 °C, bol à 2465 g.
 * Les deux trames forment une paire (même séquence 0x2F) : elles valident aussi le suivi d'écho.
 *
 * Aucune trame n'a été capturée au repos, en moteur seul ni en Turbo : ce qui ne peut qu'y
 * reformuler l'implémentation est signalé comme tel au lieu d'être présenté comme une validation.
 */

/** Commande : séquence 0x2F, commande 2, niveau 12 (90 °C), 4 demi-pas, fonction 1, 0 h 3 min 0 s. */
private const val TX_CHAUFFE =
    "AA 00 25 02 4F 42 00 2F 08 02 0C 00 00 00 00 00 04 00 00 01 00 00 00 00 00 00 " +
        "03 00 00 00 00 00 00 00 00 00 00 05"

/** État correspondant : firmware 3090, 45 °C mesurés, 2465 g, vitesse 2, consigne 90 °C. */
private const val RX_CHAUFFE =
    "AA 00 34 01 0F 00 00 2F 08 02 0C 12 00 00 00 00 00 0C 00 00 00 2D 00 00 00 04 " +
        "00 00 01 00 00 00 09 A1 02 00 00 00 00 00 03 00 00 00 00 00 00 00 00 00 00 00 88"

class SmartCodecTest {

    private val codec = SmartCodec()
    private val tx = parseHex(TX_CHAUFFE)
    private val rx = parseHex(RX_CHAUFFE)

    /** Niveau de l'application pour 90 °C (table du Connect), celui qu'attend `encodeTx`. */
    private val niveau90 = Mcc.levelForCelsius(90)

    /** Copie de [frame] avec des octets remplacés, somme de contrôle recalculée. */
    private fun altered(frame: ByteArray, vararg changes: Pair<Int, Int>): ByteArray {
        val copy = frame.copyOf()
        for ((i, v) in changes) copy[i] = v.toByte()
        copy[copy.size - 1] = Smart.checksum(copy, copy.size - 1).toByte()
        return copy
    }

    /**
     * Amène la séquence du codec juste avant 0x2F, par des trames d'arrêt, pour que la commande
     * suivante porte la séquence de la trame mesurée et se compare octet pour octet.
     */
    private fun avanceJusquA2E() {
        repeat(0x2E) { codec.stopFrame(Direction.CLOCKWISE) }
    }

    /** La commande de chauffe mesurée, émise avec sa vraie séquence. */
    private fun chauffe(): ByteArray =
        codec.encodeTx(Operation.STANDARD, 2, niveau90, Direction.CLOCKWISE, durationSeconds = 180)

    // ------------------------------------------------------------------ encodage

    @Test
    fun `la commande de chauffe mesurée est produite à l'octet près`() {
        avanceJusquA2E()
        assertEquals(hex(tx), hex(chauffe()))
    }

    @Test
    fun `le réglage inchangé est réémis à l'identique, séquence comprise`() {
        val premiere = chauffe()
        val seconde = chauffe()
        assertArrayEquals(premiere, seconde)
        // Un réglage différent repart sur une séquence neuve.
        val autre = codec.encodeTx(Operation.STANDARD, 3, niveau90, Direction.CLOCKWISE, durationSeconds = 180)
        assertNotEquals(premiere[7], autre[7])
        // Et la durée fait partie du réglage : elle passe sur le fil.
        val plusLongue = codec.encodeTx(Operation.STANDARD, 3, niveau90, Direction.CLOCKWISE, durationSeconds = 181)
        assertNotEquals(autre[7], plusLongue[7])
        assertEquals(181 % 60, plusLongue[27].toInt())
    }

    @Test
    fun `l'arrêt annule la réémission et la tare passe en commande 3`() {
        val active = chauffe()
        val arret = codec.encodeTx(Operation.STOP)
        assertEquals(2, arret[9].toInt())
        assertEquals(0, arret[16].toInt())
        assertEquals(0, arret[10].toInt())
        // Après un arrêt, le même réglage est réencodé au lieu d'être réémis.
        assertNotEquals(active[7], chauffe()[7])

        val tare = codec.encodeTx(Operation.STOP, tare = true)
        assertEquals(3, tare[9].toInt())
        assertEquals(1, tare[21].toInt())
    }

    @Test
    fun `la tare est refusée hors du repos`() {
        val refus = assertThrows(IllegalArgumentException::class.java) {
            codec.encodeTx(Operation.STANDARD, 2, niveau90, Direction.CLOCKWISE, tare = true)
        }
        assertEquals("tare seulement au repos", refus.message)
        assertTrue(codec.tareOnlyAtRest)
    }

    @Test
    fun `la trame d'arrêt de secours est une commande 2 sans réglage`() {
        val arret = codec.stopFrame(Direction.COUNTER_CLOCKWISE)
        assertEquals(Smart.TX_SIZE, arret.size)
        assertEquals(2, arret[9].toInt())
        for (i in intArrayOf(10, 12, 16, 17, 19, 21, 25, 26, 27)) assertEquals("octet $i", 0, arret[i].toInt())
    }

    @Test
    fun `chaque opération prise en charge porte sa fonction et sa vitesse en demi-pas`() {
        val malaxer = codec.encodeTx(Operation.KNEAD, 4, 0, Direction.COUNTER_CLOCKWISE)
        assertEquals(Operation.KNEAD.wire, malaxer[19].toInt())
        assertEquals(8, malaxer[16].toInt())
        assertEquals(1, malaxer[17].toInt())

        val vapeur = codec.encodeTx(Operation.STEAM, 1, 17, Direction.CLOCKWISE)
        assertEquals(Operation.STEAM.wire, vapeur[19].toInt())
        assertEquals(Smart.TEMPERATURE_LEVELS.indexOf(120), vapeur[10].toInt())

        val saisir = codec.encodeTx(Operation.TOAST, 1, 19, Direction.COUNTER_CLOCKWISE)
        assertEquals(Operation.TOAST.wire, saisir[19].toInt())
        assertEquals(Smart.TEMPERATURE_LEVELS.indexOf(130), saisir[10].toInt())
        assertEquals(1, saisir[17].toInt())
    }

    /** Aucune trame Turbo n'a été capturée : ces valeurs viennent de l'appli décompilée seule. */
    @Test
    fun `le turbo utilise la trame courte et sa propre séquence`() {
        val turbo = codec.encodeTx(Operation.TURBO, 10, 0, Direction.CLOCKWISE)
        assertEquals(Smart.TURBO_SIZE, turbo.size)
        assertArrayEquals(Smart.buildTurbo(1), turbo)
        // Tant que l'appui dure, la trame est réémise à l'identique.
        assertArrayEquals(turbo, codec.encodeTx(Operation.TURBO, 10, 0, Direction.CLOCKWISE))
        // La séquence du Turbo est indépendante de celle des commandes ordinaires.
        codec.encodeTx(Operation.STOP)
        val second = codec.encodeTx(Operation.TURBO, 10, 0, Direction.CLOCKWISE)
        assertArrayEquals(Smart.buildTurbo(2), second)
    }

    @Test
    fun `un programme impose ses réglages sur le fil`() {
        val riz = SmartProgram.RICE
        val raw = codec.encodeTx(
            Operation.STANDARD, riz.speed, Mcc.levelAtMost(riz.targetCelsius), riz.direction,
            durationSeconds = riz.defaultS, program = riz,
        )
        assertEquals(riz.function, raw[19].toInt())
        assertEquals(riz.level, raw[10].toInt())
        assertEquals(riz.celsius, raw[12].toInt())
        assertEquals(riz.speedHalfSteps, raw[16].toInt())
        assertEquals(1, raw[17].toInt())
        assertEquals(riz.defaultS / 3600, raw[25].toInt())
        assertEquals((riz.defaultS / 60) % 60, raw[26].toInt())
    }

    // ------------------------------------------------------------------ décodage

    @Test
    fun `l'état mesuré se décode sur les valeurs lues à l'écran du robot`() {
        val t = codec.decodeRx(rx)
        assertEquals("firmware", 3090, t.firmwareVersion)
        assertEquals("température mesurée", 45, t.actualTemperature)
        assertEquals("niveau de consigne", 12, t.targetTemperatureLevel)
        assertEquals("consigne en °C", 90, t.targetTemperature)
        assertEquals("poids", 2465, t.weight)
        assertEquals("vitesse annoncée", 2, t.reportedSpeedLevel)
        assertEquals("vitesse réelle", 2, t.actualSpeedLevel)
        assertEquals("sens", Direction.CLOCKWISE, t.direction)
        assertFalse("erreur", t.errorDetected)
        assertEquals("code d'erreur", 0, t.errorCode)
        assertTrue("bol", t.bowlPresent)
        assertFalse("couvercle", t.lidOpen)
        assertTrue("moteur", t.motorOn)
        assertTrue("chauffe", t.heaterOn)
        assertFalse("au-dessus de la consigne", t.aboveTargetTemperature)
        assertEquals("aucun avertissement", emptyList<String>(), t.warnings)
        assertEquals(hex(rx), t.hex)
    }

    @Test
    fun `la température mesurée est signée`() {
        assertEquals(-3, codec.decodeRx(altered(rx, 20 to 0xFF, 21 to 0xFD)).actualTemperature)
    }

    @Test
    fun `le bol retiré et le couvercle ouvert se lisent dans les bits d'état`() {
        assertFalse(codec.decodeRx(altered(rx, 12 to 0x40)).bowlPresent)
        assertTrue(codec.decodeRx(altered(rx, 12 to 0x80)).lidOpen)
        assertTrue(codec.decodeRx(altered(rx, 12 to 0x20)).aboveTargetTemperature)
    }

    @Test
    fun `les octets inattendus donnent un avertissement`() {
        assertTrue(codec.decodeRx(altered(rx, 12 to 0x01)).warnings.contains("Bits d'état 0-3 inattendus"))
        assertTrue(codec.decodeRx(altered(rx, 12 to 0x10)).warnings.contains("Bit d'erreur"))
        assertTrue(codec.decodeRx(altered(rx, 17 to 21)).warnings.contains("Niveau de température hors table"))
        assertTrue(codec.decodeRx(altered(rx, 25 to 21)).warnings.contains("Vitesse hors 0..20"))
        assertTrue(codec.decodeRx(altered(rx, 27 to 5)).warnings.contains("Touche turbo inattendue"))
        assertTrue(codec.decodeRx(altered(rx, 9 to 4)).warnings.contains("Commande répondue inconnue"))
        assertTrue(codec.decodeRx(altered(rx, 50 to 1)).warnings.contains("Octets 47-51 non nuls"))
    }

    @Test
    fun `la touche turbo l'emporte sur la vitesse annoncée`() {
        assertEquals(10, codec.decodeRx(altered(rx, 25 to 0, 27 to 10)).reportedSpeedLevel)
    }

    @Test
    fun `une trame d'état invalide est refusée`() {
        assertThrows(MccProtocolException::class.java) { codec.decodeRx(tx) }
    }

    /** Contrat du validateur : seule [MccProtocolException] passe, donc le tampon ne se bloque pas. */
    @Test
    fun `le découpeur de flux refuse une somme fausse sans se bloquer`() {
        val parser = codec.newRxParser()
        val cassee = rx.copyOf().also { it[52] = (it[52].toInt() xor 1).toByte() }
        assertTrue(parser.feed(cassee).isEmpty())
        assertTrue(parser.invalidFrames >= 1)
        assertArrayEquals(rx, parser.feed(rx).single())
    }

    // ------------------------------------------------------------------ suivi d'écho

    @Test
    fun `la paire mesurée passe le suivi d'écho sans erreur`() {
        avanceJusquA2E()
        val envoyee = chauffe()
        assertEquals(0x2F, envoyee[7].toInt())
        assertEquals(0, codec.decodeRx(rx).errorCode)
    }

    @Test
    fun `une réponse qui ne reprend pas la commande lève le 512 et arrête tout`() {
        avanceJusquA2E()
        chauffe()
        val t = codec.decodeRx(altered(rx, 25 to 2)) // vitesse différente de celle envoyée
        assertEquals(SmartCodec.ECHO_MISMATCH, t.errorCode)
        assertTrue(t.errorDetected)
        assertEquals(
            "La base n'a pas repris la commande envoyée : tout est arrêté",
            codec.errorMessage(t.errorCode),
        )
    }

    @Test
    fun `trois réponses étrangères d'affilée lèvent le 513`() {
        avanceJusquA2E()
        chauffe()
        val etrangere = altered(rx, 7 to 0x30) // séquence jamais émise par Bae
        assertEquals(0, codec.decodeRx(etrangere).errorCode)
        assertEquals(0, codec.decodeRx(etrangere).errorCode)
        val t = codec.decodeRx(etrangere)
        assertEquals(SmartCodec.ECHO_FOREIGN, t.errorCode)
        assertTrue(t.errorDetected)
        assertEquals(
            "La base répond à des commandes qui ne viennent pas de Bae : tout est arrêté",
            codec.errorMessage(t.errorCode),
        )
    }

    @Test
    fun `un écho correct remet le compteur d'états étrangers à zéro`() {
        avanceJusquA2E()
        chauffe()
        val etrangere = altered(rx, 7 to 0x30)
        assertEquals(0, codec.decodeRx(etrangere).errorCode)
        assertEquals(0, codec.decodeRx(etrangere).errorCode)
        assertEquals(0, codec.decodeRx(rx).errorCode) // écho correct
        assertEquals(0, codec.decodeRx(etrangere).errorCode)
        assertEquals(0, codec.decodeRx(etrangere).errorCode)
    }

    @Test
    fun `l'anneau ne garde que les huit dernières trames émises`() {
        avanceJusquA2E()
        chauffe() // séquence 0x2F, puis huit autres trames la chassent de l'anneau
        repeat(8) { codec.encodeTx(Operation.STANDARD, it % 10 + 1, 0, Direction.CLOCKWISE) }
        // L'état n'est plus apparié : étranger, pas désaccord.
        assertEquals(0, codec.decodeRx(rx).errorCode)
    }

    /**
     * Portée réelle du contrôle d'écho : l'octet 27 est ignoré hors Turbo, donc un état qui annonce
     * la touche turbo enfoncée passe quand même. Ce test fige la limite, il ne la valide pas.
     */
    @Test
    fun `l'écho ne prouve pas que la base exécute exactement la commande envoyée`() {
        avanceJusquA2E()
        chauffe()
        assertEquals(0, codec.decodeRx(altered(rx, 27 to 10)).errorCode)
    }

    @Test
    fun `aucun suivi d'écho quand le bol est retiré ou le couvercle ouvert`() {
        avanceJusquA2E()
        chauffe()
        val etrangere = altered(rx, 7 to 0x30)
        repeat(5) { assertEquals(0, codec.decodeRx(altered(etrangere, 12 to 0x80)).errorCode) }
        assertEquals(0, codec.decodeRx(etrangere).errorCode)
    }

    @Test
    fun `un état reçu avant toute commande n'est pas une réponse étrangère`() {
        repeat(5) { assertEquals(0, codec.decodeRx(rx).errorCode) }
    }

    /**
     * Codes de la base : l'octet 16 (code d'erreur) remonte décalé de 256, l'octet 15 (code retour)
     * tel quel et il l'emporte. Les deux arrêtent tout. Aucune des deux trames mesurées ne porte de
     * code non nul : le partage des rôles vient de `SmartCodec.java` seul (cf. rapport de tâche).
     */
    @Test
    fun `un code de la base remonte et arrête tout`() {
        val erreur = codec.decodeRx(altered(rx, 16 to 7))
        assertEquals(263, erreur.errorCode)
        assertTrue(erreur.errorDetected)
        assertEquals(
            "La base a refusé la commande (code retour 7) : tout est arrêté",
            codec.errorMessage(erreur.errorCode),
        )

        val retour = codec.decodeRx(altered(rx, 15 to 9, 16 to 7))
        assertEquals(9, retour.errorCode)
        assertTrue(retour.errorDetected)
        assertEquals("Erreur de la base (code 9)", codec.errorMessage(retour.errorCode))
    }

    /**
     * Le code d'erreur de l'octet 16 remonte même couvercle ouvert ou bol retiré. La référence
     * l'abandonnait dans ces deux cas, alors que c'est là qu'il importe le plus : sans cela l'erreur
     * était muette, ou remontait en « code 0 » quand le bit d'erreur était mis.
     */
    @Test
    fun `un code d'erreur de la base remonte couvercle ouvert ou bol retiré`() {
        for ((nom, etat) in listOf("couvercle ouvert" to 0x80, "bol retiré" to 0x40)) {
            val t = codec.decodeRx(altered(rx, 12 to etat, 16 to 7))
            assertEquals(nom, 263, t.errorCode)
            assertTrue(nom, t.errorDetected)
        }
        // Sans code, ces deux états ne sont toujours pas des erreurs.
        assertEquals(0, codec.decodeRx(altered(rx, 12 to 0x80)).errorCode)
    }

    // ------------------------------------------------------------------ règles de refus

    @Test
    fun `les opérations prises en charge sont celles de la base Smart`() {
        for (op in Operation.values()) {
            assertEquals(op.toString(), op in SmartCodec.SUPPORTED, codec.supports(op))
        }
        assertFalse(codec.supports(Operation.SLEEP))
        assertFalse(codec.accepts(Operation.SLEEP, 0, 0, Direction.CLOCKWISE))
    }

    @Test
    fun `chaque règle de refus a son motif`() {
        val refus = mapOf(
            "opération non prise en charge" to
                { codec.accepts(Operation.SLEEP, 0, 0, Direction.CLOCKWISE) },
            "vitesse hors plage" to { codec.accepts(Operation.STANDARD, 11, 0, Direction.CLOCKWISE) },
            "vitesse négative" to { codec.accepts(Operation.STANDARD, -1, 0, Direction.CLOCKWISE) },
            "niveau hors plage" to { codec.accepts(Operation.STANDARD, 0, 20, Direction.CLOCKWISE) },
            "réglage sans effet" to { codec.accepts(Operation.STANDARD, 0, 0, Direction.CLOCKWISE) },
            "Malaxer vitesse" to { codec.accepts(Operation.KNEAD, 3, 0, Direction.CLOCKWISE) },
            "Malaxer chauffe" to { codec.accepts(Operation.KNEAD, 4, 1, Direction.CLOCKWISE) },
            "Vapeur température" to { codec.accepts(Operation.STEAM, 1, 16, Direction.CLOCKWISE) },
            "Vapeur sens" to { codec.accepts(Operation.STEAM, 1, 17, Direction.COUNTER_CLOCKWISE) },
            "Saisir température" to { codec.accepts(Operation.TOAST, 1, 18, Direction.COUNTER_CLOCKWISE) },
            "Saisir sens" to { codec.accepts(Operation.TOAST, 1, 19, Direction.CLOCKWISE) },
            "Turbo vitesse" to { codec.accepts(Operation.TURBO, 9, 0, Direction.CLOCKWISE) },
            "Turbo chauffe" to { codec.accepts(Operation.TURBO, 10, 1, Direction.CLOCKWISE) },
            "Turbo sens" to { codec.accepts(Operation.TURBO, 10, 0, Direction.COUNTER_CLOCKWISE) },
            "°C exacts sans programme" to
                { codec.accepts(Operation.STANDARD, 1, 0, Direction.CLOCKWISE, exactCelsius = 40) },
            "niveau Smart hors cuisson manuelle" to
                { codec.accepts(Operation.KNEAD, 4, 0, Direction.CLOCKWISE, smartTemperatureLevel = 0) },
            "niveau Smart hors plage" to
                { codec.accepts(Operation.STANDARD, 1, 0, Direction.CLOCKWISE, smartTemperatureLevel = 21) },
            "niveau Smart incohérent" to
                { codec.accepts(Operation.STANDARD, 1, 0, Direction.CLOCKWISE, smartTemperatureLevel = 12) },
            "programme inconnu" to
                { codec.accepts(Operation.STANDARD, 1, 0, Direction.CLOCKWISE, program = ProgrammeEtranger) },
        )
        for ((motif, cas) in refus) assertFalse(motif, cas())

        // Et les réglages légitimes passent.
        assertTrue(codec.accepts(Operation.STOP, 0, 0, Direction.CLOCKWISE))
        assertTrue(codec.accepts(Operation.STANDARD, 2, niveau90, Direction.CLOCKWISE))
        assertTrue(codec.accepts(Operation.KNEAD, 4, 0, Direction.CLOCKWISE))
        assertTrue(codec.accepts(Operation.STEAM, 1, 17, Direction.CLOCKWISE))
        assertTrue(codec.accepts(Operation.TOAST, 1, 19, Direction.COUNTER_CLOCKWISE))
        assertTrue(codec.accepts(Operation.TURBO, 10, 0, Direction.CLOCKWISE))
    }

    /** Le niveau propre au Smart donne accès à 40 °C, absent de la table de l'application. */
    @Test
    fun `le niveau du Smart doit rester cohérent avec le niveau de l'application`() {
        val niveau40 = Smart.TEMPERATURE_LEVELS.indexOf(40)
        assertTrue(codec.accepts(Operation.STANDARD, 0, 1, Direction.CLOCKWISE, smartTemperatureLevel = niveau40))
        val raw = codec.encodeTx(Operation.STANDARD, 0, 1, Direction.CLOCKWISE, smartTemperatureLevel = niveau40)
        assertEquals(niveau40, raw[10].toInt())
        assertFalse(codec.accepts(Operation.STANDARD, 0, 0, Direction.CLOCKWISE, smartTemperatureLevel = 0))
    }

    @Test
    fun `un programme n'accepte que ses propres réglages`() {
        val malaxer = SmartProgram.MALAXER_V4
        assertTrue(codec.accepts(Operation.KNEAD, 4, 0, malaxer.direction, program = malaxer))
        assertFalse(codec.accepts(Operation.KNEAD, 3, 0, malaxer.direction, program = malaxer))
        assertFalse(codec.accepts(Operation.KNEAD, 4, 0, Direction.COUNTER_CLOCKWISE, program = malaxer))
        // Mauvaise opération, ou niveau du Smart en même temps qu'un programme.
        assertFalse(codec.accepts(Operation.STANDARD, 4, 0, malaxer.direction, program = malaxer))
        assertFalse(
            codec.accepts(Operation.KNEAD, 4, 0, malaxer.direction, program = malaxer, smartTemperatureLevel = 0),
        )
        // Température exacte hors de la plage de l'appli d'origine.
        val mijoter = SmartProgram.MIJOTER_BRASSE
        assertTrue(codec.accepts(Operation.STANDARD, 1, Mcc.levelAtMost(60), mijoter.direction, mijoter, null, 60))
        assertFalse(codec.accepts(Operation.STANDARD, 1, Mcc.levelAtMost(60), mijoter.direction, mijoter, null, 59))
    }

    /**
     * Défaut connu de la référence : la fermentation accepte 30..36 °C, que la table de
     * l'application ne sait pas représenter, et `SmartProgram.toqueLevelFor` y lève. Ici c'est un
     * refus motivé : sur un chemin qui commande un moteur et une résistance, un refus est sûr, un
     * plantage ne l'est pas.
     */
    @Test
    fun `la fermentation sous 37 degrés est refusée au lieu de planter`() {
        val fermenter = SmartProgram.FERMENTER_BRASSE
        for (celsius in 30..36) {
            for (niveau in 0..19) {
                assertFalse(
                    "$celsius °C niveau $niveau",
                    codec.accepts(Operation.STANDARD, 1, niveau, fermenter.direction, fermenter, null, celsius),
                )
            }
            assertThrows(IllegalArgumentException::class.java) {
                codec.encodeTx(
                    Operation.STANDARD, 1, 0, fermenter.direction, program = fermenter, exactCelsius = celsius,
                )
            }
        }
        // À 40 °C, la table de l'application a un niveau (37 °C) : le réglage passe.
        assertTrue(codec.accepts(Operation.STANDARD, 1, Mcc.levelAtMost(40), fermenter.direction, fermenter, null, 40))
    }

    /** `accepts` est un prédicat de sécurité : il doit répondre, jamais lever. */
    @Test
    fun `accepts ne lève jamais, quelle que soit l'entrée`() {
        val programmes: List<BoardProgram?> = listOf(null, ProgrammeEtranger) + SmartProgram.values()
        for (op in Operation.values()) {
            for (programme in programmes) {
                for (speed in intArrayOf(-1, 0, 1, 4, 10, 11)) {
                    for (niveau in intArrayOf(-1, 0, 1, 12, 19, 20)) {
                        for (direction in Direction.values()) {
                            for (smart in listOf(null, -1, 0, 12, 21)) {
                                for (celsius in listOf(null, 0, 30, 40, 131)) {
                                    codec.accepts(op, speed, niveau, direction, programme, smart, celsius)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    /** `encodeTx` ne lève que là où `accepts` a déjà dit non. */
    @Test
    fun `accepts et encodeTx disent la même chose`() {
        for (op in listOf(Operation.STOP, Operation.STANDARD, Operation.KNEAD, Operation.STEAM, Operation.TOAST)) {
            for (speed in -1..11) {
                for (niveau in intArrayOf(-1, 0, 1, 17, 19, 20)) {
                    for (direction in Direction.values()) {
                        val ok = codec.accepts(op, speed, niveau, direction)
                        val encode = try {
                            codec.encodeTx(op, speed, niveau, direction)
                            true
                        } catch (_: IllegalArgumentException) {
                            false
                        }
                        assertEquals("$op v$speed t$niveau $direction", ok, encode)
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ capacités

    @Test
    fun `les capacités décrivent le Smart`() {
        assertFalse("la base renvoie 0 °C sans chauffe", codec.temperatureReliable)
        assertTrue(codec.tareOnlyAtRest)
        assertEquals(2000L, codec.stopSettleMs)
        // Les températures restent exprimées dans la table de l'application.
        for (level in 0..19) assertEquals(Mcc.celsiusForLevel(level), codec.celsiusForLevel(level))
        assertEquals(11, codec.levelForCelsius(90))
        assertEquals(11, codec.levelAtMost(94))
    }

    /**
     * Contrat de [SmartCodec.programsFor], qui est lui-même le garde-fou : la cuisson manuelle ne
     * reçoit **aucun** programme, sans quoi un réglage manuel pourrait partir sous la fonction d'un
     * programme de l'appli d'origine (bouilloire, riz, nettoyage) — soit un autre octet 19 que celui
     * que l'utilisateur a demandé.
     */
    @Test
    fun `la table des programmes ne s'ouvre qu'aux opérations que Bae nomme`() {
        assertTrue(codec.programsFor(Operation.STANDARD).isEmpty())
        assertEquals(
            listOf(SmartProgram.SAISIR_BRASSE, SmartProgram.SAISIR_REPOS),
            codec.programsFor(Operation.TOAST),
        )
        assertEquals(
            listOf(
                SmartProgram.MALAXER_V4, SmartProgram.MALAXER_V4_INVERSE,
                SmartProgram.MALAXER_REPOS, SmartProgram.MALAXER_REPOS_INVERSE,
            ),
            codec.programsFor(Operation.KNEAD),
        )
        // Aucune vapeur dans la table de la base : la fonction reste hors d'atteinte par cette voie.
        assertTrue(codec.programsFor(Operation.STEAM).isEmpty())
        assertTrue(codec.programsFor(Operation.STOP).isEmpty())
    }

    /**
     * La phase chauffée à l'arrêt de Rissoler, refusée en réglage libre, est acceptée par
     * `SAISIR_REPOS` et émise sous sa fonction. C'est la seule voie que la base admette pour elle.
     */
    @Test
    fun `la phase chauffée à l'arrêt de Saisir ne passe que par son programme`() {
        val repos = SmartProgram.SAISIR_REPOS
        assertFalse(codec.accepts(Operation.TOAST, 0, 19, Direction.COUNTER_CLOCKWISE))
        assertTrue(codec.accepts(Operation.TOAST, 0, 19, Direction.COUNTER_CLOCKWISE, repos))
        val raw = codec.encodeTx(Operation.TOAST, 0, 19, Direction.COUNTER_CLOCKWISE, program = repos)
        assertEquals("fonction Saisir", 4, raw[19].toInt())
        assertEquals("cran 130 °C de la table du fil", 20, raw[10].toInt())
        assertEquals("aucune rotation", 0, raw[16].toInt())
        assertEquals("sens inverse", 1, raw[17].toInt())
    }

    /** La table du fil est celle que la base porte, et elle compte un cran de plus que l'application. */
    @Test
    fun `la table du fil expose les 21 crans de la base`() {
        assertEquals(Smart.TEMPERATURE_LEVELS.size, codec.boardTemperaturesC.size)
        assertEquals(Mcc.TEMPERATURE_LEVELS.size + 1, codec.boardTemperaturesC.size)
        assertEquals(40, codec.boardTemperaturesC[2])
    }

    /**
     * La table de la base ne se laisse pas réécrire par ses lecteurs. Rendue comme l'`IntArray` des
     * constantes, elle laissait n'importe quel appelant modifier `Smart.TEMPERATURE_LEVELS` — c'est-à-dire
     * la table de température de la base, pour tout le processus, le sélecteur de l'écran manuel et
     * l'encodage des trames compris.
     */
    @Test
    fun `la table du fil n est pas le tableau des constantes`() {
        val seen = codec.boardTemperaturesC
        assertEquals(Smart.TEMPERATURE_LEVELS.toList(), seen)
        // aucun lecteur ne peut l'altérer : le type rendu n'a pas de quoi écrire, et il ne partage pas
        // son stockage avec les constantes
        assertEquals(40, Smart.TEMPERATURE_LEVELS[2])
        assertEquals(Mcc.TEMPERATURE_LEVELS.toList(), ConnectCodec.boardTemperaturesC)
    }

    private object ProgrammeEtranger : BoardProgram
}
