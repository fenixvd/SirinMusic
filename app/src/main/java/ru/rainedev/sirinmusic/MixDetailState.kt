package ru.rainedev.sirinmusic

import ru.rainedev.sirinmusic.data.Mix
import ru.rainedev.sirinmusic.data.Playlist
import ru.rainedev.sirinmusic.data.Track

data class MixDetailState(
    val kind: String? = null,
    val mix: Mix? = null,
    val title: String = "",
    val tracks: List<Track> = emptyList(),
    val playlist: Playlist? = null,
    val loading: Boolean = false,
    val reordered: Boolean = false,
)
