package com.qin.downloader.extractor

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.schabi.newpipe.extractor.services.youtube.YoutubeJavaScriptPlayerManager
import java.util.concurrent.TimeUnit

/**
 * 多客户端接口解析 (借鉴 yt-dlp 的客户端轮换): 直接向 youtubei/v1/player
 * 轮流用不同客户端身份 (VR/电视嵌入/网页嵌入/iOS/安卓) 请求播放数据。
 * 不同客户端在 YouTube 那边的风控待遇不同, 某个被拦时换下一个;
 * 拿到带地址 (直链或签名) 的流列表就算成功。纯 HTTP, 速度快, 不用登录。
 */
object InnertubeParser {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true).build()

    private data class ClientProfile(
        val label: String, val clientName: String, val clientVersion: String,
        val apiKey: String, val userAgent: String, val clientIdHeader: String,
        val extra: Map<String, Any> = emptyMap(), val embedded: Boolean = false
    )

    private const val KEY_WEB = "AIzaSyAO_FJ2SlqU8Q4STEHLGCilw_Y9_11qcW8"
    private const val KEY_ANDROID = "AIzaSyA8eiZmM1FaDVjRy-df2KTyQ_vz_yYM39w"
    private const val KEY_IOS = "AIzaSyB-63vPrdThhKuerbB2N_l7Kwwcxj6yUAc"

    private val profiles = listOf(
        ClientProfile("VR客户端", "ANDROID_VR", "1.65.10", KEY_WEB,
            "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip", "28",
            mapOf("deviceMake" to "Oculus", "deviceModel" to "Quest 3", "androidSdkVersion" to 32,
                "osName" to "Android", "osVersion" to "12L", "hl" to "en", "gl" to "US")),
        ClientProfile("电视客户端", "TVHTML5", "7.20250205.16.00", KEY_WEB,
            "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/25.lts.30.1034943-gold (Sony, BRAVIA 4K GB ATV3, Wired) Cobalt/25.lts.30.1034943-gold", "7",
            mapOf("hl" to "en", "gl" to "US")),
        ClientProfile("电视嵌入", "TVHTML5_SIMPLY_EMBEDDED_PLAYER", "2.0", KEY_WEB,
            "Mozilla/5.0 (PlayStation; PlayStation 4/12.02) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/13.0 Safari/605.1.15", "85",
            mapOf("hl" to "en", "gl" to "US"), embedded = true),
        ClientProfile("网页嵌入", "WEB_EMBEDDED_PLAYER", "1.20241009.01.00", KEY_WEB,
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36", "56",
            mapOf("hl" to "en", "gl" to "US"), embedded = true),
        ClientProfile("iOS客户端", "IOS", "19.45.4", KEY_IOS,
            "com.google.ios.youtube/19.45.4 (iPhone16,2; U; CPU iOS 18_1_0 like Mac OS X;)", "5",
            mapOf("deviceMake" to "Apple", "deviceModel" to "iPhone16,2",
                "osName" to "iPhone", "osVersion" to "18.1.0.22B83", "hl" to "en", "gl" to "US")),
        ClientProfile("安卓客户端", "ANDROID", "19.44.38", KEY_ANDROID,
            "com.google.android.youtube/19.44.38 (Linux; U; Android 14; US) gzip", "3",
            mapOf("androidSdkVersion" to 34, "osName" to "Android", "osVersion" to "14", "hl" to "en", "gl" to "US")),
        ClientProfile("移动网页", "MWEB", "2.20241202.07.00", KEY_WEB,
            "Mozilla/5.0 (iPhone; CPU iPhone OS 17_7 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.4 Mobile/15E148 Safari/604.1", "2",
            mapOf("hl" to "en", "gl" to "US"))
    )

    suspend fun extract(videoId: String): ExtractorEngine.VideoInfo = withContext(Dispatchers.IO) {
        val sts = runCatching { YoutubeJavaScriptPlayerManager.getSignatureTimestamp(videoId) }.getOrNull()
        val failures = mutableListOf<String>()
        // 不同客户端给的清晰度不一样 (有的只给 360p 保底): 7 个请求同时发出 (网络等待重叠),
        // 结果按优先级逐个合并; 凑齐高清分离流 + 音频就提前收工, 不等剩下的
        var title = ""; var duration = 0L; var thumb = ""
        val allVideos = mutableListOf<StreamOption>()
        val allAudios = mutableListOf<StreamOption>()
        coroutineScope {
            val deferreds = profiles.map { p -> async { runCatching { fetchPlayer(p, videoId, sts) } } }
            for ((i, p) in profiles.withIndex()) {
                val result = deferreds[i].await()
                val json = result.getOrNull()
                if (json == null) {
                    failures += "${p.label}: ${(result.exceptionOrNull()?.message ?: "异常").take(40)}"
                    continue
                }
                try {
                    val status = json.optJSONObject("playabilityStatus")?.optString("status")
                    if (status != "OK") { failures += "${p.label}: ${status ?: "无状态"}"; continue }
                    val parts = PlayerResponseMapper.collect(json.toString(), videoId)
                    if (parts.videos.isEmpty() && parts.audios.isEmpty()) { failures += "${p.label}: 无流地址"; continue }
                    if (title.isBlank() && parts.title.isNotBlank()) { title = parts.title; duration = parts.durationSec; thumb = parts.thumb }
                    allVideos += parts.videos; allAudios += parts.audios
                    val merged = allVideos.distinctBy { "${it.quality}-${it.codec}-${it.bitrate}-${it.isVideoOnly}" }
                    if (merged.any { it.isVideoOnly && it.quality >= 1080 } && allAudios.isNotEmpty()) {
                        deferreds.forEach { it.cancel() }; break
                    }
                } catch (e: Exception) {
                    failures += "${p.label}: ${(e.message ?: "异常").take(40)}"
                }
            }
        }
        val videos = allVideos.distinctBy { "${it.quality}-${it.codec}-${it.bitrate}-${it.isVideoOnly}" }.sortedByDescending { it.quality }
        val audios = allAudios.distinctBy { "${it.codec}-${it.bitrate}" }.sortedByDescending { it.bitrate }
        if (videos.isEmpty()) throw Exception("多客户端都没过 — ${failures.joinToString(" / ")}")
        ExtractorEngine.VideoInfo(title.ifBlank { "video" }, duration, thumb, videos, audios)
    }

    private fun fetchPlayer(p: ClientProfile, videoId: String, sts: Int?): JSONObject {
        val clientJson = JSONObject().apply {
            put("clientName", p.clientName); put("clientVersion", p.clientVersion)
            // 指纹一致性: 请求体里的 userAgent 必须和 HTTP 头的一字不差, 对不上是最明显的破绽
            put("userAgent", p.userAgent)
            p.extra.forEach { (k, v) -> put(k, v) }
            if (!has("hl")) put("hl", "en")
            if (!has("gl")) put("gl", "US")
        }
        val context = JSONObject().put("client", clientJson)
        if (p.embedded) context.put("thirdParty", JSONObject().put("embedUrl", "https://www.youtube.com/watch?v=$videoId"))
        val playback = JSONObject().put("contentPlaybackContext", JSONObject().apply {
            put("vis", 0); put("splay", false); put("lactMilliseconds", "-1")
            sts?.let { put("signatureTimestamp", it) }
        })
        val body = JSONObject().apply {
            put("context", context); put("videoId", videoId)
            put("playbackContext", playback)
            put("racyCheckOk", true); put("contentCheckOk", true)
        }
        val builder = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/player?key=${p.apiKey}&prettyPrint=false")
            .header("User-Agent", p.userAgent)
            .header("X-YouTube-Client-Name", p.clientIdHeader)
            .header("X-YouTube-Client-Version", p.clientVersion)
            .header("Content-Type", "application/json")
            .header("Accept-Language", "en-US,en;q=0.9")
            .header("Accept", "*/*")
        // 网页类身份补齐浏览器该有的来源头和客户端提示头, 与 UA 互相印证
        if (p.embedded || p.clientName == "MWEB") {
            builder.header("Origin", "https://www.youtube.com")
            builder.header("Referer", "https://www.youtube.com/watch?v=$videoId")
        }
        if (p.clientName == "WEB_EMBEDDED_PLAYER") {
            builder.header("Sec-CH-UA", "\"Chromium\";v=\"126\", \"Google Chrome\";v=\"126\", \"Not-A.Brand\";v=\"99\"")
            builder.header("Sec-CH-UA-Mobile", "?0")
            builder.header("Sec-CH-UA-Platform", "\"Windows\"")
        }
        val cookie = ExtractorEngine.cookieHeader()
        cookie?.let { builder.header("Cookie", it) }
        // 网页系客户端光带 Cookie 几乎没用, YouTube 认的是 SAPISID 签名头 (真实网页请求必带):
        // Authorization: SAPISIDHASH <时间戳>_<SHA1(时间戳 SAPISID 来源)>
        if (cookie != null && (p.clientName == "WEB_EMBEDDED_PLAYER" || p.clientName == "MWEB")) {
            val sapisid = Regex("(?:^|;\\s*)(?:SAPISID|__Secure-3PAPISID)=([^;]+)").find(cookie)?.groupValues?.get(1)
            if (sapisid != null) {
                val ts = System.currentTimeMillis() / 1000
                val origin = "https://www.youtube.com"
                val hex = java.security.MessageDigest.getInstance("SHA-1")
                    .digest("$ts $sapisid $origin".toByteArray(Charsets.UTF_8))
                    .joinToString("") { "%02x".format(it) }
                builder.header("Authorization", "SAPISIDHASH ${ts}_$hex")
                builder.header("X-Origin", origin)
            }
        }
        val req = builder.post(body.toString().toRequestBody("application/json".toMediaType())).build()
        client.newCall(req).execute().use { resp ->
            val text = resp.body?.string() ?: throw Exception("HTTP ${resp.code} 空响应")
            if (!resp.isSuccessful) throw Exception("HTTP ${resp.code}")
            return JSONObject(text)
        }
    }
}
