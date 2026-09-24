package com.xinye.maoying.web

import android.net.Uri
import android.util.Log
import android.webkit.WebView
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.xinye.maoying.AppConfig
import com.xinye.maoying.download.DownloadMedia
import com.xinye.maoying.model.CastMedia
import com.xinye.maoying.model.CastPlaylistItem
import org.json.JSONArray
import org.json.JSONObject

class CastWebBridge(
    private val webView: WebView,
    private val host: Host,
) {
    interface Host {
        fun onStartCast(media: CastMedia)
        fun onCastCommand(command: String, value: Double?)
        fun onStartDownload(media: DownloadMedia)
        fun onStartBatchDownload(items: List<DownloadMedia>)
        fun onOpenDownloads()
    }

    private var replyProxy: JavaScriptReplyProxy? = null

    fun install(): Boolean {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            Log.e(TAG, "当前 Android System WebView 不支持 WEB_MESSAGE_LISTENER")
            return false
        }

        WebViewCompat.addWebMessageListener(
            webView,
            AppConfig.BRIDGE_NAME,
            setOf(AppConfig.WEB_ALLOWED_ORIGIN),
        ) { _: WebView,
            message: WebMessageCompat,
            sourceOrigin: Uri,
            isMainFrame: Boolean,
            proxy: JavaScriptReplyProxy ->

            if (!isMainFrame || sourceOrigin.toString() != AppConfig.WEB_ALLOWED_ORIGIN) {
                Log.w(TAG, "拒绝非可信来源消息: $sourceOrigin")
                return@addWebMessageListener
            }

            val text = message.data ?: return@addWebMessageListener
            replyProxy = proxy
            handleMessage(text)
        }
        return true
    }

    fun sendState(
        state: String,
        deviceName: String? = null,
        message: String? = null,
        errorCode: String? = null,
        currentTime: Long? = null,
        duration: Long? = null,
    ) {
        val payload = JSONObject().apply {
            put("event", "castStateChanged")
            put("state", state)
            if (!deviceName.isNullOrBlank()) put("deviceName", deviceName)
            if (!message.isNullOrBlank()) put("message", message)
            if (!errorCode.isNullOrBlank()) put("errorCode", errorCode)
            if (currentTime != null) put("currentTime", currentTime)
            if (duration != null) put("duration", duration)
        }
        replyProxy?.postMessage(payload.toString())
    }

    fun sendEpisodeChanged(episodeIndex: Int) {
        val payload = JSONObject().apply {
            put("event", "castEpisodeChanged")
            put("episodeIndex", episodeIndex)
        }
        replyProxy?.postMessage(payload.toString())
    }

    fun sendDownloadState(
        state: String,
        message: String? = null,
        id: String? = null,
        done: Int? = null,
        total: Int? = null,
    ) {
        val payload = JSONObject().apply {
            put("event", "downloadStateChanged")
            put("state", state)
            if (!message.isNullOrBlank()) put("message", message)
            if (!id.isNullOrBlank()) put("id", id)
            if (done != null) put("done", done)
            if (total != null) put("total", total)
        }
        replyProxy?.postMessage(payload.toString())
    }

    private fun handleMessage(raw: String) {
        try {
            val payload = JSONObject(raw)
            when (payload.optString("action")) {
                "startCast" -> handleStartCast(payload)
                "castCommand" -> {
                    val command = payload.optString("command")
                    val value = if (payload.has("value")) payload.optDouble("value") else null
                    host.onCastCommand(command, value)
                }
                "startDownload" -> {
                    val media = payload.optJSONObject("media")?.let(DownloadMedia::fromJson)
                    if (media == null) {
                        sendDownloadState("error", "下载参数不完整")
                    } else {
                        host.onStartDownload(media)
                    }
                }
                "startSeasonDownload" -> {
                    val array = payload.optJSONArray("items")
                    val items = buildList {
                        if (array != null) {
                            for (index in 0 until array.length()) {
                                array.optJSONObject(index)?.let(DownloadMedia::fromJson)?.let(::add)
                            }
                        }
                    }
                    if (items.isEmpty()) {
                        sendDownloadState("error", "没有可下载的剧集")
                    } else {
                        host.onStartBatchDownload(items)
                    }
                }
                "openDownloads" -> host.onOpenDownloads()
                else -> Log.w(TAG, "未知消息: $raw")
            }
        } catch (error: Exception) {
            Log.e(TAG, "解析网页原生消息失败: $raw", error)
            sendDownloadState("error", "原生请求格式错误")
        }
    }

    private fun handleStartCast(payload: JSONObject) {
        val mediaJson = payload.optJSONObject("media") ?: return
        val url = mediaJson.optString("url").trim()
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            sendState("error", message = "当前视频地址无法用于投屏", errorCode = "INVALID_MEDIA_URL")
            return
        }
        val playlist = parsePlaylist(mediaJson.optJSONArray("playlist"))
        val currentIndex = mediaJson.optInt("currentIndex", 0)
            .coerceIn(0, (playlist.size - 1).coerceAtLeast(0))
        host.onStartCast(
            CastMedia(
                url = url,
                title = mediaJson.optString("title"),
                episode = mediaJson.optString("episode"),
                poster = mediaJson.optString("poster"),
                currentTime = mediaJson.optDouble("currentTime", 0.0),
                playlist = playlist,
                currentIndex = currentIndex,
                autoPlayNext = mediaJson.optBoolean("autoPlayNext", false),
            )
        )
    }

    private fun parsePlaylist(array: JSONArray?): List<CastPlaylistItem> {
        if (array == null) return emptyList()

        return buildList {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val itemUrl = item.optString("url").trim()
                if (!itemUrl.startsWith("http://") && !itemUrl.startsWith("https://")) continue

                add(
                    CastPlaylistItem(
                        url = itemUrl,
                        title = item.optString("title"),
                        episode = item.optString("episode"),
                        poster = item.optString("poster"),
                    )
                )
            }
        }
    }

    companion object {
        private const val TAG = "CineCastBridge"
    }
}
