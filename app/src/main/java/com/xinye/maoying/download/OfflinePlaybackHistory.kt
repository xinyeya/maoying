package com.xinye.maoying.download

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.util.Log
import android.webkit.CookieManager
import com.xinye.maoying.AppConfig
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors

/** Progress for local playback. Entries remain pending until the play-record API accepts them. */
object OfflinePlaybackHistory {
    private const val TAG = "OfflinePlaybackHistory"
    private const val PREFS = "offline_playback_history"
    private const val ENTRY_PREFIX = "entry_"
    private const val LAST_OWNER = "last_authenticated_owner"
    private val worker = Executors.newSingleThreadExecutor()

    fun resumePositionMs(context: Context, metadata: DownloadMetadata): Long {
        val owner = localOwner(context)
        val raw = prefs(context).getString(entryKey(owner, metadata), null) ?: return 0L
        val record = runCatching { JSONObject(raw).getJSONObject("record") }.getOrNull() ?: return 0L
        if (record.optInt("index", 1) != episodeIndex(metadata)) return 0L
        val position = record.optLong("play_time", 0L)
        val duration = record.optLong("total_time", 0L)
        if (duration > 0 && position >= duration - 15) return 0L
        return position.coerceAtLeast(0L) * 1_000L
    }

    fun save(context: Context, metadata: DownloadMetadata, positionMs: Long, durationMs: Long, syncNow: Boolean = true) {
        if (positionMs < 1_000L) return
        val owner = localOwner(context)
        val index = episodeIndex(metadata)
        val record = JSONObject().apply {
            put("title", metadata.title)
            put("source_name", metadata.sourceName.ifBlank { metadata.source })
            put("cover", metadata.poster)
            put("year", "")
            put("index", index)
            put("total_episodes", maxOf(metadata.totalEpisodes, index))
            put("play_time", positionMs / 1_000L)
            put("total_time", durationMs.coerceAtLeast(0L) / 1_000L)
            put("save_time", System.currentTimeMillis())
            put("search_title", metadata.title)
        }
        val entry = JSONObject().apply {
            put("owner", owner)
            put("key", "${metadata.source}+${metadata.mediaId}")
            put("record", record)
            put("pending", true)
        }
        prefs(context).edit().putString(entryKey(owner, metadata), entry.toString()).apply()
        if (syncNow) syncPending(context)
    }

    fun syncPending(context: Context) {
        val (owner, cookie) = authCookie() ?: return
        val appContext = context.applicationContext
        prefs(appContext).edit().putString(LAST_OWNER, owner).apply()
        if (!prefs(appContext).all.values.any { value ->
                val entry = runCatching { JSONObject(value as String) }.getOrNull()
                entry?.optString("owner") == owner && entry.optBoolean("pending")
            }) return
        worker.execute {
            if (!hasNetwork(appContext)) return@execute
            runCatching {
                val remote = fetchRemote(cookie) ?: return@runCatching
                val pending = prefs(appContext).all
                    .filterKeys { it.startsWith(ENTRY_PREFIX) }
                    .mapNotNull { (key, value) ->
                        val entry = runCatching { JSONObject(value as String) }.getOrNull()
                        if (entry?.optString("owner") == owner && entry.optBoolean("pending")) key to entry else null
                    }
                pending.forEach { (storageKey, entry) ->
                    val key = entry.optString("key")
                    val record = entry.optJSONObject("record") ?: return@forEach
                    val localTime = record.optLong("save_time")
                    val cloudRecord = remote.optJSONObject(key)
                    if (cloudRecord != null && cloudRecord.optLong("save_time") > localTime) {
                        markSynced(appContext, storageKey, localTime, cloudRecord)
                    } else if (postRecord(cookie, key, record)) {
                        markSynced(appContext, storageKey, localTime, null)
                    }
                }
            }.onFailure { Log.w(TAG, "离线观影记录暂未同步，稍后重试", it) }
        }
    }

    private fun markSynced(context: Context, storageKey: String, expectedTime: Long, newer: JSONObject?) {
        val preferences = prefs(context)
        val current = runCatching { JSONObject(preferences.getString(storageKey, null) ?: return) }.getOrNull() ?: return
        if (current.optJSONObject("record")?.optLong("save_time") != expectedTime) return
        if (newer != null) current.put("record", newer)
        current.put("pending", false)
        preferences.edit().putString(storageKey, current.toString()).apply()
    }

    private fun fetchRemote(cookie: String): JSONObject? {
        val connection = openConnection(cookie, "GET")
        return try {
            if (connection.responseCode != HttpURLConnection.HTTP_OK) return null
            JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
        } finally {
            connection.disconnect()
        }
    }

    private fun postRecord(cookie: String, key: String, record: JSONObject): Boolean {
        val connection = openConnection(cookie, "POST")
        return try {
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.outputStream.use { stream ->
                stream.write(JSONObject().put("key", key).put("record", record).toString().toByteArray(Charsets.UTF_8))
            }
            connection.responseCode == HttpURLConnection.HTTP_OK
        } finally {
            connection.disconnect()
        }
    }

    private fun openConnection(cookie: String, method: String): HttpURLConnection =
        (URL(AppConfig.WEB_BASE_URL.trimEnd('/') + "/api/playrecords").openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 8_000
            readTimeout = 8_000
            setRequestProperty("Cookie", cookie)
            setRequestProperty("Accept", "application/json")
            setRequestProperty("X-Maoying-Client", "android")
        }

    private fun authCookie(): Pair<String, String>? {
        val cookie = CookieManager.getInstance().getCookie(AppConfig.WEB_BASE_URL).orEmpty()
        val encoded = cookie.split(';').map { it.trim() }.firstOrNull { it.startsWith("auth=") }
            ?.substringAfter('=') ?: return null
        val username = runCatching {
            val once = Uri.decode(encoded)
            val json = runCatching { JSONObject(once) }.getOrElse { JSONObject(Uri.decode(once)) }
            json.optString("username").trim()
        }.getOrNull().orEmpty()
        return if (username.isBlank()) null else username to cookie
    }

    private fun localOwner(context: Context): String {
        val current = authCookie()?.first
        if (current != null) {
            prefs(context).edit().putString(LAST_OWNER, current).apply()
            return current
        }
        return if (!hasNetwork(context)) prefs(context).getString(LAST_OWNER, "").orEmpty() else ""
    }

    private fun hasNetwork(context: Context): Boolean {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val network = manager.activeNetwork ?: return false
        return manager.getNetworkCapabilities(network)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    }

    private fun episodeIndex(metadata: DownloadMetadata): Int =
        (metadata.episodeId.toIntOrNull() ?: Regex("第(\\d+)集").find(metadata.episodeTitle)?.groupValues?.get(1)?.toIntOrNull() ?: 1)
            .coerceAtLeast(1)

    private fun entryKey(owner: String, metadata: DownloadMetadata): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$owner|${metadata.source}|${metadata.mediaId}".toByteArray(Charsets.UTF_8))
        return ENTRY_PREFIX + digest.take(16).joinToString("") { "%02x".format(it) }
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
