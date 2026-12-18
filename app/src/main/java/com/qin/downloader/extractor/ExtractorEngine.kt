package com.qin.downloader.extractor

import com.qin.downloader.potoken.PoTokenProviderImpl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.VideoStream
import java.util.Locale

/** 解析层: 只做 YouTube (v1). 输入链接 -> 标题/时长 + 视频流/音频流列表 */
object ExtractorEngine {
    data class VideoInfo(
        val title: String, val durationSec: Long, val thumbnailUrl: String,
        val videos: List<StreamOption>, val audios: List<StreamOption>,
        val sourceNote: String = "" // 赛跑模式标注谁赢了 (正式版永远为空, 显示不变)
    )

    /** 其他解析方法开关: 多客户端 / 网页数据 / 浏览器解析页, 由设置页控制 (默认全开) */
    data class FallbackToggles(val innertube: Boolean = true, val html: Boolean = true, val webView: Boolean = true) {
        fun anyOn() = innertube || html || webView
    }

    @Volatile private var inited = false
    @Volatile private var cookieProviderRef: (() -> String?)? = null
    @Volatile private var relayProviderRef: (() -> Pair<String, String>)? = null
    @Volatile private var fallbackProviderRef: (() -> FallbackToggles)? = null
    @Volatile private var cookieRefresherRef: (suspend () -> Boolean)? = null
    fun init(cookieProvider: () -> String?, relayProvider: (() -> Pair<String, String>)? = null,
             fallbackProvider: (() -> FallbackToggles)? = null,
             cookieRefresher: (suspend () -> Boolean)? = null,
             context: android.content.Context? = null) {
        if (context != null) com.qin.downloader.potoken.PoTokenProviderImpl.init(context)
        cookieProviderRef = cookieProvider
        relayProviderRef = relayProvider
        if (fallbackProvider != null) fallbackProviderRef = fallbackProvider
        if (cookieRefresher != null) cookieRefresherRef = cookieRefresher
        if (inited) return
        NewPipe.init(OkHttpDownloader(cookieProvider), Localization(Locale.CHINA.language, Locale.CHINA.country))
        // WEB 客户端 PO token (NewPipe 同款 WebView BotGuard 生成):
        // 没它时被标记出口只给故事板/360p 半残清单
        org.schabi.newpipe.extractor.services.youtube.extractors.YoutubeStreamExtractor
            .setPoTokenProvider(com.qin.downloader.potoken.PoTokenProviderImpl)
        inited = true
    }

    /** 自建中转配置 (地址 to 口令), 没配置返回 null */
    fun relayConfig(): Pair<String, String>? =
        runCatching { relayProviderRef?.invoke() }.getOrNull()?.takeIf { it.first.isNotBlank() }

    /** 当前保存的登录 Cookie (给网页解析等备用路线用) */
    fun cookieHeader(): String? = runCatching { cookieProviderRef?.invoke() }.getOrNull()?.takeIf { it.isNotBlank() }

    /** 设置页里其他解析方法的开关状态 (没注入时默认全开) */
    fun fallbackToggles(): FallbackToggles =
        runCatching { fallbackProviderRef?.invoke() }.getOrNull() ?: FallbackToggles()

    /** Shorts/直播/短链统一换成普通 watch 链接再解析 (Shorts 直解在旧版容易触发 reload 错误) */
    fun normalizeUrl(raw: String): String {
        val u = raw.trim()
        val id = Regex("(?:v=|/shorts/|/live/|/embed/|youtu\\.be/)([A-Za-z0-9_-]{11})").find(u)?.groupValues?.get(1)
            ?: Regex("^([A-Za-z0-9_-]{11})$").find(u)?.groupValues?.get(1)
        return if (id != null) "https://www.youtube.com/watch?v=$id" else u
    }

    // 解析结果缓存 5 分钟: 同一链接重复解析/失败重试时直接命中, 不再重新请求 YouTube
    private val cache = java.util.concurrent.ConcurrentHashMap<String, Pair<VideoInfo, Long>>()
    private const val CACHE_TTL = 5 * 60 * 1000L

    // 普通接口一旦被机器人拦, 10 分钟内不再碰它 (重试只会白等 + 把 IP 标得更深), 直接走备用链
    @Volatile private var newPipeCooldownUntil = 0L

    private fun isBotBlock(e: Throwable): Boolean {
        val m = e.message ?: return false
        return m.contains("LOGIN_REQUIRED") || m.contains("not a bot") || m.contains("Got HTML document")
    }

