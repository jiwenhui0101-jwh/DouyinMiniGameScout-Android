package com.jiwenhui.minigamescout

import java.io.ByteArrayOutputStream
import java.io.File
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

    /**
     * Keep the compatibility paths that worked in earlier builds.
     * In particular, some KernelSU setups expose su through PATH or require
     * the shell-wrapper exec path; a direct /system/bin/su exec may return ENOENT.
     */
    /**
     * Match the historical 0.4.x resolver first: probe every known KernelSU
     * location, including debug_ramdisk, vendor and /data/adb/ksu/bin.
     * Then enumerate every PATH directory. Keep shell wrappers as last-resort
     * compatibility fallbacks. Every candidate still has to return UID 0.
     */
    /**
     * Stable strategy names are reused for the read-only probe and real command.
     * current: ordinary su -c; ksu-mount-master: KernelSU Next -M;
     * nsenter-pid1: execute in PID 1's mount namespace.
     */
    private fun launchStrategies(
        command: String,
        includeNamespaceModes: Boolean = true
    ): List<Launch> {
        val absolutePaths = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/vendor/bin/su",
            "/data/adb/ksu/bin/su"
        )
        val pathEntries = (System.getenv("PATH") ?: "")
            .split(File.pathSeparatorChar)
            .filter { it.isNotBlank() }
            .map { File(it, "su").absolutePath }
        val result = mutableListOf<Launch>()

        fun addCandidate(label: String, suPath: String, wrapper: Boolean) {
            val modes = mutableListOf<Pair<String, List<String>>>()
            modes += "current" to listOf("-c", command)
            if (includeNamespaceModes) {
                modes += "ksu-mount-master" to listOf("-M", "-c", command)
                val nsenterCommand =
                    "nsenter -t 1 -m -- /system/bin/sh -c " + shellQuote(command)
                modes += "nsenter-pid1" to listOf("-c", nsenterCommand)
            }
            for ((mode, args) in modes) {
                val argv = if (wrapper) {
                    val execCommand = "exec " + shellQuote(suPath) + " " +
                        args.joinToString(" ") { shellQuote(it) }
                    listOf("/system/bin/sh", "-c", execCommand)
                } else {
                    listOf(suPath) + args
                }
                result += Launch("$label [$mode]", argv)
            }
        }

        val paths = (listOf("su") + absolutePaths + pathEntries).distinct()
        for (path in paths) {
            val label = when (path) {
                "su" -> "PATH su command"
                "/system/bin/su" -> "historical /system/bin/su"
                "/system/xbin/su" -> "historical /system/xbin/su"
                "/sbin/su" -> "historical /sbin/su"
                "/debug_ramdisk/su" -> "historical /debug_ramdisk/su"
                "/vendor/bin/su" -> "historical /vendor/bin/su"
                "/data/adb/ksu/bin/su" -> "historical /data/adb/ksu/bin/su"
                else -> "PATH candidate $path"
            }
            addCandidate(label, path, wrapper = false)
        }
        for (path in listOf("su", "/data/adb/ksu/bin/su", "/system/bin/su")) {
            addCandidate("shell wrapper -> $path", path, wrapper = true)
        }
        return result.distinctBy { it.name }
    }

    private fun logSuPathDiagnostics() {
        val paths = linkedSetOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/vendor/bin/su",
            "/data/adb/ksu/bin/su"
        )
        (System.getenv("PATH") ?: "").split(File.pathSeparatorChar)
            .filter { it.isNotBlank() }
            .forEach { paths.add(File(it, "su").absolutePath) }
        for (path in paths) {
            val file = File(path)
            Logger.log(
                "su 文件状态 [$path]：exists=${file.exists()}, isFile=${file.isFile}, canExecute=${file.canExecute()}"
            )
        }
    }

    private fun isUidZero(result: RootResult): Boolean {
        if (!result.success) return false
        return Regex("""(?:^|\s)uid=0(?:\(|\s|$)""")
            .containsMatchIn(result.stdout + "\n" + result.stderr)
    }

    private fun resolveRootStrategy(timeoutMs: Long = Config.CMD_TIMEOUT_MS): Launch? {
        logSuPathDiagnostics()
        val candidates = launchStrategies("id", includeNamespaceModes = false)
        val preferred = selectedStrategy?.let { name -> candidates.firstOrNull { it.name == name } }
        val ordered = (listOfNotNull(preferred) + candidates).distinctBy { it.name }

        for (candidate in ordered) {
            val result = executeCandidate(candidate, null, timeoutMs)
            val output = (result.stdout + " " + result.stderr).trim().take(260)
            Logger.log(
                "Root 探测 [${candidate.name}] => exit=${result.exitCode}, " +
                    "timedOut=${result.timedOut}, stdout=${result.stdout.trim().take(140)}, " +
                    "stderr=${result.stderr.trim().take(140)}"
            )
            if (isUidZero(result)) {
                selectedStrategy = candidate.name
                Logger.log("Root 已确认 UID 0，采用入口：${candidate.name}")
                return candidate
            }
            if (output.isNotBlank()) {
                Logger.log("Root 入口未通过 UID 0 验证 [${candidate.name}]：$output")
            }
        }

        selectedStrategy = null
        return null
    }

    /**
     * Probe files/bdp rather than launchcache: Douyin may create launchcache
     * only after the first mini-game starts.
     */
    private fun targetAccessProbe(): String {
        val dir = shellQuote(Config.BDP_DIR)
        return """
            id
            if [ -d $dir ] && [ -r $dir ] && [ -x $dir ] &&
               ls -la $dir >/dev/null 2>&1; then
                echo __SCOUT_BDP_ACCESS_OK__
            else
                echo __SCOUT_BDP_ACCESS_FAILED__
            fi
        """.trimIndent()
    }

    private fun resolveTargetStrategy(
        timeoutMs: Long = Config.CMD_TIMEOUT_MS
    ): Launch? {
        val candidates = launchStrategies(targetAccessProbe())
        val preferred = selectedStrategy?.let { name ->
            candidates.firstOrNull { it.name == name }
        }
        val ordered = (listOfNotNull(preferred) + candidates).distinctBy { it.name }

        for (candidate in ordered) {
            val result = executeCandidate(candidate, null, timeoutMs)
            val uidZero = isUidZero(result)
            val accessible = result.stdout.contains("__SCOUT_BDP_ACCESS_OK__")
            Logger.log(
                "BDP 策略探测 [\${candidate.name}] => exit=\${result.exitCode}, " +
                    "timedOut=\${result.timedOut}, uid0=$uidZero, accessible=$accessible, " +
                    "stdout=\${result.stdout.trim().take(180)}, " +
                    "stderr=\${result.stderr.trim().take(180)}"
            )
            if (uidZero && accessible) {
                selectedStrategy = candidate.name
                Logger.log("Root UID 0 与 BDP 目录访问均已确认，采用：\${candidate.name}")
                return candidate
            }
        }
        Logger.log(
            "Root UID 0 或 BDP 目录访问未通过；已尝试当前 namespace、" +
                "KernelSU -M 和 nsenter PID 1 namespace。"
        )
        return null
    }

    fun checkRoot(timeoutMs: Long = Config.CMD_TIMEOUT_MS): RootResult =
        run("id", timeoutMs)

    fun run(
        command: String,
        timeoutMs: Long = Config.CMD_TIMEOUT_MS,
        requireDouyinBdp: Boolean = false
    ): RootResult {
        val chosen = if (requireDouyinBdp) {
            resolveTargetStrategy(timeoutMs)
        } else {
            resolveRootStrategy(timeoutMs)
        } ?: return RootResult(
            if (requireDouyinBdp) 78 else 126,
            "",
            if (requireDouyinBdp) {
                "UID 0 或 BDP 目录访问验证失败；当前命名空间策略均未通过探测。"
            } else {
                "所有兼容 su 入口均未通过 UID 0 验证；详见逐入口诊断日志。"
            },
            false
        )
        val actual = launchStrategies(
            command,
            includeNamespaceModes = requireDouyinBdp
        ).firstOrNull { it.name == chosen.name }
            ?: return RootResult(127, "", "Root 入口配置丢失：\${chosen.name}", false)
        // A file permission error must not invalidate an already verified su entry.
        return executeCandidate(actual, null, timeoutMs)
    }

    fun runScript(
        script: String,
        args: List<String>,
        timeoutMs: Long = Config.CMD_TIMEOUT_MS,
        requireDouyinBdp: Boolean = false
    ): RootResult {
        val shellArgs = args.joinToString(" ") { shellQuote(it) }
        val command = if (shellArgs.isBlank()) {
            "/system/bin/sh -s"
        } else {
            "/system/bin/sh -s -- " + shellArgs
        }
        val chosen = if (requireDouyinBdp) {
            resolveTargetStrategy(timeoutMs)
        } else {
            resolveRootStrategy(timeoutMs)
        } ?: return RootResult(
            if (requireDouyinBdp) 78 else 126,
            "",
            if (requireDouyinBdp) {
                "UID 0 或 BDP 目录访问验证失败；已取消脚本执行。"
            } else {
                "所有兼容 su 入口均未通过 UID 0 验证；已取消脚本执行。"
            },
            false
        )
        val actual = launchStrategies(
            command,
            includeNamespaceModes = requireDouyinBdp
        ).firstOrNull { it.name == chosen.name }
            ?: return RootResult(127, "", "Root 入口配置丢失：\${chosen.name}", false)
        // stdin is inherited through su/nsenter; run only after the read-only probe.
        return executeCandidate(actual, script, timeoutMs)
    }

    /**
     * Read-only diagnostics under the app UID. These results are never
     * interpreted as Root and do not inspect Douyin's private cache.
     */
    fun logEnvironmentDiagnostics(appUid: Int, packageName: String) {
        Logger.log("Root 环境诊断（以下命令以应用普通 UID 运行，不代表 Root）：")
        Logger.log("应用 package=$packageName，UID=$appUid")
        Logger.log("环境：PATH=${System.getenv("PATH") ?: "(empty)"}")

        val script = """
            echo "shell_id=$(id 2>&1)"
            echo "sdk=$(getprop ro.build.version.sdk 2>/dev/null)"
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

        Logger.log("Root 探测包含历史 su 入口、完整 PATH、shell exec wrapper；访问 BDP 时额外尝试 KernelSU -M 与 nsenter -t 1 -m。UID 0 和 BDP 目录访问分别验证。")
        Logger.log("不会创建或复制 su，也不会在 UID 0 验证前扫描或导出抖音目录。")
    }

    private fun executeCandidate(
        candidate: Launch,
        stdinText: String?,
        timeoutMs: Long
    ): RootResult {
        val process = try {
            ProcessBuilder(candidate.argv).redirectErrorStream(false).start()
        } catch (error: Exception) {
            return RootResult(127, "", error.message ?: error.javaClass.simpleName, false)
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
