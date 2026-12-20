package com.jiwenhui.audiencecounter

import android.content.Context
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * On-device diagnostics. Cookies, signatures and URL query parameters are redacted.
 */
object DiagnosticLog {
    private const val FILE_NAME = "audience-diagnostic.log"
    private const val MAX_BYTES = 768 * 1024
    private val lock = Any()
    private val clock = ThreadLocal.withInitial {
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    }

    fun beginSession(context: Context, input: String) {
        synchronized(lock) {
            runCatching { file(context).writeText("") }
        }
        write(
            context,
            "INFO",
            "SESSION",
            "app=" + appVersion(context) +
                "; android=" + Build.VERSION.SDK_INT +
                "; device=" + safe(Build.MANUFACTURER) + " " + safe(Build.MODEL)
        )
        write(context, "INFO", "INPUT", "chars=" + input.length + "; content=" + safeShareText(input))
    }

    fun info(context: Context, stage: String, message: String) =
        write(context, "INFO", stage, message)

    fun warn(context: Context, stage: String, message: String) =
        write(context, "WARN", stage, message)

    fun error(context: Context, stage: String, error: Throwable, extra: String = "") {
        val message = buildString {
            append(error.javaClass.simpleName)
            append(": ")
            append(error.message ?: "(no message)")
            if (extra.isNotBlank()) {
                append("; ")
                append(extra)
            }
            error.cause?.let {
                append("; cause=")
                append(it.javaClass.simpleName)
                append(": ")
                append(it.message ?: "")
            }
        }
        write(context, "ERROR", stage, message)
    }

    fun snapshot(context: Context): String = synchronized(lock) {
        val content = runCatching { file(context).readText() }.getOrDefault("")
        buildString {
            appendLine("=== 抖音在线人数诊断日志 ===")
            appendLine("app=" + appVersion(context) + "; Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")")
            appendLine("设备=" + safe(Build.MANUFACTURER) + " " + safe(Build.MODEL))
            appendLine("日志已自动隐藏 Cookie、签名和部分 URL 参数。")
            appendLine("--------------------------------")
            append(content)
            if (content.isBlank()) appendLine("(暂无日志，请先重新连接一次)")
            appendLine("--------------------------------")
            appendLine("=== 日志结束 ===")
        }
    }

    fun clear(context: Context) {
        synchronized(lock) {
            runCatching { file(context).writeText("") }
        }
    }

    private fun write(context: Context, level: String, stage: String, message: String) {
        val line = clock.get().format(Date()) + " [" + level + "] [" + stage + "] " + redact(message) + "\n"
        synchronized(lock) {
            runCatching {
                val target = file(context)
                if (target.exists() && target.length() > MAX_BYTES) {
                    val old = File(context.filesDir, FILE_NAME + ".old")
                    if (old.exists()) old.delete()
                    target.renameTo(old)
                }
                target.appendText(line)
            }
        }
    }

    private fun file(context: Context) = File(context.filesDir, FILE_NAME)

    private fun appVersion(context: Context): String = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        (info.versionName ?: "unknown") + " (" + info.versionCode + ")"
    }.getOrDefault("unknown")

    private fun safe(value: String): String =
        value.replace(Regex("""[\r\n\t]"""), " ").take(100)

    private fun safeShareText(value: String): String {
        val url = Regex("""(?i)https?://[^\s，。<>]+""").find(value)?.value
        val short = url?.let {
            runCatching {
                val parsed = android.net.Uri.parse(it)
                parsed.scheme + "://" + parsed.host + parsed.path.orEmpty()
            }.getOrDefault("url-present")
        } ?: "no-url"
        val digits = Regex("""(?<!\d)\d{8,20}(?!\d)""").find(value)?.value?.let { "numericId=" + it } ?: ""
        return "shareUrl=" + short + "; " + digits
    }

    private fun redact(value: String): String {
        var result = safe(value)
        result = result.replace(
            Regex("""(?i)(ttwid|msToken|X-Bogus|signature|webid|device_id)=([^&;\s,"']+)""")
        ) { match -> match.groupValues[1] + "=<redacted>" }
        result = result.replace(
            Regex("""(?i)(["']?(?:ttwid|msToken|X-Bogus|signature|webid|device_id)["']?\s*[:=]\s*["']?)([^"',}&;\s]+)""")
        ) { match -> match.groupValues[1] + "<redacted>" }
        result = result.replace(
            Regex("""(?i)(Cookie|Set-Cookie):\s*[^;\r\n]+(?:;[^\r\n]*)?""")
        ) { match -> match.groupValues[1] + ": <redacted>" }
        result = result.replace(
            Regex("""(?i)(https?://[^?\s]+)\?[^\s]+""")
        ) { match -> match.groupValues[1] + "?<query-redacted>" }
        return result.take(1800)
    }
}
