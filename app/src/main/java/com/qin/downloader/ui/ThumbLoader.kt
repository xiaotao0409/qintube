package com.qin.downloader.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.widget.ImageView
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/** 轻量缩略图加载 (无第三方库): 内存缓存 + 后台线程拉取 */
object ThumbLoader {
    private val cache = ConcurrentHashMap<String, Bitmap>()
    private val client = OkHttpClient()
    private val main = Handler(Looper.getMainLooper())

    fun load(url: String, into: ImageView) {
        if (url.isBlank()) return
        cache[url]?.let { into.setImageBitmap(it); return }
        into.tag = url
        thread {
            runCatching {
                client.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                    resp.body?.bytes()?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                }
            }.getOrNull()?.let { bmp ->
                cache[url] = bmp
                main.post { if (into.tag == url) into.setImageBitmap(bmp) }
            }
        }
    }
}
