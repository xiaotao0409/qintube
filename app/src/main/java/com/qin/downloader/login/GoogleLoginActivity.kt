package com.qin.downloader.login

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.ViewGroup.LayoutParams.*
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.*

/**
 * Google 登录: WebView 打开 Google 登录页 (桌面版 UA, 否则 Google 会以"浏览器不安全"拒绝内嵌登录),
 * 登录后跳到 youtube.com 触发其 Cookie 落盘, 抓到登录 Cookie 后加密保存.
 * 顶部有"完成登录, 保存并返回"按钮: 自动抓取没命中时可手动保存.
 *
 * 现实说明: Google 不开放 "用 OAuth 下载 YouTube 视频" 的接口,
 * 所有同类 App (含 yt-dlp --cookies) 都是 Cookie 路线.
 * 风控提醒: 频繁用登录态下载有触发账号验证/限制的可能, 建议小号.
 */
class GoogleLoginActivity : Activity() {
    private lateinit var web: WebView
    private var wentToYouTube = false
    private var saved = false

    private fun trySaveAndFinish(): Boolean {
        if (saved) return true
        val (cookies, count) = CookieHarvest.harvest() ?: return false
        saved = true
        CookieStore.save(this, cookies)
        Toast.makeText(this, "登录成功, 已保存 Cookie $count 条", Toast.LENGTH_SHORT).show()
        setResult(RESULT_OK); finish(); return true
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; setBackgroundColor(Color.rgb(15, 118, 110))
            setPadding(16, 10, 16, 10)
        }
        bar.addView(TextView(this).apply {
            text = "登录 Google (建议小号)"; setTextColor(Color.WHITE); textSize = 15f
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        bar.addView(Button(this).apply {
            text = "完成登录, 保存并返回"
            setOnClickListener {
                if (!trySaveAndFinish())
                    Toast.makeText(this@GoogleLoginActivity,
                        "还没检测到登录状态, 请先在页面里完成登录, 看到 YouTube 首页后再点这个按钮",
                        Toast.LENGTH_LONG).show()
            }
        })
        root.addView(bar)
        web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        // 用 WebView 默认 UA: 之前版本实测能正常登录 (桌面 UA 反而触发"浏览器不安全"拦截),
        // 之前的问题不在登录而在保存 — 保存逻辑已在 harvestCookies 里修复 (合并两域 Cookie + 多种关键字段 + 手动保存按钮)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                if (saved || url == null) return
                // 只在 youtube.com 页面加载完后才自动保存: 登录流程中途 google.com 的
                // Cookie 先出现, 那时就保存会漏掉 youtube 域的会话/轮换 Cookie (抓不全).
                // 页面加载完再等 2 秒, 让 Cookie 轮换的 JS 跑完再抓.
                if (url.contains("youtube.com")) {
                    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                        { trySaveAndFinish() }, 2000)
                    return
                }
                // 已登录 Google 但还没去过 youtube.com: 主动跳一次, 让 youtube 的 Cookie 落盘
                if (!wentToYouTube &&
                    (url.contains("myaccount.google.com") || url.contains("accounts.google.com/AccountChooser"))) {
                    wentToYouTube = true
                    view?.loadUrl("https://www.youtube.com/")
                }
            }
        }
        root.addView(web, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        setContentView(root)
        web.loadUrl("https://accounts.google.com/ServiceLogin?service=youtube&continue=https://www.youtube.com/")
    }
}
