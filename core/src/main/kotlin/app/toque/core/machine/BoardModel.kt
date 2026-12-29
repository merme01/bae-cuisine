package app.toque.core.machine

import app.toque.core.protocol.BoardCodec
import app.toque.core.protocol.ConnectCodec
import app.toque.core.protocol.SmartCodec

/**
 * Les deux robots pilotés, avec ce qui les distingue : port série, débit, appli d'origine et codec.
 *
 * La détection est une fonction pure ([detect]) ; la lecture des propriétés Android est faite par
 * l'application (`HardwareProbe`).
 */
enum class BoardModel(
    val device: String,
    val baud: Int,
    val stockPackage: String,
    /**
     * Activité d'accueil de l'appli d'origine (`category.HOME`), quand elle est **constatée** sur le
     * robot. `null` ailleurs : `set-home-activity` sait retrouver l'accueil d'un paquet seul, et on
     * préfère le laisser chercher plutôt que d'inventer un nom de classe (contrainte globale 8).
     */
    val stockHomeActivity: String? = null,
) {
    /** Monsieur Cuisine Connect SKMC 1200 (MT6580). */
    CONNECT("/dev/ttyMT0", 4800, "de.silpion.mc2"),

    /** Monsieur Cuisine Smart SKMS 1200 (MT8167, `ro.product.model` = SPM288). */
    SMART("/dev/ttyMT1", 9600, "com.tecpal.device.mc30", "com.tecpal.device.activity.MainActivity");

    /** Une instance neuve : le codec du Smart a un état. */
    fun newCodec(): BoardCodec = when (this) {
        CONNECT -> ConnectCodec
        SMART -> SmartCodec()
    }

    companion object {
        /**
         * Reconnaît le robot d'après `ro.product.model`, `ro.board.platform` et `ro.hardware`.
         * Chaque modèle doit être identifié **positivement** : rien de reconnu, ou des indices des
         * deux modèles à la fois, donne `null`, et le port série reste alors fermé. Écrire les trames
         * d'un modèle à la base de l'autre est un risque matériel non évalué.
         *
         * La présence de `/dev/ttyMT1` n'est volontairement pas un indice : rien n'établit que le
         * Connect n'a pas ce nœud. [RootSerialTransport] vérifie en revanche que le port du modèle
         * reconnu existe avant de l'ouvrir.
         */
        fun detect(productModel: String, platform: String, hardware: String): BoardModel? {
            val chips = listOf(platform, hardware).map { it.trim().lowercase() }
            val smart = productModel.trim().equals("SPM288", ignoreCase = true) || "mt8167" in chips
            val connect = "mt6580" in chips
            return when {
                smart && !connect -> SMART
                connect && !smart -> CONNECT
                else -> null
            }
        }

        /**
         * Codec à donner à la boucle de pilotage. Il suit la **liaison**, pas seulement le matériel :
         * hors liaison réelle, la base est [SimBoard] (démo) ou le jumeau numérique, qui parlent le
         * protocole du Connect, même quand l'application tourne sur un Smart.
         */
        fun codecFor(realHardware: Boolean, detected: BoardModel?): BoardCodec =
            if (realHardware && detected != null) detected.newCodec() else ConnectCodec
    }
}
