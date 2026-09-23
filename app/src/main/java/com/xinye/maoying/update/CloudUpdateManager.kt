package com.xinye.maoying.update

import android.app.AlertDialog
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import com.xinye.maoying.AppConfig
import com.xinye.maoying.BuildConfig
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class CloudUpdateManager(
    private val activity: AppCompatActivity,
) {
    private val worker: ExecutorService = Executors.newSingleThreadExecutor()
    private val downloadManager = activity.getSystemService(DownloadManager::class.java)

    private var downloadId = -1L
    private var downloadedFile: File? = null
    private var pendingInstallFile: File? = null
    private var pendingUpdate: UpdateInfo? = null
    private var downloadDialog: AlertDialog? = null
    private var receiverRegistered = false

    private val downloadReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val completedId = intent?.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L) ?: -1L
            if (completedId != downloadId) return
            handleDownloadCompleted(completedId)
        }
    }

    fun checkForUpdates(silentWhenCurrent: Boolean = true) {
        worker.execute {
            val result = runCatching { fetchUpdateInfo() }
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread

                result.onSuccess { info ->
                    if (info.versionCode > BuildConfig.VERSION_CODE) {
                        showUpdateDialog(info)
                    } else if (!silentWhenCurrent) {
                        Toast.makeText(activity, "当前已经是最新版本", Toast.LENGTH_SHORT).show()
                    }
                }.onFailure { error ->
                    Log.w(TAG, "检查更新失败", error)
                    if (!silentWhenCurrent) {
                        Toast.makeText(activity, "检查更新失败，请稍后重试", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    fun onResume() {
        val file = pendingInstallFile ?: return
        if (canInstallPackages()) {
            pendingInstallFile = null
            installApk(file)
        }
    }

    fun destroy() {
        downloadDialog?.dismiss()
        downloadDialog = null
        unregisterDownloadReceiver()
        worker.shutdownNow()
    }

    private fun fetchUpdateInfo(): UpdateInfo {
        val separator = if (AppConfig.UPDATE_MANIFEST_URL.contains('?')) '&' else '?'
        val manifestUrl = "${AppConfig.UPDATE_MANIFEST_URL}${separator}t=${System.currentTimeMillis()}"
        val connection = (URL(manifestUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = NETWORK_TIMEOUT_MS
            readTimeout = NETWORK_TIMEOUT_MS
            requestMethod = "GET"
            useCaches = false
            instanceFollowRedirects = true
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "Maoying/${BuildConfig.VERSION_NAME} Android")
        }

        try {
            val code = connection.responseCode
            if (code !in 200..299) error("更新配置请求失败 HTTP $code")
            val json = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            return UpdateInfo.fromJson(JSONObject(json)).also { info ->
                require(info.apkUrl.startsWith("https://") || info.apkUrl.startsWith("http://")) {
                    "APK 下载地址无效"
                }
                require(info.versionName.isNotBlank()) { "versionName 不能为空" }
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun showUpdateDialog(info: UpdateInfo) {
        if (activity.isFinishing || activity.isDestroyed) return

        val message = buildString {
            append("最新版本：")
            append(info.versionName)
            if (info.changelog.isNotEmpty()) {
                append("\n\n更新内容：\n")
                info.changelog.forEach { append("• ").append(it).append('\n') }
            }
        }.trimEnd()

        val builder = AlertDialog.Builder(activity)
            .setTitle(info.title)
            .setMessage(message)
            .setPositiveButton("立即更新") { _, _ -> downloadApk(info) }

        if (!info.forceUpdate) {
            builder.setNegativeButton("稍后再说", null)
        }

        builder.setCancelable(!info.forceUpdate)
        builder.show()
    }

    private fun downloadApk(info: UpdateInfo) {
        val downloadsDirectory = activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
        if (downloadsDirectory == null) {
            Toast.makeText(activity, "无法创建下载目录", Toast.LENGTH_LONG).show()
            return
        }

        val file = File(downloadsDirectory, "maoying-${info.versionName}.apk")
        if (file.exists()) file.delete()

        registerDownloadReceiver()
        pendingUpdate = info
        downloadedFile = file

        val request = DownloadManager.Request(Uri.parse(info.apkUrl))
            .setTitle("猫影 ${info.versionName}")
            .setDescription("正在下载新版本")
            .setMimeType(APK_MIME_TYPE)
            .setAllowedOverMetered(true)
            .setAllowedOverRoaming(false)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalFilesDir(
                activity,
                Environment.DIRECTORY_DOWNLOADS,
                file.name,
            )

        downloadId = runCatching { downloadManager.enqueue(request) }
            .onFailure { Log.e(TAG, "启动更新下载失败", it) }
            .getOrElse {
                unregisterDownloadReceiver()
                Toast.makeText(activity, "无法开始下载更新包", Toast.LENGTH_LONG).show()
                return
            }
        downloadDialog?.dismiss()
        downloadDialog = AlertDialog.Builder(activity)
            .setTitle("正在下载更新")
            .setMessage("下载完成后会自动打开安装页面，也可以在系统通知栏查看进度。")
            .setNegativeButton("后台下载", null)
            .show()
    }

    private fun handleDownloadCompleted(completedId: Long) {
        unregisterDownloadReceiver()
        downloadDialog?.dismiss()
        downloadDialog = null

        val status = downloadManager.query(
            DownloadManager.Query().setFilterById(completedId)
        ).use { cursor ->
            if (!cursor.moveToFirst()) return@use DownloadManager.STATUS_FAILED
            cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
        }

        if (status != DownloadManager.STATUS_SUCCESSFUL) {
            Toast.makeText(activity, "更新包下载失败，请稍后重试", Toast.LENGTH_LONG).show()
            return
        }

        val file = downloadedFile
        val info = pendingUpdate
        if (file == null || info == null || !file.isFile) {
            Toast.makeText(activity, "没有找到下载完成的更新包", Toast.LENGTH_LONG).show()
            return
        }

        worker.execute {
            val verified = runCatching { verifySha256(file, info.sha256) }
                .onFailure { Log.e(TAG, "校验更新包失败", it) }
                .getOrDefault(false)

            activity.runOnUiThread {
                if (!verified) {
                    file.delete()
                    Toast.makeText(activity, "更新包校验失败，已取消安装", Toast.LENGTH_LONG).show()
                } else {
                    requestInstall(file)
                }
            }
        }
    }

    private fun verifySha256(file: File, expected: String): Boolean {
        if (expected.isBlank()) {
            Log.w(TAG, "更新配置未提供 SHA-256，跳过完整性校验")
            return true
        }

        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val stream = BufferedInputStream(input)
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val count = stream.read(buffer)
                if (count <= 0) break
                digest.update(buffer, 0, count)
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        return actual.equals(expected, ignoreCase = true)
    }

    private fun requestInstall(file: File) {
        if (!canInstallPackages()) {
            pendingInstallFile = file
            Toast.makeText(activity, "请允许猫影安装未知来源应用", Toast.LENGTH_LONG).show()
            activity.startActivity(
                Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${activity.packageName}"),
                )
            )
            return
        }
        installApk(file)
    }

    private fun canInstallPackages(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            activity.packageManager.canRequestPackageInstalls()
    }

    private fun installApk(file: File) {
        val uri = FileProvider.getUriForFile(
            activity,
            "${BuildConfig.APPLICATION_ID}.fileprovider",
            file,
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, APK_MIME_TYPE)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            activity.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(activity, "系统无法打开 APK 安装页面", Toast.LENGTH_LONG).show()
        }
    }

    private fun registerDownloadReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            activity.registerReceiver(downloadReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            activity.registerReceiver(downloadReceiver, filter)
        }
        receiverRegistered = true
    }

    private fun unregisterDownloadReceiver() {
        if (!receiverRegistered) return
        runCatching { activity.unregisterReceiver(downloadReceiver) }
        receiverRegistered = false
    }

    companion object {
        private const val TAG = "MaoyingUpdate"
        private const val NETWORK_TIMEOUT_MS = 10_000
        private const val APK_MIME_TYPE = "application/vnd.android.package-archive"
    }
}
