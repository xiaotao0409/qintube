package com.qin.downloader.download

// 注意: 原 com.arthenica:ffmpeg-kit-full:6.0 已于 2025-04 从 Maven Central 下架,
// 改用社区 fork com.antonkarpenko:ffmpeg-kit-full:2.3.0, 包名也随之改为 com.antonkarpenko.ffmpegkit
import com.antonkarpenko.ffmpegkit.FFmpegKit
import com.antonkarpenko.ffmpegkit.FFprobeKit
import com.antonkarpenko.ffmpegkit.ReturnCode
import java.io.File

/** FFmpeg 合并 + 完整性探针。三级策略: 无损直拷 -> 视频直拷+音频转 AAC -> 全转码, 哪级成都行 */
object Merger {
    /** 最近一次合并失败时 FFmpeg 的关键报错 (给下载列表显示具体原因) */
    @Volatile var lastError: String = ""

    fun merge(video: File, audio: File?, out: File): Boolean {
        if (audio == null) { video.copyTo(out, overwrite = true); return out.exists() && out.length() > 0 }
        val v = "\"${video.absolutePath}\""; val a = "\"${audio.absolutePath}\""; val o = "\"${out.absolutePath}\""
        // 中转 (yt-dlp) 给的流常是 VP9/AV1 视频 + Opus 音频, 直拷进 MP4 老版 FFmpeg 会拒:
        // 第 2 级把音频转成 AAC (最常见的卡点), 第 3 级全转 H.264+AAC 兜底 (慢但必成)
        val attempts = listOf(
            "-y -i $v -i $a -map 0:v:0 -map 1:a:0 -c copy $o",
            "-y -i $v -i $a -map 0:v:0 -map 1:a:0 -c:v copy -c:a aac -b:a 192k $o",
            "-y -i $v -i $a -map 0:v:0 -map 1:a:0 -c:v libx264 -preset veryfast -crf 18 -c:a aac -b:a 192k $o"
        )
        for (cmd in attempts) {
            runCatching { if (out.exists()) out.delete() }
            val session = FFmpegKit.execute(cmd)
            if (ReturnCode.isSuccess(session.returnCode) && out.exists() && out.length() > 0) return true
            val logs = runCatching { session.allLogs }.getOrNull().orEmpty()
            lastError = logs.asReversed().firstOrNull { it.message.isNotBlank() }?.message
                ?.replace("\n", " ")?.take(110) ?: "FFmpeg 返回码 ${session.returnCode}"
        }
        return false
    }

    data class Probe(val durationSec: Double, val hasVideo: Boolean, val hasAudio: Boolean)

    fun probe(file: File): Probe? {
        val info = FFprobeKit.getMediaInformation(file.absolutePath).mediaInformation ?: return null
        var hasV = false; var hasA = false
        info.streams?.forEach { when (it.type) { "video" -> hasV = true; "audio" -> hasA = true } }
        return Probe(info.duration?.toDoubleOrNull() ?: -1.0, hasV, hasA)
    }

    /** 完整才算下载成功: 有画有声 + 时长误差 < 2 秒 */
    fun verifyComplete(file: File, expectedDurationSec: Long, needAudio: Boolean = true): Boolean {
        val p = probe(file) ?: return false
        if (!p.hasVideo) return false
        if (needAudio && !p.hasAudio) return false
        return expectedDurationSec <= 0 || kotlin.math.abs(p.durationSec - expectedDurationSec) < 2.0
    }
}
