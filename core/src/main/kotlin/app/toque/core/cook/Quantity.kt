package app.toque.core.cook

import app.toque.core.i18n.I18n

/**
 * Lecture et mise à l'échelle des quantités d'ingrédients (COOK-M5) : « 200 », « 1,5 », « ½ », « 1 ½ »,
 * « 1/2 », « 1 1/2 », « 1 000 », fourchettes « 2-3 » et « 2 à 3 ». Une seule fonction, utilisée par le
 * nettoyage des recettes, la limite du bol et les rappels de dose.
 */
object Quantity {
    /** Quantité lue : [low] = [high] sauf pour une fourchette. */
    data class Amount(val low: Double, val high: Double) {
        val range: Boolean get() = low != high
    }

    private const val ONE = """\d{1,3}(?:[ \u00a0\u202f]\d{3})+|\d+\s+\d+/\d+|\d+/\d+|\d*\s*[½¼¾⅓⅔]|\d+(?:[.,]\d+)?"""
    private val SINGLE = Regex("^($ONE)$")
    private val RANGE = Regex("^($ONE)\\s*(?:-|–|à|a)\\s*($ONE)$")
    private val MIXED = Regex("""^(\d+)\s+(\d+)/(\d+)$""")
    private val FRACTION = Regex("""^(\d+)/(\d+)$""")
    private val GLYPH = Regex("""^(\d*)\s*([½¼¾⅓⅔])$""")
    private val THOUSANDS = Regex("""[ \u00a0\u202f]""")

    /** Quantité lue, ou null si le texte n'en est pas une (« une pincée », division par zéro…). */
    fun parse(text: String): Amount? {
        val t = text.trim()
        if (t.isEmpty()) return null
        SINGLE.matchEntire(t)?.let { m -> val v = one(m.groupValues[1]) ?: return null; return Amount(v, v) }
        RANGE.matchEntire(t)?.let { m ->
            val a = one(m.groupValues[1]) ?: return null
            val b = one(m.groupValues[2]) ?: return null
            return if (b >= a) Amount(a, b) else null
        }
        return null
    }

    private fun one(s: String): Double? {
        val t = s.trim()
        val v = MIXED.matchEntire(t)?.let { m -> div(m.groupValues[2], m.groupValues[3])?.let { m.groupValues[1].toDouble() + it } }
            ?: FRACTION.matchEntire(t)?.let { m -> div(m.groupValues[1], m.groupValues[2]) }
            ?: GLYPH.matchEntire(t)?.let { m ->
                val f = when (m.groupValues[2]) { "½" -> 0.5; "¼" -> 0.25; "¾" -> 0.75; "⅓" -> 1.0 / 3; else -> 2.0 / 3 }
                (m.groupValues[1].toDoubleOrNull() ?: 0.0) + f
            }
            ?: THOUSANDS.replace(t, "").replace(',', '.').toDoubleOrNull()
        return v?.takeIf { it.isFinite() && it >= 0 }
    }

    private fun div(a: String, b: String): Double? {
        val d = b.toDoubleOrNull() ?: return null
        if (d == 0.0) return null
        return (a.toDoubleOrNull() ?: return null) / d
    }

    /**
     * Nombre affiché : entier à partir de 20 ou s'il tombe juste, sinon une décimale (« 0,8 »).
     *
     * La langue de l'interface décide du séparateur — l'amont a localisé les doses (I18n.locale), et
     * notre extraction de StepDoses vers ici avait gardé Locale.FRANCE en dur : un utilisateur anglais
     * lisait « 0,8 ». Les deux suffixes sont retirés, le séparateur dépendant de la locale.
     */
    fun format(v: Double): String =
        if (v >= 20 || v == Math.floor(v)) Math.round(v).toString()
        else String.format(I18n.locale, "%.1f", v).removeSuffix(",0").removeSuffix(".0")

    /** Quantité multipliée par [k] ; texte rendu tel quel s'il n'est pas une quantité lisible. */
    fun scale(text: String, k: Double): String {
        if (k == 1.0) return text.trim()
        val a = parse(text) ?: return text.trim()
        return if (a.range) format(a.low * k) + "-" + format(a.high * k) else format(a.low * k)
    }

    // nombre entier lu d'abord (« 1 000 g », « 1/2 l », « 1 1/2 l »), jamais un bout de nombre
    private val METRIC = Regex("""(?<![\d.,/])(\d{1,3}(?:[ \u00a0\u202f]\d{3})+|\d+\s+\d+/\d+|\d+/\d+|\d+(?:[.,]\d+)?)\s*(kg|g|ml|cl|l)(?![\p{L}\d'’])""")

    /** Quantités métriques d'un texte (« 200 g de farine ») multipliées par [k]. */
    fun scaleMetric(text: String, k: Double): String {
        if (k == 1.0) return text
        return METRIC.replace(text) { m ->
            val v = parse(m.groupValues[1])?.low ?: return@replace m.value
            format(v * k) + m.value.substring(m.groupValues[1].length)
        }
    }
}
