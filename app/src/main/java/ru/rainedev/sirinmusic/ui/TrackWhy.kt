package ru.rainedev.sirinmusic.ui

import ru.rainedev.sirinmusic.R
import ru.rainedev.sirinmusic.data.Track
import ru.rainedev.sirinmusic.strings
import androidx.compose.runtime.Composable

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

/** Сервер присылает и источник, и объяснение; оба видны, когда они различаются. */
@Composable
fun trackWhyLabel(track: Track?): String? {
    val t = track ?: return null
    val source = radioSourceLabelRes(t.source)?.let { strings(it) } ?: t.source?.takeIf { it.isNotBlank() }
    val explanation = t.explanation?.trim()?.takeIf { it.isNotEmpty() && it != t.source }
    return listOfNotNull(source, explanation).distinct().joinToString(" · ").ifBlank { null }
}
