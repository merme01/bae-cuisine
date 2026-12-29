package app.toque.machine

import android.os.Build
import app.toque.core.machine.BoardModel

/**
 * Lit sur Android les propriétés du robot et les soumet à [BoardModel.detect]. Sans root : une fois
 * par processus (interface et machine), les propriétés ne changeant pas en cours de route.
 */
object HardwareProbe {
    private val productModel: String get() = Build.MODEL.orEmpty() // ro.product.model
    private val hardware: String get() = Build.HARDWARE.orEmpty() // ro.hardware
    private val platform: String by lazy { property("ro.board.platform") }

    /** `null` : robot non reconnu, le port série ne doit pas être ouvert. */
    val model: BoardModel? by lazy { BoardModel.detect(productModel, platform, hardware) }

    /** Ce qui a été lu, pour l'alerte et le journal. */
    val signals: String get() = listOf(productModel, platform, hardware).joinToString(" / ") { it.ifEmpty { "?" } }

    private fun property(name: String): String = try {
        val p = ProcessBuilder("getprop", name).start()
        p.inputStream.bufferedReader().use { it.readText() }.trim()
    } catch (_: Exception) {
        ""
    }
}
