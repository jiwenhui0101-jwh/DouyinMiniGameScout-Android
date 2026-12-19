package com.jiwenhui.minigamescout

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class ExportOutcome(
    val success: Boolean,
    val appId: String,
    val outputDir: String,
    val timedOut: Boolean
)

object Exporter {
    private val allowedOutputPrefixes = listOf(
        "/sdcard/Download/DouyinMiniGameCache/",
        "/storage/emulated/0/Download/DouyinMiniGameCache/",
        "/data/media/0/Download/DouyinMiniGameCache/"
    )

    fun export(context: Context, appId: String, mtime: Long): ExportOutcome {
        if (!Regex(Config.APPID_PATTERN).matches(appId)) {
            Logger.log("导出拒绝：非法 AppID：" + appId)
            return ExportOutcome(false, appId, "", false)
        }

        val script = try {
            context.assets.open("export_appid.sh").bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (error: Exception) {
            Logger.log("无法读取导出脚本：" + (error.message ?: error.javaClass.simpleName))
            return ExportOutcome(false, appId, "", false)
        }

        Logger.log("开始导出 AppID=$appId，launchcache mtime=$mtime")
        val result = RootShell.runScript(
            script,
            listOf(appId, mtime.toString()),
            Config.EXPORT_TIMEOUT_MS,
            requireDouyinBdp = true
        )

        if (result.stderr.isNotBlank()) Logger.log("导出命令 stderr 原文：\n" + result.stderr.trim())
        if (result.timedOut) Logger.log("导出超时：90 秒命令已终止；本次结果不会标记为成功。")

        var outputDir = ""
        var reportedSourceMtime: Long? = null
        var doneDir = ""
        var doneRecordSeen = false
        val pathRecords = JSONArray()
        val findHits = JSONArray()
        val errors = JSONArray()

        result.stdout.lineSequence().forEach { line ->
            when {
                line.startsWith("OUTPUT|") -> outputDir = line.removePrefix("OUTPUT|").trim()
                line.startsWith("SOURCE_MTIME|") -> {
                    reportedSourceMtime = line.removePrefix("SOURCE_MTIME|").trim().toLongOrNull()
                    if (reportedSourceMtime == null) {
                        errors.put("SOURCE_MTIME 记录格式无效：$line")
                        Logger.log("导出协议错误：$line")
                    }
                }
                line.startsWith("DONE|") -> {
                    doneRecordSeen = true
                    doneDir = line.removePrefix("DONE|").trim()
                }
                line.startsWith("PATH|") -> {
                    val fields = line.split("|", limit = 3)
                    if (fields.size == 3) {
                        pathRecords.put(JSONObject().put("path", fields[1]).put("exists", fields[2] == "1"))
                    } else {
                        errors.put("PATH 记录格式无效：$line")
                    }
                }
                line.startsWith("FIND|") -> findHits.put(line.removePrefix("FIND|"))
                line.startsWith("COPYERR|") -> {
                    val value = line.removePrefix("COPYERR|")
                    errors.put(value)
                    Logger.log("复制失败 stderr 原文：" + value)
                }
                line.startsWith("FINDERR|") -> {
                    val value = line.removePrefix("FINDERR|")
                    errors.put(value)
                    Logger.log("find 错误：" + value)
                }
                line.startsWith("ERROR|") -> {
                    val value = line.removePrefix("ERROR|")
                    errors.put(value)
                    Logger.log("导出错误：" + value)
                }
            }
        }

        if (result.stderr.isNotBlank()) errors.put(result.stderr.trim())
        if (result.timedOut) errors.put("命令超时：已终止执行，可能只完成部分复制。")
        if (result.exitCode != 0) errors.put("Root 命令退出码：" + result.exitCode)

        val safeOutputDir = outputDir.isNotBlank() &&
            allowedOutputPrefixes.any { outputDir.startsWith(it) }
        if (outputDir.isBlank()) {
            errors.put("导出脚本未返回 OUTPUT 记录。")
        } else if (!safeOutputDir) {
            errors.put("导出目录不在允许的 Download 路径内，拒绝写入 manifest：$outputDir")
        }

        if (reportedSourceMtime != mtime) {
            errors.put("SOURCE_MTIME 不匹配：期望 $mtime，实际 ${reportedSourceMtime ?: "缺失"}。")
        }
        if (!doneRecordSeen || doneDir != outputDir) {
            errors.put("DONE 记录缺失或目录不匹配：DONE=$doneDir，OUTPUT=$outputDir")
        }

        val protocolComplete = safeOutputDir &&
            reportedSourceMtime == mtime &&
            doneRecordSeen &&
            doneDir == outputDir

        if (safeOutputDir) {
            when {
                outputDir.startsWith("/storage/emulated/0/Download/") ->
                    Logger.log("主下载路径不可用，已 fallback 到 /storage/emulated/0/Download。")
                outputDir.startsWith("/data/media/0/Download/") ->
                    Logger.log("前两个下载路径不可用，已 fallback 到 /data/media/0/Download。")
                else -> Logger.log("导出目录：" + outputDir)
            }
        }

        val manifest = JSONObject()
            .put("appid", appId)
            .put("mtime", mtime)
            .put("reported_source_mtime", reportedSourceMtime ?: JSONObject.NULL)
            .put("output_dir", outputDir)
            .put("candidate_paths", pathRecords)
            .put("find_hits", findHits)
            .put("errors", errors)
            .put("exit_code", result.exitCode)
            .put("timed_out", result.timedOut)
            .put("protocol_complete", protocolComplete)

        var manifestWritten = false
        if (safeOutputDir) {
            val writeScript = """
                OUT="${'$'}1"
                JSON="${'$'}2"
                [ -d "${'$'}OUT" ] || exit 3
                TMP="${'$'}OUT/.manifest.json.tmp"
                printf '%s' "${'$'}JSON" > "${'$'}TMP" || exit 4
                mv "${'$'}TMP" "${'$'}OUT/manifest.json" || exit 5
                test -s "${'$'}OUT/manifest.json" || exit 6
                printf 'MANIFEST_OK|%s\n' "${'$'}OUT/manifest.json"
            """.trimIndent()
            val writeManifest = RootShell.runScript(
                writeScript,
                listOf(outputDir, manifest.toString()),
                Config.CMD_TIMEOUT_MS,
                requireDouyinBdp = true
            )
            val manifestRecord = writeManifest.stdout.lineSequence().any {
                it.trim() == "MANIFEST_OK|$outputDir/manifest.json"
            }
            manifestWritten = writeManifest.success && manifestRecord
            if (!manifestWritten) {
                Logger.log(
                    "manifest.json 写入验证失败：exit=${writeManifest.exitCode} " +
                        "timedOut=${writeManifest.timedOut} stdout=${writeManifest.stdout.trim()} " +
                        "stderr=${writeManifest.stderr.trim()}"
                )
            } else {
                Logger.log("manifest.json 已写入并通过文件存在性验证。")
            }
        } else {
            Logger.log("输出目录未通过安全检查，跳过 manifest 写入。")
        }

        val success = result.success &&
            protocolComplete &&
            errors.length() == 0 &&
            manifestWritten

        if (success) {
            Logger.log("AppID=$appId 导出完成并通过协议、源时间戳与 manifest 校验：" + outputDir)
        } else {
            Logger.log(
                "AppID=$appId 导出未完整成功：protocolComplete=$protocolComplete, " +
                    "manifestWritten=$manifestWritten, errors=${errors.length()}。"
            )
        }
        return ExportOutcome(success, appId, outputDir, result.timedOut)
    }
}
