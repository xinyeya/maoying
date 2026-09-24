package com.xinye.maoying.download

import org.json.JSONObject

/**
 * 网页交给 Android 原生下载层的媒体信息。
 */
data class DownloadMedia(
    val url: String,
    val title: String,
    val episodeTitle: String,
    val poster: String,
    val source: String,
    val sourceName: String,
    val mediaId: String,
    val episodeId: String,
    val totalEpisodes: Int,
    val quality: String,
) {
    val recordId: String
        get() = "$source:$mediaId:${episodeId.ifBlank { "movie" }}"

    fun toMetadataJson(createdAt: Long = System.currentTimeMillis()): JSONObject = JSONObject().apply {
        put("recordId", recordId)
        put("title", title)
        put("episodeTitle", episodeTitle)
        put("poster", poster)
        put("source", source)
        put("sourceName", sourceName)
        put("mediaId", mediaId)
        put("episodeId", episodeId)
        put("totalEpisodes", totalEpisodes)
        put("quality", quality)
        put("createdAt", createdAt)
    }

    companion object {
        fun fromJson(json: JSONObject): DownloadMedia? {
            val url = json.optString("url").trim()
            val title = json.optString("title").trim()
            val source = json.optString("source").trim()
            val mediaId = json.optString("mediaId").trim()
            if (url.isBlank() || title.isBlank() || source.isBlank() || mediaId.isBlank()) return null
            if (!url.startsWith("http://") && !url.startsWith("https://")) return null

            return DownloadMedia(
                url = url,
                title = title,
                episodeTitle = json.optString("episodeTitle").trim(),
                poster = json.optString("poster").trim(),
                source = source,
                sourceName = json.optString("sourceName", source).trim().ifBlank { source },
                mediaId = mediaId,
                episodeId = json.optString("episodeId").trim(),
                totalEpisodes = json.optInt("totalEpisodes", 1).coerceAtLeast(1),
                quality = normalizeQuality(json.optString("quality", "720p")),
            )
        }

        fun normalizeQuality(value: String): String = when (value.lowercase()) {
            "480p", "sd" -> "480p"
            "1080p", "fullhd", "fhd" -> "1080p"
            "best", "original", "最高", "原画" -> "best"
            else -> "720p"
        }
    }
}

/**
 * 持久化在 Media3 DownloadRequest.data 中，下载列表和服务器同步都从这里恢复信息。
 */
data class DownloadMetadata(
    val recordId: String,
    val title: String,
    val episodeTitle: String,
    val poster: String,
    val source: String,
    val sourceName: String,
    val mediaId: String,
    val episodeId: String,
    val totalEpisodes: Int,
    val quality: String,
    val resolution: String,
    val createdAt: Long,
) {
    val displayTitle: String
        get() = if (episodeTitle.isBlank()) title else "$title · $episodeTitle"

    companion object {
        fun fromBytes(data: ByteArray): DownloadMetadata? = runCatching {
            val json = JSONObject(data.toString(Charsets.UTF_8))
            DownloadMetadata(
                recordId = json.optString("recordId"),
                title = json.optString("title", "未命名视频"),
                episodeTitle = json.optString("episodeTitle"),
                poster = json.optString("poster"),
                source = json.optString("source"),
                sourceName = json.optString("sourceName"),
                mediaId = json.optString("mediaId"),
                episodeId = json.optString("episodeId"),
                totalEpisodes = json.optInt("totalEpisodes", 1).coerceAtLeast(1),
                quality = json.optString("quality", "720p"),
                resolution = json.optString("resolution"),
                createdAt = json.optLong("createdAt", System.currentTimeMillis()),
            )
        }.getOrNull()
    }
}
