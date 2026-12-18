// 移植自 NewPipe (GPLv3) 的 poToken 生成实现, 适配 QinTube: RxJava -> CompletableFuture
package com.qin.downloader.potoken

import android.content.Context
import java.io.Closeable
import java.util.concurrent.CompletableFuture

interface PoTokenGenerator : Closeable {
    fun generatePoToken(identifier: String): CompletableFuture<String>
    fun isExpired(): Boolean

    interface Factory {
        fun newPoTokenGenerator(context: Context): CompletableFuture<PoTokenGenerator>
    }
}
