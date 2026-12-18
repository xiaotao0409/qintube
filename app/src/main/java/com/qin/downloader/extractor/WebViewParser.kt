package com.qin.downloader.extractor

import android.app.Activity
import android.content.Intent
import com.qin.downloader.ui.ParseActivity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference

/**
 * 浏览器解析 (最后兜底): 打开全屏的 ParseActivity 用真实浏览器引擎加载视频页,
 * 指纹/渲染与真浏览器一致; 结果经 ParseBus 回传, 本函数挂起等待。
 */
object WebViewParser {
    private var activityRef: WeakReference<Activity>? = null
    fun attach(activity: Activity) { activityRef = WeakReference(activity) }

    suspend fun extract(watchUrl: String, videoId: String): ExtractorEngine.VideoInfo {
        val activity = activityRef?.get() ?: throw Exception("浏览器解析需要在首页打开时进行")
        val deferred = CompletableDeferred<Result<ExtractorEngine.VideoInfo>>()
        ParseBus.deferred = deferred
        withContext(Dispatchers.Main) {
            activity.startActivity(Intent(activity, ParseActivity::class.java).apply {
                putExtra("url", watchUrl); putExtra("videoId", videoId)
            })
        }
        return deferred.await().getOrThrow()
    }
}
