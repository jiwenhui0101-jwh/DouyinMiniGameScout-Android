package com.jiwenhui.minigamescout

import java.io.ByteArrayOutputStream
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
    @Volatile private var selectedStrategy: String? = null

    private data class Launch(val name: String, val argv: List<String>)

    fun shellQuote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"

    private fun launchStrategies(command: String): List<Launch> = listOf(
        // KernelSU's documented compatibility entry is the exact /system/bin/su path.
        Launch("KernelSU /system/bin/su", listOf("/system/bin/su", "-c", command)),
        // Keep conventional fallbacks for Magisk/APatch and older configurations.
        Launch("PATH su", listOf("su", "-c", command)),
        Launch("legacy /system/xbin/su", listOf("/system/xbin/su", "-c", command)),
        Launch("legacy /sbin/su", listOf("/sbin/su", "-c", command))
    )

    private fun isUidZero(result: RootResult): Boolean {
        if (!result.success) return false
        return Regex("""(?:^|\s)uid=0(?:\(|\s|$)""")
            .containsMatchIn(result.stdout + "\n" + result.stderr)
    }

    private fun resolveRootStrategy(): Launch? {
        val candidates = launchStrategies("id")
        val preferred = selectedStrategy?.let { name -> candidates.firstOrNull { it.name == name } }
        val ordered = (listOfNotNull(preferred) + candidates).distinctBy { it.name }

        for (candidate in ordered) {
            val result = executeCandidate(candidate, null, 5_000L)
            val output = (result.stdout + " " + result.stderr).trim().take(220)
            Logger.log("Root 探测 [${candidate.name}] => exit=${result.exitCode}, timedOut=${result.timedOut}, output=${output}")
            if (isUidZero(result)) {
                selectedStrategy = candidate.name
                Logger.log("Root 已确认 UID 0，采用入口：${candidate.name}")
                return candidate
            }
        }

        selectedStrategy = null
        return null
    }

    fun checkRoot(timeoutMs: Long = Config.CMD_TIMEOUT_MS): RootResult =
        run("id", timeoutMs)

    fun run(command: String, timeoutMs: Long = Config.CMD_TIMEOUT_MS): RootResult {
        val chosen = resolveRootStrategy() ?: return RootResult(
            126,
            "",
            "没有任何 su 入口通过 UID 0 验证。KernelSU 用户请检查本应用 UID 是否在超级用户允许列表中，以及 SU 兼容拦截是否对本应用生效。",
            false
        )

        val actual = launchStrategies(command).firstOrNull { it.name == chosen.name }
            ?: return RootResult(127, "", "Root 入口配置丢失：${chosen.name}", false)

        val result = executeCandidate(actual, null, timeoutMs)
        if (result.exitCode == 127 || result.stderr.contains("not found", ignoreCase = true) ||
            result.stderr.contains("inaccessible", ignoreCase = true)
        ) {
            selectedStrategy = null
        }
        return result
    }

    fun runScript(
        script: String,
        args: List<String>,
        timeoutMs: Long = Config.CMD_TIMEOUT_MS
    ): RootResult {
        val shellArgs = args.joinToString(" ") { shellQuote(it) }
        val command = if (shellArgs.isBlank()) {
            "/system/bin/sh -s"
        } else {
            "/system/bin/sh -s -- $shellArgs"
        }
        val chosen = resolveRootStrategy() ?: return RootResult(
            126,
            "",
            "没有任何 su 入口通过 UID 0 验证；已取消脚本执行。",
            false
        )
        val actual = launchStrategies(command).firstOrNull { it.name == chosen.name }
            ?: return RootResult(127, "", "Root 入口配置丢失：${chosen.name}", false)
        return executeCandidate(actual, script, timeoutMs)
    }

    /**
     * Runs only read-only diagnostics as the app's normal UID.
     * This must never be mistaken for a successful root check.
     */
    fun logEnvironmentDiagnostics(appUid: Int, packageName: String) {
        Logger.log("Root 环境诊断（以下命令以应用普通 UID 运行，不代表 Root）：")
        Logger.log("应用 package=$packageName，UID=$appUid")
        val script = """
            echo "shell_id=$(id 2>&1)"
            echo "sdk=$(getprop ro.build.version.sdk 2>/dev/null)"
            echo "PATH=${'
            echo "path_su=$(command -v su 2>/dev/null || echo MISSING)"
            echo "system_su_exec=$([ -x /system/bin/su ] && echo yes || echo no-or-virtual)"
            echo "ksud_exec=$([ -x /data/adb/ksud ] && echo yes || echo hidden-or-unavailable)"
        """.trimIndent()

        var process: Process? = null
        try {
            val started = ProcessBuilder("/system/bin/sh", "-c", script)
                .redirectErrorStream(true)
                .start()
            process = started
            val reader = Thread({
                try {
                    val output = started.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
                    output.lineSequence().filter { it.isNotBlank() }.forEach { Logger.log("环境：$it") }
                } catch (_: Exception) {
                }
            }, "scout-root-env").apply { isDaemon = true }
            reader.start()
            if (!started.waitFor(3, TimeUnit.SECONDS)) {
                started.destroyForcibly()
                Logger.log("普通权限环境诊断超时。")
            }
            reader.join(1_000L)
        } catch (error: Exception) {
            Logger.log("普通权限环境诊断失败：" + (error.message ?: error.javaClass.simpleName))
        } finally {
            if (process?.isAlive == true) process.destroyForcibly()
        }
        Logger.log("KernelSU 说明：/system/bin/su 通常由内核兼容层虚拟拦截，不要求磁盘上存在真实 su 文件；不要手动创建或复制 su。")
        Logger.log("若该入口返回 ENOENT/not found，请在 KernelSU 管理器核对本应用 UID 授权、SU 兼容功能状态及 KernelSU 内核模块是否正常加载。")
    }

    private fun executeCandidate(
        candidate: Launch,
        stdinText: String?,
        timeoutMs: Long
    ): RootResult {
        val process = try {
            ProcessBuilder(candidate.argv).redirectErrorStream(false).start()
        } catch (error: Exception) {
            return RootResult(
                127,
                "",
                (error.message ?: error.javaClass.simpleName),
                false
            )
        }

        val stdoutBytes = ByteArrayOutputStream()
        val stderrBytes = ByteArrayOutputStream()
        val stdoutThread = Thread({
            try {
                process.inputStream.use { it.copyTo(stdoutBytes) }
            } catch (_: Exception) {
            }
        }, "scout-root-stdout").apply { isDaemon = true }
        val stderrThread = Thread({
            try {
                process.errorStream.use { it.copyTo(stderrBytes) }
            } catch (_: Exception) {
            }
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
                if (!process.waitFor(400, TimeUnit.MILLISECONDS)) {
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
            stdoutThread.join(1_000L)
            stderrThread.join(1_000L)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }

        val stdout = stdoutBytes.toString("UTF-8")
        val stderr = stderrBytes.toString("UTF-8")
        val exitCode = if (timedOut) -1 else try {
            process.exitValue()
        } catch (_: IllegalThreadStateException) {
            -1
        }
        if (timedOut) {
            Logger.log("Root 命令超时（${timeoutMs}ms），已终止：${candidate.name}")
        }
        return RootResult(exitCode, stdout, stderr, timedOut)
    }
}
}PATH"
            echo "path_su=$(command -v su 2>/dev/null || echo MISSING)"
            echo "system_su_exec=$([ -x /system/bin/su ] && echo yes || echo no-or-virtual)"
            echo "ksud_exec=$([ -x /data/adb/ksud ] && echo yes || echo hidden-or-unavailable)"
        """.trimIndent()

        var process: Process? = null
        try {
            val started = ProcessBuilder("/system/bin/sh", "-c", script)
                .redirectErrorStream(true)
                .start()
            process = started
            val reader = Thread({
                try {
                    val output = started.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
                    output.lineSequence().filter { it.isNotBlank() }.forEach { Logger.log("环境：$it") }
                } catch (_: Exception) {
                }
            }, "scout-root-env").apply { isDaemon = true }
            reader.start()
            if (!started.waitFor(3, TimeUnit.SECONDS)) {
                started.destroyForcibly()
                Logger.log("普通权限环境诊断超时。")
            }
            reader.join(1_000L)
        } catch (error: Exception) {
            Logger.log("普通权限环境诊断失败：" + (error.message ?: error.javaClass.simpleName))
        } finally {
            if (process?.isAlive == true) process.destroyForcibly()
        }
        Logger.log("KernelSU 说明：/system/bin/su 通常由内核兼容层虚拟拦截，不要求磁盘上存在真实 su 文件；不要手动创建或复制 su。")
        Logger.log("若该入口返回 ENOENT/not found，请在 KernelSU 管理器核对本应用 UID 授权、SU 兼容功能状态及 KernelSU 内核模块是否正常加载。")
    }

    private fun executeCandidate(
        candidate: Launch,
        stdinText: String?,
        timeoutMs: Long
    ): RootResult {
        val process = try {
            ProcessBuilder(candidate.argv).redirectErrorStream(false).start()
        } catch (error: Exception) {
            return RootResult(
                127,
                "",
                (error.message ?: error.javaClass.simpleName),
                false
            )
        }

        val stdoutBytes = ByteArrayOutputStream()
        val stderrBytes = ByteArrayOutputStream()
        val stdoutThread = Thread({
            try {
                process.inputStream.use { it.copyTo(stdoutBytes) }
            } catch (_: Exception) {
            }
        }, "scout-root-stdout").apply { isDaemon = true }
        val stderrThread = Thread({
            try {
                process.errorStream.use { it.copyTo(stderrBytes) }
            } catch (_: Exception) {
            }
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
                if (!process.waitFor(400, TimeUnit.MILLISECONDS)) {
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
            stdoutThread.join(1_000L)
            stderrThread.join(1_000L)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }

        val stdout = stdoutBytes.toString("UTF-8")
        val stderr = stderrBytes.toString("UTF-8")
        val exitCode = if (timedOut) -1 else try {
            process.exitValue()
        } catch (_: IllegalThreadStateException) {
            -1
        }
        if (timedOut) {
            Logger.log("Root 命令超时（${timeoutMs}ms），已终止：${candidate.name}")
        }
        return RootResult(exitCode, stdout, stderr, timedOut)
    }
}
