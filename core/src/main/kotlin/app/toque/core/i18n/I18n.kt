package app.toque.core.i18n

import app.toque.core.json.Json
import java.util.Locale

/**
 * Une langue de l'interface. Le français est la langue source (textes écrits dans le code) ;
 * les autres viennent chacune d'un fichier `lang/<code>.json` : { "_name": "English", "texte français": "traduction", … }.
 */
class Language(val code: String, val name: String, val texts: Map<String, String>) {
    val locale: Locale = Locale.forLanguageTag(code)
}

object I18n {
    /** Valeur du réglage : langue du système. */
    const val AUTO = "auto"

    val FRENCH = Language("fr", "Français", emptyMap())

    /** Langues disponibles : le français, puis celles des fichiers, par nom. */
    @Volatile var languages: List<Language> = listOf(FRENCH)
        private set

    @Volatile var current: Language = FRENCH

    val code: String get() = current.code
    val locale: Locale get() = current.locale

    /** Lit un fichier de langue. Les clés commençant par « _ » sont des informations (nom…). */
    fun parse(code: String, json: String): Language {
        val o = Json.parse(json) as? Map<*, *> ?: throw IllegalArgumentException("$code : objet JSON attendu")
        val texts = HashMap<String, String>()
        for ((k, v) in o) {
            if (k !is String || k.startsWith("_")) continue
            // une traduction aux paramètres différents ferait planter String.format : on garde le français
            if (v is String && v.isNotEmpty() && placeholders(v) == placeholders(k)) texts[k] = v
        }
        val name = (o["_name"] as? String)?.takeIf { it.isNotBlank() } ?: code
        return Language(code, name, texts)
    }

    /** Remplace les langues disponibles (une langue de même code plus loin dans la liste l'emporte). */
    fun install(files: Collection<Language>) {
        val byCode = LinkedHashMap<String, Language>()
        for (l in files) if (l.code != FRENCH.code) byCode[l.code] = l
        languages = listOf(FRENCH) + byCode.values.sortedBy { it.name.lowercase(Locale.ROOT) }
        current = find(current.code) ?: FRENCH
    }

    fun find(code: String?): Language? {
        if (code.isNullOrBlank()) return null
        val c = code.lowercase(Locale.ROOT)
        return languages.firstOrNull { it.code.lowercase(Locale.ROOT) == c }
            ?: languages.firstOrNull { it.code.lowercase(Locale.ROOT).substringBefore('-') == c.substringBefore('-') }
    }

    /** Langue effective d'après le réglage (« auto » ou un code) et la langue du système. */
    fun resolve(setting: String?, systemLanguage: String): Language =
        if (setting.isNullOrBlank() || setting == AUTO) find(systemLanguage) ?: find("en") ?: FRENCH
        else find(setting) ?: FRENCH

    fun select(code: String?) {
        current = find(code) ?: FRENCH
    }

    private val PLACEHOLDER = Regex("""%(?:\d+\$)?[-#+ 0,(]*\d*(?:\.\d+)?[a-zA-Z%]""")

    /** Paramètres d'un texte, dans l'ordre (%s, %d, %.1f…). */
    fun placeholders(text: String): List<String> = PLACEHOLDER.findAll(text).map { it.value }.toList()
}

/** Traduit un texte écrit en français dans la langue de l'interface (le français s'il manque). */
fun tr(fr: String): String = I18n.current.texts[fr] ?: fr

/**
 * Comme [tr], avec des paramètres au format `String.format` (%s, %d…). Ne lève jamais : la boucle
 * moteur construit ses messages d'alerte avec, une traduction mal formée retombe sur le français.
 */
fun tr(fr: String, vararg args: Any?): String =
    try {
        String.format(I18n.locale, tr(fr), *args)
    } catch (_: java.util.IllegalFormatException) {
        try {
            String.format(I18n.locale, fr, *args)
        } catch (_: java.util.IllegalFormatException) {
            fr
        }
    }

/** Marque un texte à traduire plus tard avec [tr] (sans le traduire tout de suite). */
fun trKey(fr: String): String = fr
