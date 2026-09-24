package com.xinye.maoying

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import com.xinye.maoying.download.DownloadPreferences
import com.xinye.maoying.download.DownloadRepository
import java.util.Locale

@UnstableApi
@Suppress("DEPRECATION")
class DownloadActivity : AppCompatActivity() {
    private lateinit var listContainer: LinearLayout
    private lateinit var storageText: TextView
    private lateinit var emptyText: TextView
    private lateinit var wifiSwitch: Switch
    private lateinit var allButton: Button
    private lateinit var activeButton: Button
    private lateinit var completedButton: Button
    private lateinit var deleteSelectedButton: Button
    private val selectedIds = linkedSetOf<String>()
    private val handler = Handler(Looper.getMainLooper())
    private var filter = Filter.ALL

    private val refreshTask = object : Runnable {
        override fun run() {
            renderDownloads()
            handler.postDelayed(this, 1_000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "下载管理"
        setContentView(buildContent())
        wifiSwitch.isChecked = DownloadPreferences.isWifiOnly(this)
        wifiSwitch.setOnCheckedChangeListener { _, checked ->
            DownloadRepository.setWifiOnly(this, checked)
            Toast.makeText(
                this,
                if (checked) "已开启：仅在 Wi‑Fi 下下载" else "已允许使用移动网络下载",
                Toast.LENGTH_SHORT,
            ).show()
            renderDownloads()
        }
        renderDownloads()
    }

    override fun onResume() {
        super.onResume()
        handler.removeCallbacks(refreshTask)
        handler.post(refreshTask)
    }

    override fun onPause() {
        handler.removeCallbacks(refreshTask)
        super.onPause()
    }

    private fun buildContent(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(15, 17, 21))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(8))
        }
        header.addView(TextView(this).apply {
            text = "‹  返回"
            textSize = 17f
            setTextColor(Color.WHITE)
            setPadding(0, dp(8), dp(18), dp(8))
            setOnClickListener { finish() }
        })
        header.addView(TextView(this).apply {
            text = "离线下载"
            textSize = 22f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.WHITE)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(header)

        val storageCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setBackgroundColor(Color.rgb(28, 31, 37))
        }
        storageText = TextView(this).apply {
            textSize = 15f
            setTextColor(Color.WHITE)
        }
        wifiSwitch = Switch(this).apply {
            text = "仅在 Wi‑Fi 下下载"
            textSize = 15f
            setTextColor(Color.WHITE)
        }
        storageCard.addView(storageText)
        storageCard.addView(wifiSwitch)
        root.addView(storageCard, marginParams(dp(16), dp(6), dp(16), dp(10)))

