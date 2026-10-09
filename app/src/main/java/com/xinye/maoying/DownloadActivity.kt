package com.xinye.maoying

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.content.res.ColorStateList
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.MotionEvent
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import com.xinye.maoying.download.DownloadCoverStore
import com.xinye.maoying.download.DownloadMetadata
import com.xinye.maoying.download.DownloadPreferences
import com.xinye.maoying.download.DownloadRepository
import java.util.Locale

@UnstableApi
class DownloadActivity : AppCompatActivity() {
    private lateinit var list: LinearLayout
    private lateinit var storage: TextView
    private lateinit var title: TextView
    private lateinit var tabs: LinearLayout
    private lateinit var actions: LinearLayout
    private lateinit var selectionBar: LinearLayout
    private lateinit var bottomBar: LinearLayout
    private val handler = Handler(Looper.getMainLooper())
    private val selected = linkedSetOf<String>()
    private val pendingRemoval = linkedSetOf<String>()
    private data class SpeedSample(
        val bytes: Long,
        val timeMs: Long,
        val lastPositiveSpeed: Long = 0,
        val lastPositiveAt: Long = 0,
    )
    private val samples = mutableMapOf<String, SpeedSample>()
    private var selectionMode = false
    private var filter = Filter.ACTIVE
    private var seriesKey: String? = null
    private var fingerDown = false

    // Keep the former combined/recent view available for a later switch.
    private val showRecentDownloads = false
    private enum class Filter { ALL, ACTIVE, COMPLETED }

    private val refresh = object : Runnable {
        override fun run() {
            if (!fingerDown) render()
            handler.postDelayed(this, 1_000)
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> fingerDown = true
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> fingerDown = false
        }
        return super.dispatchTouchEvent(event)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildPage()
        DownloadRepository.allDownloads(this).mapNotNull { DownloadRepository.metadata(it) }
            .distinctBy { "${it.source}|${it.mediaId}" }
            .forEach { DownloadCoverStore.saveInBackground(this, it) }
        render()
    }

    override fun onResume() {
        super.onResume()
        handler.removeCallbacks(refresh)
        handler.post(refresh)
    }

