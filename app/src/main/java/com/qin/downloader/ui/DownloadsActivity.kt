package com.qin.downloader.ui

import android.app.Activity
import android.content.*
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.ViewGroup.LayoutParams.*
import android.widget.*
import com.qin.downloader.download.*
import com.qin.downloader.extractor.ExtractorEngine
import com.qin.downloader.extractor.FormatSelector
import com.qin.downloader.login.CookieStore
import com.qin.downloader.settings.AppSettings
import kotlinx.coroutines.*

/**
 * 下载列表页: 正在下载 (进度条+速度) / 已下载 (缩略图/时长/大小, 点击播放).
 * 失败的条目: 显示具体失败原因, 点击 = 重新解析链接并重新下载 (断点续传).
 * 长按删除记录 (已下载的连媒体库文件一起删). 底部三按钮导航.
 */
class DownloadsActivity : Activity() {
    private lateinit var listBox: LinearLayout
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) { render() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ExtractorEngine.init({ CookieStore.load(this) },
            { com.qin.downloader.settings.AppSettings.relayUrl(this) to com.qin.downloader.settings.AppSettings.relayToken(this) },
            { ExtractorEngine.FallbackToggles(
                com.qin.downloader.settings.AppSettings.fallbackInnertube(this),
                com.qin.downloader.settings.AppSettings.fallbackHtml(this),
                com.qin.downloader.settings.AppSettings.fallbackWebView(this)) },
            cookieRefresher = {
                if (isFinishing || isDestroyed) false
                else com.qin.downloader.login.CookieRefresher.refresh(this)
            },
            context = this)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.rgb(248, 250, 252)) }
        root.addView(TextView(this).apply {
            text = "下载列表"; textSize = 20f; setTextColor(Color.WHITE)
            setBackgroundColor(Color.rgb(15, 118, 110)); setPadding(32, 28, 32, 28)
        })
        listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 16, 24, 16) }
        val scroll = ScrollView(this); scroll.addView(listBox)
        root.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        root.addView(NavBar.build(this, 1))
        setContentView(root)
        render()
    }

    override fun onResume() {
        super.onResume()
        registerReceiver(receiver, IntentFilter(DownloadService.ACTION_STATUS),
            if (Build.VERSION.SDK_INT >= 33) RECEIVER_NOT_EXPORTED else 0)
        render()
    }
    override fun onPause() { runCatching { unregisterReceiver(receiver) }; super.onPause() }
    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    private fun fmtSize(b: Long) = when { b >= 1_000_000 -> "%.1f MB".format(b / 1e6); b >= 1000 -> "%.0f KB".format(b / 1e3); else -> "$b B" }
    private fun fmtDur(s: Long) = "%d:%02d".format(s / 60, s % 60)

    private fun render() {
        listBox.removeAllViews()
        val all = DownloadStore.all(this)
        val doing = all.filter { it.status == "DOWNLOADING" }
        val done = all.filter { it.status != "DOWNLOADING" }
        listBox.addView(TextView(this).apply { text = "正在下载 (${doing.size})"; textSize = 17f; setTextColor(Color.rgb(15, 23, 42)) })
        if (doing.isEmpty()) listBox.addView(TextView(this).apply { text = "没有正在下载的任务"; setTextColor(Color.GRAY) })
        doing.forEach { r -> listBox.addView(row(r)) }
        listBox.addView(TextView(this).apply {
            text = "已下载 (${done.size})"; textSize = 17f; setTextColor(Color.rgb(15, 23, 42)); setPadding(0, 28, 0, 0)
        })
        if (done.isEmpty()) listBox.addView(TextView(this).apply { text = "还没有下好的视频"; setTextColor(Color.GRAY) })
        done.forEach { r -> listBox.addView(row(r)) }
    }

    private fun row(r: DownloadRecord): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; setPadding(0, 12, 0, 12)
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
        }
        val img = ImageView(this).apply { layoutParams = LinearLayout.LayoutParams(190, 130); scaleType = ImageView.ScaleType.CENTER_CROP }
        ThumbLoader.load(r.thumbUrl, img); row.addView(img)
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(18, 0, 0, 0) }
        texts.addView(TextView(this).apply { text = r.title; textSize = 15f; setTextColor(Color.rgb(15, 23, 42)); maxLines = 2 })
        when (r.status) {
            "DOWNLOADING" -> {
                texts.addView(ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                    max = 100; progress = r.progressPct
                    layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 8 }
                })
                texts.addView(TextView(this).apply {
                    text = "${r.progressPct}% · ${r.speedText} · ${r.qualityLabel}"; setTextColor(Color.GRAY)
                })
            }
            "DONE" -> texts.addView(TextView(this).apply {
                text = "${r.qualityLabel} · ${fmtDur(r.durationSec)} · ${fmtSize(r.sizeBytes)}"; setTextColor(Color.GRAY)
            })
            else -> {
                texts.addView(TextView(this).apply {
                    text = "失败 (点击重新下载)"; setTextColor(Color.rgb(220, 38, 38))
                })
                if (r.err.isNotEmpty()) texts.addView(TextView(this).apply {
                    text = r.err; setTextColor(Color.GRAY); textSize = 12f
                })
            }
        }
        row.addView(texts, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        row.setOnClickListener {
            when {
                r.status == "DONE" && r.fileUri.isNotEmpty() ->
                    startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(r.fileUri), "video/*"))
                r.status == "FAILED" -> retry(r)
            }
        }
        row.setOnLongClickListener {
            if (r.status == "DONE" && r.fileUri.startsWith("content://"))
                runCatching { contentResolver.delete(Uri.parse(r.fileUri), null, null) }
            DownloadStore.remove(this, r.id); render(); true
        }
        return row
    }

    /** 失败重试: 流地址已过期, 重新解析原链接, 按原清晰度重新下载 (同一条记录, 断点续传) */
    private fun retry(r: DownloadRecord) {
        if (r.srcUrl.isEmpty()) {
            Toast.makeText(this, "这条记录没有原链接, 请回首页重新解析下载", Toast.LENGTH_LONG).show(); return
        }
        Toast.makeText(this, "重新解析中…", Toast.LENGTH_SHORT).show()
        scope.launch {
            runCatching { ExtractorEngine.extract(r.srcUrl) }
                .onSuccess { info ->
                    if (r.qualityHeight == -1) {
                        val a = info.audios.maxByOrNull { it.bitrate } ?: return@onSuccess
                        startDl(r, info, a.url, null)
                    } else {
                        val (v, a) = FormatSelector.pickBest(info.videos, info.audios,
                            if (r.qualityHeight == 0) Int.MAX_VALUE else r.qualityHeight, AppSettings.wechatCompat(this@DownloadsActivity))
                        startDl(r, info, v.url, if (v.isVideoOnly) a?.url else null)
                    }
                    render()
                }
                .onFailure { Toast.makeText(this@DownloadsActivity, "重新解析失败: ${it.message}", Toast.LENGTH_LONG).show() }
        }
    }

    private fun startDl(r: DownloadRecord, info: ExtractorEngine.VideoInfo, videoUrl: String, audioUrl: String?) {
        val intent = Intent(this, DownloadService::class.java).apply {
            putExtra("id", r.id); putExtra("title", info.title)
            putExtra("videoUrl", videoUrl); putExtra("audioUrl", audioUrl)
            putExtra("duration", info.durationSec); putExtra("thumb", info.thumbnailUrl)
            putExtra("qualityLabel", r.qualityLabel)
            putExtra("srcUrl", r.srcUrl); putExtra("qualityHeight", r.qualityHeight)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
        Toast.makeText(this, "已重新开始下载", Toast.LENGTH_SHORT).show()
    }
}
