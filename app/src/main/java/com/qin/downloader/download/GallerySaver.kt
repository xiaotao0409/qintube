package com.qin.downloader.download

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File

/**
 * 把成品视频登记进系统媒体库, 这样相册/图库能直接看到.
 * Android 10+ 走 MediaStore (分区存储, 不需要存储权限);
 * Android 8/9 走公共目录拷贝 + MediaScanner 扫描.
 * 返回 (contentUri字符串, 可读路径说明)
 */
object GallerySaver {
    fun save(ctx: Context, src: File, displayName: String, relativeDir: String): Pair<String, String> {
        // 自定义位置: 走系统文件框架 (SAF) 写进用户选的文件夹
        if (com.qin.downloader.settings.AppSettings.storage(ctx) ==
            com.qin.downloader.settings.AppSettings.STORAGE_CUSTOM) {
            val tree = com.qin.downloader.settings.AppSettings.customTreeUri(ctx)
            if (tree.isNotEmpty()) return saveToCustomFolder(ctx, src, displayName, Uri.parse(tree))
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // 关键: MediaStore 的视频集合不允许 Download 一级目录 (只允许 DCIM/Movies/Pictures),
            // 存 Download 必须走 Downloads 集合, 否则直接抛 IllegalArgumentException.
            val isDownloadDir = relativeDir.startsWith("Download")
            val collection = if (isDownloadDir) MediaStore.Downloads.EXTERNAL_CONTENT_URI
                else MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            val (durMs, metaW, metaH) = mediaMeta(src)
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
                put(MediaStore.MediaColumns.RELATIVE_PATH, relativeDir)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
                // 时长/宽高当场写进媒体库 (2026-12-08 v0.5.6 起): 微信选择器读媒体库 DURATION, 等扫描补太慢会误报"请选择1秒以上的视频"
                if (durMs > 0) put(MediaStore.MediaColumns.DURATION, durMs)
                if (metaW > 0) put(MediaStore.MediaColumns.WIDTH, metaW)
                if (metaH > 0) put(MediaStore.MediaColumns.HEIGHT, metaH)
            }
            val resolver = ctx.contentResolver
            val uri: Uri = runCatching { resolver.insert(collection, values) }.getOrNull()
                ?: run { // 个别机型不接受某个附加列时, 退回只写基本列, 保证文件先存进去
                    values.clear()
                    values.put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                    values.put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
                    values.put(MediaStore.MediaColumns.RELATIVE_PATH, relativeDir)
                    values.put(MediaStore.MediaColumns.IS_PENDING, 1)
                    resolver.insert(collection, values)
                }
                ?: throw Exception("MediaStore 插入失败")
            resolver.openOutputStream(uri)?.use { out -> src.inputStream().use { it.copyTo(out) } }
                ?: throw Exception("无法写入媒体库")
            values.clear(); values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            // 写完后再补写一次元数据: insert 时文件还是空的/待定状态, 个别机型会把附加列丢掉, 写完后 update 更稳
            if (durMs > 0 || metaW > 0 || metaH > 0) runCatching {
                val meta = ContentValues().apply {
                    if (durMs > 0) put(MediaStore.MediaColumns.DURATION, durMs)
                    if (metaW > 0) put(MediaStore.MediaColumns.WIDTH, metaW)
                    if (metaH > 0) put(MediaStore.MediaColumns.HEIGHT, metaH)
                }
                resolver.update(uri, meta, null, null)
            }
            // 查系统实际给的名字/路径再扫描 (2026-12-08 v0.5.7 的关键修复):
            // 同一个视频反复下载时, MediaStore 会把重名文件自动改成 "名字 (1).mp4" 落盘,
            // 而旧代码按原名拼路径去 scanFile, 扫中的是第一份旧文件, 新文件那条记录永远没被扫描补齐
            // —— 这正是"刚开始能传、下载次数多了就要改名"的成因 (Qin 2026-12-08 00:37 的观察对上了)。
            var actualName = displayName
            var actualPath: String? = null
            runCatching {
                resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.DATA),
                    null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        actualName = c.getString(0)?.takeIf { it.isNotBlank() } ?: displayName
                        actualPath = c.getString(1)?.takeIf { it.isNotBlank() }
                    }
                }
            }
            val scanPath = actualPath ?: "/storage/emulated/0/$relativeDir/$actualName"
            runCatching {
                MediaScannerConnection.scanFile(ctx, arrayOf(scanPath), arrayOf("video/mp4"), null)
            }
            return uri.toString() to "内部存储/$relativeDir/$actualName"
        }
        val destDir = File(Environment.getExternalStoragePublicDirectory(
            if (relativeDir.startsWith("Movies")) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_DOWNLOADS), "QinTube")
        destDir.mkdirs()
        val dest = File(destDir, displayName); src.copyTo(dest, overwrite = true)
        MediaScannerConnection.scanFile(ctx, arrayOf(dest.absolutePath), arrayOf("video/mp4"), null)
        return dest.absolutePath to dest.absolutePath
    }

    /** 从成品文件本身读时长(毫秒)/宽/高, 读不到返回 0 (不影响保存, 只是媒体库信息晚点被扫描补齐) */
    private fun mediaMeta(src: File): Triple<Long, Int, Int> = runCatching {
        val r = android.media.MediaMetadataRetriever()
        try {
            r.setDataSource(src.absolutePath)
            val dur = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val w = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val h = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            Triple(dur, w, h)
        } finally { runCatching { r.release() } }
    }.getOrDefault(Triple(0L, 0, 0))

    /** SAF 写入: 在用户选定的文件夹里新建文件并写入 (纯系统 API, 不依赖 androidx) */
    private fun saveToCustomFolder(ctx: Context, src: File, displayName: String, treeUri: Uri): Pair<String, String> {
        val resolver = ctx.contentResolver
        val docId = android.provider.DocumentsContract.getTreeDocumentId(treeUri)
        val parentDocUri = android.provider.DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
        val newUri = android.provider.DocumentsContract.createDocument(resolver, parentDocUri, "video/mp4", displayName)
            ?: throw Exception("在自定义文件夹创建文件失败, 请到设置里重新选择文件夹")
        resolver.openOutputStream(newUri)?.use { out -> src.inputStream().use { it.copyTo(out) } }
            ?: throw Exception("无法写入自定义文件夹")
        // 顺手请求媒体扫描, 部分相册能识别到 (取决于所选文件夹是否被媒体库索引)
        runCatching { MediaScannerConnection.scanFile(ctx, arrayOf(newUri.path ?: ""), arrayOf("video/mp4"), null) }
        return newUri.toString() to "自定义文件夹/$displayName"
    }
}
