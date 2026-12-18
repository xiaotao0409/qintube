package com.qin.downloader.settings

import android.content.Context

/** 全局设置 (SharedPreferences): 存储位置 / 默认清晰度 / 最大同时下载数 */
object AppSettings {
    private const val PREF = "qin_settings"
    const val STORAGE_DOWNLOAD = "download" // Download/QinTube
    const val STORAGE_MOVIES = "movies"     // Movies/QinTube (相册最容易识别)
    const val STORAGE_CUSTOM = "custom"     // 用户自选文件夹 (SAF)

    private fun p(ctx: Context) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun storage(ctx: Context): String = p(ctx).getString("storage", STORAGE_DOWNLOAD) ?: STORAGE_DOWNLOAD
    fun setStorage(ctx: Context, v: String) = p(ctx).edit().putString("storage", v).apply()
    fun customTreeUri(ctx: Context): String = p(ctx).getString("customTreeUri", "") ?: ""
    fun setCustomTreeUri(ctx: Context, v: String) = p(ctx).edit().putString("customTreeUri", v).apply()
    fun storageRelativePath(ctx: Context) =
        if (storage(ctx) == STORAGE_MOVIES) "Movies/QinTube" else "Download/QinTube"
    fun storageLabel(ctx: Context) =
        if (storage(ctx) == STORAGE_MOVIES) "内部存储/Movies/QinTube" else "内部存储/Download/QinTube"

    /** 默认清晰度: 0=最高, 其余为高度 (1080/720/480), -1=仅音频 */
    fun quality(ctx: Context): Int = p(ctx).getInt("quality", 1080)
    fun setQuality(ctx: Context, v: Int) = p(ctx).edit().putInt("quality", v).apply()
    fun qualityLabel(v: Int) = when (v) { 0 -> "最高"; -1 -> "仅音频"; else -> "${v}p" }

    fun maxTasks(ctx: Context): Int = p(ctx).getInt("maxTasks", 2)
    fun setMaxTasks(ctx: Context, v: Int) = p(ctx).edit().putInt("maxTasks", v).apply()

    /** 其他解析方法开关 (中转 + 本地 NewPipe 之外的兜底路线, Qin 2026-12-07 要求自己决定开不开; 默认全开 = 原行为) */
    fun fallbackInnertube(ctx: Context): Boolean = p(ctx).getBoolean("fbInnertube", true)
    fun setFallbackInnertube(ctx: Context, v: Boolean) = p(ctx).edit().putBoolean("fbInnertube", v).apply()
    fun fallbackHtml(ctx: Context): Boolean = p(ctx).getBoolean("fbHtml", true)
    fun setFallbackHtml(ctx: Context, v: Boolean) = p(ctx).edit().putBoolean("fbHtml", v).apply()
    fun fallbackWebView(ctx: Context): Boolean = p(ctx).getBoolean("fbWebView", true)
    fun setFallbackWebView(ctx: Context, v: Boolean) = p(ctx).edit().putBoolean("fbWebView", v).apply()

    /** 微信兼容模式 (Qin 2026-12-06 晚上提的"微信问题"; 测试版实验后于 2026-12-07 转正): 强制 H.264 视频 + AAC 音频, 最高 1080p; 默认关 = 原行为 */
    fun wechatCompat(ctx: Context): Boolean = p(ctx).getBoolean("wechatCompat", false)
    fun setWechatCompat(ctx: Context, v: Boolean) = p(ctx).edit().putBoolean("wechatCompat", v).apply()

    /** 自建解析中转 (OpenWrt Docker 里的 yt-dlp 服务): 地址如 http://192.168.1.1:8765, 留空 = 不用中转 */
    fun relayUrl(ctx: Context): String = p(ctx).getString("relayUrl", "") ?: ""
    fun setRelayUrl(ctx: Context, v: String) = p(ctx).edit().putString("relayUrl", v.trim().trimEnd('/')).apply()
    fun relayToken(ctx: Context): String = p(ctx).getString("relayToken", "") ?: ""
    fun setRelayToken(ctx: Context, v: String) = p(ctx).edit().putString("relayToken", v.trim()).apply()
}
