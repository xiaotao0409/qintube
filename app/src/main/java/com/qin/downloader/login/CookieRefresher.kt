package com.qin.downloader.login

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/**
 * 登录 Cookie 现刷: 后台打开一次 youtube.com, 让 Google 把轮换后的新 Cookie
 * 写进 WebView 的 CookieManager, 再抓取保存. 原理同 Snaptube 的活会话:
 * Google 的会话 Cookie 会轮换, 登录那一刻存下的静态快照重放几次就失效,
 * 解析撞墙时现刷一份新鲜的再重试.
 */
object CookieRefresher {
    /** ctx 需为 Activity (WebView 需要); 成功抓到并保存返回 true */
    suspend fun refresh(ctx: Context): Boolean = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { cont ->
            val web = WebView(ctx)
            web.settings.javaScriptEnabled = true
            web.settings.domStorageEnabled = true
            CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
            var done = false
            fun finish(ok: Boolean) {
                if (done) return; done = true
                runCatching { web.stopLoading(); web.destroy() }
                if (cont.isActive) cont.resume(ok)
            }
            web.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    if (url?.contains("youtube.com") == true) {
                        // 等页面 JS 跑完 Cookie 轮换再抓
                        Handler(Looper.getMainLooper()).postDelayed({
                            val h = CookieHarvest.harvest()
                            if (h != null) { CookieStore.save(ctx, h.first); finish(true) }
                            else finish(false)
                        }, 2500)
                    }
                }
                override fun onReceivedError(view: WebView?, req: WebResourceRequest?, err: WebResourceError?) {
                    if (req?.isForMainFrame == true) finish(false)
                }
            }
            cont.invokeOnCancellation { runCatching { web.stopLoading(); web.destroy() } }
            Handler(Looper.getMainLooper()).postDelayed({ finish(false) }, 20_000) // 超时兜底
            web.loadUrl("https://www.youtube.com/")
        }
    }
}
