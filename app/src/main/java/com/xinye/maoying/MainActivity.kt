package com.xinye.maoying

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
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
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.xinye.maoying.dlna.DlnaController
import com.xinye.maoying.model.CastMedia
import com.xinye.maoying.model.DlnaDevice
import com.xinye.maoying.web.CastWebBridge
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity(), CastWebBridge.Host {

    private lateinit var webView: WebView
    private lateinit var pageProgress: ProgressBar
    private lateinit var rootContainer: FrameLayout
    private lateinit var bridge: CastWebBridge

    private val worker: ExecutorService = Executors.newSingleThreadExecutor()

    @Volatile
    private var currentController: DlnaController? = null

    @Volatile
    private var currentDevice: DlnaDevice? = null

    private var pendingCastMedia: CastMedia? = null
    private var fullScreenView: View? = null
    private var fullScreenCallback: WebChromeClient.CustomViewCallback? = null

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

        rootContainer = findViewById(R.id.rootContainer)
        webView = findViewById(R.id.webView)
        pageProgress = findViewById(R.id.pageProgress)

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

        webView.loadUrl(AppConfig.WEB_BASE_URL)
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
            cacheMode = WebSettings.LOAD_DEFAULT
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
                pageProgress.visibility = View.GONE
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val uri = request?.url ?: return false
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
            }

            runOnUiThread {
                result.onSuccess {
                    bridge.sendState("connected", deviceName = device.friendlyName)
                    bridge.sendState("playing", deviceName = device.friendlyName, message = "投屏成功")
                }.onFailure { error ->
                    Log.e(TAG, "投屏失败: ${device.friendlyName}", error)
                    currentController = null
                    currentDevice = null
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
                            currentController = null
                            currentDevice = null
                            bridge.sendState("stopped", deviceName = device.friendlyName)
                        }
                        "seek" -> bridge.sendState("playing", deviceName = device.friendlyName)
                    }
                }.onFailure { error ->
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
        webView.visibility = View.VISIBLE
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_VISIBLE
        fullScreenCallback?.onCustomViewHidden()
        fullScreenCallback = null
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            fullScreenView != null -> hideCustomView()
            webView.canGoBack() -> webView.goBack()
            else -> super.onBackPressed()
        }
    }

    override fun onDestroy() {
        currentController = null
        currentDevice = null
        worker.shutdownNow()
        webView.apply {
            stopLoading()
            loadUrl("about:blank")
            clearHistory()
            removeAllViews()
            destroy()
        }
        super.onDestroy()
    }

    companion object {
        private const val TAG = "CineCast"
    }
}
