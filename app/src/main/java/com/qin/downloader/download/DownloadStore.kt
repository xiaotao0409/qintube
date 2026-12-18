package com.qin.downloader.download

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** 下载记录 (JSON 文件持久化): 下载列表页的数据源 */
data class DownloadRecord(
    val id: String, val title: String, val qualityLabel: String,
    val durationSec: Long, val thumbUrl: String,
    var status: String, // DOWNLOADING / DONE / FAILED
    var progressPct: Int = 0, var speedText: String = "",
    var fileUri: String = "", var filePath: String = "", var sizeBytes: Long = 0,
    val createdAt: Long = System.currentTimeMillis(),
    var err: String = "", val srcUrl: String = "", val qualityHeight: Int = 1080
)

object DownloadStore {
    private fun file(ctx: Context) = File(ctx.filesDir, "downloads.json")

    @Synchronized fun all(ctx: Context): MutableList<DownloadRecord> {
        val f = file(ctx); if (!f.exists()) return mutableListOf()
        return runCatching {
            val arr = JSONArray(f.readText()); val out = mutableListOf<DownloadRecord>()
            for (i in 0 until arr.length()) { val o = arr.getJSONObject(i)
                out += DownloadRecord(o.getString("id"), o.getString("title"), o.optString("q"),
                    o.optLong("dur"), o.optString("thumb"), o.optString("status", "DONE"),
                    o.optInt("pct"), o.optString("speed"), o.optString("uri"), o.optString("path"),
                    o.optLong("size"), o.optLong("created"),
                    o.optString("err"), o.optString("src"), o.optInt("qh", 1080))
            }; out.sortedByDescending { it.createdAt }.toMutableList()
        }.getOrElse { mutableListOf() }
    }

    @Synchronized fun save(ctx: Context, list: List<DownloadRecord>) {
        val arr = JSONArray()
        list.forEach { r -> arr.put(JSONObject().apply {
            put("id", r.id); put("title", r.title); put("q", r.qualityLabel); put("dur", r.durationSec)
            put("thumb", r.thumbUrl); put("status", r.status); put("pct", r.progressPct)
            put("speed", r.speedText); put("uri", r.fileUri); put("path", r.filePath)
            put("size", r.sizeBytes); put("created", r.createdAt)
            put("err", r.err); put("src", r.srcUrl); put("qh", r.qualityHeight)
        }) }
        file(ctx).writeText(arr.toString())
    }

    @Synchronized fun upsert(ctx: Context, rec: DownloadRecord) {
        val list = all(ctx); val idx = list.indexOfFirst { it.id == rec.id }
        if (idx >= 0) list[idx] = rec else list.add(0, rec); save(ctx, list)
    }

    @Synchronized fun update(ctx: Context, id: String, block: (DownloadRecord) -> Unit) {
        val list = all(ctx); list.firstOrNull { it.id == id }?.let { block(it); save(ctx, list) }
    }

    @Synchronized fun remove(ctx: Context, id: String) = save(ctx, all(ctx).filter { it.id != id })
}
