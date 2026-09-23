package com.xinye.maoying.model

data class CastPlaylistItem(
    val url: String,
    val title: String = "",
    val episode: String = "",
    val poster: String = "",
)

data class CastMedia(
    val url: String,
    val title: String = "",
    val episode: String = "",
    val poster: String = "",
    val currentTime: Double = 0.0,
    val playlist: List<CastPlaylistItem> = emptyList(),
    val currentIndex: Int = 0,
    val autoPlayNext: Boolean = false,
) {
    fun mediaAt(index: Int, startTime: Double = 0.0): CastMedia? {
        val item = playlist.getOrNull(index) ?: return null
        return copy(
            url = item.url,
            title = item.title.ifBlank { title },
            episode = item.episode,
            poster = item.poster.ifBlank { poster },
            currentTime = startTime,
            currentIndex = index,
        )
    }
}