        val globalActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(12), 0, dp(12), dp(8))
        }
        globalActions.addView(actionButton("全部暂停") { DownloadRepository.pauseAll(this) }, weightedParams())
        globalActions.addView(actionButton("全部继续") { DownloadRepository.resumeAll(this) }, weightedParams())
        deleteSelectedButton = actionButton("删除所选") { confirmDeleteSelected() }
        globalActions.addView(deleteSelectedButton, weightedParams())
        globalActions.addView(actionButton("清理已下载") { confirmClearCompleted() }, weightedParams())
        root.addView(globalActions)

        val filters = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(12), 0, dp(12), dp(8))
        }
        allButton = filterButton("全部", Filter.ALL)
        activeButton = filterButton("下载中", Filter.ACTIVE)
        completedButton = filterButton("已下载", Filter.COMPLETED)
        filters.addView(allButton, weightedParams())
        filters.addView(activeButton, weightedParams())
        filters.addView(completedButton, weightedParams())
        root.addView(filters)

        val scroll = ScrollView(this).apply {
            isFillViewport = true
        }
        listContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, dp(12), dp(24))
        }
        emptyText = TextView(this).apply {
            text = "这里还没有离线下载"
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(155, 160, 170))
            setPadding(dp(20), dp(80), dp(20), dp(80))
        }
        scroll.addView(listContainer, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        return root
    }

    private fun renderDownloads() {
        val all = DownloadRepository.allDownloads(this)
        val visible = all.filter { download ->
            when (filter) {
                Filter.ALL -> true
                Filter.ACTIVE -> download.state != Download.STATE_COMPLETED && download.state != Download.STATE_REMOVING
                Filter.COMPLETED -> download.state == Download.STATE_COMPLETED
            }
        }

        storageText.text = "已占用 ${formatBytes(DownloadRepository.cacheBytes(this))}   ·   可用 ${formatBytes(DownloadRepository.freeBytes(this))}"
        deleteSelectedButton.isEnabled = selectedIds.isNotEmpty()
        updateFilterButtons()

        listContainer.removeAllViews()
        if (visible.isEmpty()) {
            listContainer.addView(emptyText)
            return
        }
        visible.forEach { download -> listContainer.addView(buildDownloadRow(download)) }
    }

    private fun buildDownloadRow(download: Download): View {
        val metadata = DownloadRepository.metadata(download)
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setBackgroundColor(Color.rgb(28, 31, 37))
        }

        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val checkbox = CheckBox(this).apply {
            isChecked = selectedIds.contains(download.request.id)
            setOnCheckedChangeListener { _, checked ->
                if (checked) selectedIds.add(download.request.id) else selectedIds.remove(download.request.id)
                deleteSelectedButton.isEnabled = selectedIds.isNotEmpty()
            }
        }
        val title = TextView(this).apply {
            text = metadata?.displayTitle ?: "未命名视频"
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.WHITE)
            maxLines = 2
        }
        titleRow.addView(checkbox)
        titleRow.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(titleRow)

        val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = when (download.state) {
                Download.STATE_COMPLETED -> 100
                else -> download.percentDownloaded.takeIf { it.isFinite() }?.toInt()?.coerceIn(0, 100) ?: 0
            }
        }
        card.addView(progress, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(8)).apply {
            topMargin = dp(8)
        })

        val statusLine = TextView(this).apply {
            val sizeText = if (download.contentLength > 0) {
                "${formatBytes(download.bytesDownloaded)} / ${formatBytes(download.contentLength)}"
            } else {
                formatBytes(download.bytesDownloaded)
            }
            val quality = metadata?.quality?.let { " · $it" }.orEmpty()
            text = "${DownloadRepository.stateLabel(download)} · $sizeText$quality"
            textSize = 13f
            setTextColor(Color.rgb(180, 185, 195))
            setPadding(0, dp(6), 0, dp(8))
        }
        card.addView(statusLine)

        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        when (download.state) {
            Download.STATE_COMPLETED -> {
                actions.addView(smallButton("本地播放") {
                    startActivity(Intent(this, OfflinePlayerActivity::class.java).putExtra(OfflinePlayerActivity.EXTRA_DOWNLOAD_ID, download.request.id))
                }, weightedParams())
            }
            Download.STATE_DOWNLOADING, Download.STATE_QUEUED -> {
                actions.addView(smallButton("暂停") { DownloadRepository.pause(this, download.request.id) }, weightedParams())
            }
            Download.STATE_STOPPED -> {
                actions.addView(smallButton("继续") { DownloadRepository.resume(this, download.request.id) }, weightedParams())
            }
            Download.STATE_FAILED -> {
                actions.addView(smallButton("重试") { DownloadRepository.retry(this, download.request.id) }, weightedParams())
            }
        }
        actions.addView(smallButton("删除") { confirmDelete(download.request.id, metadata?.displayTitle ?: "该下载") }, weightedParams())
        card.addView(actions)
        return card.apply {
            layoutParams = marginParams(0, dp(5), 0, dp(7))
        }
    }

    private fun confirmDelete(id: String, title: String) {
        AlertDialog.Builder(this)
            .setTitle("删除离线视频")
            .setMessage("确定删除“$title”的本地文件吗？")
            .setNegativeButton("取消", null)
            .setPositiveButton("删除") { _, _ ->
                selectedIds.remove(id)
                DownloadRepository.remove(this, id)
                renderDownloads()
            }
            .show()
    }

    private fun confirmDeleteSelected() {
        val ids = selectedIds.toList()
        if (ids.isEmpty()) return
        AlertDialog.Builder(this)
            .setTitle("批量删除")
            .setMessage("确定删除选中的 ${ids.size} 个离线任务和文件吗？")
            .setNegativeButton("取消", null)
            .setPositiveButton("删除") { _, _ ->
                DownloadRepository.removeMany(this, ids)
                selectedIds.clear()
                renderDownloads()
            }
            .show()
    }

    private fun confirmClearCompleted() {
        val completed = DownloadRepository.allDownloads(this).count { it.state == Download.STATE_COMPLETED }
        if (completed == 0) {
            Toast.makeText(this, "没有已完成的缓存可清理", Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("清理空间")
            .setMessage("将删除全部 $completed 个已下载视频，是否继续？")
            .setNegativeButton("取消", null)
            .setPositiveButton("清理") { _, _ ->
                DownloadRepository.removeCompleted(this)
                selectedIds.clear()
                renderDownloads()
            }
            .show()
    }

    private fun filterButton(text: String, target: Filter): Button = actionButton(text) {
        filter = target
        renderDownloads()
    }

    private fun updateFilterButtons() {
        allButton.alpha = if (filter == Filter.ALL) 1f else 0.55f
        activeButton.alpha = if (filter == Filter.ACTIVE) 1f else 0.55f
        completedButton.alpha = if (filter == Filter.COMPLETED) 1f else 0.55f
    }

    private fun actionButton(text: String, action: () -> Unit): Button = Button(this).apply {
        this.text = text
        textSize = 12f
        isAllCaps = false
        setOnClickListener { action() }
    }

    private fun smallButton(text: String, action: () -> Unit): Button = actionButton(text, action).apply {
        minHeight = 0
        minimumHeight = 0
    }

    private fun weightedParams() = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
        marginStart = dp(3)
        marginEnd = dp(3)
    }

    private fun marginParams(left: Int, top: Int, right: Int, bottom: Int) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(left, top, right, bottom)
        }

    private fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        var value = bytes.toDouble()
        var index = 0
        while (value >= 1024 && index < units.lastIndex) {
            value /= 1024
            index++
        }
        return if (index == 0) "${value.toLong()} ${units[index]}" else String.format(Locale.US, "%.1f %s", value, units[index])
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private enum class Filter { ALL, ACTIVE, COMPLETED }
}
