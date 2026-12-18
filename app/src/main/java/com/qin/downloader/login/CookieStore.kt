package com.qin.downloader.login

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/** 登录 Cookie 加密存储 (Android Keystore), 明文不落盘 */
object CookieStore {
    private const val FILE = "qin_cookies"
    private const val KEY = "youtube_cookie"
    private const val KEY_TIME = "youtube_cookie_saved_at"

    private fun prefs(ctx: Context) = EncryptedSharedPreferences.create(
        ctx, FILE, MasterKey.Builder(ctx).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    fun save(ctx: Context, cookies: String) = prefs(ctx).edit()
        .putString(KEY, cookies).putLong(KEY_TIME, System.currentTimeMillis()).apply()

    /** 上次保存/刷新时间 (毫秒), 没记录返回 0 */
    fun savedAt(ctx: Context): Long = runCatching { prefs(ctx).getLong(KEY_TIME, 0L) }.getOrDefault(0L)

    /** 当前保存的 Cookie 条数 (给设置页显示, 确认登录时到底抓到没有) */
    fun count(ctx: Context): Int = load(ctx)?.split(";")?.count { it.contains("=") } ?: 0

    /**
     * 从用户粘贴的文本导入 Cookie, 支持两种格式:
     * 1) Cookie 请求头原文 ("SID=...; SAPISID=..."), 可带 "Cookie:" 前缀
     * 2) cookies.txt (Netscape 格式, 浏览器扩展导出), 自动提取 youtube/google 域的行
     * 成功返回 true (必须包含登录关键字段 SAPISID 或 SID)
     */
    fun saveFromText(ctx: Context, text: String): Boolean {
        val raw = text.trim()
        if (raw.isEmpty()) return false
        val header: String = if (raw.contains("\t") && (raw.contains("youtube.com") || raw.contains("google.com"))) {
            val map = linkedMapOf<String, String>()
            raw.lineSequence().forEach { line ->
                if (line.startsWith("#") || line.isBlank()) return@forEach
                val p = line.split("\t")
                if (p.size >= 7 && (p[0].contains("youtube.com") || p[0].contains("google.com")))
                    map[p[5]] = p[6]
            }
            map.entries.joinToString("; ") { "${it.key}=${it.value}" }
        } else raw.removePrefix("Cookie:").removePrefix("cookie:").trim()
        if (!header.contains("SAPISID") && !header.contains("SID=")) return false
        save(ctx, header); return true
    }
    fun load(ctx: Context): String? = runCatching { prefs(ctx).getString(KEY, null) }.getOrNull()
    fun clear(ctx: Context) = prefs(ctx).edit().remove(KEY).remove(KEY_TIME).apply()
    fun isLoggedIn(ctx: Context): Boolean {
        val c = load(ctx) ?: return false
        return c.contains("SAPISID") || c.contains("SID=")
    }
}
