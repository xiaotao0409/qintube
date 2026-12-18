// 移植自 NewPipe (GPLv3) 的 poToken 工具函数, 适配 QinTube: nanojson/okio -> org.json/java.util.Base64
package com.qin.downloader.potoken

import java.util.Base64
import org.json.JSONArray
import org.json.JSONObject

/**
 * Parses the raw challenge data obtained from the Create endpoint and returns an object that can be
 * embedded in a JavaScript snippet.
 */
fun parseChallengeData(rawChallengeData: String): String {
    val scrambled = JSONArray(rawChallengeData)

    val challengeData = if (scrambled.length() > 1 && scrambled.opt(1) is String) {
        JSONArray(descramble(scrambled.getString(1)))
    } else {
        scrambled.getJSONArray(0)
    }

    fun firstStringIn(arr: JSONArray?): String? {
        if (arr == null) return null
        for (i in 0 until arr.length()) {
            val v = arr.opt(i)
            if (v is String) return v
        }
        return null
    }

    val interpreterJavascript = JSONObject()
        .put("privateDoNotAccessOrElseSafeScriptWrappedValue",
            firstStringIn(challengeData.optJSONArray(1)) ?: JSONObject.NULL)
        .put("privateDoNotAccessOrElseTrustedResourceUrlWrappedValue",
            firstStringIn(challengeData.optJSONArray(2)) ?: JSONObject.NULL)

    return JSONObject()
        .put("messageId", challengeData.getString(0))
        .put("interpreterJavascript", interpreterJavascript)
        .put("interpreterHash", challengeData.getString(3))
        .put("program", challengeData.getString(4))
        .put("globalName", challengeData.getString(5))
        .put("clientExperimentsStateBlob", challengeData.getString(7))
        .toString()
}

/**
 * Parses the raw integrity token data obtained from the GenerateIT endpoint to a JavaScript
 * `Uint8Array` that can be embedded directly in JavaScript code, and the duration of this
 * token in seconds.
 */
fun parseIntegrityTokenData(rawIntegrityTokenData: String): Pair<String, Long> {
    val integrityTokenData = JSONArray(rawIntegrityTokenData)
    return base64ToU8(integrityTokenData.getString(0)) to integrityTokenData.getLong(1)
}

fun stringToU8(identifier: String): String {
    return newUint8Array(identifier.toByteArray())
}

fun u8ToBase64(poToken: String): String {
    val bytes = poToken.split(",")
        .map { it.toUByte().toByte() }
        .toByteArray()
    return Base64.getEncoder().encodeToString(bytes)
        .replace("+", "-")
        .replace("/", "_")
}

private fun descramble(scrambledChallenge: String): String {
    return base64ToBytes(scrambledChallenge)
        .map { (it + 97).toByte() }
        .toByteArray()
        .decodeToString()
}

private fun base64ToU8(base64: String): String {
    return newUint8Array(base64ToBytes(base64))
}

private fun newUint8Array(contents: ByteArray): String {
    return "new Uint8Array([" + contents.joinToString(separator = ",") { it.toUByte().toString() } + "])"
}

private fun base64ToBytes(base64: String): ByteArray {
    val base64Mod = base64
        .replace('-', '+')
        .replace('_', '/')
        .replace('.', '=')
    return try {
        Base64.getDecoder().decode(base64Mod)
    } catch (e: IllegalArgumentException) {
        throw PoTokenException("Cannot base64 decode")
    }
}