    override fun onPause() {
        handler.removeCallbacks(refresh)
        samples.clear()
        super.onPause()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            selectionMode -> exitSelection()
            seriesKey != null -> { seriesKey = null; render() }
            else -> super.onBackPressed()
        }
    }

    private fun buildPage() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(13, 15, 21))
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(12))
        }
        title = label("下载缓存", 23f, Color.WHITE, true)
        title.setOnClickListener { onBackPressed() }
        storage = label("", 12f, Color.rgb(154, 162, 176))
        val titleRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        titleRow.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        titleRow.addView(label("⋮", 24f, Color.rgb(170, 179, 195)).apply {
            gravity = Gravity.CENTER
            setOnClickListener { anchor ->
                PopupMenu(this@DownloadActivity, anchor).apply {
                    val wifi = menu.add("仅在 Wi-Fi 下下载").apply {
                        isCheckable = true
                        isChecked = DownloadPreferences.isWifiOnly(this@DownloadActivity)
                    }
                    setOnMenuItemClickListener {
                        if (it == wifi) {
                            val enabled = !wifi.isChecked
                            DownloadRepository.setWifiOnly(this@DownloadActivity, enabled)
                            Toast.makeText(this@DownloadActivity,
                                if (enabled) "已开启 Wi-Fi 下载限制" else "已允许移动网络下载", Toast.LENGTH_SHORT).show()
                        }
                        true
                    }
                    show()
                }
            }
        }, LinearLayout.LayoutParams(dp(44), dp(40)))
        header.addView(titleRow)
        header.addView(storage, margin(0, dp(5), 0, 0))
        root.addView(header)

        selectionBar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(5), dp(18), dp(10))
            visibility = View.GONE
        }
        val cancel = label("取消", 15f, Color.rgb(224, 228, 236))
        cancel.setOnClickListener { exitSelection() }
        selectionBar.addView(cancel)
        selectionBar.addView(label("", 15f, Color.WHITE, true).also { it.tag = "count" },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(22) })
        root.addView(selectionBar)

        tabs = LinearLayout(this).apply { setPadding(dp(14), 0, dp(14), dp(10)) }
        root.addView(tabs)
        actions = LinearLayout(this).apply { setPadding(dp(18), 0, dp(18), dp(10)) }
        root.addView(actions)
        val scroll = ScrollView(this).apply { isFillViewport = true }
        list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), 0, dp(14), dp(22))
        }
        scroll.addView(list)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        bottomBar = LinearLayout(this).apply {
            setPadding(dp(18), dp(10), dp(18), dp(16))
            visibility = View.GONE
            setBackgroundColor(Color.rgb(24, 27, 35))
        }
        bottomBar.addView(pill("全选", false) { selectAllVisible() }, LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(8) })
        bottomBar.addView(pill("删除", true) { confirmDelete() }, LinearLayout.LayoutParams(0, dp(44), 1f))
        root.addView(bottomBar)
        setContentView(root)
        applySafeArea(root)
    }

    private fun render() {
        val all = DownloadRepository.allDownloads(this)
        pendingRemoval.removeAll { id -> all.none { it.request.id == id } }
        val current = all.filterNot { it.request.id in pendingRemoval || it.state == Download.STATE_REMOVING }
        storage.text = "已使用 ${formatBytes(DownloadRepository.cacheBytes(this))} / 剩余 ${formatBytes(DownloadRepository.freeBytes(this))}"
        val series = seriesKey
        title.text = if (series == null) "‹  下载缓存" else "‹  ${current.firstOrNull { key(it) == series }?.let { DownloadRepository.metadata(it)?.title } ?: "剧集"}"
        tabs.visibility = if (series == null && !selectionMode) View.VISIBLE else View.GONE
        if (tabs.visibility == View.VISIBLE) renderTabs(current)
        actions.visibility = if (series == null && !selectionMode) View.VISIBLE else View.GONE
        if (actions.visibility == View.VISIBLE) renderActions(current)
        selectionBar.visibility = if (selectionMode) View.VISIBLE else View.GONE
        bottomBar.visibility = if (selectionMode) View.VISIBLE else View.GONE
        val selectionCount = if (filter == Filter.COMPLETED && series == null)
            current.filter { it.request.id in selected }.map { key(it) }.distinct().size
        else selected.size
        selectionBar.findViewWithTag<TextView>("count")?.text = "已选择 $selectionCount 项"

        val visible = current.filter {
            when (filter) {
                Filter.ALL -> true
                Filter.ACTIVE -> it.state != Download.STATE_COMPLETED
                Filter.COMPLETED -> it.state == Download.STATE_COMPLETED
            }
        }.filter { series == null || key(it) == series }
        list.removeAllViews()
        if (visible.isEmpty()) {
            list.addView(label(if (filter == Filter.ACTIVE) "暂无下载中的任务" else "暂无已下载的视频", 15f,
                Color.rgb(154, 162, 176)).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(85), 0, 0)
            })
            return
        }
        if (filter == Filter.COMPLETED && series == null) {
            visible.groupBy { key(it) }.values.forEach { downloads ->
                val metadata = DownloadRepository.metadata(downloads.first())
                list.addView(if (metadata?.episodeId?.isNotBlank() == true || downloads.size > 1) groupCard(downloads)
                    else videoCard(downloads.first()))
            }
        } else visible.forEach { list.addView(videoCard(it)) }
    }

    private fun renderTabs(downloads: List<Download>) {
        tabs.removeAllViews()
        if (showRecentDownloads) tabs.addView(tab("最近下载", Filter.ALL))
        tabs.addView(tab("下载中 (${downloads.count { it.state != Download.STATE_COMPLETED }})", Filter.ACTIVE))
        tabs.addView(tab("已下载 (${downloads.filter { it.state == Download.STATE_COMPLETED }.map { key(it) }.distinct().size})", Filter.COMPLETED))
    }

    private fun renderActions(downloads: List<Download>) {
        actions.removeAllViews()
        when (filter) {
            Filter.ACTIVE, Filter.ALL -> {
                actions.addView(actionChip("全部暂停") { DownloadRepository.pauseAll(this) }, actionParams())
                actions.addView(actionChip("全部继续") { DownloadRepository.resumeAll(this) }, actionParams())
            }
            Filter.COMPLETED -> {
                actions.addView(actionChip("全选") {
                    selectionMode = true
                    selected.addAll(downloads.filter { it.state == Download.STATE_COMPLETED }.map { it.request.id })
                    render()
                }, actionParams())
                actions.addView(actionChip("删除所选") {
                    if (selected.isEmpty()) {
                        selectionMode = true
                        render()
                    } else confirmDelete()
                }, actionParams())
            }
        }
    }

    private fun tab(text: String, target: Filter): View = label(text, 15f,
        if (filter == target) Color.WHITE else Color.rgb(145, 153, 168), filter == target).apply {
        gravity = Gravity.CENTER
        background = rounded(if (filter == target) Color.rgb(103, 58, 194) else Color.rgb(35, 40, 51), 12)
        setOnClickListener {
            if (filter != target) samples.clear()
            filter = target
            exitSelection()
        }
        layoutParams = LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginStart = dp(4); marginEnd = dp(4) }
    }

    private fun groupCard(downloads: List<Download>): View {
        val metadata = DownloadRepository.metadata(downloads.first())
        val ids = downloads.map { it.request.id }
        val card = cardBase(metadata)
        val info = card.getChildAt(card.childCount - 1) as LinearLayout
        info.addView(label(metadata?.title ?: "未命名电视剧", 16f, Color.WHITE, true))
        info.addView(detail("已下载 ${downloads.size} 集"))
        info.addView(detail(formatBytes(downloads.sumOf { it.bytesDownloaded })))
        info.addView(detail(qualityText(metadata)))
        card.setOnClickListener {
            if (selectionMode) toggleSelection(ids) else { seriesKey = key(downloads.first()); render() }
        }
        card.setOnLongClickListener { enterSelection(ids); true }
        addCheck(card, ids)
        return card
    }

    private fun videoCard(download: Download): View {
        val metadata = DownloadRepository.metadata(download)
        val id = download.request.id
        val card = cardBase(metadata)
        val info = card.getChildAt(card.childCount - 1) as LinearLayout
        val itemTitle = if (seriesKey != null && !metadata?.episodeTitle.isNullOrBlank()) metadata?.episodeTitle
            else metadata?.displayTitle
        info.addView(label(itemTitle ?: "未命名视频", 16f, Color.WHITE, true).apply { maxLines = 2 })
        if (download.state == Download.STATE_COMPLETED) {
            info.addView(detail(formatBytes(download.bytesDownloaded)))
            info.addView(detail(qualityText(metadata)))
            info.addView(detail(if (metadata?.episodeId.isNullOrBlank()) "电影 · 点击本地播放" else "剧集 · 点击本地播放"))
        } else {
            val paused = download.state == Download.STATE_STOPPED && download.stopReason == DownloadRepository.STOP_REASON_USER_PAUSED
            val downloading = download.state == Download.STATE_DOWNLOADING
            val queued = download.state == Download.STATE_QUEUED
            val status = when {
                paused -> "已暂停 · 点击继续下载"
                downloading -> "下载中"
                download.state == Download.STATE_FAILED -> "下载失败 · 点击重试"
                else -> DownloadRepository.stateLabel(download)
            }
            info.addView(detail(status))
            if (!paused && !queued) {
                val percent = download.percentDownloaded.takeIf { it.isFinite() && it >= 0f }?.toInt()
                info.addView(detail(if (percent != null) "$percent%" else "计算进度中").apply {
                    setTextColor(Color.rgb(199, 159, 255))
                })
                info.addView(ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                    max = 100
                    progress = percent ?: 0
                    progressTintList = ColorStateList.valueOf(Color.rgb(157, 95, 247))
                    progressBackgroundTintList = ColorStateList.valueOf(Color.rgb(56, 62, 77))
                }, LinearLayout.LayoutParams(-1, dp(6)).apply { topMargin = dp(6) })
            }
            val size = if (download.contentLength > 0) {
                    "${formatBytes(download.bytesDownloaded)} / ${formatBytes(download.contentLength)}"
                } else formatBytes(download.bytesDownloaded)
            val transferRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            transferRow.addView(detail(size), LinearLayout.LayoutParams(0, -2, 1f))
            if (downloading) {
                val speed = speedLabel(download)
                transferRow.addView(detail(speed).apply { gravity = Gravity.END })
            } else {
                samples.remove(id)
            }
            info.addView(transferRow)
        }
        card.setOnClickListener {
            if (selectionMode) toggleSelection(listOf(id))
            else when (download.state) {
                Download.STATE_COMPLETED -> startActivity(Intent(this, OfflinePlayerActivity::class.java)
                    .putExtra(OfflinePlayerActivity.EXTRA_DOWNLOAD_ID, id))
                Download.STATE_STOPPED -> DownloadRepository.resume(this, id)
                Download.STATE_FAILED -> DownloadRepository.retry(this, id)
                else -> DownloadRepository.pause(this, id)
            }
        }
        card.setOnLongClickListener { enterSelection(listOf(id)); true }
        addCheck(card, listOf(id))
        return card
    }

    private fun cardBase(metadata: DownloadMetadata?): LinearLayout {
        val card = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = rounded(Color.rgb(27, 31, 40), 16)
            layoutParams = margin(0, dp(5), 0, dp(7))
        }
        val cover = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = rounded(Color.rgb(48, 54, 67), 10)
            clipToOutline = true
            val bitmap = metadata?.let { DownloadCoverStore.loadCover(this@DownloadActivity, it.source, it.mediaId) }
            if (bitmap != null) setImageBitmap(bitmap) else setImageResource(R.drawable.ic_download_24)
        }
        card.addView(cover, LinearLayout.LayoutParams(dp(88), dp(122)).apply { marginEnd = dp(14) })
        card.addView(LinearLayout(this).apply { orientation = LinearLayout.VERTICAL },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        return card
    }

    private fun addCheck(card: LinearLayout, ids: List<String>) {
        if (!selectionMode) return
        card.addView(CheckBox(this).apply {
            isChecked = ids.all { it in selected }
            setOnClickListener { toggleSelection(ids) }
        }, 0, LinearLayout.LayoutParams(dp(38), dp(48)))
    }

    private fun enterSelection(ids: List<String>) {
        selectionMode = true
        selected.addAll(ids)
        render()
    }

    private fun toggleSelection(ids: List<String>) {
        if (ids.all { it in selected }) selected.removeAll(ids.toSet()) else selected.addAll(ids)
        render()
    }

    private fun exitSelection() {
        selectionMode = false
        selected.clear()
        render()
    }

    private fun selectAllVisible() {
        val candidates = DownloadRepository.allDownloads(this).filter {
            it.state != Download.STATE_REMOVING && it.request.id !in pendingRemoval &&
                (filter == Filter.ALL || (filter == Filter.COMPLETED) == (it.state == Download.STATE_COMPLETED)) &&
                (seriesKey == null || key(it) == seriesKey)
        }.map { it.request.id }
        if (candidates.all { it in selected }) selected.removeAll(candidates.toSet()) else selected.addAll(candidates)
        render()
    }

    private fun confirmDelete() {
        val ids = selected.toList()
        if (ids.isEmpty()) return
        AlertDialog.Builder(this).setTitle("删除下载")
            .setMessage("删除选中的 ${ids.size} 个视频及其下载文件？")
            .setNegativeButton("取消", null)
            .setPositiveButton("删除") { _, _ ->
                pendingRemoval.addAll(ids)
                DownloadRepository.removeMany(this, ids)
                exitSelection()
            }.show()
    }

    private fun speedLabel(download: Download): String {
        val now = System.currentTimeMillis()
        val previous = samples[download.request.id]
        if (previous == null || now <= previous.timeMs) {
            samples[download.request.id] = SpeedSample(download.bytesDownloaded, now)
            return "速度计算中"
        }
        val delta = (download.bytesDownloaded - previous.bytes).coerceAtLeast(0)
        if (delta > 0) {
            val instant = delta * 1000 / (now - previous.timeMs)
            val smoothed = if (previous.lastPositiveSpeed > 0)
                (previous.lastPositiveSpeed + instant) / 2 else instant
            samples[download.request.id] = SpeedSample(download.bytesDownloaded, now, smoothed, now)
            return "↓ ${formatBytes(smoothed)}/s"
        }
        samples[download.request.id] = previous.copy(timeMs = now)
        return if (previous.lastPositiveSpeed > 0 && now - previous.lastPositiveAt < 6_000)
            "↓ ${formatBytes(previous.lastPositiveSpeed)}/s" else "等待数据"
    }

    private fun key(download: Download): String = DownloadRepository.metadata(download)?.let { "${it.source}|${it.mediaId}" }
        ?: download.request.id

    private fun pill(text: String, primary: Boolean, action: () -> Unit): View = label(text, 15f, Color.WHITE, true).apply {
        gravity = Gravity.CENTER
        background = rounded(if (primary) Color.rgb(192, 55, 72) else Color.rgb(54, 61, 76), 12)
        setOnClickListener { action() }
    }

    private fun actionChip(text: String, action: () -> Unit): View = label(text, 13f, Color.rgb(222, 226, 237), true).apply {
        gravity = Gravity.CENTER
        background = rounded(Color.rgb(39, 45, 59), 12)
        setOnClickListener { action() }
    }

    private fun actionParams() = LinearLayout.LayoutParams(0, dp(40), 1f).apply {
        marginStart = dp(4)
        marginEnd = dp(4)
    }

    private fun detail(text: String): TextView = label(text, 13f, Color.rgb(168, 178, 194)).apply {
        setPadding(0, dp(5), 0, 0)
    }

    private fun qualityText(metadata: DownloadMetadata?): String = when {
        metadata == null -> ""
        metadata.resolution.isNotBlank() -> metadata.resolution
        else -> if (metadata.quality == "best") "画质 原画" else "画质 ${metadata.quality.uppercase(Locale.ROOT)}"
    }

    private fun label(text: String, size: Float, color: Int, bold: Boolean = false): TextView = TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    private fun margin(left: Int, top: Int, right: Int, bottom: Int) =
        LinearLayout.LayoutParams(-1, -2).apply { setMargins(left, top, right, bottom) }

    private fun formatBytes(bytes: Long): String {
        if (bytes <= 0) return "0 B"
        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        var value = bytes.toDouble()
        var index = 0
        while (value >= 1024 && index < units.lastIndex) { value /= 1024; index++ }
        return if (index == 0) "${value.toLong()} ${units[index]}"
        else String.format(Locale.US, "%.1f %s", value, units[index])
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
