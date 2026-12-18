package com.roadcopilot.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LanguageCatalogTest {
    @Test
    fun includesRequestedAndAllEuropeanLanguages() {
        val tags = LanguageCatalog.languages.map { it.tag }.toSet()
        assertTrue(tags.containsAll(listOf("pt-PT", "en-GB", "fr-FR", "es-ES", "it-IT", "de-DE", "pl-PL")))
        assertTrue(tags.containsAll(listOf("nl-NL", "sv-SE", "da-DK", "nb-NO", "fi-FI", "cs-CZ", "sk-SK", "hu-HU", "ro-RO", "bg-BG", "el-GR", "hr-HR", "sr-RS", "sl-SI", "lt-LT", "lv-LV", "et-EE", "uk-UA", "ru-RU", "tr-TR", "cy-GB", "ga-IE", "mt-MT", "lb-LU", "ka-GE")))
        assertTrue(LanguageCatalog.languages.size >= 40)
    }

    @Test
    fun normalizesTagsAndAliasesSafely() {
        assertEquals("fr-FR", LanguageCatalog.normalize("fr"))
        assertEquals("fr-FR", LanguageCatalog.normalize("fr_FR"))
        assertEquals("de-DE", LanguageCatalog.normalize("de-de"))
        assertEquals("pt-PT", LanguageCatalog.normalize("unknown"))
        assertEquals("pt-PT", LanguageCatalog.normalize(null))
        assertEquals("fr", LanguageCatalog.baseLanguage("fr-FR"))
        assertNotNull(LanguageCatalog.byTag("pl-PL"))
    }

    @Test
    fun settingsDefaultUsesPortuguese() {
        assertEquals("pt-PT", AppSettings().appLanguage)
    }
}
