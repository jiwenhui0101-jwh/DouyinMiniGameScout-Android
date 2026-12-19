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
        val result = RootShell.runScript(script, listOf(appId, mtime.toString()), Config.EXPORT_TIMEOUT_MS, requireDouyinBdp = true)

        if (result.stderr.isNotBlank()) Logger.log("导出命令 stderr 原文：\n" + result.stderr.trim())
        if (result.timedOut) Logger.log("导出超时：90 秒命令已终止；可能留下部分导出文件。")

        var outputDir = ""
        val pathRecords = JSONArray()
        val findHits = JSONArray()
        val errors = JSONArray()

        result.stdout.lineSequence().forEach { line ->
            when {
                line.startsWith("OUTPUT|") -> outputDir = line.removePrefix("OUTPUT|").trim()
                line.startsWith("PATH|") -> {
                    val fields = line.split("|", limit = 3)
                    if (fields.size == 3) {
                        pathRecords.put(JSONObject().put("path", fields[1]).put("exists", fields[2] == "1"))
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

        var manifestWritten = false
        if (outputDir.isNotBlank()) {
            when {
                outputDir.startsWith("/storage/emulated/0/Download/") ->
                    Logger.log("主下载路径不可用，已 fallback 到 /storage/emulated/0/Download。")
                outputDir.startsWith("/data/media/0/Download/") ->
                    Logger.log("前两个下载路径不可用，已 fallback 到 /data/media/0/Download。")
                else -> Logger.log("导出目录：" + outputDir)
            }

            val manifest = JSONObject()
                .put("appid", appId)
                .put("mtime", mtime)
                .put("output_dir", outputDir)
                .put("candidate_paths", pathRecords)
                .put("find_hits", findHits)
                .put("errors", errors)
                .put("exit_code", result.exitCode)
                .put("timed_out", result.timedOut)

            val writeScript = "OUT=\$1\nJSON=\$2\nprintf '%s' \"\$JSON\" > \"\$OUT/manifest.json\"\n"
            val writeManifest = RootShell.runScript(writeScript, listOf(outputDir, manifest.toString()), Config.CMD_TIMEOUT_MS, requireDouyinBdp = true)
            if (!writeManifest.success) {
                Logger.log("manifest.json 写入失败：exit=" + writeManifest.exitCode +
                    " timedOut=" + writeManifest.timedOut + " stderr=" + writeManifest.stderr)
            } else {
                manifestWritten = true
                Logger.log("manifest.json 已写入。")
            }
        } else {
            Logger.log("导出脚本没有返回输出目录。exit=" + result.exitCode + " timedOut=" + result.timedOut)
        }

        val success = result.success && outputDir.isNotBlank() && manifestWritten
        if (success) Logger.log("AppID=$appId 导出完成：" + outputDir)
        else Logger.log("AppID=$appId 导出未完整成功，请检查以上 stderr 和错误记录。")
        return ExportOutcome(success, appId, outputDir, result.timedOut)
    }
}
