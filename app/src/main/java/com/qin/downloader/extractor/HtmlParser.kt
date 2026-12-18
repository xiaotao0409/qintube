package com.qin.downloader.extractor

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * 网页数据解析 (借鉴 Snaptube 包里的做法): 不调接口、也不开浏览器,
 * 直接用 HTTP 抓视频页 HTML, 把里面的 ytInitialPlayerResponse 抠出来解签。
 * 带登录 Cookie + 桌面 UA 请求时, 网页本身通常比接口宽松, 速度只要一两秒。
 */
object HtmlParser {
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true).build()

    suspend fun extract(watchUrl: String, videoId: String): ExtractorEngine.VideoInfo = withContext(Dispatchers.IO) {
        val builder = Request.Builder().url(watchUrl)
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36")
            .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.5")
            // 按真实 Chrome 导航请求的完整头来: Accept/客户端提示/Fetch 元数据都对齐同一个 UA
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8")
            .header("Sec-CH-UA", "\"Chromium\";v=\"126\", \"Google Chrome\";v=\"126\", \"Not-A.Brand\";v=\"99\"")
            .header("Sec-CH-UA-Mobile", "?0")
            .header("Sec-CH-UA-Platform", "\"Windows\"")
            .header("Sec-Fetch-Dest", "document")
            .header("Sec-Fetch-Mode", "navigate")
            .header("Sec-Fetch-Site", "none")
            .header("Sec-Fetch-User", "?1")
            .header("Upgrade-Insecure-Requests", "1")
        ExtractorEngine.cookieHeader()?.let { builder.header("Cookie", it) }
        val html = client.newCall(builder.build()).execute().use { resp ->
            if (!resp.isSuccessful) throw Exception("网页解析: 视频页请求失败 HTTP ${resp.code}")
            resp.body?.string() ?: throw Exception("网页解析: 视频页是空的")
        }
        // 页面里可能出现多处 ytInitialPlayerResponse, 挨个试, 优先用带流数据的那份
        var blockedInfo: String? = null
        var idx = 0
        while (true) {
            val json = extractJsonObject(html, "ytInitialPlayerResponse", idx) ?: break
            idx = html.indexOf("ytInitialPlayerResponse", idx) + 1
            if (idx <= 0) break
            val obj = runCatching { JSONObject(json) }.getOrNull() ?: continue
            if (obj.has("streamingData")) {
                return@withContext PlayerResponseMapper.map(json, videoId)
            }
            val st = obj.optJSONObject("playabilityStatus")
            if (st != null) blockedInfo = "状态 ${st.optString("status")}${st.optString("reason").takeIf { it.isNotBlank() }?.let { ": $it" } ?: ""}"
        }
        throw Exception("网页解析没拿到流数据${blockedInfo?.let { " ($it)" } ?: " (页面里没找到播放数据, 可能被卡在同意页/验证页)"}")
    }

    /** 从 fromIndex 之后 marker 处找到第一个 { 并做括号配平扫描 (跳过字符串内容), 截出完整 JSON 对象 */
    internal fun extractJsonObject(text: String, marker: String, fromIndex: Int = 0): String? {
        val idx = text.indexOf(marker, fromIndex); if (idx < 0) return null
        val start = text.indexOf('{', idx); if (start < 0) return null
        var depth = 0; var inStr = false; var esc = false
        for (i in start until text.length) {
            val c = text[i]
            if (inStr) {
                if (esc) esc = false else if (c == '\\') esc = true else if (c == '"') inStr = false
            } else when (c) {
                '"' -> inStr = true
                '{' -> depth++
                '}' -> { depth--; if (depth == 0) return text.substring(start, i + 1) }
            }
        }
        return null
    }
}
