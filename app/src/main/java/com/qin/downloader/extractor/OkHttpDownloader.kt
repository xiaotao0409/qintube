package com.qin.downloader.extractor

import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request as NpRequest
import org.schabi.newpipe.extractor.downloader.Response as NpResponse
import java.util.concurrent.TimeUnit

/** NewPipeExtractor 要求的 Downloader 实现, 底层走 OkHttp (与分段下载器共用连接池) */
class OkHttpDownloader(private var cookieProvider: () -> String?) : Downloader() {
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true).build()

    override fun execute(request: NpRequest): NpResponse {
        val builder = okhttp3.Request.Builder().url(request.url())
            // 完整的真实机型 UA (与用户手机 Redmi K70 一致), 半截 UA 本身就是破绽
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14; 23113RKC6C Build/UKQ1.230804.001) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.6478.122 Mobile Safari/537.36")
        request.headers().forEach { (k, values) -> values.forEach { builder.addHeader(k, it) } }
        cookieProvider()?.takeIf { it.isNotBlank() }?.let { builder.header("Cookie", it) }
        val body = request.dataToSend()?.toRequestBody()
        // NewPipeExtractor 0.24: httpMethod() 返回 String ("GET"/"POST"/"HEAD"), 不是枚举
        when (request.httpMethod()) {
            "GET" -> builder.get()
            "POST" -> builder.post(body ?: ByteArray(0).toRequestBody())
            "HEAD" -> builder.head()
            else -> builder.method(request.httpMethod(), body)
        }
        client.newCall(builder.build()).execute().use { resp ->
            return NpResponse(resp.code, resp.message, resp.headers.toMultimap(),
                resp.body?.string(), resp.request.url.toString())
        }
    }
}
