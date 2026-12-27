/*
 * Programmes du Monsieur Cuisine Smart et les réglages que l'appli d'origine leur impose.
 *
 * Table calquée sur la décompilation de Toque 0.15.0 (SmartProgram.java).
 * Le commentaire au-dessus de chaque groupe reprend le repère de capture noté dans cette source.
 */
package app.toque.core.protocol

/**
 * @property function fonction émise sur le fil (octet 19).
 * @property level niveau de température émis sur le fil (octet 10, table [Smart.TEMPERATURE_LEVELS]).
 * @property celsius température exacte émise sur le fil (octet 12) ; 0 si le programme n'en donne pas.
 * @property speedHalfSteps vitesse en demi-pas (octet 16).
 * @property reverse sens inverse (octet 17).
 * @property defaultS durée proposée, en secondes, entre [minS] et [maxS].
 * @property operation opération de l'application sous laquelle le programme est lancé.
 * @property minCelsius plage de réglage de [celsius] ; réduite à [celsius] si elle n'est pas réglable.
 */
enum class SmartProgram(
    val function: Int,
    val level: Int,
    val celsius: Int,
    val speedHalfSteps: Int,
    val reverse: Boolean,
    val defaultS: Int,
    val minS: Int,
    val maxS: Int,
    val operation: Operation = Operation.STANDARD,
    val minCelsius: Int = celsius,
    val maxCelsius: Int = celsius,
) : BoardProgram {
    // 12-mixer 19:11:17
    MIXER(12, 0, 0, 16, false, 30, 30, 120),
    // 14-eau 19:28:33
    SMOOTHIE(13, 0, 0, 20, false, 60, 30, 120),
    // 14-eau 19:23:20
    EGGS(8, 1, 130, 2, false, 480, 60, 1200),
    // 14-eau 19:24:40
    SOUS_VIDE(9, 1, 60, 2, true, 21600, 900, 43200, minCelsius = 40, maxCelsius = 85),
    // 14-eau 19:30:31
    RICE(1, 14, 100, 2, true, 1800, 1200, 2400),
    // 14-eau 19:31:24
    KETTLE(3, 14, 100, 2, true, 600, 60, 1200),

    // 16-etapes-mc30, 16:45:54 à 17:03:47
    MIJOTER_BRASSE(10, 1, 90, 2, true, 14400, 900, 28800, minCelsius = 60, maxCelsius = 100),
    MIJOTER_REPOS(10, 1, 90, 0, true, 14400, 900, 28800, minCelsius = 60, maxCelsius = 100),
    FERMENTER_BRASSE(11, 1, 40, 2, true, 28800, 1800, 43200, minCelsius = 30, maxCelsius = 50),
    FERMENTER_REPOS(11, 1, 40, 0, true, 28800, 1800, 43200, minCelsius = 30, maxCelsius = 50),

    // 16-etapes-mc30, 16:39:01 à 16:43:50
    SAISIR_BRASSE(4, 20, 0, 2, true, 420, 60, 840, Operation.TOAST),
    SAISIR_REPOS(4, 20, 0, 0, true, 420, 60, 840, Operation.TOAST),
    MALAXER_V4(5, 0, 0, 8, false, 120, 30, 120, Operation.KNEAD),
    MALAXER_V4_INVERSE(5, 0, 0, 8, true, 120, 30, 120, Operation.KNEAD),
    MALAXER_REPOS(5, 0, 0, 0, false, 120, 30, 120, Operation.KNEAD),
    MALAXER_REPOS_INVERSE(5, 0, 0, 0, true, 120, 30, 120, Operation.KNEAD),

    // 16-etapes-mc30, 17:06:31 à 17:12:00 : prélavage et les quatre phases du nettoyage
    PRELAVAGE_V10(6, 1, 0, 20, false, 90, 90, 90),
    PRELAVAGE_V4_INVERSE(6, 1, 0, 8, true, 90, 90, 90),
    NETTOYAGE_V10(7, 1, 0, 20, false, 1035, 1035, 1035),
    NETTOYAGE_CHAUFFE(7, 2, 0, 2, false, 1035, 1035, 1035),
    NETTOYAGE_V4_INVERSE(7, 1, 0, 8, true, 1035, 1035, 1035),
    NETTOYAGE_FIN(7, 0, 0, 20, false, 1035, 1035, 1035);

    /** Vitesse en niveaux entiers, comme dans le reste de l'application. */
    val speed: Int get() = speedHalfSteps / 2

    val direction: Direction get() = if (reverse) Direction.COUNTER_CLOCKWISE else Direction.CLOCKWISE

    /** Prélavage ou nettoyage. */
    val nettoyage: Boolean get() = function == 6 || function == 7

    /** Température visée en °C : [celsius], sinon celle que désigne [level]. */
    val targetCelsius: Int get() = if (celsius > 0) celsius else Smart.TEMPERATURE_LEVELS.getOrElse(level) { 0 }

    /** Cette température exacte est-elle dans la plage de l'appli d'origine. Faux sans [celsius]. */
    fun allowsCelsius(value: Int): Boolean = celsius > 0 && value in minCelsius..maxCelsius

    companion object {
        /**
         * Niveau de température de l'application (table [Mcc.TEMPERATURE_LEVELS], celle du Connect)
         * correspondant à [celsius] : le niveau exact, sinon le plus proche en dessous.
         *
         * Lève [IllegalStateException] pour une température non nulle sous 37 °C, qui n'a aucun niveau.
         */
        fun toqueLevelFor(celsius: Int): Int {
            if (celsius == 0) return 0
            val level = Mcc.levelAtMost(celsius)
            check(level > 0) { "aucun niveau de température pour $celsius °C" }
            return level
        }
    }
}
