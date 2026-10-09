package com.xinye.maoying

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.xinye.maoying.dlna.DlnaDiscovery
import com.xinye.maoying.model.DlnaDevice
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class CastDeviceActivity : AppCompatActivity() {

    private lateinit var scanProgress: ProgressBar
    private lateinit var scanStatus: TextView
    private lateinit var refreshButton: TextView
    private lateinit var emptyText: TextView
    private lateinit var deviceListContainer: LinearLayout

    private val scanWorker: ExecutorService = Executors.newSingleThreadExecutor()
    private val shownDeviceIds = linkedSetOf<String>()

    @Volatile
    private var scanning = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_cast_device)
        applySafeArea(findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0))

        findViewById<ImageButton>(R.id.backButton).setOnClickListener { finish() }
        scanProgress = findViewById(R.id.scanProgress)
        scanStatus = findViewById(R.id.scanStatus)
        refreshButton = findViewById(R.id.refreshButton)
        emptyText = findViewById(R.id.emptyText)
        deviceListContainer = findViewById(R.id.deviceListContainer)

        refreshButton.setOnClickListener { startScan() }
        startScan()
    }

    private fun startScan() {
        if (scanning) return

        scanning = true
        shownDeviceIds.clear()
        deviceListContainer.removeAllViews()
        emptyText.visibility = View.GONE
        refreshButton.visibility = View.GONE
        scanProgress.visibility = View.VISIBLE
        scanStatus.text = "正在搜索设备"

        scanWorker.execute {
            val result = runCatching {
                DlnaDiscovery(applicationContext).discover(
                    timeoutMs = AppConfig.DISCOVERY_TIMEOUT_MS,
                    onDeviceFound = { device ->
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed) {
                                addDevice(device)
                            }
                        }
                    },
                )
            }

            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread

                scanning = false
                scanProgress.visibility = View.GONE
                refreshButton.visibility = View.VISIBLE

                result.onSuccess { devices ->
                    if (devices.isEmpty()) {
                        scanStatus.text = "未发现可投屏设备"
                        emptyText.visibility = View.VISIBLE
                    } else {
                        scanStatus.text = "已发现 ${devices.size} 个可投屏设备"
                        emptyText.visibility = View.GONE
                    }
                }.onFailure { error ->
                    Log.e(TAG, "扫描 DLNA 设备失败", error)
                    scanStatus.text = "搜索设备失败"
                    emptyText.text = "搜索失败，请检查 Wi‑Fi 和本地网络权限后重试。"
                    emptyText.visibility = View.VISIBLE
                }
            }
        }
    }

    private fun addDevice(device: DlnaDevice) {
        if (!shownDeviceIds.add(device.stableId)) return

        emptyText.visibility = View.GONE

        val row = LayoutInflater.from(this)
            .inflate(R.layout.item_cast_device, deviceListContainer, false)
        val title = row.findViewById<TextView>(R.id.deviceName)
        val detail = row.findViewById<TextView>(R.id.deviceDetail)

        title.text = device.friendlyName.ifBlank { "DLNA 播放设备" }
        val detailText = listOf(device.manufacturer, device.modelName)
            .map { it.trim() }
            .filter { it.isNotBlank() && !title.text.toString().contains(it, ignoreCase = true) }
            .distinct()
            .joinToString(" · ")

        if (detailText.isBlank()) {
            detail.visibility = View.GONE
        } else {
            detail.text = detailText
            detail.visibility = View.VISIBLE
        }

        row.setOnClickListener {
            val result = Intent().putExtra(EXTRA_SELECTED_DEVICE, device)
            setResult(Activity.RESULT_OK, result)
            finish()
        }
        deviceListContainer.addView(row)
    }

    override fun onDestroy() {
        scanWorker.shutdownNow()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_SELECTED_DEVICE = "cinecast_selected_device"
        private const val TAG = "CineCastPicker"
    }
}
