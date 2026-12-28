package ru.rainedev.sirinmusic.ui

import ru.rainedev.sirinmusic.R
import ru.rainedev.sirinmusic.data.Track
import ru.rainedev.sirinmusic.strings
import androidx.compose.runtime.Composable
import java.util.Locale

fun radioSourceLabelRes(code: String?): Int? = when (code) {
    "exploit" -> R.string.radio_source_exploit
    "transition" -> R.string.radio_source_transition
    "explore", "explore_adjacent" -> R.string.radio_source_explore
    "resurface" -> R.string.radio_source_resurface
    "new_in_library" -> R.string.radio_source_new
    "wildcard" -> R.string.radio_source_wildcard
    "radio_start" -> R.string.radio_source_radio_start
    "refill" -> R.string.radio_source_refill
    "manual" -> R.string.radio_source_manual
    "back" -> R.string.radio_source_back
    else -> null
}

/** Сервер присылает технические коды источника и этапа выбора трека. */
@Composable
fun trackWhyLabel(track: Track?): String? {
    val t = track ?: return null
    val source = t.source?.trim()?.takeIf { it.isNotEmpty() }?.let { code ->
        radioSourceLabelRes(code.lowercase(Locale.ROOT))?.let { strings(it) } ?: code
    }
    val explanation = t.explanation?.split('·')?.mapNotNull { part ->
        val token = part.trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        when (val code = token.lowercase(Locale.ROOT)) {
            "sequence" -> strings(R.string.radio_explanation_sequence)
            else -> radioSourceLabelRes(code)?.let { strings(it) } ?: token
        }
    }.orEmpty()
    return (listOfNotNull(source) + explanation).distinct().joinToString(" · ").ifBlank { null }
}
