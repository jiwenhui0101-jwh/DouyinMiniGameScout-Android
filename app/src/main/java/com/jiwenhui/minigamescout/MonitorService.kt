package com.jiwenhui.minigamescout

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Process

private data class PendingApp(
    val mtime: Long,
    val detectTime: Long,
    val attempts: Int = 0
)

class MonitorService : Service() {
    private var workerThread: HandlerThread? = null
    private var workerHandler: Handler? = null
    private var started = false
    private var baselineReady = false
    private val lastSeenMtime = LinkedHashMap<String, Long>()
    private val lastExportedMtime = LinkedHashMap<String, Long>()
    private val pending = LinkedHashMap<String, PendingApp>()

    @Volatile private var recentAppId = "—"
    @Volatile private var recentOutputDir = "—"
    @Volatile private var rootState = "检查中"

    private val pollTask = object : Runnable {
        override fun run() {
            pollOnce()
            workerHandler?.postDelayed(this, Config.POLL_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        Logger.initialize(this)
        createNotificationChannel()
        startAsForeground()
        Logger.log("前台监控服务已创建。")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!started) {
            started = true
            startWorker()
        }
        return START_STICKY
    }

    private fun startAsForeground() {
        val notification = buildNotification("正在初始化 Root 与缓存目录扫描")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                Config.NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(Config.NOTIFICATION_ID, notification)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                Config.NOTIFICATION_CHANNEL_ID,
                "小游戏缓存监控",
                NotificationManager.IMPORTANCE_LOW
            )
            channel.description = "显示 Root 监控状态和最近识别到的小游戏 AppID"
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, Config.NOTIFICATION_CHANNEL_ID)
        } else {
            Notification.Builder(this)
        }
        return builder
            .setSmallIcon(android.R.drawable.ic_menu_search)
            .setContentTitle("DouyinMiniGameScout 正在监控")
            .setContentText(text)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun updateNotification() {
        val summary = "Root=$rootState · AppID=$recentAppId"
        getSystemService(NotificationManager::class.java)
            .notify(Config.NOTIFICATION_ID, buildNotification(summary))
        publishStatus("监控中")
    }

    private fun startWorker() {
        val thread = HandlerThread("DouyinMiniGameScout-Monitor", Process.THREAD_PRIORITY_BACKGROUND)
        thread.start()
        workerThread = thread
        val handler = Handler(thread.looper)
        workerHandler = handler
        handler.post {
            runRootDiagnostics()
            val initial = scanLaunchCache()
            if (initial != null) {
                lastSeenMtime.clear()
                lastSeenMtime.putAll(initial)
                baselineReady = true
                Logger.log("基线扫描完成：发现 ${initial.size} 个合法 AppID；第一轮只记录，不导出。")
            } else {
                Logger.log("基线扫描失败；后续轮询会继续尝试建立基线。")
            }
            updateNotification()
            handler.postDelayed(pollTask, Config.POLL_MS)
        }
    }

    private fun runRootDiagnostics() {
        val id = RootShell.run("id", Config.CMD_TIMEOUT_MS)
        logCommandResult("su -c 'id'", id)
        rootState = if (id.success && id.stdout.contains("uid=0")) "已授权 UID 0" else "未确认 UID 0"

        val selinux = RootShell.run("getenforce", Config.CMD_TIMEOUT_MS)
        logCommandResult("getenforce", selinux)

        val directory = RootShell.run(
            "ls -ld " + RootShell.shellQuote(Config.LAUNCH_DIR),
            Config.CMD_TIMEOUT_MS
        )
        logCommandResult("ls -ld " + Config.LAUNCH_DIR, directory)
        if (directory.exitCode != 0 || directory.stdout.contains("No such file")) {
            Logger.log("目录不存在或不可访问：" + Config.LAUNCH_DIR)
        }
    }

    private fun logCommandResult(name: String, result: RootResult) {
        Logger.log(
            "$name => exit=${result.exitCode}, timedOut=${result.timedOut}, stdout=${result.stdout.trim()}, stderr=${result.stderr.trim()}"
        )
    }

    private fun scanLaunchCache(): Map<String, Long>? {
        val command = """
            d=${RootShell.shellQuote(Config.LAUNCH_DIR)}
            if [ ! -d "${'
                [ -d "${'$'}x" ] || continue
                printf "%s|%s\n" "${'$'}(basename "${'$'}x")" "${'$'}(stat -c %Y "${'$'}x" 2>/dev/null)"
            done
        """.trimIndent()
        val result = RootShell.run(command, Config.CMD_TIMEOUT_MS)

        if (result.timedOut || result.exitCode != 0) {
            Logger.log(
                "launchcache 扫描失败：exit=${result.exitCode} timedOut=${result.timedOut} stdout=${result.stdout.trim()} stderr=${result.stderr.trim()}"
            )
            if (result.stderr.contains("Permission denied") || result.stderr.contains("No such file")) {
                Logger.log("Root 访问 launchcache 失败，具体错误：" + result.stderr.trim())
            }
            return null
        }

        val snapshot = LinkedHashMap<String, Long>()
        result.stdout.lineSequence().forEach { raw ->
            val line = raw.trim()
            if (line.isEmpty()) return@forEach
            val parts = line.split("|", limit = 2)
            if (parts.size != 2 || !parts[0].startsWith("appid_")) {
                Logger.log("丢弃异常扫描行：" + line)
                return@forEach
            }
            val appId = parts[0].removePrefix("appid_")
            if (!Regex(Config.APPID_PATTERN).matches(appId)) {
                Logger.log("丢弃非法 AppID：" + appId)
                return@forEach
            }
            val mtime = parts[1].toLongOrNull()
            if (mtime == null) {
                Logger.log("丢弃无效 mtime：AppID=$appId，原始值=${parts[1]}")
                return@forEach
            }
            snapshot[appId] = mtime
        }
        return snapshot
    }

    private fun pollOnce() {
        val current = scanLaunchCache()
        if (current == null) {
            updateNotification()
            return
        }

        if (!baselineReady) {
            lastSeenMtime.clear()
            lastSeenMtime.putAll(current)
            baselineReady = true
            Logger.log("基线重新建立：发现 ${current.size} 个 AppID；本轮不导出。")
            updateNotification()
            return
        }

        val now = System.currentTimeMillis()
        for ((appId, mtime) in current) {
            val previous = lastSeenMtime[appId]
            if (previous == null || mtime > previous) {
                val lastExported = lastExportedMtime[appId] ?: Long.MIN_VALUE
                if (mtime > lastExported) {
                    pending[appId] = PendingApp(mtime, now)
                    recentAppId = appId
                    Logger.log(
                        if (previous == null) "发现新 AppID=$appId，进入 2 秒去抖。"
                        else "AppID=$appId mtime 增大：$previous -> $mtime，进入 2 秒去抖。"
                    )
                }
                lastSeenMtime[appId] = mtime
            } else if (mtime < previous) {
                Logger.log("AppID=$appId 的目录 mtime 回退：$previous -> $mtime；忽略本次回退。")
            }
        }

        val iterator = pending.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val appId = entry.key
            val item = entry.value
            val currentMtime = current[appId]

            if (currentMtime == null) {
                Logger.log("待导出的 AppID=$appId 已从 launchcache 消失，取消本次导出。")
                iterator.remove()
                continue
            }
            if (currentMtime != item.mtime) {
                entry.setValue(PendingApp(currentMtime, now, item.attempts))
                Logger.log("AppID=$appId 在去抖期间继续变化，重置 2 秒计时。")
                continue
            }
            if (now - item.detectTime < Config.DEBOUNCE_MS) continue
            val lastExported = lastExportedMtime[appId] ?: Long.MIN_VALUE
            if (item.mtime <= lastExported) {
                iterator.remove()
                continue
            }

            val outcome = Exporter.export(this, appId, item.mtime)
            if (outcome.success) {
                lastExportedMtime[appId] = item.mtime
                recentOutputDir = outcome.outputDir
                iterator.remove()
                Logger.log("AppID=$appId 本次导出成功；记录 lastExportedMtime=${item.mtime}。")
            } else if (item.attempts < 2) {
                entry.setValue(PendingApp(item.mtime, now, item.attempts + 1))
                Logger.log("AppID=$appId 导出失败，稍后重试（第 ${item.attempts + 2} 次尝试）。")
            } else {
                iterator.remove()
                Logger.log("AppID=$appId 已重试 3 次仍失败，停止自动重试。")
            }
        }
        updateNotification()
    }

    private fun publishStatus(monitorState: String) {
        val intent = Intent(ACTION_STATUS).setPackage(packageName)
            .putExtra(EXTRA_ROOT, rootState)
            .putExtra(EXTRA_MONITOR, monitorState)
            .putExtra(EXTRA_APPID, recentAppId)
            .putExtra(EXTRA_OUTPUT, recentOutputDir)
        sendBroadcast(intent)
    }

    override fun onDestroy() {
        workerHandler?.removeCallbacksAndMessages(null)
        workerThread?.quitSafely()
        workerHandler = null
        workerThread = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        Logger.log("监控已停止，轮询 Handler 已取消，前台通知已移除。")
        publishStatus("已停止")
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_STATUS = "com.jiwenhui.minigamescout.MONITOR_STATUS"
        const val EXTRA_ROOT = "root_state"
        const val EXTRA_MONITOR = "monitor_state"
        const val EXTRA_APPID = "recent_appid"
        const val EXTRA_OUTPUT = "recent_output"
    }
}
}d" ]; then
                echo "launchcache directory missing or inaccessible: ${'
                [ -d "${'$'}x" ] || continue
                printf "%s|%s\n" "${'$'}(basename "${'$'}x")" "${'$'}(stat -c %Y "${'$'}x" 2>/dev/null)"
            done
        """.trimIndent()
        val result = RootShell.run(command, Config.CMD_TIMEOUT_MS)

        if (result.timedOut || result.exitCode != 0) {
            Logger.log(
                "launchcache 扫描失败：exit=${result.exitCode} timedOut=${result.timedOut} stdout=${result.stdout.trim()} stderr=${result.stderr.trim()}"
            )
            if (result.stderr.contains("Permission denied") || result.stderr.contains("No such file")) {
                Logger.log("Root 访问 launchcache 失败，具体错误：" + result.stderr.trim())
            }
            return null
        }

        val snapshot = LinkedHashMap<String, Long>()
        result.stdout.lineSequence().forEach { raw ->
            val line = raw.trim()
            if (line.isEmpty()) return@forEach
            val parts = line.split("|", limit = 2)
            if (parts.size != 2 || !parts[0].startsWith("appid_")) {
                Logger.log("丢弃异常扫描行：" + line)
                return@forEach
            }
            val appId = parts[0].removePrefix("appid_")
            if (!Regex(Config.APPID_PATTERN).matches(appId)) {
                Logger.log("丢弃非法 AppID：" + appId)
                return@forEach
            }
            val mtime = parts[1].toLongOrNull()
            if (mtime == null) {
                Logger.log("丢弃无效 mtime：AppID=$appId，原始值=${parts[1]}")
                return@forEach
            }
            snapshot[appId] = mtime
        }
        return snapshot
    }

    private fun pollOnce() {
        val current = scanLaunchCache()
        if (current == null) {
            updateNotification()
            return
        }

        if (!baselineReady) {
            lastSeenMtime.clear()
            lastSeenMtime.putAll(current)
            baselineReady = true
            Logger.log("基线重新建立：发现 ${current.size} 个 AppID；本轮不导出。")
            updateNotification()
            return
        }

        val now = System.currentTimeMillis()
        for ((appId, mtime) in current) {
            val previous = lastSeenMtime[appId]
            if (previous == null || mtime > previous) {
                val lastExported = lastExportedMtime[appId] ?: Long.MIN_VALUE
                if (mtime > lastExported) {
                    pending[appId] = PendingApp(mtime, now)
                    recentAppId = appId
                    Logger.log(
                        if (previous == null) "发现新 AppID=$appId，进入 2 秒去抖。"
                        else "AppID=$appId mtime 增大：$previous -> $mtime，进入 2 秒去抖。"
                    )
                }
                lastSeenMtime[appId] = mtime
            } else if (mtime < previous) {
                Logger.log("AppID=$appId 的目录 mtime 回退：$previous -> $mtime；忽略本次回退。")
            }
        }

        val iterator = pending.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val appId = entry.key
            val item = entry.value
            val currentMtime = current[appId]

            if (currentMtime == null) {
                Logger.log("待导出的 AppID=$appId 已从 launchcache 消失，取消本次导出。")
                iterator.remove()
                continue
            }
            if (currentMtime != item.mtime) {
                entry.setValue(PendingApp(currentMtime, now, item.attempts))
                Logger.log("AppID=$appId 在去抖期间继续变化，重置 2 秒计时。")
                continue
            }
            if (now - item.detectTime < Config.DEBOUNCE_MS) continue
            val lastExported = lastExportedMtime[appId] ?: Long.MIN_VALUE
            if (item.mtime <= lastExported) {
                iterator.remove()
                continue
            }

            val outcome = Exporter.export(this, appId, item.mtime)
            if (outcome.success) {
                lastExportedMtime[appId] = item.mtime
                recentOutputDir = outcome.outputDir
                iterator.remove()
                Logger.log("AppID=$appId 本次导出成功；记录 lastExportedMtime=${item.mtime}。")
            } else if (item.attempts < 2) {
                entry.setValue(PendingApp(item.mtime, now, item.attempts + 1))
                Logger.log("AppID=$appId 导出失败，稍后重试（第 ${item.attempts + 2} 次尝试）。")
            } else {
                iterator.remove()
                Logger.log("AppID=$appId 已重试 3 次仍失败，停止自动重试。")
            }
        }
        updateNotification()
    }

    private fun publishStatus(monitorState: String) {
        val intent = Intent(ACTION_STATUS).setPackage(packageName)
            .putExtra(EXTRA_ROOT, rootState)
            .putExtra(EXTRA_MONITOR, monitorState)
            .putExtra(EXTRA_APPID, recentAppId)
            .putExtra(EXTRA_OUTPUT, recentOutputDir)
        sendBroadcast(intent)
    }

    override fun onDestroy() {
        workerHandler?.removeCallbacksAndMessages(null)
        workerThread?.quitSafely()
        workerHandler = null
        workerThread = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        Logger.log("监控已停止，轮询 Handler 已取消，前台通知已移除。")
        publishStatus("已停止")
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_STATUS = "com.jiwenhui.minigamescout.MONITOR_STATUS"
        const val EXTRA_ROOT = "root_state"
        const val EXTRA_MONITOR = "monitor_state"
        const val EXTRA_APPID = "recent_appid"
        const val EXTRA_OUTPUT = "recent_output"
    }
}
}d" >&2
                exit 2
            fi
            for x in "${'
                [ -d "${'$'}x" ] || continue
                printf "%s|%s\n" "${'$'}(basename "${'$'}x")" "${'$'}(stat -c %Y "${'$'}x" 2>/dev/null)"
            done
        """.trimIndent()
        val result = RootShell.run(command, Config.CMD_TIMEOUT_MS)

        if (result.timedOut || result.exitCode != 0) {
            Logger.log(
                "launchcache 扫描失败：exit=${result.exitCode} timedOut=${result.timedOut} stdout=${result.stdout.trim()} stderr=${result.stderr.trim()}"
            )
            if (result.stderr.contains("Permission denied") || result.stderr.contains("No such file")) {
                Logger.log("Root 访问 launchcache 失败，具体错误：" + result.stderr.trim())
            }
            return null
        }

        val snapshot = LinkedHashMap<String, Long>()
        result.stdout.lineSequence().forEach { raw ->
            val line = raw.trim()
            if (line.isEmpty()) return@forEach
            val parts = line.split("|", limit = 2)
            if (parts.size != 2 || !parts[0].startsWith("appid_")) {
                Logger.log("丢弃异常扫描行：" + line)
                return@forEach
            }
            val appId = parts[0].removePrefix("appid_")
            if (!Regex(Config.APPID_PATTERN).matches(appId)) {
                Logger.log("丢弃非法 AppID：" + appId)
                return@forEach
            }
            val mtime = parts[1].toLongOrNull()
            if (mtime == null) {
                Logger.log("丢弃无效 mtime：AppID=$appId，原始值=${parts[1]}")
                return@forEach
            }
            snapshot[appId] = mtime
        }
        return snapshot
    }

    private fun pollOnce() {
        val current = scanLaunchCache()
        if (current == null) {
            updateNotification()
            return
        }

        if (!baselineReady) {
            lastSeenMtime.clear()
            lastSeenMtime.putAll(current)
            baselineReady = true
            Logger.log("基线重新建立：发现 ${current.size} 个 AppID；本轮不导出。")
            updateNotification()
            return
        }

        val now = System.currentTimeMillis()
        for ((appId, mtime) in current) {
            val previous = lastSeenMtime[appId]
            if (previous == null || mtime > previous) {
                val lastExported = lastExportedMtime[appId] ?: Long.MIN_VALUE
                if (mtime > lastExported) {
                    pending[appId] = PendingApp(mtime, now)
                    recentAppId = appId
                    Logger.log(
                        if (previous == null) "发现新 AppID=$appId，进入 2 秒去抖。"
                        else "AppID=$appId mtime 增大：$previous -> $mtime，进入 2 秒去抖。"
                    )
                }
                lastSeenMtime[appId] = mtime
            } else if (mtime < previous) {
                Logger.log("AppID=$appId 的目录 mtime 回退：$previous -> $mtime；忽略本次回退。")
            }
        }

        val iterator = pending.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val appId = entry.key
            val item = entry.value
            val currentMtime = current[appId]

            if (currentMtime == null) {
                Logger.log("待导出的 AppID=$appId 已从 launchcache 消失，取消本次导出。")
                iterator.remove()
                continue
            }
            if (currentMtime != item.mtime) {
                entry.setValue(PendingApp(currentMtime, now, item.attempts))
                Logger.log("AppID=$appId 在去抖期间继续变化，重置 2 秒计时。")
                continue
            }
            if (now - item.detectTime < Config.DEBOUNCE_MS) continue
            val lastExported = lastExportedMtime[appId] ?: Long.MIN_VALUE
            if (item.mtime <= lastExported) {
                iterator.remove()
                continue
            }

            val outcome = Exporter.export(this, appId, item.mtime)
            if (outcome.success) {
                lastExportedMtime[appId] = item.mtime
                recentOutputDir = outcome.outputDir
                iterator.remove()
                Logger.log("AppID=$appId 本次导出成功；记录 lastExportedMtime=${item.mtime}。")
            } else if (item.attempts < 2) {
                entry.setValue(PendingApp(item.mtime, now, item.attempts + 1))
                Logger.log("AppID=$appId 导出失败，稍后重试（第 ${item.attempts + 2} 次尝试）。")
            } else {
                iterator.remove()
                Logger.log("AppID=$appId 已重试 3 次仍失败，停止自动重试。")
            }
        }
        updateNotification()
    }

    private fun publishStatus(monitorState: String) {
        val intent = Intent(ACTION_STATUS).setPackage(packageName)
            .putExtra(EXTRA_ROOT, rootState)
            .putExtra(EXTRA_MONITOR, monitorState)
            .putExtra(EXTRA_APPID, recentAppId)
            .putExtra(EXTRA_OUTPUT, recentOutputDir)
        sendBroadcast(intent)
    }

    override fun onDestroy() {
        workerHandler?.removeCallbacksAndMessages(null)
        workerThread?.quitSafely()
        workerHandler = null
        workerThread = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        Logger.log("监控已停止，轮询 Handler 已取消，前台通知已移除。")
        publishStatus("已停止")
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_STATUS = "com.jiwenhui.minigamescout.MONITOR_STATUS"
        const val EXTRA_ROOT = "root_state"
        const val EXTRA_MONITOR = "monitor_state"
        const val EXTRA_APPID = "recent_appid"
        const val EXTRA_OUTPUT = "recent_output"
    }
}
}d"/appid_*; do
                [ -d "${'$'}x" ] || continue
                printf "%s|%s\n" "${'$'}(basename "${'$'}x")" "${'$'}(stat -c %Y "${'$'}x" 2>/dev/null)"
            done
        """.trimIndent()
        val result = RootShell.run(command, Config.CMD_TIMEOUT_MS)

        if (result.timedOut || result.exitCode != 0) {
            Logger.log(
                "launchcache 扫描失败：exit=${result.exitCode} timedOut=${result.timedOut} stdout=${result.stdout.trim()} stderr=${result.stderr.trim()}"
            )
            if (result.stderr.contains("Permission denied") || result.stderr.contains("No such file")) {
                Logger.log("Root 访问 launchcache 失败，具体错误：" + result.stderr.trim())
            }
            return null
        }

        val snapshot = LinkedHashMap<String, Long>()
        result.stdout.lineSequence().forEach { raw ->
            val line = raw.trim()
            if (line.isEmpty()) return@forEach
            val parts = line.split("|", limit = 2)
            if (parts.size != 2 || !parts[0].startsWith("appid_")) {
                Logger.log("丢弃异常扫描行：" + line)
                return@forEach
            }
            val appId = parts[0].removePrefix("appid_")
            if (!Regex(Config.APPID_PATTERN).matches(appId)) {
                Logger.log("丢弃非法 AppID：" + appId)
                return@forEach
            }
            val mtime = parts[1].toLongOrNull()
            if (mtime == null) {
                Logger.log("丢弃无效 mtime：AppID=$appId，原始值=${parts[1]}")
                return@forEach
            }
            snapshot[appId] = mtime
        }
        return snapshot
    }

    private fun pollOnce() {
        val current = scanLaunchCache()
        if (current == null) {
            updateNotification()
            return
        }

        if (!baselineReady) {
            lastSeenMtime.clear()
            lastSeenMtime.putAll(current)
            baselineReady = true
            Logger.log("基线重新建立：发现 ${current.size} 个 AppID；本轮不导出。")
            updateNotification()
            return
        }

        val now = System.currentTimeMillis()
        for ((appId, mtime) in current) {
            val previous = lastSeenMtime[appId]
            if (previous == null || mtime > previous) {
                val lastExported = lastExportedMtime[appId] ?: Long.MIN_VALUE
                if (mtime > lastExported) {
                    pending[appId] = PendingApp(mtime, now)
                    recentAppId = appId
                    Logger.log(
                        if (previous == null) "发现新 AppID=$appId，进入 2 秒去抖。"
                        else "AppID=$appId mtime 增大：$previous -> $mtime，进入 2 秒去抖。"
                    )
                }
                lastSeenMtime[appId] = mtime
            } else if (mtime < previous) {
                Logger.log("AppID=$appId 的目录 mtime 回退：$previous -> $mtime；忽略本次回退。")
            }
        }

        val iterator = pending.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val appId = entry.key
            val item = entry.value
            val currentMtime = current[appId]

            if (currentMtime == null) {
                Logger.log("待导出的 AppID=$appId 已从 launchcache 消失，取消本次导出。")
                iterator.remove()
                continue
            }
            if (currentMtime != item.mtime) {
                entry.setValue(PendingApp(currentMtime, now, item.attempts))
                Logger.log("AppID=$appId 在去抖期间继续变化，重置 2 秒计时。")
                continue
            }
            if (now - item.detectTime < Config.DEBOUNCE_MS) continue
            val lastExported = lastExportedMtime[appId] ?: Long.MIN_VALUE
            if (item.mtime <= lastExported) {
                iterator.remove()
                continue
            }

            val outcome = Exporter.export(this, appId, item.mtime)
            if (outcome.success) {
                lastExportedMtime[appId] = item.mtime
                recentOutputDir = outcome.outputDir
                iterator.remove()
                Logger.log("AppID=$appId 本次导出成功；记录 lastExportedMtime=${item.mtime}。")
            } else if (item.attempts < 2) {
                entry.setValue(PendingApp(item.mtime, now, item.attempts + 1))
                Logger.log("AppID=$appId 导出失败，稍后重试（第 ${item.attempts + 2} 次尝试）。")
            } else {
                iterator.remove()
                Logger.log("AppID=$appId 已重试 3 次仍失败，停止自动重试。")
            }
        }
        updateNotification()
    }

    private fun publishStatus(monitorState: String) {
        val intent = Intent(ACTION_STATUS).setPackage(packageName)
            .putExtra(EXTRA_ROOT, rootState)
            .putExtra(EXTRA_MONITOR, monitorState)
            .putExtra(EXTRA_APPID, recentAppId)
            .putExtra(EXTRA_OUTPUT, recentOutputDir)
        sendBroadcast(intent)
    }

    override fun onDestroy() {
        workerHandler?.removeCallbacksAndMessages(null)
        workerThread?.quitSafely()
        workerHandler = null
        workerThread = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        Logger.log("监控已停止，轮询 Handler 已取消，前台通知已移除。")
        publishStatus("已停止")
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_STATUS = "com.jiwenhui.minigamescout.MONITOR_STATUS"
        const val EXTRA_ROOT = "root_state"
        const val EXTRA_MONITOR = "monitor_state"
        const val EXTRA_APPID = "recent_appid"
        const val EXTRA_OUTPUT = "recent_output"
    }
}
