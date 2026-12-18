package com.qin.downloader.extractor

import kotlinx.coroutines.CompletableDeferred

/** 浏览器解析页 (ParseActivity) 与调用方之间的结果通道: 调用方挂起等这里完成 */
object ParseBus {
    var deferred: CompletableDeferred<Result<ExtractorEngine.VideoInfo>>? = null
}
