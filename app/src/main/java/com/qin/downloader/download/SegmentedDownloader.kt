package com.qin.downloader.download

import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicLong

/**
 * IDM 式分段下载器
 * 原理: googlevideo 单连接限速 -> 用 Range 把一个文件切成 N 段, N 个连接并行下,
 *      总速度约 = 单连接速度 x N (直到跑满本地带宽或触发服务端总量上限).
 * 保证: 每段下完核对字节数; 断点进度写 .meta 文件, 暂停/杀进程后可续传;
 *      单段失败只重试该段, 不整文件重来.
 */
class SegmentedDownloader(
    private val client: OkHttpClient,
    private val segments: Int = 16,          // IDM 默认 8, 这里默认 16, 可在设置里 4~32 调
    private val maxRetryPerSegment: Int = 5
) {
    data class Progress(val downloaded: Long, val total: Long, val speedBps: Long)

    suspend fun download(
        url: String,
        headers: Map<String, String>,
        dest: File,
        onProgress: (Progress) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        // 1) 探测: 总大小 + 是否支持 Range
        val total = probe(url, headers)
            ?: return@withContext Result.failure(Exception("无法获取文件大小, 流地址可能已过期, 需重新解析"))
        if (total <= 0) return@withContext Result.failure(Exception("文件大小异常: $total"))

        val partFiles = (0 until segments).map { File(dest.parent, dest.name + ".part$it") }
        val metaFile = File(dest.parent, dest.name + ".meta") // 每段已完成标记, 用于断点续传
        val done = loadMeta(metaFile, segments)
        val segSize = (total + segments - 1) / segments
        val downloaded = AtomicLong(partFiles.sumOf { if (it.exists()) it.length() else 0L })

        // 2) 并行下载每一段
        val startAt = System.currentTimeMillis()
        val jobs = (0 until segments).map { i ->
            async {
                if (done[i]) return@async true
                val start = i * segSize
                val end = minOf(start + segSize, total) - 1
                if (start > end) return@async true
                val ok = downloadSegment(url, headers, partFiles[i], start, end, downloaded)
                if (ok) { done[i] = true; saveMeta(metaFile, done) }
                ok
            }
        }
        // 进度回调
        val progressJob = launch {
            var lastBytes = 0L; var lastTime = startAt
            while (isActive) {
                delay(500)
                val now = System.currentTimeMillis(); val cur = downloaded.get()
                val speed = (cur - lastBytes) * 1000 / maxOf(1, now - lastTime)
                onProgress(Progress(cur, total, speed))
                lastBytes = cur; lastTime = now
            }
        }
        val results = jobs.awaitAll()
        progressJob.cancel()
        if (results.any { !it }) return@withContext Result.failure(Exception("有分段多次重试仍失败, 已保留断点, 可续传"))

        // 3) 合并分段 -> 目标文件, 并核对总大小 (完整性校验 1/3)
        java.io.FileOutputStream(dest).use { out ->
            partFiles.forEach { pf -> pf.inputStream().use { it.copyTo(out) } }
        }
        if (dest.length() != total) {
            return@withContext Result.failure(Exception("合并后大小不符: ${dest.length()} != $total, 文件不完整"))
        }
        partFiles.forEach { it.delete() }; metaFile.delete()
        Result.success(dest)
    }

    private fun probe(url: String, headers: Map<String, String>): Long? {
        // 用 Range: bytes=0-0 探测, 响应头 Content-Range: bytes 0-0/总大小
        val req = Request.Builder().url(url).header("Range", "bytes=0-0")
            .apply { headers.forEach { (k, v) -> header(k, v) } }.build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful && resp.code != 206) return null
            resp.header("Content-Range")?.substringAfter('/')?.toLongOrNull()?.let { return it }
            return resp.header("Content-Length")?.toLongOrNull()
        }
    }

    private suspend fun downloadSegment(
        url: String, headers: Map<String, String>, part: File,
        start: Long, end: Long, downloaded: AtomicLong
    ): Boolean {
        val expected = end - start + 1
        var attempt = 0
        while (attempt < maxRetryPerSegment) {
            try {
                val existing = if (part.exists()) part.length() else 0L
                if (existing == expected) { return true }
                if (existing > expected) part.delete()
                val from = start + (if (part.exists()) part.length() else 0L)
                val req = Request.Builder().url(url).header("Range", "bytes=$from-$end")
                    .apply { headers.forEach { (k, v) -> header(k, v) } }.build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) throw Exception("HTTP ${resp.code}")
                    val body = resp.body ?: throw Exception("空响应")
                    RandomAccessFile(part, "rw").use { raf ->
                        raf.seek(raf.length())
                        val buf = ByteArray(64 * 1024)
                        body.byteStream().use { input ->
                            while (true) {
                                val n = input.read(buf); if (n == -1) break
                                raf.write(buf, 0, n); downloaded.addAndGet(n.toLong())
                            }
                        }
                    }
                }
                if (part.length() == expected) return true
            } catch (e: Exception) {
                attempt++
                delay(1000L * attempt) // 退避重试, 只重试本段
            }
        }
        return false
    }

    private fun loadMeta(f: File, n: Int): MutableList<Boolean> =
        if (f.exists()) f.readText().trim().map { it == '1' }.toMutableList()
            .also { while (it.size < n) it.add(false) }
        else MutableList(n) { false }

    private fun saveMeta(f: File, done: List<Boolean>) =
        f.writeText(done.joinToString("") { if (it) "1" else "0" })
}