    suspend fun extract(rawUrl: String, onPhase: (String) -> Unit = {}): VideoInfo {
        val key = normalizeUrl(rawUrl)
        cache[key]?.let { (info, at) -> if (System.currentTimeMillis() - at < CACHE_TTL) return info }
        // onPhase 会在赛跑的后台线程里被调用, 而它改的是界面文字:
        // 统一切回主线程再回调 (之前本地选手因此被系统判负, 备用路线根本没跑成)
        val uiPhase: (String) -> Unit = { phase ->
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) onPhase(phase)
            else android.os.Handler(android.os.Looper.getMainLooper()).post { onPhase(phase) }
        }
        // v0.5.1 起全版本默认赛跑 (先在测试版验证通过, Qin 确认后转正):
        // 中转和本地同时开跑谁先成功用谁, 取代旧的"先探中转、不通再串行回落"
        return extractRace(key, uiPhase)
    }

    /**
     * 赛跑解析 (v0.5.0-beta 首发, v0.5.1 转正): 中转和本地同时开跑, 谁先成功用谁, 输的那份丢弃。
     * 选手跑在独立作用域里: 本函数一拿到赢家立刻返回, 不等输家 (它的阻塞网络调用
     * 在后台自己超时结束, 结果没人收)。本地选手禁用浏览器路线 (会弹孤儿页);
     * 两边都失败时再走一遍完整串行链 (含浏览器), 兜底能力不减。
     */
    private suspend fun extractRace(key: String, onPhase: (String) -> Unit,
                                    allowRefreshRetry: Boolean = true): VideoInfo {
        val t0 = System.currentTimeMillis()
        val relayCfg = relayConfig()
        onPhase(if (relayCfg != null) "赛跑解析中: 中转和本地同时开跑, 谁先出来用谁…" else "解析中: 正在本地解析…")
        val results = kotlinx.coroutines.channels.Channel<Pair<String, Result<VideoInfo>>>(kotlinx.coroutines.channels.Channel.UNLIMITED)
        val raceScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO + kotlinx.coroutines.SupervisorJob())
        val jobs = mutableListOf<kotlinx.coroutines.Job>()
        var racers = 0
        if (relayCfg != null) {
            racers++
            jobs += raceScope.launch { results.trySend("中转" to runCatching { RelayParser.extract(key, relayCfg.first, relayCfg.second) }) }
        }
        racers++
        jobs += raceScope.launch { results.trySend("本地" to runCatching { extractLocal(key, onPhase, allowWebView = false) }) }
        val errs = mutableListOf<String>()
        var winner: VideoInfo? = null
        var winnerName = ""
        var received = 0
        // 质量感知赛跑: 弱客户端常 3 秒就回 360p, 先到先得会把中转的高清结果取消掉。
        // 先到的若最高只有 360p 且另一边还没回, 先存着等另一边 (总时长上限 20 秒),
        // 另一边拿到更高清晰度就用它, 失败/超时再用存着的低清结果。
        var stash: VideoInfo? = null
        var stashName = ""
        var stashQ = 0
        var waitTimedOut = false
        fun maxQ(info: VideoInfo) = info.videos.maxOfOrNull { it.quality } ?: 0
        while (received < racers) {
            val got = if (stash != null) {
                val remain = t0 + 20_000L - System.currentTimeMillis()
                if (remain <= 0) null
                else kotlinx.coroutines.withTimeoutOrNull(remain) { results.receive() }
            } else results.receive()
            if (got == null) { waitTimedOut = true; break }
            val (who, res) = got
            received++
            val info = res.getOrNull()
            if (info == null) {
                errs += "$who: ${(res.exceptionOrNull()?.message ?: "失败").take(140)}"
                continue
            }
            val q = maxQ(info)
            if (stash == null && (q > 360 || received >= racers)) {
                winner = info; winnerName = who; break
            }
            if (stash == null) {
                stash = info; stashName = who; stashQ = q
                onPhase("$who 先到但最高只有 ${q}p, 等待另一边的高清结果…")
            } else if (q > stashQ) {
                winner = info; winnerName = who; break
            }
            // 两边都回了且都不高: 用清晰度较高的那份
            if (received >= racers && winner == null) {
                winner = stash; winnerName = stashName
            }
        }
        if (winner == null && stash != null) { winner = stash; winnerName = stashName }
        jobs.forEach { it.cancel() }
        val secsStr = "%.1f".format((System.currentTimeMillis() - t0) / 1000.0)
        if (winner != null) {
            val wq = maxQ(winner)
            val note = when {
                stash != null && winnerName != stashName ->
                    "🏁 赛跑: $stashName 先到 ${stashQ}p, 等 $winnerName 拿到 ${wq}p · 用时 ${secsStr}s"
                waitTimedOut ->
                    "🐢 赛跑: $winnerName 先到 ${wq}p, 另一边超时未回 · 用时 ${secsStr}s"
                errs.isNotEmpty() ->
                    "🐢 赛跑: $winnerName 胜出 ${wq}p (${errs.joinToString("; ")}) · 用时 ${secsStr}s"
                winnerName == "中转" -> "🚀 赛跑: 中转先到 · 用时 ${secsStr}s"
                else -> "🐢 赛跑: 本地先到 · 用时 ${secsStr}s (中转这次没赶上)"
            }
            val info = winner.copy(sourceNote = note + " · POT:${PoTokenProviderImpl.lastStatus}" + if (winner.sourceNote.isNotBlank()) " · ${winner.sourceNote}" else "")
            cache[key] = info to System.currentTimeMillis()
            return info
        }
        if (!fallbackToggles().anyOn()) {
            throw Exception("中转和本地都没过 (${errs.joinToString("; ")}); 其他解析方法已在设置里全部关闭, 未走兜底链")
        }
        onPhase("赛跑两边都没过, 再走完整解析链 (含浏览器)…")
        try {
            return extractLocal(key, onPhase).copy(sourceNote = "赛跑未分胜负, 完整链兜底成功")
        } catch (e: Exception) {
            // 全线撞机器人墙时现刷一次登录 Cookie 再重试一轮:
            // Google 会轮换会话 Cookie, 登录那一刻存下的快照重放几次就失效;
            // 现刷一份新鲜的往往就能过 (顺利时不刷, 零额外耗时)
            val allErr = errs.joinToString("; ") + " " + (e.message ?: "")
            val botWall = allErr.contains("LOGIN_REQUIRED") || allErr.contains("not a bot") ||
                allErr.contains("Sign in to conf")
            val refresher = cookieRefresherRef
            if (allowRefreshRetry && botWall && refresher != null && cookieHeader() != null) {
                onPhase("撞上机器人验证, 正在刷新登录 Cookie 后重试…")
                val refreshed = runCatching { refresher() }.getOrDefault(false)
                if (refreshed) {
                    newPipeCooldownUntil = 0L // 新 Cookie 下普通接口也值得再试
                    cache.remove(key)
                    val info = extractRace(key, onPhase, allowRefreshRetry = false)
                    return info.copy(sourceNote = info.sourceNote + " (刷新 Cookie 后重试成功)")
                }
            }
            throw Exception("赛跑失败 (${errs.joinToString("; ")}); 完整链: ${e.message}")
        }
    }

    private suspend fun extractLocal(key: String, onPhase: (String) -> Unit = {}, allowWebView: Boolean = true): VideoInfo {
        var lastError: Exception? = null
        var tryFallback = false // 诊断版: 不再冷却跳过 NewPipe, 每回都先试带 POT 的路线
        if (!tryFallback) {
            // 普通错误 (reloaded 等偶发) 重试 3 次; 一眼是机器人拦截就立刻降级, 不白耗重试
            repeat(3) { attempt ->
                if (tryFallback) return@repeat
                try { return extractOnce(key).copy(sourceNote = "本地路线:NewPipe").also { cache[key] = it to System.currentTimeMillis() } }
                catch (e: Exception) {
                    lastError = e
                    when {
                        isBotBlock(e) -> {
                            tryFallback = true
                            newPipeCooldownUntil = System.currentTimeMillis() + 10 * 60 * 1000L
                        }
                        (e.message ?: "").contains("reloaded") -> tryFallback = true
                        attempt == 1 -> kotlinx.coroutines.delay(800)
                    }
                }
            }
        }
        // 备用链: 多客户端接口 -> 网页数据 -> 浏览器解析页, 每条都受设置页开关控制 (关了就跳过)
        if (tryFallback) {
            val videoId = Regex("[?&]v=([A-Za-z0-9_-]{11})").find(key)?.groupValues?.get(1)
            if (videoId != null) {
                val tg = fallbackToggles()
                val errs = mutableListOf("接口: ${friendlyMessage(lastError ?: Exception("失败")).take(50)}")
                if (tg.innertube) {
                    onPhase("普通解析被拦, 正在用多客户端接口解析 (轮换 VR/电视/iOS 等身份, 很快)…")
                    try {
                        return InnertubeParser.extract(videoId).copy(sourceNote = "本地路线:多客户端").also { cache[key] = it to System.currentTimeMillis() }
                    } catch (e0: Exception) { errs += "多客户端: ${(e0.message ?: "").take(70)}" }
                }
                if (tg.html) {
                    onPhase("正在用网页数据解析…")
                    try {
                        return HtmlParser.extract(key, videoId).copy(sourceNote = "本地路线:网页").also { cache[key] = it to System.currentTimeMillis() }
                    } catch (e1: Exception) { errs += "网页: ${(e1.message ?: "").take(40)}" }
                }
                if (tg.webView) {
                    // 赛跑模式下不进浏览器路线: 它会弹一个解析页, 赛跑若已被中转赢下会留下孤儿页面
                    if (!allowWebView) throw Exception("解析路线都没过(赛跑跳过浏览器) — ${errs.joinToString(" / ")}")
                    onPhase("正在打开浏览器解析页 (抓到数据会自动返回)…")
                    try {
                        return WebViewParser.extract(key, videoId).also { cache[key] = it to System.currentTimeMillis() }
                    } catch (e2: Exception) { errs += "浏览器: ${(e2.message ?: "").take(40)}" }
                }
                if (!tg.anyOn()) errs += "其他解析方法已在设置里全部关闭"
                // 各路线的失败原因一次说清, 方便定位到底卡在哪一层
                throw Exception("解析路线都没过 — ${errs.joinToString(" / ")}")
            }
        }
        throw lastError?.let { Exception(friendlyMessage(it)) } ?: Exception("解析失败")
    }

    /** 把解析库的英文报错翻成能照着做的中文提示 */
    fun friendlyMessage(e: Throwable): String {
        val m = e.message ?: return "解析失败"
        return when {
            m.contains("LOGIN_REQUIRED") || m.contains("not a bot") || m.contains("Got HTML document") ->
                "YouTube 把当前网络 IP 当机器人拦了 (需要登录验证)。办法: 到「设置」里登录 Google 后再解析; 还不行就换个网络/节点再试"
            m.contains("page needs to be reloaded") || m.contains("reloaded") ->
                "YouTube 页面结构又变了或被临时拦截, 请稍后重试; 反复出现请告诉开发者升级解析库"
            m.contains("Unable to resolve host") || m.contains("timeout") || m.contains("Timeout") ->
                "网络连不上 YouTube, 检查一下网络/代理是否正常"
            m.contains("Private") || m.contains("private") -> "这是私密视频, 需要登录 Google 后再解析"
            m.contains("Sign in") || m.contains("age") -> "这个视频需要登录验证, 到「设置」里登录 Google 后再解析"
            else -> m
        }
    }

    private suspend fun extractOnce(url: String): VideoInfo = withContext(Dispatchers.IO) {
        val service = ServiceList.YouTube
        val extractor = service.getStreamExtractor(url)
        extractor.fetchPage()
        val videos = mutableListOf<StreamOption>()
        // 音画一体流 (最高 720p) 也纳入列表, isVideoOnly=false
        extractor.videoStreams.forEach { videos += it.toOption(isVideoOnly = false) }
        extractor.videoOnlyStreams.forEach { videos += it.toOption(isVideoOnly = true) }
        val audios = extractor.audioStreams.map { it.toOption() }
        if (videos.isEmpty()) throw Exception("没解析到视频流, 可能需要登录 Google 后重试, 或 Extractor 版本已过期需升级")
        VideoInfo(
            title = extractor.name ?: "video",
            durationSec = extractor.length,
            thumbnailUrl = extractor.thumbnails.firstOrNull()?.url ?: "",
            videos = videos.distinctBy { "${it.quality}-${it.codec}-${it.bitrate}" }.sortedByDescending { it.quality },
            audios = audios.sortedByDescending { it.bitrate }
        )
    }

    // Stream 没有 contentLength: 流地址不带文件大小, 下载时由分段下载器探测, 这里填 0
    // codec 必须用流自带的真实编码 (avc1../vp09../mp4a..): 以前误把 format 名 (容器名 MPEG-4/WEBM/M4A)
    // 排在前面, 导致本地路线的选流排序和微信兼容过滤全都认不出编码、双双失效 (2026-12-07 Qin 实测"开了微信也没用"定位)
    private fun VideoStream.toOption(isVideoOnly: Boolean) = StreamOption(
        url = url ?: "", height = if (height > 0) height else resolution.removeSuffix("p").toIntOrNull() ?: 0,
        fps = fps, bitrate = bitrate,
        codec = (codec?.takeIf { it.isNotBlank() } ?: format?.getName() ?: "").lowercase(),
        isVideoOnly = isVideoOnly, approxSize = 0L, width = width
    )

    private fun AudioStream.toOption() = StreamOption(
        url = url ?: "", height = 0, fps = 0, bitrate = averageBitrate,
        codec = (codec?.takeIf { it.isNotBlank() } ?: format?.getName() ?: "").lowercase(),
        isVideoOnly = false, approxSize = 0L
    )
}
