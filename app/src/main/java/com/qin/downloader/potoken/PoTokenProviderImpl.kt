// 移植自 NewPipe (GPLv3) 的 poToken 提供者, 适配 QinTube
package com.qin.downloader.potoken

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.concurrent.TimeUnit
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.services.youtube.InnertubeClientRequestInfo
import org.schabi.newpipe.extractor.services.youtube.PoTokenProvider
import org.schabi.newpipe.extractor.services.youtube.PoTokenResult
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper

/**
 * 给 NewPipeExtractor 的 WEB 客户端提供 PO token (player + streaming 两个),
 * 生成方式与 NewPipe 官方一致: 隐藏 WebView 里跑 BotGuard。
 * 没有它时, 被标记出口上 Extractor 只能拿到故事板/360p 半残清单。
 */
object PoTokenProviderImpl : PoTokenProvider {
    private const val TAG = "PoTokenProviderImpl"
    /** 最近一次 token 生成状态, 显示在解析结果标注里方便诊断 */
    @Volatile var lastStatus: String = "未调用"
    @Volatile private var appContext: Context? = null
    private var webViewBadImpl = false

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    private object WebPoTokenGenLock
    private var webPoTokenVisitorData: String? = null
    private var webPoTokenStreamingPot: String? = null
    private var webPoTokenGenerator: PoTokenGenerator? = null

    override fun getWebClientPoToken(videoId: String): PoTokenResult? {
        if (appContext == null) { lastStatus = "未初始化"; return null }
        if (webViewBadImpl) { lastStatus = "WebView不可用"; return null }
        val t0 = System.currentTimeMillis()
        return try {
            val r = getWebClientPoToken(videoId, forceRecreate = false)
            lastStatus = "已生成(${(System.currentTimeMillis() - t0) / 1000}s)"
            r
        } catch (e: Exception) {
            val cause = e.cause ?: e
            lastStatus = "失败:${cause.javaClass.simpleName} ${cause.message?.take(60)}"
            if (cause is BadWebViewException) {
                Log.e(TAG, "WebView 坏了, 放弃 poToken", e)
                webViewBadImpl = true
                null
            } else {
                Log.e(TAG, "poToken 生成失败", e)
                null // 拿不到 token 就裸奔解析, 不阻断主流程
            }
        }
    }

    private fun getWebClientPoToken(videoId: String, forceRecreate: Boolean): PoTokenResult {
        data class Quadruple<T1, T2, T3, T4>(val t1: T1, val t2: T2, val t3: T3, val t4: T4)

        val (poTokenGenerator, visitorData, streamingPot, hasBeenRecreated) =
            synchronized(WebPoTokenGenLock) {
                val shouldRecreate = webPoTokenGenerator == null || forceRecreate ||
                    webPoTokenGenerator!!.isExpired()

                if (shouldRecreate) {
                    val innertubeClientRequestInfo = InnertubeClientRequestInfo.ofWebClient()
                    innertubeClientRequestInfo.clientInfo.clientVersion =
                        YoutubeParsingHelper.getClientVersion()

                    webPoTokenVisitorData = YoutubeParsingHelper.getVisitorDataFromInnertube(
                        innertubeClientRequestInfo,
                        NewPipe.getPreferredLocalization(),
                        NewPipe.getPreferredContentCountry(),
                        YoutubeParsingHelper.getYouTubeHeaders(),
                        YoutubeParsingHelper.YOUTUBEI_V1_URL,
                        null,
                        false
                    )
                    webPoTokenGenerator?.let {
                        Handler(Looper.getMainLooper()).post { it.close() }
                    }
                    webPoTokenGenerator = PoTokenWebView
                        .newPoTokenGenerator(appContext!!).get(30, TimeUnit.SECONDS)
                    // streaming poToken 必须第一个生成, 且只生成一次
                    webPoTokenStreamingPot = webPoTokenGenerator!!
                        .generatePoToken(webPoTokenVisitorData!!).get(30, TimeUnit.SECONDS)
                    Log.i(TAG, "poToken 生成器就绪")
                }

                Quadruple(
                    webPoTokenGenerator!!,
                    webPoTokenVisitorData!!,
                    webPoTokenStreamingPot!!,
                    shouldRecreate
                )
            }

        val playerPot = try {
            poTokenGenerator.generatePoToken(videoId).get(30, TimeUnit.SECONDS)
        } catch (throwable: Throwable) {
            if (hasBeenRecreated) throw throwable
            Log.e(TAG, "player poToken 失败, 重建生成器重试", throwable)
            return getWebClientPoToken(videoId, forceRecreate = true)
        }

        return PoTokenResult(visitorData, playerPot, streamingPot)
    }
}
