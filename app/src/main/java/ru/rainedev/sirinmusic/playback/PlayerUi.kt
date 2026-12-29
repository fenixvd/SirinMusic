package ru.rainedev.sirinmusic.playback

import ru.rainedev.sirinmusic.data.Track

internal const val LOCAL_SESSION_PREFIX = "local:"

data class PlayerUi(
    val current: Track? = null,
    val queue: List<Track> = emptyList(),
    val queueIndex: Int = -1,
    val sourceKey: String? = null,
    val sessionId: String? = null,
    val contextIds: List<String> = emptyList(),
    val maturity: String? = null,
    val mode: String = "",
    val isPlaying: Boolean = false,
    val positionSec: Double = 0.0,
    val durationSec: Double = 0.0,
    val busy: Boolean = false,
    val error: String? = null,
    val favorites: Set<Long> = emptySet(),
    val ratings: Map<Long, String> = emptyMap(),
    val ratingPending: Set<Long> = emptySet(),
    val fixed: Boolean = false,
    val ended: Boolean = false,
    val repeatOne: Boolean = false,
    val repeatAll: Boolean = false,
) {
    val hasServerSession: Boolean
        get() = !sessionId.isNullOrBlank() && !sessionId.startsWith(LOCAL_SESSION_PREFIX)

    internal fun canRefreshFromServer(): Boolean =
        !busy && (current == null || (hasServerSession && !ended))

    internal fun finishRating(session: String, id: Long, rating: String?): PlayerUi {
        if (sessionId != session) return this
        return copy(
            ratings = if (rating == null) ratings else ratings + (id to rating),
            ratingPending = ratingPending - id,
        )
    }
}
