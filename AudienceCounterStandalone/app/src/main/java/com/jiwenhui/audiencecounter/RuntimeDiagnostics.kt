package com.jiwenhui.audiencecounter

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Local runtime log. Cookies, signatures and full share links are never intentionally recorded. */
object RuntimeDiagnostics {
    private const val FILE_NAME = "audience-counter-runtime.log"
    private const val MAX_BYTES = 512 * 1024L
    private const val KEEP_BYTES = 256 * 1024L

    @Synchronized
    fun log(context: Context, message: String) {
        try {
            val file = File(context.filesDir, FILE_NAME)
            if (file.exists() && file.length() > MAX_BYTES) {
                file.writeText(file.readText().takeLast(KEEP_BYTES.toInt()))
            }
            val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
            file.appendText("$stamp  ${redact(message)}\n")
        } catch (_: Exception) {
            // A logging failure must never interrupt the live data connection.
        }
    }

    @Synchronized
    fun export(context: Context): String {
        return try {
            val file = File(context.filesDir, FILE_NAME)
            if (file.exists() && file.length() > 0L) {
                file.readText()
            } else {
                "当前没有运行日志。请先尝试连接一个直播间，再导出日志。"
            }
        } catch (error: Exception) {
            "读取运行日志失败：${error.message ?: "unknown"}"
        }
    }

    private fun redact(value: String): String {
        return value
            .replace(Regex("(?i)(ttwid|mstoken|signature|cookie)=([^&;\\s]+)"), "\\$1=<redacted>")
            .replace(Regex("(?i)(authorization)[:=]\\s*[^\\s,]+"), "\\$1=<redacted>")
            .take(2_000)
    }
}
