package com.qin.downloader.ui

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.*
import android.widget.*
import com.qin.downloader.download.DownloadService
import com.qin.downloader.extractor.ExtractorEngine
import com.qin.downloader.extractor.WebViewParser
import com.qin.downloader.extractor.FormatSelector
import com.qin.downloader.extractor.StreamOption
import com.qin.downloader.login.CookieStore
import com.qin.downloader.settings.AppSettings
import kotlinx.coroutines.*

/**
 * 首页: 粘贴链接 -> 解析 -> 按默认清晰度一键下载 / 手动选清晰度.
 * 下载在后台服务里跑, 可以连续解析、连续添加多个任务 (同时下载数在设置里调).
 * 底部导航: 首页 / 下载列表 / 设置.
 */
class MainActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var status: TextView
    private lateinit var qualityBox: LinearLayout

    private val accent = Color.rgb(15, 118, 110)
    private fun roundedBtn(text: String, primary: Boolean = false) = Button(this).apply {
        this.text = text; setTextColor(if (primary) Color.WHITE else Color.rgb(30, 41, 59))
        background = GradientDrawable().apply {
            cornerRadius = 24f; setColor(if (primary) accent else Color.rgb(226, 232, 240))
        }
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
        WebViewParser.attach(this)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.rgb(248, 250, 252)) }
        // 顶栏
        root.addView(TextView(this).apply {
            text = "QinTube"; textSize = 22f; setTextColor(Color.WHITE); setBackgroundColor(accent)
            setPadding(32, 28, 32, 28); gravity = Gravity.CENTER_VERTICAL
        })
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(28, 24, 28, 16) }
        // 输入框: ✕ 在框内最右边 (FrameLayout 叠放), 右侧留出 ✕ 的位置避免文字压住
        val urlInput = EditText(this).apply {
            hint = "粘贴 YouTube 链接 (视频/Shorts 都行)"; textSize = 15f
            setText(intent?.getStringExtra(Intent.EXTRA_TEXT)?.substringBefore("\n")?.trim() ?: "")
            background = GradientDrawable().apply { cornerRadius = 18f; setColor(Color.WHITE); setStroke(2, Color.rgb(203, 213, 225)) }
            setPadding(24, 20, 110, 20)
            isSingleLine = false; maxLines = 3
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_GO
        }
        val urlFrame = android.widget.FrameLayout(this)
        urlFrame.addView(urlInput, android.widget.FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        val clearBtn = TextView(this).apply {
            text = "✕"; textSize = 17f; gravity = Gravity.CENTER
            setTextColor(Color.rgb(100, 116, 139))
            setOnClickListener {
                urlInput.text.clear(); qualityBox.removeAllViews(); status.text = ""
            }
        }
        urlFrame.addView(clearBtn, android.widget.FrameLayout.LayoutParams(96, MATCH_PARENT).apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        })
        body.addView(urlFrame, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        val parseBtn = roundedBtn("解 析", primary = true).apply { textSize = 16f }
        body.addView(parseBtn, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 16 })
        status = TextView(this).apply { setPadding(0, 18, 0, 6); setTextColor(Color.rgb(71, 85, 105)); textSize = 14f }
        body.addView(status)
        qualityBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this); scroll.addView(qualityBox)
        body.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        root.addView(body, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        root.addView(NavBar.build(this, 0))
        setContentView(root)

        fun doParse() {
            val url = urlInput.text.toString().trim()
            if (!url.contains("youtu")) { status.text = "先粘贴一个 YouTube 链接"; return }
            lastUrl = url
            status.text = "解析中…"; qualityBox.removeAllViews()
            scope.launch {
                runCatching { ExtractorEngine.extract(url) { phase -> status.text = phase } }
                    .onSuccess { showQualities(it) }
                    .onFailure { status.text = "解析失败: ${it.message}" }
            }
        }
        parseBtn.setOnClickListener { doParse() }
        // 粘贴完链接按回车 (键盘的"前往/搜索"键) 自动解析
        urlInput.setOnEditorActionListener { _, actionId, event ->
            val isEnter = event?.keyCode == android.view.KeyEvent.KEYCODE_ENTER && event.action == android.view.KeyEvent.ACTION_DOWN
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_GO ||
                actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH || isEnter) {
                doParse(); true
            } else false
        }
    }

    private var lastUrl: String = ""

    private fun showQualities(info: ExtractorEngine.VideoInfo) {
        val defaultQ = AppSettings.quality(this)
        status.text = "${info.title}\n时长 ${info.durationSec / 60}分${info.durationSec % 60}秒" +
            if (info.sourceNote.isNotBlank()) "\n${info.sourceNote}" else ""
        // 一键按默认清晰度下载
        qualityBox.addView(roundedBtn("按默认清晰度 ${AppSettings.qualityLabel(defaultQ)} 直接下载", primary = true).apply {
            setOnClickListener {
                if (defaultQ == -1) {
                    val a = info.audios.maxByOrNull { it.bitrate } ?: return@setOnClickListener
                    startDownload(info, a, null, "仅音频", -1)
                } else {
                    val (v, a) = FormatSelector.pickBest(info.videos, info.audios, if (defaultQ == 0) Int.MAX_VALUE else defaultQ, AppSettings.wechatCompat(this@MainActivity))
                    startDownload(info, v, a, "${v.quality}p", v.quality)
                }
            }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 14; bottomMargin = 6 })
        // 手动选清晰度 (按真实清晰度分组: 竖屏 1080x1920 显示为 1080p)
        info.videos.groupBy { it.quality }.toSortedMap(compareByDescending { it }).forEach { (h, list) ->
            val v = list.first()
            qualityBox.addView(roundedBtn(
                (if (h >= 2160) "4K ${h}p" else "${h}p") + if (v.isVideoOnly) " · 视频+音频合并" else " · 音画一体"
            ).apply {
                setOnClickListener {
                    val audio = if (v.isVideoOnly) FormatSelector.pickBest(info.videos, info.audios, h, AppSettings.wechatCompat(this@MainActivity)).second else null
                    startDownload(info, v, audio, "${h}p", h)
                }
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 8 })
        }
        qualityBox.addView(roundedBtn("仅音频 · 最高码率").apply {
            setOnClickListener {
                val a = info.audios.maxByOrNull { it.bitrate } ?: return@setOnClickListener
                startDownload(info, a, null, "仅音频", -1)
            }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 8 })
    }

    private fun startDownload(info: ExtractorEngine.VideoInfo, stream: StreamOption, audio: StreamOption?, qualityLabel: String, qualityHeight: Int) {
        val id = "${System.currentTimeMillis()}-${(1000..9999).random()}"
        val intent = Intent(this, DownloadService::class.java).apply {
            putExtra("id", id); putExtra("title", info.title)
            putExtra("videoUrl", stream.url); putExtra("audioUrl", audio?.url)
            putExtra("duration", info.durationSec); putExtra("thumb", info.thumbnailUrl)
            putExtra("qualityLabel", qualityLabel)
            putExtra("srcUrl", lastUrl); putExtra("qualityHeight", qualityHeight)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
        Toast.makeText(this, "已加入下载队列 ($qualityLabel), 可继续解析下一个链接", Toast.LENGTH_LONG).show()
        status.text = "已加入下载: ${info.title} ($qualityLabel)\n在 设置 里可调同时下载任务数, 下载列表 里看进度"
    }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }
}
