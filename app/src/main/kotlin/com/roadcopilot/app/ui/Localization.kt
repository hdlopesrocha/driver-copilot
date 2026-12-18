package com.roadcopilot.app.ui

import android.content.Context
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text as MaterialText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import com.roadcopilot.design.LocalAppLocalizer
import com.roadcopilot.settings.LanguageCatalog
import kotlinx.serialization.json.Json
import java.util.concurrent.ConcurrentHashMap

/**
 * Loads per-language UI dictionaries from assets/i18n/<tag>.json. Missing entries fall back to the
 * English dictionary and then to the original Portuguese text.
 */
object UiTranslator {
    private val json = Json { ignoreUnknownKeys = true }
    private val cache = ConcurrentHashMap<String, Map<String, String>>()
    @Volatile private var languageTag: String = LanguageCatalog.DEFAULT_TAG
    @Volatile private var activeMap: Map<String, String> = emptyMap()
    @Volatile private var englishMap: Map<String, String> = emptyMap()

    private fun load(context: Context, tag: String): Map<String, String> {
        if (tag == LanguageCatalog.DEFAULT_TAG) return emptyMap()
        return cache.getOrPut(tag) {
            runCatching {
                context.applicationContext.assets.open("i18n/$tag.json").bufferedReader(Charsets.UTF_8).use { reader ->
                    val parsed = json.decodeFromString<Map<String, String>>(reader.readText())
                    parsed
                }
            }.getOrDefault(emptyMap())
        }
    }

    /** Loads dictionaries for [tag]; call from a background dispatcher before updating UI state. */
    fun activate(context: Context, tag: String) {
        val normalized = LanguageCatalog.normalize(tag)
        val english = if (normalized == "en-GB") emptyMap() else load(context, "en-GB")
        val target = load(context, normalized)
        englishMap = english
        activeMap = target
        languageTag = normalized
    }

    fun currentLanguage(): String = languageTag

    fun translate(text: String): String {
        if (text.isEmpty() || languageTag == LanguageCatalog.DEFAULT_TAG) return text
        if (languageTag == "en-GB") return activeMap[text] ?: text
        return activeMap[text] ?: englishMap[text] ?: text
    }
}

/** Package-level Text that localizes every displayed string with [LocalAppLocalizer]. */
@Composable
fun Text(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    fontSize: TextUnit = TextUnit.Unspecified,
    fontStyle: FontStyle? = null,
    fontWeight: FontWeight? = null,
    fontFamily: FontFamily? = null,
    letterSpacing: TextUnit = TextUnit.Unspecified,
    textDecoration: TextDecoration? = null,
    textAlign: TextAlign? = null,
    lineHeight: TextUnit = TextUnit.Unspecified,
    overflow: TextOverflow = TextOverflow.Clip,
    softWrap: Boolean = true,
    maxLines: Int = Int.MAX_VALUE,
    minLines: Int = 1,
    onTextLayout: ((TextLayoutResult) -> Unit)? = null,
    style: TextStyle = LocalTextStyle.current,
) {
    val loc = LocalAppLocalizer.current
    MaterialText(
        text = loc(text),
        modifier = modifier,
        color = color,
        fontSize = fontSize,
        fontStyle = fontStyle,
        fontWeight = fontWeight,
        fontFamily = fontFamily,
        letterSpacing = letterSpacing,
        textDecoration = textDecoration,
        textAlign = textAlign,
        lineHeight = lineHeight,
        overflow = overflow,
        softWrap = softWrap,
        maxLines = maxLines,
        minLines = minLines,
        onTextLayout = onTextLayout,
        style = style,
    )
}
