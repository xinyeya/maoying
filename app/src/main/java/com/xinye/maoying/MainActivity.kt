package com.xinye.maoying

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.media3.common.util.UnstableApi
import com.xinye.maoying.dlna.DlnaController
import com.xinye.maoying.download.DownloadMedia
import com.xinye.maoying.download.DownloadRepository
import com.xinye.maoying.download.OfflinePlaybackHistory
import com.xinye.maoying.model.CastMedia
import com.xinye.maoying.model.DlnaDevice
import com.xinye.maoying.update.CloudUpdateManager
import com.xinye.maoying.web.CastWebBridge
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

@UnstableApi
class MainActivity : AppCompatActivity(), CastWebBridge.Host {

    private lateinit var webView: WebView
    private lateinit var pageProgress: ProgressBar
    private lateinit var rootContainer: FrameLayout
    private lateinit var bridge: CastWebBridge
    private lateinit var updateManager: CloudUpdateManager

    private val worker: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor()

    @Volatile
    private var currentController: DlnaController? = null

    @Volatile
    private var currentDevice: DlnaDevice? = null

    @Volatile
    private var currentCastMedia: CastMedia? = null

    @Volatile
    private var manualStopRequested = false

    private var castMonitorFuture: ScheduledFuture<*>? = null
    private var lastPositionSeconds = 0L
    private var lastDurationSeconds = 0L
    private var seenPlayingSinceEpisodeStart = false

