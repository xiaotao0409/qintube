package com.qin.downloader.login

import android.webkit.CookieManager

/**
 * 从 WebView 的 CookieManager 抓取登录 Cookie (youtube.com + google.com 两域合并).
 * 登录页和"撞墙现刷"共用同一套抓取口径.
 */
object CookieHarvest {
    private val AUTH_KEYS = listOf("SAPISID", "__Secure-3PAPISID", "__Secure-1PAPISID", "SID")

    /** 返回 (Cookie 请求头 to 条数); 没检测到登录关键字段时返回 null */
    fun harvest(): Pair<String, Int>? {
        val cm = CookieManager.getInstance(); cm.flush()
        val yt = cm.getCookie("https://www.youtube.com") ?: ""
        val gg = cm.getCookie("https://www.google.com") ?: ""
        // 合并两个域的 Cookie (同名以 youtube 的为准)
        val map = linkedMapOf<String, String>()
        fun parse(s: String) { s.split(";").forEach { p ->
            val kv = p.trim().split("=", limit = 2); if (kv.size == 2 && kv[0].isNotBlank()) map[kv[0]] = kv[1] } }
        parse(gg); parse(yt)
        if (AUTH_KEYS.none { map.containsKey(it) } || map.isEmpty()) return null
        return map.entries.joinToString("; ") { "${it.key}=${it.value}" } to map.size
    }
}
