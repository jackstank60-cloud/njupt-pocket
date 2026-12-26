package com.njupt.pocket

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.JavascriptInterface
import androidx.annotation.Keep
import java.io.File

/**
 * 注入到主 WebView 的 JavaScript 桥接对象，注入名称固定为 "NjuptApp"。
 *
 * 所有 @JavascriptInterface 方法默认在 WebView 的后台 JavaBridge 线程执行，
 * 启动 Activity 或操作 WebView 一律通过 activity.runOnUiThread { ... } 切回主线程。
 */
@Keep
class NjuptBridge(
    private val activity: Activity,
    private val host: Host
) {

    interface Host {
        fun onOpenClassroomQuery()
        fun onRequestBalance()
        fun onOpenPortal(url: String, mode: String)
        fun onOpenAlipayScan()
        fun onSaveTextToDownloads(filename: String, content: String, mimeType: String): Boolean
    }

    /**
     * 打开 PortalWebViewActivity（mode = "classroom"，默认 https://i.njupt.edu.cn）
     * 抓取完成后主线程回调：window.__classroomHtml('<base64>')
     */
    @Keep
    @JavascriptInterface
    fun openClassroomQuery() {
        activity.runOnUiThread {
            if (!activity.isFinishing && !activity.isDestroyed) {
                host.onOpenClassroomQuery()
            }
        }
    }

    /**
     * 打开 PortalWebViewActivity（mode = "balance"，默认 https://i.njupt.edu.cn）
     * 成功回调：window.__nativeBalance('12.34')
     * 未找到关闭回调：window.__nativeBalanceFailed('没找到余额', false)
     */
    @Keep
    @JavascriptInterface
    fun requestBalance() {
        activity.runOnUiThread {
            if (!activity.isFinishing && !activity.isDestroyed) {
                host.onRequestBalance()
            }
        }
    }

    /**
     * 打开 PortalWebViewActivity（支持 browse / timetable / classroom / balance 模式）
     */
    @Keep
    @JavascriptInterface
    fun openPortal(url: String?, mode: String?) {
        val rawUrl = url?.trim().orEmpty()
        val safeUrl = if (
            rawUrl.startsWith("http://", ignoreCase = true) ||
            rawUrl.startsWith("https://", ignoreCase = true)
        ) {
            rawUrl
        } else {
            PortalUrls.PORTAL_HOME_URL
        }
        val safeMode = when (mode?.trim()?.lowercase()) {
            PortalWebViewActivity.MODE_CLASSROOM,
            PortalWebViewActivity.MODE_BALANCE,
            PortalWebViewActivity.MODE_TIMETABLE,
            PortalWebViewActivity.MODE_BROWSE -> mode.trim().lowercase()
            else -> PortalWebViewActivity.MODE_BROWSE
        }
        activity.runOnUiThread {
            if (!activity.isFinishing && !activity.isDestroyed) {
                host.onOpenPortal(safeUrl, safeMode)
            }
        }
    }

    /**
     * Intent 拉起支付宝扫一扫（alipays://platformapi/startapp?appId=10000007&url=/www/scan.htm）
     * 未安装时主线程回调：window.__alipayMissing()
     */
    @Keep
    @JavascriptInterface
    fun openAlipayScan() {
        activity.runOnUiThread {
            if (!activity.isFinishing && !activity.isDestroyed) {
                host.onOpenAlipayScan()
            }
        }
    }

    /**
     * 将导出文件（ICS 日历 / JSON 备份）保存到系统「下载」目录并返回 true/false
     */
    @Keep
    @JavascriptInterface
    fun saveText(filename: String?, text: String?, mime: String?): Boolean {
        val safeName = sanitizeFilename(filename)
        val body = text ?: return false
        val safeMime = mime?.takeIf { it.isNotBlank() } ?: "text/plain"
        return host.onSaveTextToDownloads(safeName, body, safeMime)
    }

    companion object {
        const val JS_INTERFACE_NAME: String = "NjuptApp"

        private fun sanitizeFilename(raw: String?): String {
            val cleaned = (raw ?: "export.txt")
                .replace(Regex("[\\\\/:*?\"<>|\\r\\n]"), "_")
                .trim()
                .trimStart('.')
            return if (cleaned.isEmpty()) "export.txt" else cleaned
        }

        fun writeTextToDownloads(
            context: Context,
            filename: String,
            content: String,
            mimeType: String
        ): Boolean {
            return try {
                val bytes = content.toByteArray(Charsets.UTF_8)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, filename)
                        put(MediaStore.Downloads.MIME_TYPE, mimeType)
                        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                        put(MediaStore.Downloads.IS_PENDING, 1)
                    }
                    val resolver = context.contentResolver
                    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                        ?: return false
                    resolver.openOutputStream(uri)?.use { out ->
                        out.write(bytes)
                        out.flush()
                    } ?: return false
                    values.clear()
                    values.put(MediaStore.Downloads.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                    true
                } else {
                    @Suppress("DEPRECATION")
                    val dir = Environment.getExternalStoragePublicDirectory(
                        Environment.DIRECTORY_DOWNLOADS
                    )
                    if (!dir.exists()) dir.mkdirs()
                    val file = File(dir, filename)
                    file.writeBytes(bytes)
                    true
                }
            } catch (_: Exception) {
                false
            }
        }
    }
}
