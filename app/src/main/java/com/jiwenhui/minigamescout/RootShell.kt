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
            Launch("/system/bin/su", listOf("/system/bin/su", "-c", command)),
            Launch("/system/xbin/su", listOf("/system/xbin/su", "-c", command)),
            Launch("shell wrapper -> su", listOf("/system/bin/sh", "-c", "exec su -c $quoted")),
            Launch("shell wrapper -> /system/bin/su", listOf("/system/bin/sh", "-c", "exec /system/bin/su -c $quoted"))
        )
        return (listOfNotNull(selectedStrategy?.let { preferred -> all.firstOrNull { it.name == preferred } }) + all)
            .distinctBy { it.name }
    }

    // A process starting successfully does not prove that it obtained UID 0.
    // Verify every candidate so a broken PATH su cannot mask KernelSU's entry.
    private fun resolveRootStrategy(): Launch? {
        selectedStrategy?.let { preferred ->
            launchStrategies("id").firstOrNull { it.name == preferred }?.let { return it }
        }

        for (candidate in launchStrategies("id")) {
            var process: Process? = null
            try {
                process = ProcessBuilder(candidate.argv).redirectErrorStream(true).start()
                if (!process.waitFor(4, TimeUnit.SECONDS)) {
                    process.destroy()
                    if (!process.waitFor(300, TimeUnit.MILLISECONDS)) process.destroyForcibly()
                    Logger.log("Root 探测入口超时：${candidate.name}")
                    continue
                }
                val output = process.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }.trim()
                val rootGranted = process.exitValue() == 0 && Regex("""(?:^|\\s)uid=0(?:\\(|\\s|$)""").containsMatchIn(output)
                Logger.log("Root 探测 [${candidate.name}] => exit=${process.exitValue()}, output=${output.take(180)}")
                if (rootGranted) {
                    selectedStrategy = candidate.name
                    Logger.log("Root 已确认，采用入口：${candidate.name}")
                    return candidate
                }
            } catch (error: Exception) {
                val detail = error.message ?: error.javaClass.simpleName
                Logger.log("Root 探测入口失败 [${candidate.name}]：$detail")
            } finally {
                if (process?.isAlive == true) process.destroyForcibly()
            }
        }
        selectedStrategy = null
        return null
    }

    private fun execute(command: String, stdinText: String?, timeoutMs: Long): RootResult {
        val chosen = resolveRootStrategy()
        if (chosen == null) {
            val message = "所有 su 入口均未通过 UID 0 验证。请检查 KernelSU 对本应用的授权状态，然后重新点击“请求 Root”。"
            Logger.log(message)
            return RootResult(126, "", message, false)
        }

        val actual = launchStrategies(command).firstOrNull { it.name == chosen.name }
            ?: return RootResult(127, "", "Root 入口配置丢失：${chosen.name}", false)

        val process = try {
            ProcessBuilder(actual.argv).redirectErrorStream(false).start()
        } catch (error: IOException) {
            selectedStrategy = null
            val message = "已验证的 Root 入口无法启动 [${chosen.name}]：${error.message}"
            Logger.log(message)
            return RootResult(127, "", message, false)
        }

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
