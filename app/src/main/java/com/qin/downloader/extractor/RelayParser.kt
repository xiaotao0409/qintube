package com.qin.downloader.extractor

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * 自建解析中转 (跑在自家 OpenWrt Docker 里的 yt-dlp 服务):
 * 手机把链接发给路由器, 路由器解析后把流地址发回来, 手机照常分段下载。
 * 路由器出口 IP 干净 + yt-dlp 有社区维护, 是目前最稳的一条解析路线。
 */
object RelayParser {
    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS).readTimeout(90, TimeUnit.SECONDS)
        .build()

    suspend fun extract(url: String, base: String, token: String): ExtractorEngine.VideoInfo =
        withContext(Dispatchers.IO) {
            val body = JSONObject().apply {
                put("url", url)
                put("max_height", 4320) // 不让中转按高度过滤 (竖屏视频 height 是长边), App 自己按短边选
                // 登录 Cookie 转成 cookies.txt (Netscape) 格式带上, 登录才能看的视频也能解
                cookieNetscape()?.let { put("cookies", it) }
            }
            val builder = Request.Builder()
                .url(base.trimEnd('/') + "/resolve")
                .header("Content-Type", "application/json")
            if (token.isNotBlank()) builder.header("X-Relay-Token", token)
            val req = builder.post(body.toString().toRequestBody("application/json".toMediaType())).build()
            client.newCall(req).execute().use { resp ->
                val text = resp.body?.string() ?: throw Exception("中转空响应 (HTTP ${resp.code})")
                if (!resp.isSuccessful) {
                    val err = runCatching { JSONObject(text).optString("error") }.getOrNull()
                    throw Exception("中转返回 HTTP ${resp.code}${err?.let { ": ${it.take(80)}" } ?: ""}")
                }
                val root = JSONObject(text)
                fun mapFormats(arr: JSONArray?, video: Boolean): List<StreamOption> {
                    if (arr == null) return emptyList()
                    val out = mutableListOf<StreamOption>()
                    for (i in 0 until arr.length()) {
                        val f = arr.getJSONObject(i)
                        val u = f.optString("url"); if (u.isBlank()) continue
                        // 防御: 清单地址 (HLS/DASH) 下回来是文本不是视频, 跳过 (新版中转已在源头滤除)
                        val path = u.substringBefore("?")
                        if (path.endsWith(".m3u8") || path.endsWith(".mpd") ||
                            u.contains("hls_playlist") || u.contains("/manifest/")) continue
                        out += StreamOption(
                            url = u,
                            height = f.optInt("height"), width = f.optInt("width"),
                            fps = f.optInt("fps"), bitrate = f.optInt("bitrate"),
                            codec = f.optString("codec"),
                            isVideoOnly = if (video) f.optBoolean("video_only", true) else false,
                            approxSize = f.optLong("filesize")
                        )
                    }
                    return out
                }
                val videos = mapFormats(root.optJSONArray("formats"), true)
                    .distinctBy { "${it.quality}-${it.codec}-${it.bitrate}" }
                    .sortedByDescending { it.quality }
                val audios = mapFormats(root.optJSONArray("audio_formats"), false)
                    .sortedByDescending { it.bitrate }
                if (videos.isEmpty()) throw Exception("中转没解出视频流")
                ExtractorEngine.VideoInfo(
                    title = root.optString("title", "video"),
                    durationSec = root.optLong("duration"),
                    thumbnailUrl = root.optString("thumbnail"),
                    videos = videos, audios = audios
                )
            }
        }

    /**
     * 把保存的 Cookie 请求头转成 yt-dlp 认的 cookies.txt 文本.
     * 注意: 过期时间不能写 0 — Python 的 Cookie 加载默认会把过期时间为 0 的
     * Cookie 当已过期丢弃 (实测), 那样中转收到的等于没 Cookie.
     * 写未来时间戳, 且 youtube.com / google.com 两域各写一份.
     */
    private fun cookieNetscape(): String? {
        val header = ExtractorEngine.cookieHeader() ?: return null
        val expiry = System.currentTimeMillis() / 1000 + 365L * 24 * 3600
        val sb = StringBuilder("# Netscape HTTP Cookie File\n")
        var n = 0
        for (part in header.split(";")) {
            val kv = part.trim().split("=", limit = 2)
            if (kv.size == 2 && kv[0].isNotBlank()) {
                for (domain in listOf(".youtube.com", ".google.com")) {
                    sb.append("$domain\tTRUE\t/\tTRUE\t$expiry\t${kv[0].trim()}\t${kv[1].trim()}\n")
                }
                n++
            }
        }
        return if (n > 0) sb.toString() else null
    }
}
