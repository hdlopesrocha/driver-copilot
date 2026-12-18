package com.roadcopilot.settings

import java.util.Locale

data class AppLanguage(val tag: String, val nativeName: String, val englishName: String)

/**
 * All European languages offered for the app interface, voice, routing instructions and search.
 * Languages with a bundled UI dictionary are translated directly; any missing string falls back to
 * English (and then to the original Portuguese text).
 */
object LanguageCatalog {
    const val DEFAULT_TAG = "pt-PT"

    val languages: List<AppLanguage> = listOf(
        AppLanguage("pt-PT", "Português", "Portuguese"),
        AppLanguage("en-GB", "English", "English"),
        AppLanguage("es-ES", "Español", "Spanish"),
        AppLanguage("fr-FR", "Français", "French"),
        AppLanguage("it-IT", "Italiano", "Italian"),
        AppLanguage("de-DE", "Deutsch", "German"),
        AppLanguage("pl-PL", "Polski", "Polish"),
        AppLanguage("nl-NL", "Nederlands", "Dutch"),
        AppLanguage("sv-SE", "Svenska", "Swedish"),
        AppLanguage("da-DK", "Dansk", "Danish"),
        AppLanguage("nb-NO", "Norsk bokmål", "Norwegian Bokmål"),
        AppLanguage("fi-FI", "Suomi", "Finnish"),
        AppLanguage("is-IS", "Íslenska", "Icelandic"),
        AppLanguage("fo-FO", "Føroyskt", "Faroese"),
        AppLanguage("cs-CZ", "Čeština", "Czech"),
        AppLanguage("sk-SK", "Slovenčina", "Slovak"),
        AppLanguage("hu-HU", "Magyar", "Hungarian"),
        AppLanguage("ro-RO", "Română", "Romanian"),
        AppLanguage("bg-BG", "Български", "Bulgarian"),
        AppLanguage("el-GR", "Ελληνικά", "Greek"),
        AppLanguage("hr-HR", "Hrvatski", "Croatian"),
        AppLanguage("sr-RS", "Српски", "Serbian"),
        AppLanguage("bs-BA", "Bosanski", "Bosnian"),
        AppLanguage("sl-SI", "Slovenščina", "Slovenian"),
        AppLanguage("mk-MK", "Македонски", "Macedonian"),
        AppLanguage("sq-AL", "Shqip", "Albanian"),
        AppLanguage("lt-LT", "Lietuvių", "Lithuanian"),
        AppLanguage("lv-LV", "Latviešu", "Latvian"),
        AppLanguage("et-EE", "Eesti", "Estonian"),
        AppLanguage("uk-UA", "Українська", "Ukrainian"),
        AppLanguage("ru-RU", "Русский", "Russian"),
        AppLanguage("be-BY", "Беларуская", "Belarusian"),
        AppLanguage("tr-TR", "Türkçe", "Turkish"),
        AppLanguage("ca-ES", "Català", "Catalan"),
        AppLanguage("gl-ES", "Galego", "Galician"),
        AppLanguage("eu-ES", "Euskara", "Basque"),
        AppLanguage("cy-GB", "Cymraeg", "Welsh"),
        AppLanguage("ga-IE", "Gaeilge", "Irish"),
        AppLanguage("gd-GB", "Gàidhlig", "Scottish Gaelic"),
        AppLanguage("mt-MT", "Malti", "Maltese"),
        AppLanguage("lb-LU", "Lëtzebuergesch", "Luxembourgish"),
        AppLanguage("br-FR", "Brezhoneg", "Breton"),
        AppLanguage("co-FR", "Corsu", "Corsican"),
        AppLanguage("oc-FR", "Occitan", "Occitan"),
        AppLanguage("rm-CH", "Rumantsch", "Romansh"),
        AppLanguage("ka-GE", "ქართული", "Georgian"),
        AppLanguage("hy-AM", "Հայերեն", "Armenian"),
        AppLanguage("az-AZ", "Azərbaycanca", "Azerbaijani"),
    )

    private val byTag: Map<String, AppLanguage> = languages.associateBy { it.tag.lowercase(Locale.ROOT) }
    private val byBase: Map<String, AppLanguage> = languages.groupBy { it.tag.substringBefore('-').lowercase(Locale.ROOT) }
        .mapValues { it.value.first() }

    fun normalize(tag: String?): String {
        val raw = tag?.trim()?.replace('_', '-')?.takeIf { it.isNotEmpty() } ?: return DEFAULT_TAG
        val exact = byTag[raw.lowercase(Locale.ROOT)]?.tag
        if (exact != null) return exact
        val base = raw.substringBefore('-').lowercase(Locale.ROOT)
        return byBase[base]?.tag ?: DEFAULT_TAG
    }

    fun byTag(tag: String?): AppLanguage? {
        val normalized = normalize(tag)
        return byTag[normalized.lowercase(Locale.ROOT)]
    }

    fun baseLanguage(tag: String?): String = normalize(tag).substringBefore('-').lowercase(Locale.ROOT)
}
