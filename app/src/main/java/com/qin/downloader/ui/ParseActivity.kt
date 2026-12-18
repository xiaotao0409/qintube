package com.qin.downloader.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.*
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.*
import com.qin.downloader.extractor.ParseBus
import com.qin.downloader.extractor.PlayerResponseMapper
import kotlinx.coroutines.*
import org.json.JSONObject

/**
 * 浏览器解析页 (最后兜底路线): 全屏真实浏览器打开视频页, 指纹/渲染都和真浏览器一致。
 * 每 0.8 秒检查页面里的 ytInitialPlayerResponse, 抓到流数据就自动返回;
 * 页面若出现同意/验证, 用户可以直接在页面上点掉。60 秒超时或用户返回 = 失败。
 */
class ParseActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var web: WebView
    private var done = false

    private fun finishWith(result: Result<com.qin.downloader.extractor.ExtractorEngine.VideoInfo>) {
        if (done) return
        done = true
        ParseBus.deferred?.complete(result)
        ParseBus.deferred = null
        finish()
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val watchUrl = intent.getStringExtra("url") ?: ""
        val videoId = intent.getStringExtra("videoId") ?: ""
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; setBackgroundColor(Color.rgb(15, 118, 110))
            gravity = Gravity.CENTER_VERTICAL; setPadding(24, 18, 24, 18)
        }
        bar.addView(TextView(this).apply {
            text = "浏览器解析中: 抓到播放数据会自动返回; 页面有验证请手动点一下"
            setTextColor(Color.WHITE); textSize = 13f
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        bar.addView(Button(this).apply {
            text = "取消"
            setOnClickListener { finishWith(Result.failure(Exception("用户取消了浏览器解析"))) }
        })
        root.addView(bar)
        web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        // 桌面 UA + 桌面版页面: 播放数据是服务端直出在 HTML 里的, 结构最标准
        web.settings.userAgentString = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
        web.settings.loadWithOverviewMode = true
        web.settings.useWideViewPort = true
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.webViewClient = WebViewClient()
        root.addView(web, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        setContentView(root)
        web.loadUrl(watchUrl)

        scope.launch {
            val deadline = System.currentTimeMillis() + 60_000
            while (System.currentTimeMillis() < deadline && !done) {
                delay(800)
                val probe = eval("(function(){try{var pr=window.ytInitialPlayerResponse;if(!pr)return 'NO';var st=(pr.playabilityStatus&&pr.playabilityStatus.status)||'?';return (pr.streamingData?'READY:':'WAIT:')+st;}catch(e){return 'ERR'}})()")
                val p = decode(probe) ?: "NO"
                when {
                    p.startsWith("READY:") -> {
                        val full = eval("(function(){var pr=window.ytInitialPlayerResponse;return JSON.stringify({videoDetails:pr.videoDetails,streamingData:pr.streamingData,playabilityStatus:pr.playabilityStatus,microformat:pr.microformat});})()")
                        val text = decode(full)
                        if (!text.isNullOrBlank()) {
                            val r = withContext(Dispatchers.IO) { runCatching { PlayerResponseMapper.map(text, videoId) } }
                            finishWith(r)
                            return@launch
                        }
                    }
                    p.startsWith("WAIT:") && p.removePrefix("WAIT:") != "OK" -> {
                        val reason = decode(eval("(window.ytInitialPlayerResponse.playabilityStatus&&window.ytInitialPlayerResponse.playabilityStatus.reason)||''"))
                        finishWith(Result.failure(Exception("浏览器页面里视频也放不了 (状态 ${p.removePrefix("WAIT:")}${if (!reason.isNullOrBlank()) ": $reason" else ""})")))
                        return@launch
                    }
                }
            }
            if (!done) finishWith(Result.failure(Exception("浏览器解析超时 (60 秒没等到播放数据, 可能页面被卡在验证上)")))
        }
    }

    private fun decode(raw: String?): String? {
        if (raw == null || raw == "null") return null
        return runCatching { JSONObject("{\"v\":$raw}").getString("v") }.getOrNull()
    }

    private suspend fun eval(js: String): String? = suspendCancellableCoroutine { cont ->
        web.evaluateJavascript(js) { result -> if (cont.isActive) cont.resume(result, null) }
    }

    override fun onDestroy() {
        if (!done) {
            ParseBus.deferred?.complete(Result.failure(Exception("浏览器解析被中断")))
            ParseBus.deferred = null
        }
        scope.cancel()
        runCatching { web.destroy() }
        super.onDestroy()
    }
}
