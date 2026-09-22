package com.xinye.maoying.web

import android.net.Uri
import android.util.Log
import android.webkit.WebView
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.xinye.maoying.AppConfig
import com.xinye.maoying.model.CastMedia
import org.json.JSONObject

class CastWebBridge(
    private val webView: WebView,
    private val host: Host,
) {
    interface Host {
        fun onStartCast(media: CastMedia)
        fun onCastCommand(command: String, value: Double?)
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

    private fun handleMessage(raw: String) {
        try {
            val payload = JSONObject(raw)
            when (payload.optString("action")) {
                "startCast" -> {
                    val mediaJson = payload.optJSONObject("media") ?: return
                    val url = mediaJson.optString("url").trim()
                    if (!url.startsWith("http://") && !url.startsWith("https://")) {
                        sendState("error", message = "当前视频地址无法用于投屏", errorCode = "INVALID_MEDIA_URL")
                        return
                    }
                    host.onStartCast(
                        CastMedia(
                            url = url,
                            title = mediaJson.optString("title"),
                            episode = mediaJson.optString("episode"),
                            poster = mediaJson.optString("poster"),
                            currentTime = mediaJson.optDouble("currentTime", 0.0),
                        )
                    )
                }

                "castCommand" -> {
                    val command = payload.optString("command")
                    val value = if (payload.has("value")) payload.optDouble("value") else null
                    host.onCastCommand(command, value)
                }

                else -> Log.w(TAG, "未知消息: $raw")
            }
        } catch (error: Exception) {
            Log.e(TAG, "解析网页投屏消息失败: $raw", error)
            sendState("error", message = "投屏请求格式错误", errorCode = "BAD_BRIDGE_MESSAGE")
        }
    }

    companion object {
        private const val TAG = "CineCastBridge"
    }
}
