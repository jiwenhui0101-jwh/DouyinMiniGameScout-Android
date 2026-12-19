package com.jiwenhui.minigamescout

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

data class RootResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val timedOut: Boolean
) {
    val success: Boolean get() = exitCode == 0 && !timedOut
}

object RootShell {
    @Volatile private var selectedSu: String? = null
    private val fallbackPaths = listOf(
        "/system/bin/su",
        "/system/xbin/su",
        "/sbin/su",
        "/debug_ramdisk/su",
        "/vendor/bin/su",
        "/data/adb/ksu/bin/su"
    )

    fun run(command: String, timeoutMs: Long = Config.CMD_TIMEOUT_MS): RootResult =
        execute(command, null, timeoutMs)

    /**
     * Script bytes travel through stdin. AppID and other values are positional
     * shell arguments and are never embedded into the script body.
     */
    fun runScript(script: String, args: List<String>, timeoutMs: Long = Config.CMD_TIMEOUT_MS): RootResult {
        val command = "/system/bin/sh -s -- " + args.joinToString(" ") { shellQuote(it) }
        return execute(command, script, timeoutMs)
    }

    fun shellQuote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"

    private fun execute(command: String, stdinText: String?, timeoutMs: Long): RootResult {
        val candidates = buildList {
            selectedSu?.let { add(it) }
            add("su")
            addAll(fallbackPaths)
        }.distinct()

        var process: Process? = null
        var chosenBinary = ""
        var lastStartError: IOException? = null

        for (candidate in candidates) {
            try {
                process = ProcessBuilder(candidate, "-c", command)
                    .redirectErrorStream(false)
                    .start()
                chosenBinary = candidate
                break
            } catch (error: IOException) {
                lastStartError = error
            }
        }

        val activeProcess = process
        if (activeProcess == null) {
            val message = "无法启动 su。已尝试 PATH 中的 su 及常见绝对路径；最后错误：" +
                (lastStartError?.message ?: "unknown process start error")
            Logger.log(message)
            return RootResult(127, "", message, false)
        }

        if (selectedSu != chosenBinary) {
            selectedSu = chosenBinary
            Logger.log("RootShell 已启动 su：" + chosenBinary)
        }

        val stdoutBytes = ByteArrayOutputStream()
        val stderrBytes = ByteArrayOutputStream()
        val stdoutThread = Thread({
            try { activeProcess.inputStream.use { it.copyTo(stdoutBytes) } } catch (_: Exception) { }
        }, "scout-root-stdout").apply { isDaemon = true }
        val stderrThread = Thread({
            try { activeProcess.errorStream.use { it.copyTo(stderrBytes) } } catch (_: Exception) { }
        }, "scout-root-stderr").apply { isDaemon = true }

        stdoutThread.start()
        stderrThread.start()

        try {
            activeProcess.outputStream.use { output ->
                if (stdinText != null) {
                    output.write(stdinText.toByteArray(StandardCharsets.UTF_8))
                    output.flush()
                }
            }
        } catch (error: Exception) {
            Logger.log("RootShell 写入脚本 stdin 失败：" + (error.message ?: error.javaClass.simpleName))
        }

        var timedOut = false
        try {
            if (!activeProcess.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
                timedOut = true
                activeProcess.destroy()
                if (!activeProcess.waitFor(500, TimeUnit.MILLISECONDS)) {
                    activeProcess.destroyForcibly()
                    activeProcess.waitFor(1, TimeUnit.SECONDS)
                }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            timedOut = true
            activeProcess.destroyForcibly()
        }

        try {
            stdoutThread.join(1_500L)
            stderrThread.join(1_500L)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }

        val stdout = stdoutBytes.toString("UTF-8")
        val stderr = stderrBytes.toString("UTF-8")
        val exitCode = if (timedOut) -1 else try {
            activeProcess.exitValue()
        } catch (_: IllegalThreadStateException) {
            -1
        }

        if (timedOut) {
            Logger.log("RootShell 命令超时（" + timeoutMs + "ms），已终止进程：" + command.take(100))
        }
        return RootResult(exitCode, stdout, stderr, timedOut)
    }
}
