package com.qin.downloader.ui

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.*
import com.qin.downloader.login.CookieStore
import com.qin.downloader.login.GoogleLoginActivity
import com.qin.downloader.settings.AppSettings

/** 设置页: 账号登录 / 存储位置 / 默认清晰度 / 最大下载任务数 */
class SettingsActivity : Activity() {
    private lateinit var loginStatus: TextView
    private fun refreshLogin() {
        if (!::loginStatus.isInitialized) return
        loginStatus.text = if (CookieStore.isLoggedIn(this)) {
            val at = CookieStore.savedAt(this)
            val when_ = if (at > 0) " · " + java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA)
                .format(java.util.Date(at)) + " 保存" else ""
            "Google: 已登录 (Cookie ${CookieStore.count(this)} 条$when_)"
        } else "Google: 未登录 (部分视频需要登录才能解析)"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.rgb(248, 250, 252)) }
        root.addView(TextView(this).apply {
            text = "设置"; textSize = 20f; setTextColor(Color.WHITE)
            setBackgroundColor(Color.rgb(15, 118, 110)); setPadding(32, 28, 32, 28)
        })
        val scroll = ScrollView(this); val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(28, 8, 28, 24)
        }
        scroll.addView(box)
        root.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        root.addView(NavBar.build(this, 2))
        setContentView(root)

        // 账号登录
        box.addView(section("账号"))
        loginStatus = TextView(this)
        refreshLogin(); box.addView(loginStatus)
        box.addView(Button(this).apply { text = "登录 Google"; setOnClickListener {
            startActivity(Intent(this@SettingsActivity, GoogleLoginActivity::class.java))
        } })
        box.addView(Button(this).apply { text = "粘贴 Cookie 登录 (网页登录被拦时用这个)"; setOnClickListener {
            showPasteCookieDialog()
        } })
        box.addView(Button(this).apply { text = "退出登录 (清除Cookie)"; setOnClickListener {
            CookieStore.clear(this@SettingsActivity); refreshLogin()
            Toast.makeText(this@SettingsActivity, "已退出登录", Toast.LENGTH_SHORT).show()
        } })

        // 存储位置
        box.addView(section("视频存储位置 (保存后相册可见)"))
        val storageGroup = RadioGroup(this)
        val rbDownload = RadioButton(this).apply { text = "内部存储/Download/QinTube"; id = 1 }
        val rbMovies = RadioButton(this).apply { text = "内部存储/Movies/QinTube (相册识别更稳)"; id = 2 }
        val rbCustom = RadioButton(this).apply { text = "自定义位置 (自己选文件夹)"; id = 3 }
        storageGroup.addView(rbDownload); storageGroup.addView(rbMovies); storageGroup.addView(rbCustom)
        storageGroup.check(when (AppSettings.storage(this)) {
            AppSettings.STORAGE_MOVIES -> 2; AppSettings.STORAGE_CUSTOM -> 3; else -> 1
        })
        storageGroup.setOnCheckedChangeListener { _, checkedId ->
            AppSettings.setStorage(this, when (checkedId) {
                2 -> AppSettings.STORAGE_MOVIES; 3 -> AppSettings.STORAGE_CUSTOM; else -> AppSettings.STORAGE_DOWNLOAD
            })
        }
        box.addView(storageGroup)
        val customLabel = TextView(this).apply {
            textSize = 13f; setTextColor(Color.GRAY)
            text = customLabelText()
        }
        box.addView(customLabel)
        box.addView(Button(this).apply {
            text = "选择自定义文件夹"
            setOnClickListener {
                val pick = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                startActivityForResult(pick, REQ_PICK_FOLDER)
            }
        })
        box.addView(TextView(this).apply {
            text = "注意: 自定义文件夹如果不在 Download/Movies 这类媒体目录下, 相册可能刷不到, 但文件管理器里能打开播放。"
            setTextColor(Color.GRAY); textSize = 12f
        })

        // 默认清晰度
        box.addView(section("默认清晰度 (解析后自动按此清晰度开始下载)"))
        val qualityGroup = RadioGroup(this)
        val qualityOptions = listOf(0, 1080, 720, 480, -1)
        qualityOptions.forEachIndexed { idx, q ->
            qualityGroup.addView(RadioButton(this).apply { text = AppSettings.qualityLabel(q); id = 100 + idx })
        }
        qualityGroup.check(100 + qualityOptions.indexOf(AppSettings.quality(this)).coerceAtLeast(1))
        qualityGroup.setOnCheckedChangeListener { _, checkedId ->
            AppSettings.setQuality(this, qualityOptions[checkedId - 100])
        }
        box.addView(qualityGroup)

        // 最大下载任务数
        box.addView(section("最大同时下载任务数"))
        val taskGroup = RadioGroup(this)
        listOf(1, 2, 3, 5).forEachIndexed { idx, n ->
            taskGroup.addView(RadioButton(this).apply { text = "$n 个"; id = 200 + idx })
        }
        taskGroup.check(200 + listOf(1, 2, 3, 5).indexOf(AppSettings.maxTasks(this)).coerceAtLeast(1))
        taskGroup.setOnCheckedChangeListener { _, checkedId ->
            AppSettings.setMaxTasks(this, listOf(1, 2, 3, 5)[checkedId - 200])
        }
        box.addView(taskGroup)
        box.addView(TextView(this).apply {
            text = "\n提示: 单个任务内部已经是 16 段并行, 任务数开太多反而互相抢带宽, 一般 2 个就够。"
            setTextColor(Color.GRAY); textSize = 13f
        })

        // 自建解析中转 (OpenWrt Docker 里的 yt-dlp): 配了就优先走中转解析, 下载仍在手机上
        box.addView(section("解析中转 (自家路由器上的 yt-dlp, 最稳)"))
        val relayUrlInput = EditText(this).apply {
            hint = "中转地址, 例: http://192.168.1.1:8765 (留空 = 不用中转)"
            setText(AppSettings.relayUrl(this@SettingsActivity)); textSize = 14f
            setSingleLine(true)
        }
        box.addView(relayUrlInput)
        val relayTokenInput = EditText(this).apply {
            hint = "中转口令 (和路由器上填的一致)"
            setText(AppSettings.relayToken(this@SettingsActivity)); textSize = 14f
            setSingleLine(true)
        }
        box.addView(relayTokenInput)
        val relayBtnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        relayBtnRow.addView(Button(this).apply {
            text = "保存中转设置"
            setOnClickListener {
                AppSettings.setRelayUrl(this@SettingsActivity, relayUrlInput.text.toString())
                AppSettings.setRelayToken(this@SettingsActivity, relayTokenInput.text.toString())
                Toast.makeText(this@SettingsActivity, "已保存, 回首页解析会先走中转", Toast.LENGTH_SHORT).show()
            }
        })
        relayBtnRow.addView(Button(this).apply {
            text = "测试连接"
            setOnClickListener {
                val base = relayUrlInput.text.toString().trim().trimEnd('/')
                if (base.isEmpty()) {
                    Toast.makeText(this@SettingsActivity, "先填中转地址", Toast.LENGTH_SHORT).show(); return@setOnClickListener
                }
                Toast.makeText(this@SettingsActivity, "正在测试…", Toast.LENGTH_SHORT).show()
                Thread {
                    val result = runCatching {
                        val conn = java.net.URL("$base/health").openConnection() as java.net.HttpURLConnection
                        conn.connectTimeout = 4000; conn.readTimeout = 4000
                        val txt = conn.inputStream.bufferedReader().readText()
                        if (txt.contains("\"ok\"")) "连通了, 中转正常" else "连上了但返回异常: ${txt.take(60)}"
                    }.getOrElse { "连不上: ${it.message?.take(60)} (检查地址/路由器上容器是否在跑)" }
                    runOnUiThread { Toast.makeText(this@SettingsActivity, result, Toast.LENGTH_LONG).show() }
                }.start()
            }
        })
        box.addView(relayBtnRow)
        box.addView(TextView(this).apply {
            text = "中转只负责解析出流地址, 视频还是手机自己下载。在家里 WiFi 下用最稳 (解析和下载走同一个出口)。"
            setTextColor(Color.GRAY); textSize = 12f
        })

        // 其他解析方法开关: 中转和本地 (NewPipe) 是主路线, 永远开; 下面三条是兜底路线, 由用户自己决定开不开
        box.addView(section("其他解析方法 (兜底路线, 自己决定开不开)"))
        box.addView(TextView(this).apply {
            text = "中转和本地解析永远开, 不受这里影响。下面三条只在主路线被拦时才上场: 关掉后, 主路线失败就直接报错, 不再慢慢磨兜底 (失败更快, 但少了翻盘机会)。默认全开。"
            setTextColor(Color.GRAY); textSize = 12f
        })
        fun fallbackSwitch(label: String, desc: String, initial: Boolean, onChange: (Boolean) -> Unit) {
            box.addView(Switch(this).apply {
                text = label; textSize = 15f; isChecked = initial
                setOnCheckedChangeListener { _, checked -> onChange(checked) }
            })
            box.addView(TextView(this).apply {
                text = desc; setTextColor(Color.GRAY); textSize = 12f; setPadding(8, 0, 0, 6)
            })
        }
        fallbackSwitch("多客户端接口", "轮换 VR / 电视 / iOS 等客户端身份请求接口, 速度较快, 是兜底里最常用的一条。",
            AppSettings.fallbackInnertube(this)) { AppSettings.setFallbackInnertube(this, it) }
        fallbackSwitch("网页数据解析", "直接抓 YouTube 网页里的播放数据, 速度中等。",
            AppSettings.fallbackHtml(this)) { AppSettings.setFallbackHtml(this, it) }
        fallbackSwitch("浏览器解析页", "打开一个可见的浏览器页面抓数据, 最慢, 还可能要你手动过验证; 只在赛跑之外的完整链里用。",
            AppSettings.fallbackWebView(this)) { AppSettings.setFallbackWebView(this, it) }

        // 微信兼容模式 (Qin 2026-12-06 晚上提的"微信问题"): 先在测试版 v0.5.3-beta 实验, 2026-12-07 Qin 拍板转正, 正式版同样显示生效
        box.addView(section("微信兼容"))
        fallbackSwitch("微信兼容模式", "只下载 H.264 视频 + AAC 音频 (最高 1080p), 微信转发兼容最好; 没有 H.264 时自动按原有方式选。",
            AppSettings.wechatCompat(this)) { AppSettings.setWechatCompat(this, it) }
    }

    private fun section(t: String) = TextView(this).apply {
        text = t; textSize = 17f; setTextColor(Color.BLACK); setPadding(0, 32, 0, 10)
    }
    override fun onResume() { super.onResume(); refreshLogin() } // 界面保活切换后 onCreate 不重跑, 登录状态必须在 onResume 刷新

    /** 粘贴 Cookie 登录: Google 禁止 App 内嵌网页登录时的备用路线 (yt-dlp 同款做法) */
    private fun showPasteCookieDialog() {
        val input = EditText(this).apply {
            hint = "把 Cookie 内容粘贴到这里"
            minLines = 5; gravity = Gravity.TOP or Gravity.START
            setTextIsSelectable(true)
        }
        val msg = TextView(this).apply {
            text = "Google 不让 App 内嵌网页登录, 改用这个办法:\n" +
                "1. 在电脑或手机的正规浏览器里打开 youtube.com 并登录 (小号)\n" +
                "2. 电脑 Chrome: 装扩展「Get cookies.txt LOCALLY」, 在 youtube.com 页面点它导出, 把文件内容全选复制\n" +
                "   手机: 用支持扩展的浏览器 (如 Firefox) 同样导出; 或在浏览器开发者工具的网络请求里复制 Cookie 请求头\n" +
                "3. 粘贴到下面, 点保存。Cookie 只加密存在本机, 不上传。"
            setPadding(48, 32, 48, 8); textSize = 13f
        }
        val container = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; addView(msg); addView(input) }
        android.app.AlertDialog.Builder(this)
            .setTitle("粘贴 Cookie 登录")
            .setView(container)
            .setPositiveButton("保存") { _, _ ->
                val ok = CookieStore.saveFromText(this, input.text.toString())
                Toast.makeText(this,
                    if (ok) "Cookie 已保存, 已是登录状态" else "没识别到登录 Cookie (需包含 SAPISID 或 SID), 检查一下粘贴内容",
                    Toast.LENGTH_LONG).show()
                refreshLogin()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun customLabelText(): String {
        val uri = AppSettings.customTreeUri(this)
        if (uri.isEmpty()) return "自定义文件夹: 未选择"
        val decoded = android.net.Uri.decode(uri)
        val tail = decoded.substringAfterLast("tree/", decoded).substringAfterLast(":", decoded)
        return "自定义文件夹: …/$tail"
    }

    @Deprecated("系统文件夹选择回调")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PICK_FOLDER && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            runCatching { contentResolver.takePersistableUriPermission(uri, flags) }
            AppSettings.setCustomTreeUri(this, uri.toString())
            AppSettings.setStorage(this, AppSettings.STORAGE_CUSTOM)
            Toast.makeText(this, "已设为自定义位置, 重新进入设置页可见", Toast.LENGTH_SHORT).show()
            recreate()
        }
    }

    companion object { private const val REQ_PICK_FOLDER = 42 }
}
