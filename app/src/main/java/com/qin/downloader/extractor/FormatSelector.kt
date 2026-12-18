package com.qin.downloader.extractor

/** 一条可下载的流 (来自 NewPipeExtractor) */
data class StreamOption(
    val url: String,
    val height: Int,          // 0 = 仅音频
    val fps: Int,
    val bitrate: Int,
    val codec: String,        // 如 avc1 / vp9 / av01, 同清晰度优先 avc1 (兼容性最好)
    val isVideoOnly: Boolean, // DASH 流为 true, 需要配音频合并
    val approxSize: Long,
    val width: Int = 0
) {
    /** 显示/选择用的清晰度: 竖屏视频 (Shorts) 取宽高较小的一边, 如 1080x1920 -> 1080 */
    val quality: Int get() = if (width > 0 && height > 0) minOf(width, height) else height
}

/**
 * 选流策略 (借鉴 yt-dlp 的 bv+ba):
 *  - 1080p 及以上 YouTube 只有分离流, 必须 视频+音频 配对, 下完 FFmpeg 合并
 *  - 默认目标高度 1080 (用户主用), 列表里其它清晰度手动可选
 *  - 同高度排序: avc1 > vp9 > av01 (av01 省流但很多播放器/电视不兼容), 码率高的优先
 */
object FormatSelector {
    fun pickBest(videos: List<StreamOption>, audios: List<StreamOption>, targetHeight: Int = 1080, compat: Boolean = false): Pair<StreamOption, StreamOption?> {
        // 同一套排序/兜底逻辑, compat 模式下先在限定子集里跑, 没有才回退到全集
        fun pickFrom(list: List<StreamOption>): StreamOption? =
            list.filter { it.quality in 1..targetHeight }
                .sortedWith(compareByDescending<StreamOption> { it.quality }
                    .thenBy { codecRank(it.codec) }
                    .thenByDescending { it.bitrate })
                .firstOrNull() ?: list.minByOrNull { kotlin.math.abs(it.quality - targetHeight) }
        val v = if (compat) {
            // 微信兼容模式: 视频只认 H.264; 没有 H.264 流时回退到原有选择, 保证还能下
            pickFrom(videos.filter { isAvc(it.codec) }) ?: pickFrom(videos)
        } else {
            pickFrom(videos)
        } ?: throw Exception("没有可用视频流")
        // 配对音频优先 AAC (mp4a): Opus 码率虽高, 但拷进 MP4 兼容性差, 是合并失败的常见元凶
        val a = if (v.isVideoOnly) {
            if (compat) {
                // 微信兼容模式: 音频只认 AAC; 没有 AAC 时回退到原有 audioRank 逻辑
                audios.filter { isAac(it.codec) }.maxByOrNull { it.bitrate }
                    ?: audios.sortedWith(compareBy<StreamOption> { audioRank(it.codec) }.thenByDescending { it.bitrate }).firstOrNull()
            } else {
                audios.sortedWith(compareBy<StreamOption> { audioRank(it.codec) }.thenByDescending { it.bitrate }).firstOrNull()
            }
        } else null
        return v to a
    }

    // 编码名各来源写法不一 (avc1.640028 / vp09 / mp4a.40.2 / opus), 用 contains 匹配, 不靠前缀碰运气
    private fun isAvc(codec: String) = codec.contains("avc") || codec.contains("h264") || codec.contains("h.264")
    private fun isAac(codec: String) = codec.contains("mp4a") || codec.contains("aac")

    private fun audioRank(codec: String) = when {
        isAac(codec) -> 0
        codec.contains("opus") -> 1
        else -> 2
    }

    private fun codecRank(codec: String) = when {
        isAvc(codec) -> 0
        codec.contains("vp9") || codec.contains("vp09") -> 1
        else -> 2 // av01 等
    }
}