    private var pendingCastMedia: CastMedia? = null
    private var fullScreenView: View? = null
    private var fullScreenCallback: WebChromeClient.CustomViewCallback? = null
    private var webBootstrapState = WebBootstrapState.INITIAL
    private var pendingDownloadAction: (() -> Unit)? = null

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        val action = pendingDownloadAction
        pendingDownloadAction = null
        action?.invoke()
    }

    private val devicePickerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val media = pendingCastMedia
        pendingCastMedia = null

        if (result.resultCode == Activity.RESULT_OK && media != null) {
            @Suppress("DEPRECATION")
            val device = result.data?.getSerializableExtra(
                CastDeviceActivity.EXTRA_SELECTED_DEVICE
            ) as? DlnaDevice

            if (device != null) {
                connectAndPlay(device, media)
            } else {
                bridge.sendState(
                    "error",
                    message = "未能读取所选投屏设备",
                    errorCode = "INVALID_DEVICE",
                )
            }
        } else if (currentController == null) {
            bridge.sendState("stopped", message = "已取消投屏")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                handleBackNavigation()
            }
        })

        rootContainer = findViewById(R.id.rootContainer)
        applySafeArea(rootContainer) { fullScreenView != null }
        webView = findViewById(R.id.webView)
        pageProgress = findViewById(R.id.pageProgress)
        updateManager = CloudUpdateManager(this)

        val lastCleanedVersion = getSharedPreferences(
            WEB_CACHE_PREFERENCES,
            MODE_PRIVATE,
        ).getInt(WEB_CACHE_VERSION_KEY, -1)

        webBootstrapState = if (lastCleanedVersion == BuildConfig.VERSION_CODE) {
            WebBootstrapState.READY
        } else {
            WebBootstrapState.INITIAL
        }

        configureWebView()

        bridge = CastWebBridge(webView, this)
        val bridgeInstalled = bridge.install()
        if (!bridgeInstalled) {
            Toast.makeText(
                this,
                "系统 WebView 版本过旧，原生投屏按钮可能不会显示",
                Toast.LENGTH_LONG,
            ).show()
        }

        webView.loadUrl(buildFreshWebUrl())
        webView.postDelayed(
            {
                if (!isFinishing && !isDestroyed) {
                    updateManager.checkForUpdates(silentWhenCurrent = true)
                }
            },
            UPDATE_CHECK_DELAY_MS,
        )
    }

    override fun onResume() {
        super.onResume()
        OfflinePlaybackHistory.syncPending(this)
        if (::updateManager.isInitialized) {
            updateManager.onResume()
        }
    }

    private fun configureWebView() {
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(webView, true)
        }

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            cacheMode = WebSettings.LOAD_NO_CACHE
            allowFileAccess = false
            allowContentAccess = true
            builtInZoomControls = false
            displayZoomControls = false
            userAgentString = "$userAgentString CineCast/1.0"
        }

        webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                pageProgress.visibility = View.VISIBLE
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                val currentView = view ?: return
                if (url?.startsWith(AppConfig.WEB_BASE_URL) == true) {
                    OfflinePlaybackHistory.syncPending(this@MainActivity)
                }

                when (webBootstrapState) {
                    WebBootstrapState.INITIAL -> {
                        if (url?.startsWith(AppConfig.WEB_BASE_URL) == true) {
                            webBootstrapState = WebBootstrapState.WAITING_FOR_BLANK
                            currentView.evaluateJavascript(CLEAR_PWA_CACHE_SCRIPT, null)
                            return
                        }
                    }

                    WebBootstrapState.WAITING_FOR_BLANK -> {
                        if (url == "about:blank") {
                            webBootstrapState = WebBootstrapState.LOADING_FRESH
                            currentView.settings.cacheMode = WebSettings.LOAD_NO_CACHE
                            currentView.loadUrl(buildFreshWebUrl())
                            return
                        }
                    }

                    WebBootstrapState.LOADING_FRESH -> {
                        if (url?.startsWith(AppConfig.WEB_BASE_URL) == true) {
                            webBootstrapState = WebBootstrapState.READY

                            getSharedPreferences(
                                WEB_CACHE_PREFERENCES,
                                MODE_PRIVATE,
                            ).edit()
                                .putInt(WEB_CACHE_VERSION_KEY, BuildConfig.VERSION_CODE)
                                .apply()

                            currentView.clearHistory()
                            currentView.settings.cacheMode = WebSettings.LOAD_DEFAULT
                        }
                    }

                    WebBootstrapState.READY -> {
                        if (url?.startsWith(AppConfig.WEB_BASE_URL) == true) {
                            currentView.settings.cacheMode = WebSettings.LOAD_DEFAULT
                        }
                    }
                }

                pageProgress.visibility = View.GONE
            }

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?,
            ): Boolean {
                val uri = request?.url ?: return false

                // 允许缓存清理流程进入空白页
                if (
                    webBootstrapState == WebBootstrapState.WAITING_FOR_BLANK &&
                    uri.toString() == "about:blank"
                ) {
                    return false
                }

                return if (isTrustedWebPage(uri)) {
                    false
                } else {
                    openExternal(uri)
                    true
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                pageProgress.progress = newProgress
                pageProgress.visibility = if (newProgress >= 100) View.GONE else View.VISIBLE
            }

            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (view == null || fullScreenView != null) {
                    callback?.onCustomViewHidden()
                    return
                }

                fullScreenView = view
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                androidx.core.view.ViewCompat.requestApplyInsets(rootContainer)
                fullScreenCallback = callback
                webView.visibility = View.GONE
                rootContainer.addView(
                    view,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                )
                window.decorView.systemUiVisibility = (
                    View.SYSTEM_UI_FLAG_FULLSCREEN
                        or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    )
            }

            override fun onHideCustomView() {
                hideCustomView()
            }
        }
    }

    override fun onStartCast(media: CastMedia) {
        if (fullScreenView != null) {
            hideCustomView()
        }

        pendingCastMedia = media
        bridge.sendState("searching", message = "正在搜索电视/投影仪…")
        devicePickerLauncher.launch(Intent(this, CastDeviceActivity::class.java))
    }

    private fun connectAndPlay(device: DlnaDevice, media: CastMedia) {
        bridge.sendState("connecting", deviceName = device.friendlyName, message = "正在连接设备…")

        worker.execute {
            val result = runCatching {
                val controller = DlnaController(device)
                controller.setMedia(media)

                if (media.currentTime >= 2.0) {
                    runCatching { controller.seek(media.currentTime) }
                        .onFailure { Log.w(TAG, "设备不支持初始 Seek，继续从头播放", it) }
                }

                controller.play()
                currentController = controller
                currentDevice = device
                currentCastMedia = media
                manualStopRequested = false
                resetCastMonitorState()
                startCastMonitor()
                schedulePrepareNextEpisode(controller, media)
            }

            runOnUiThread {
                result.onSuccess {
                    bridge.sendState("connected", deviceName = device.friendlyName)
                    bridge.sendState("playing", deviceName = device.friendlyName, message = "投屏成功")
                }.onFailure { error ->
                    Log.e(TAG, "投屏失败: ${device.friendlyName}", error)
                    currentController = null
                    currentDevice = null
                    currentCastMedia = null
                    stopCastMonitor()
                    bridge.sendState(
                        "error",
                        deviceName = device.friendlyName,
                        message = "设备已找到，但视频无法开始播放：${error.message ?: "未知错误"}",
                        errorCode = "PLAY_FAILED",
                    )
                }
            }
        }
    }

    override fun onCastCommand(command: String, value: Double?) {
        val controller = currentController
        val device = currentDevice
        if (controller == null || device == null) {
            bridge.sendState("error", message = "当前没有已连接的投屏设备", errorCode = "NOT_CONNECTED")
            return
        }

        if (command == "stop") {
            manualStopRequested = true
            stopCastMonitor()
        }

        worker.execute {
            val result = runCatching {
                when (command) {
                    "play" -> controller.play()
                    "pause" -> controller.pause()
                    "stop" -> controller.stop()
                    "seek" -> controller.seek(value ?: 0.0)
                    else -> error("不支持的投屏命令: $command")
                }
            }

            runOnUiThread {
                result.onSuccess {
                    when (command) {
                        "play" -> bridge.sendState("playing", deviceName = device.friendlyName)
                        "pause" -> bridge.sendState("paused", deviceName = device.friendlyName)
                        "stop" -> {
                            stopCastMonitor()
                            currentController = null
                            currentDevice = null
                            currentCastMedia = null
                            bridge.sendState("stopped", deviceName = device.friendlyName)
                        }
                        "seek" -> bridge.sendState("playing", deviceName = device.friendlyName)
                    }
                }.onFailure { error ->
                    if (command == "stop") {
                        manualStopRequested = false
                        startCastMonitor()
                    }
                    Log.e(TAG, "播控失败: $command", error)
                    bridge.sendState(
                        "error",
                        deviceName = device.friendlyName,
                        message = "投屏控制失败：${error.message ?: "未知错误"}",
                        errorCode = "CONTROL_FAILED",
                    )
                }
            }
        }
    }

    override fun onStartDownload(media: DownloadMedia) {
        ensureNotificationPermission {
            bridge.sendDownloadState("preparing", "正在准备下载…")
            DownloadRepository.enqueue(this, media) { result ->
                result.onSuccess { id ->
                    bridge.sendDownloadState(
                        state = "queued",
                        message = "已加入下载队列",
                        id = id,
                    )
                    Toast.makeText(this, "已加入下载队列", Toast.LENGTH_SHORT).show()
                }.onFailure { error ->
                    bridge.sendDownloadState(
                        state = "error",
                        message = error.message ?: "无法创建下载任务",
                    )
                    Toast.makeText(this, error.message ?: "无法创建下载任务", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    override fun onStartBatchDownload(items: List<DownloadMedia>) {
        ensureNotificationPermission {
            bridge.sendDownloadState(
                state = "preparing",
                message = "已在后台分批创建 ${items.size} 集下载任务",
                done = 0,
                total = items.size,
            )
            var failures = 0
            DownloadRepository.enqueueBatch(this, items) { done, total, result ->
                if (result.isFailure) failures++
                val message = if (result.isSuccess) {
                    "已加入 $done / $total 集"
                } else {
                    "第 $done 集加入失败：${result.exceptionOrNull()?.message ?: "未知错误"}"
                }
                bridge.sendDownloadState(
                    state = if (done == total && failures > 0) "error" else if (done == total) "queued" else "preparing",
                    message = if (done == total && failures > 0) "已创建 ${total - failures} / $total 集，$failures 集失败" else message,
                    id = result.getOrNull(),
                    done = done,
                    total = total,
                )
                if (done == total) {
                    Toast.makeText(this, "已创建 ${total - failures} / $total 集下载任务", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    override fun onOpenDownloads() {
        startActivity(Intent(this, DownloadActivity::class.java))
    }

    private fun ensureNotificationPermission(action: () -> Unit) {
        if (
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        ) {
            action()
            return
        }
        pendingDownloadAction = action
        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun startCastMonitor() {
        stopCastMonitor()
        castMonitorFuture = worker.scheduleWithFixedDelay(
            { pollCastState() },
            CAST_MONITOR_INITIAL_DELAY_SECONDS,
            CAST_MONITOR_INTERVAL_SECONDS,
            TimeUnit.SECONDS,
        )
    }

    private fun stopCastMonitor() {
        castMonitorFuture?.cancel(false)
        castMonitorFuture = null
    }

    private fun resetCastMonitorState() {
        lastPositionSeconds = 0L
        lastDurationSeconds = 0L
        seenPlayingSinceEpisodeStart = false
    }

    private fun pollCastState() {
        val controller = currentController ?: return
        val media = currentCastMedia ?: return
        if (manualStopRequested) return

        val position = runCatching { controller.getPositionInfo() }
            .onFailure { Log.d(TAG, "暂时无法读取投屏进度: ${it.message}") }
            .getOrNull()

        if (position != null) {
            if (position.currentSeconds > 0) lastPositionSeconds = position.currentSeconds
            if (position.durationSeconds > 0) lastDurationSeconds = position.durationSeconds

            val nextIndex = media.currentIndex + 1
            val nextUrl = media.playlist.getOrNull(nextIndex)?.url
            if (
                !nextUrl.isNullOrBlank() &&
                position.trackUri.isNotBlank() &&
                sameMediaUrl(position.trackUri, nextUrl)
            ) {
                adoptDeviceAdvancedEpisode(nextIndex)
                return
            }
        }

        val state = runCatching { controller.getTransportState().uppercase() }
            .onFailure { Log.d(TAG, "暂时无法读取投屏状态: ${it.message}") }
            .getOrNull()
            ?: return

        if (state == "PLAYING") seenPlayingSinceEpisodeStart = true

        val stoppedAfterPlaying =
            (state == "STOPPED" || state == "NO_MEDIA_PRESENT") &&
                seenPlayingSinceEpisodeStart
        val reachedNaturalEnd =
            lastDurationSeconds > 0 &&
                lastPositionSeconds >= (lastDurationSeconds - AUTO_NEXT_END_TOLERANCE_SECONDS)
                    .coerceAtLeast(0)

        if (stoppedAfterPlaying && reachedNaturalEnd) {
            advanceToNextEpisode()
            return
        }

    }

    private fun adoptDeviceAdvancedEpisode(nextIndex: Int) {
        val controller = currentController ?: return
        val current = currentCastMedia ?: return
        val next = current.mediaAt(nextIndex) ?: return

        currentCastMedia = next
        resetCastMonitorState()
        seenPlayingSinceEpisodeStart = true
        schedulePrepareNextEpisode(controller, next)

        runOnUiThread {
            bridge.sendEpisodeChanged(nextIndex)
            bridge.sendState(
                "playing",
                deviceName = currentDevice?.friendlyName,
                message = "已自动播放${next.episode.ifBlank { "下一集" }}",
            )
        }
    }

    private fun advanceToNextEpisode() {
        val controller = currentController ?: return
        val current = currentCastMedia ?: return
        val nextIndex = current.currentIndex + 1
        val next = current.mediaAt(nextIndex)

        if (!current.autoPlayNext || next == null) {
            stopCastMonitor()
            val deviceName = currentDevice?.friendlyName
            currentController = null
            currentDevice = null
            currentCastMedia = null
            runOnUiThread {
                bridge.sendState(
                    "stopped",
                    deviceName = deviceName,
                    message = "已播放完最后一集",
                )
            }
            return
        }

        val result = runCatching {
            controller.setMedia(next)
            controller.play()
            currentCastMedia = next
            resetCastMonitorState()
            seenPlayingSinceEpisodeStart = true
            schedulePrepareNextEpisode(controller, next)
        }

        runOnUiThread {
            result.onSuccess {
                bridge.sendEpisodeChanged(nextIndex)
                bridge.sendState(
                    "playing",
                    deviceName = currentDevice?.friendlyName,
                    message = "已自动播放${next.episode.ifBlank { "下一集" }}",
                )
            }.onFailure { error ->
                Log.e(TAG, "自动播放下一集失败", error)
                stopCastMonitor()
                bridge.sendState(
                    "error",
                    deviceName = currentDevice?.friendlyName,
                    message = "自动播放下一集失败：${error.message ?: "未知错误"}",
                    errorCode = "AUTO_NEXT_FAILED",
                )
            }
        }
    }

    private fun prepareNextEpisode(controller: DlnaController, media: CastMedia) {
        if (!media.autoPlayNext) return
        val next = media.mediaAt(media.currentIndex + 1) ?: return
        val prepared = controller.setNextMedia(next)
        Log.d(TAG, if (prepared) "设备已预载下一集" else "设备不支持预载，结束后自动切换")
    }

    private fun schedulePrepareNextEpisode(controller: DlnaController, media: CastMedia) {
        worker.schedule(
            {
                if (currentController === controller && currentCastMedia?.currentIndex == media.currentIndex) {
                    prepareNextEpisode(controller, media)
                }
            },
            PREPARE_NEXT_DELAY_SECONDS,
            TimeUnit.SECONDS,
        )
    }

    private fun sameMediaUrl(left: String, right: String): Boolean {
        return left.trim() == right.trim()
    }

    private fun buildFreshWebUrl(): String {
        val separator = if (AppConfig.WEB_BASE_URL.contains("?")) "&" else "?"
        return "${AppConfig.WEB_BASE_URL}${separator}maoying_app=" +
            "${BuildConfig.VERSION_CODE}&t=${System.currentTimeMillis()}"
    }

    private fun isTrustedWebPage(uri: Uri): Boolean {
        return (uri.scheme == "http" || uri.scheme == "https") && uri.host == AppConfig.WEB_HOST
    }

    private fun openExternal(uri: Uri) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "无法打开外部链接", Toast.LENGTH_SHORT).show()
        }
    }

    private fun hideCustomView() {
        val view = fullScreenView ?: return
        rootContainer.removeView(view)
        fullScreenView = null
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        webView.visibility = View.VISIBLE
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_VISIBLE
        androidx.core.view.ViewCompat.requestApplyInsets(rootContainer)
        fullScreenCallback?.onCustomViewHidden()
        fullScreenCallback = null
    }

    private fun handleBackNavigation() {
        when {
            fullScreenView != null -> hideCustomView()
            webView.canGoBack() -> webView.goBack()
            else -> finish()
        }
    }

    override fun onDestroy() {
        manualStopRequested = true
        stopCastMonitor()
        currentController = null
        currentDevice = null
        currentCastMedia = null
        worker.shutdownNow()
        if (::updateManager.isInitialized) {
            updateManager.destroy()
        }
        webView.apply {
            stopLoading()
            loadUrl("about:blank")
            clearHistory()
            removeAllViews()
            destroy()
        }
        super.onDestroy()
    }

    private enum class WebBootstrapState {
        INITIAL,
        WAITING_FOR_BLANK,
        LOADING_FRESH,
        READY,
    }

    companion object {
        private const val TAG = "CineCast"
        private const val CAST_MONITOR_INITIAL_DELAY_SECONDS = 2L
        private const val CAST_MONITOR_INTERVAL_SECONDS = 2L
        private const val AUTO_NEXT_END_TOLERANCE_SECONDS = 8L
        private const val PREPARE_NEXT_DELAY_SECONDS = 1L
        private const val UPDATE_CHECK_DELAY_MS = 3_000L
        private const val WEB_CACHE_PREFERENCES = "maoying_web_cache"
        private const val WEB_CACHE_VERSION_KEY = "last_cleaned_app_version"
        private val CLEAR_PWA_CACHE_SCRIPT = """
            (async function() {
                try {
                    if ('serviceWorker' in navigator) {
                        const registrations =
                            await navigator.serviceWorker.getRegistrations();

                        await Promise.all(
                            registrations.map(function(registration) {
                                return registration.unregister();
                            })
                        );
                    }

                    if ('caches' in window) {
                        const cacheNames = await caches.keys();

                        await Promise.all(
                            cacheNames.map(function(cacheName) {
                                return caches.delete(cacheName);
                            })
                        );
                    }
                } catch (error) {
                    console.warn('清理网页缓存失败', error);
                } finally {
                    window.location.replace('about:blank');
                }
            })();
        """.trimIndent()
    }
}
