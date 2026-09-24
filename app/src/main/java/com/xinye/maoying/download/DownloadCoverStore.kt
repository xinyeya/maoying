package com.xinye.maoying.download

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import android.util.LruCache
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.ConcurrentHashMap

/** One small cover file per title. Media3 owns the video cache separately. */
object DownloadCoverStore {
    private const val TAG = "DownloadCoverStore"
    private const val MAX_COVER_BYTES = 3 * 1024 * 1024
    private val worker = Executors.newSingleThreadExecutor()
    private val coverCache = LruCache<String, Bitmap>(12)
    private val generations = ConcurrentHashMap<String, Int>()

    fun coverFile(context: Context, source: String, mediaId: String): File =
        File(groupDirectory(context, source, mediaId), "cover.jpg")

    fun loadCover(context: Context, source: String, mediaId: String): Bitmap? {
        val file = coverFile(context, source, mediaId)
        if (!file.isFile) return null
        val cacheKey = "${file.absolutePath}:${file.lastModified()}:${file.length()}"
        coverCache.get(cacheKey)?.let { return it }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val sample = generateSequence(1) { it * 2 }
            .first { bounds.outWidth / it <= 300 && bounds.outHeight / it <= 400 }
        return BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply {
            inSampleSize = sample
        })?.also { coverCache.put(cacheKey, it) }
    }

    fun saveInBackground(context: Context, media: DownloadMedia) =
        saveInBackground(context, media.source, media.mediaId, media.title, media.poster)

    fun saveInBackground(context: Context, metadata: DownloadMetadata) =
        saveInBackground(context, metadata.source, metadata.mediaId, metadata.title, metadata.poster)

    private fun saveInBackground(context: Context, source: String, mediaId: String, title: String, poster: String) {
        if (poster.isBlank()) return
        val appContext = context.applicationContext
        val groupKey = "$source|$mediaId"
        val generation = generations[groupKey] ?: 0
        worker.execute {
            val target = coverFile(appContext, source, mediaId)
            if (target.isFile) return@execute
            val incoming = File(target.parentFile, "poster.partial")
            val temporary = File(target.parentFile, "cover.partial")
            runCatching {
                val url = URL(poster)
                require(url.protocol == "http" || url.protocol == "https")
                target.parentFile?.mkdirs()
                val connection = (url.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10_000
                    readTimeout = 15_000
                    instanceFollowRedirects = true
                }
                try {
                    require(connection.responseCode in 200..299)
                    connection.inputStream.use { input ->
                        incoming.outputStream().use { output ->
                            val buffer = ByteArray(16 * 1024)
                            var count = 0
                            while (true) {
                                val read = input.read(buffer)
                                if (read < 0) break
                                count += read
                                require(count <= MAX_COVER_BYTES) { "封面文件过大" }
                                output.write(buffer, 0, read)
                            }
                        }
                    }
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(incoming.absolutePath, bounds)
                    require(bounds.outWidth > 0 && bounds.outHeight > 0) { "封面格式无效" }
                    var sample = 1
                    while (bounds.outWidth / sample > 900 || bounds.outHeight / sample > 1200) sample *= 2
                    val bitmap = BitmapFactory.decodeFile(incoming.absolutePath,
                        BitmapFactory.Options().apply { inSampleSize = sample })
                        ?: error("无法解码封面")
                    try {
                        temporary.outputStream().use { output ->
                            require(bitmap.compress(Bitmap.CompressFormat.JPEG, 85, output)) { "无法转换封面" }
                        }
                    } finally {
                        bitmap.recycle()
                    }
                    require((generations[groupKey] ?: 0) == generation) {
                        "影片已删除"
                    }
                    require(temporary.renameTo(target)) { "无法保存封面" }
                } finally {
                    connection.disconnect()
                    incoming.delete()
                }
            }.onFailure {
                incoming.delete()
                temporary.delete()
                Log.w(TAG, "保存下载封面失败: $title", it)
            }
        }
    }

    fun deleteTitleFiles(context: Context, source: String, mediaId: String) {
        val groupKey = "$source|$mediaId"
        generations.compute(groupKey) { _, value -> (value ?: 0) + 1 }
        val directory = groupDirectory(context, source, mediaId)
        if (directory.exists() && !directory.deleteRecursively()) {
            Log.w(TAG, "删除影片封面目录失败: ${directory.absolutePath}")
        }
    }

    private fun groupDirectory(context: Context, source: String, mediaId: String): File {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$source|$mediaId".toByteArray(Charsets.UTF_8))
            .take(16)
            .joinToString("") { "%02x".format(it) }
        return File(File(context.applicationContext.filesDir, "offline_library"), digest)
    }
}
