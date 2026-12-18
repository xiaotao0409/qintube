package com.qin.downloader.download

import android.app.*
import android.content.Intent
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.qin.downloader.settings.AppSettings
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * 前台下载服务: 视频+音频并行分段下载 -> 合并 -> 完整性校验 -> 存入媒体库(相册可见) -> 写下载记录.
 * 同时下载数受设置里的"最大下载任务数"限制 (信号量排队).
 */
class DownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val http = OkHttpClient.Builder().connectTimeout(30, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
    private val downloader = SegmentedDownloader(http, segments = 16)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val id = intent?.getStringExtra("id") ?: System.currentTimeMillis().toString()
        val title = intent?.getStringExtra("title") ?: "video"
        val videoUrl = intent?.getStringExtra("videoUrl") ?: return START_NOT_STICKY
        val audioUrl = intent?.getStringExtra("audioUrl")
        val duration = intent?.getLongExtra("duration", 0) ?: 0
        val thumb = intent?.getStringExtra("thumb") ?: ""
        val qualityLabel = intent?.getStringExtra("qualityLabel") ?: ""
        val srcUrl = intent?.getStringExtra("srcUrl") ?: ""
        val qualityHeight = intent?.getIntExtra("qualityHeight", 1080) ?: 1080
        createChannel()
        startForeground(NOTIF_ID, notification("排队/下载中: $title", 0))
        DownloadStore.upsert(this, DownloadRecord(id, title, qualityLabel, duration, thumb, "DOWNLOADING",
            srcUrl = srcUrl, qualityHeight = qualityHeight))
        broadcastStatus()
        scope.launch {
            semaphoreFor(AppSettings.maxTasks(this@DownloadService)).acquire()
            try { runTask(id, title, videoUrl, audioUrl, duration) }
            finally { semaphore.release() }
        }
        return START_STICKY
    }

    private suspend fun runTask(id: String, title: String, videoUrl: String, audioUrl: String?, duration: Long) {
        val workDir = File(getExternalFilesDir(null), "work-$id").apply { mkdirs() }
        // 文件名过滤: 除了文件系统禁的字符, 再去掉 # 和 % (标题里的 "#shorts" 之类对按 URI 解析路径的应用不友好)。
        // 注: "请选择1秒以上的视频"的总根源是媒体库 DURATION 没补齐 (见 GallerySaver 的当场写入), # 只是可能的诱因之一。
        val safeName = title.replace(Regex("[\\\\/:*?\"<>|#%]"), "_").trim().trimStart('.').take(80).ifBlank { "video" }
        val videoFile = File(workDir, "v.mp4"); val audioFile = File(workDir, "a.m4a")
        val mergedFile = File(workDir, "out.mp4")
        val vJob = scope.async { downloader.download(videoUrl, UA, videoFile) { p ->
            val pct = if (p.total > 0) (p.downloaded * 100 / p.total).toInt() else 0
            DownloadStore.update(this@DownloadService, id) { it.progressPct = pct; it.speedText = "%.1f MB/s".format(p.speedBps / 1_000_000.0) }
            notifyText("下载 $title $pct%", pct); broadcastStatus()
        } }
        val aJob = audioUrl?.let { scope.async { downloader.download(it, UA, audioFile) { } } }
        val vOk = vJob.await(); val aOk = aJob?.await()
        if (vOk.isFailure || (aJob != null && aOk?.isFailure == true)) {
            val reason = (vOk.exceptionOrNull() ?: aOk?.exceptionOrNull())?.message ?: "下载失败"
            fail(id, "下载失败: $reason"); return
        }
        // 合并前先探一下下载到的文件: 清单文本/坏文件直接报清原因, 别让 FFmpeg 抛一句看不懂的 Invalid data
        val vProbe = Merger.probe(videoFile)
        if (vProbe == null || !vProbe.hasVideo) {
            fail(id, "下载到的视频文件无效 (大小 ${videoFile.length()} 字节, 探针读不出视频流 — 可能是清单流地址, 建议重试或换个清晰度)"); return
        }
        if (aJob != null) {
            val aProbe = Merger.probe(audioFile)
            if (aProbe == null || !aProbe.hasAudio) {
                fail(id, "下载到的音频文件无效 (大小 ${audioFile.length()} 字节, 探针读不出音频流)"); return
            }
        }
        notifyText("正在合并音视频: $title")
        val merged = Merger.merge(videoFile, if (aJob != null) audioFile else null, mergedFile)
        if (!merged) { fail(id, "合并失败: ${Merger.lastError.ifBlank { "FFmpeg 合并音视频出错" }}"); return }
        val probe = Merger.probe(mergedFile)
        val complete = Merger.verifyComplete(mergedFile, duration, needAudio = aJob != null)
        if (!complete) {
            fail(id, "校验不完整: 时长 期望${duration}s 实际${probe?.durationSec ?: -1}s, 视频流=${probe?.hasVideo} 音频流=${probe?.hasAudio}")
            return
        }
        // 存入媒体库 -> 相册可见, 位置按设置
        val fileName = "$safeName.mp4"
        val (uriStr, pathDesc) = runCatching {
            GallerySaver.save(this, mergedFile, fileName, AppSettings.storageRelativePath(this))
        }.getOrElse {
            fail(id, "保存到相册失败: ${it.message}"); return
        }
        DownloadStore.update(this, id) { r ->
            r.status = "DONE"; r.progressPct = 100; r.fileUri = uriStr; r.filePath = pathDesc; r.sizeBytes = mergedFile.length()
        }
        workDir.deleteRecursively()
        notifyDone("下载完成: $fileName")
        broadcastStatus()
    }

    private fun fail(id: String, reason: String) {
        DownloadStore.update(this, id) { it.status = "FAILED"; it.err = reason }
        notifyDone(reason); broadcastStatus()
    }

    private fun broadcastStatus() = sendBroadcast(Intent(ACTION_STATUS).setPackage(packageName))

    private fun createChannel() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "下载", NotificationManager.IMPORTANCE_LOW))
    }
    private fun notification(text: String, pct: Int) = NotificationCompat.Builder(this, CHANNEL)
        .setSmallIcon(android.R.drawable.stat_sys_download).setContentTitle("QinTube")
        .setContentText(text).setProgress(100, pct, pct == 0).setOngoing(true).build()
    private fun notifyText(text: String, pct: Int = 0) =
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notification(text, pct))
    private fun notifyDone(text: String) = getSystemService(NotificationManager::class.java)
        .notify((System.currentTimeMillis() % 100000).toInt(), NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done).setContentTitle("QinTube")
            .setContentText(text).setAutoCancel(true).build())

    override fun onDestroy() { scope.cancel(); super.onDestroy() }
    companion object {
        const val CHANNEL = "download"; const val NOTIF_ID = 1
        const val ACTION_STATUS = "com.qin.downloader.STATUS"
        val UA = mapOf("User-Agent" to "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36")
        @Volatile private var semaphore = Semaphore(2)
        @Volatile private var semaphoreSize = 2
        @Synchronized fun semaphoreFor(n: Int): Semaphore {
            if (n != semaphoreSize) { semaphore = Semaphore(n); semaphoreSize = n }
            return semaphore
        }
    }
}
