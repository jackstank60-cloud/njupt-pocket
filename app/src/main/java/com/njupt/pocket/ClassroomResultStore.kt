package com.njupt.pocket

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * 教务系统整页 HTML（含同源 iframe）经 Base64 编码后可能超过 Android Binder
 * 约 1MB 的 Intent 传输上限（容易触发 TransactionTooLargeException）。
 * 这里使用一次性进程内暂存区中转，读取后立即销毁，不落盘。
 */
object ClassroomResultStore {

    private val payloads = ConcurrentHashMap<String, String>()

    fun put(base64Html: String): String {
        val token = UUID.randomUUID().toString()
        payloads[token] = base64Html
        return token
    }

    fun consume(token: String?): String? {
        if (token.isNullOrEmpty()) return null
        return payloads.remove(token)
    }

    fun clear() {
        payloads.clear()
    }
}
