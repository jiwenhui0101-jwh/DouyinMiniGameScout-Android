package com.jiwenhui.minigamescout

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

data class RootResult(val exitCode: Int, val stdout: String, val stderr: String, val timedOut: Boolean) {
    val success: Boolean get() = exitCode == 0 && !timedOut
}

object RootShell {
    @Volatile private var selectedStrategy: String? = null
    private data class Launch(val name: String, val argv: List<String>)

    fun run(command: String, timeoutMs: Long = Config.CMD_TIMEOUT_MS): RootResult =
        execute(command, null, timeoutMs)

    fun runScript(script: String, args: List<String>, timeoutMs: Long = Config.CMD_TIMEOUT_MS): RootResult {
        val command = "/system/bin/sh -s -- " + args.joinToString(" ") { shellQuote(it) }
        return execute(command, script, timeoutMs)
    }

    fun shellQuote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"

    private fun launchStrategies(command: String): List<Launch> {
        val quoted = shellQuote(command)
        val all = listOf(
            Launch("PATH su", listOf("su", "-c", command)),
            Launch("/system/bin/su (KernelSU compatibility)", listOf("/system/bin/su", "-c", command)),
            Launch("/system/xbin/su", listOf("/system/xbin/su", "-c", command)),
            Launch("shell wrapper -> su", listOf("/system/bin/sh", "-c", "exec su -c $quoted")),
            Launch("shell wrapper -> /system/bin/su", listOf("/system/bin/sh", "-c", "exec /system/bin/su -c $quoted"))
        )
        return (listOfNotNull(selectedStrategy?.let { preferred -> all.firstOrNull { it.name == preferred } }) + all)
            .distinctBy { it.name }
    }

    private fun execute(command: String, stdinText: String?, timeoutMs: Long): RootResult {
        val failures = mutableListOf<String>()
        var activeProcess: Process? = null
        var chosen: Launch? = null

        for (launch in launchStrategies(command)) {
            try {
                activeProcess = ProcessBuilder(launch.argv).redirectErrorStream(false).start()
                chosen = launch
                break
            } catch (error: IOException) {
                val detail = error.message ?: error.javaClass.simpleName
                failures += "${launch.name}: $detail"
                Logger.log("RootShell 启动方式失败 [${launch.name}]：$detail")
            }
        }

        if (activeProcess == null || chosen == null) {
            val message = "所有标准 su 入口均无法启动。未尝试执行 KSU 内部私有二进制；详情：" +
                failures.joinToString(" | ")
            Logger.log(message)
            return RootResult(127, "", message, false)
        }

        selectedStrategy = chosen.name
        Logger.log("RootShell 使用入口：${chosen.name}")

        val process = activeProcess
        val stdoutBytes = ByteArrayOutputStream()
        val stderrBytes = ByteArrayOutputStream()
        val stdoutThread = Thread({
            try { process.inputStream.use { it.copyTo(stdoutBytes) } } catch (_: Exception) { }
        }, "scout-root-stdout").apply { isDaemon = true }
        val stderrThread = Thread({
            try { process.errorStream.use { it.copyTo(stderrBytes) } } catch (_: Exception) { }
        }, "scout-root-stderr").apply { isDaemon = true }
        stdoutThread.start()
        stderrThread.start()

        try {
            process.outputStream.use { output ->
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
            if (!process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
                timedOut = true
                process.destroy()
                if (!process.waitFor(500, TimeUnit.MILLISECONDS)) {
                    process.destroyForcibly()
                    process.waitFor(1, TimeUnit.SECONDS)
                }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            timedOut = true
            process.destroyForcibly()
        }

        try {
            stdoutThread.join(1_500L)
            stderrThread.join(1_500L)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }

        val stdout = stdoutBytes.toString("UTF-8")
        val stderr = stderrBytes.toString("UTF-8")
        val exitCode = if (timedOut) -1 else try { process.exitValue() } catch (_: IllegalThreadStateException) { -1 }
        if (timedOut) Logger.log("RootShell 命令超时（${timeoutMs}ms），已终止进程：${command.take(100)}")
        return RootResult(exitCode, stdout, stderr, timedOut)
    }
}
