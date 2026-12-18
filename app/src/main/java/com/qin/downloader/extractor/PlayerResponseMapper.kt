package com.qin.downloader.extractor

import org.json.JSONObject
import org.schabi.newpipe.extractor.services.youtube.YoutubeJavaScriptPlayerManager
import java.net.URLDecoder
import java.net.URLEncoder

/** 把 ytInitialPlayerResponse 的 JSON 映射成统一的 VideoInfo (网页解析与浏览器会话解析共用), 顺带解签 + 解 n 参数 */
object PlayerResponseMapper {
    data class Parts(
        val title: String, val durationSec: Long, val thumb: String,
        val videos: List<StreamOption>, val audios: List<StreamOption>, val hasStreaming: Boolean
    )

    fun map(jsonText: String, videoId: String): ExtractorEngine.VideoInfo {
        val p = collect(jsonText, videoId)
        if (p.videos.isEmpty()) throw Exception("解析到了页面, 但没有可下载的视频流")
        return ExtractorEngine.VideoInfo(p.title, p.durationSec, p.thumb, p.videos, p.audios)
    }

    /** 只收集不抛错 (多客户端合并用): 有多少流收多少 */
    fun collect(jsonText: String, videoId: String): Parts {
        val root = JSONObject(jsonText)
        // 有些页面形态 (Shorts/移动页) 的播放数据里没有 videoDetails, 标题/时长改从 microformat 兜底
        val details = root.optJSONObject("videoDetails")
        val micro = root.optJSONObject("microformat")?.optJSONObject("playerMicroformatRenderer")
        val title = details?.optString("title")?.takeIf { it.isNotBlank() }
            ?: micro?.optJSONObject("title")?.optString("simpleText")?.takeIf { it.isNotBlank() }
            ?: micro?.optString("title")?.takeIf { it.isNotBlank() }
            ?: "video"
        val duration = (details?.optString("lengthSeconds") ?: micro?.optString("lengthSeconds") ?: "0").toLongOrNull() ?: 0L
        var thumb = ""
        val thumbArr = details?.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
            ?: micro?.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
        thumbArr?.let { arr ->
            var best = -1
            for (i in 0 until arr.length()) {
                val t = arr.getJSONObject(i); val w = t.optInt("width")
                if (w >= best) { best = w; thumb = t.optString("url") }
            }
        }
        val streaming = root.optJSONObject("streamingData")
            ?: return Parts(title, duration, thumb, emptyList(), emptyList(), hasStreaming = false)
        val videos = mutableListOf<StreamOption>()
        val audios = mutableListOf<StreamOption>()
        fun addFormats(arrName: String, muxed: Boolean) {
            val arr = streaming.optJSONArray(arrName) ?: return
            for (i in 0 until arr.length()) {
                val f = arr.getJSONObject(i)
                val mime = f.optString("mimeType")
                val url = resolveUrl(f, videoId) ?: continue
                val size = f.optString("contentLength", "0").toLongOrNull() ?: 0L
                val codecFull = Regex("codecs=\"([^\"]+)\"").find(mime)?.groupValues?.get(1) ?: ""
                val codec = codecFull.split(",").first().trim()
                when {
                    mime.startsWith("video/") -> videos += StreamOption(
                        url = url, height = f.optInt("height"), fps = f.optInt("fps"),
                        bitrate = f.optInt("bitrate"), codec = codec,
                        isVideoOnly = !muxed, approxSize = size, width = f.optInt("width")
                    )
                    mime.startsWith("audio/") -> audios += StreamOption(
                        url = url, height = 0, fps = 0, bitrate = f.optInt("bitrate"),
                        codec = codec, isVideoOnly = false, approxSize = size
                    )
                }
            }
        }
        addFormats("adaptiveFormats", muxed = false)
        addFormats("formats", muxed = true)
        return Parts(
            title = title, durationSec = duration, thumb = thumb,
            videos = videos.distinctBy { "${it.quality}-${it.codec}-${it.bitrate}" }.sortedByDescending { it.quality },
            audios = audios.sortedByDescending { it.bitrate }, hasStreaming = true
        )
    }

    /** 直链直接用; 带签名参数的先解签, 再解 n 参数防限速 (复用解析库的 JS 引擎)。解不开的那条流跳过 */
    private fun resolveUrl(f: JSONObject, videoId: String): String? {
        var url = f.optString("url", "")
        if (url.isBlank()) {
            val cipher = f.optString("signatureCipher", f.optString("cipher", ""))
            if (cipher.isBlank()) return null
            val params = cipher.split("&").mapNotNull {
                val kv = it.split("=", limit = 2); if (kv.size == 2) kv[0] to URLDecoder.decode(kv[1], "UTF-8") else null
            }.toMap()
            val base = params["url"] ?: return null
            val s = params["s"] ?: return null
            val sp = params["sp"] ?: "signature"
            val sig = runCatching { YoutubeJavaScriptPlayerManager.deobfuscateSignature(videoId, s) }.getOrNull() ?: return null
            url = base + "&" + sp + "=" + URLEncoder.encode(sig, "UTF-8")
        }
        return runCatching { YoutubeJavaScriptPlayerManager.getUrlWithThrottlingParameterDeobfuscated(videoId, url) }
            .getOrDefault(url)
    }
}
