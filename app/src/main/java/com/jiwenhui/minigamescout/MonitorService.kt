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
    @Volatile private var started = false
    private var baselineReady = false
    private val lastSeenMtime = LinkedHashMap<String, Long>()
    private val lastExportedMtime = LinkedHashMap<String, Long>()
    private val pending = LinkedHashMap<String, PendingApp>()
    private var gameDataBaseline: Map<String, String>? = null

    @Volatile private var recentAppId = "—"
    @Volatile private var recentOutputDir = "—"
    @Volatile private var rootState = "检查中"

    private val pollTask = object : Runnable {
        override fun run() {
            try {
                pollOnce()
            } catch (error: Exception) {
                Logger.log("监控轮询异常：" + (error.message ?: error.javaClass.simpleName))
            } finally {
                if (started) workerHandler?.postDelayed(this, Config.POLL_MS)
            }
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
            startForeground(Config.NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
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
            if (!runRootDiagnostics()) {
                started = false
                Logger.log("Root 未确认，已阻止 launchcache 基线扫描、轮询和导出。")
                publishStatus("Root 未就绪")
                stopSelf()
                return@post
            }

            val initial = scanLaunchCache()
            if (initial != null) {
                lastSeenMtime.clear()
                lastSeenMtime.putAll(initial)
                baselineReady = true
                Logger.log("基线扫描完成：发现 ${initial.size} 个合法 AppID；第一轮只记录，不导出。")
            } else {
                Logger.log("基线扫描失败；后续轮询会继续尝试建立基线。")
            }
            val initialGameData = GameDataInspector.snapshot()
            if (initialGameData != null) {
                gameDataBaseline = initialGameData.files
                Logger.log(
                    "《我的快递人生》本地数据监测基线已建立：AppID=${Config.COURIER_GAME_APPID}，" +
                        "候选文件=${initialGameData.files.size}，可访问目录=${initialGameData.roots.size}。" +
                        "本功能只观察文件路径/时间/大小，不读取内容或修改源数据。"
                )
                if (initialGameData.roots.isNotEmpty()) {
                    Logger.log("已监测目录：" + initialGameData.roots.joinToString("；"))
                }
            } else {
                Logger.log("《我的快递人生》本地数据首轮扫描失败；后续轮询会重试。")
            }
            updateNotification()
            handler.postDelayed(pollTask, Config.POLL_MS)
        }
    }

    private fun runRootDiagnostics(): Boolean {
        val id = RootShell.checkRoot(Config.CMD_TIMEOUT_MS)
        logCommandResult("Root UID 0 验证", id)
        val granted = id.success && Regex("""(?:^|\s)uid=0(?:\(|\s|$)""")
            .containsMatchIn(id.stdout + "\n" + id.stderr)
        if (!granted) {
            rootState = "SU 入口未生效"
            RootShell.logEnvironmentDiagnostics(Process.myUid(), packageName)
            Logger.log("Root 未确认：不会继续调用 getenforce 或访问 launchcache。")
            return false
        }

        rootState = "已授权 UID 0"
        val selinux = RootShell.run("getenforce", Config.CMD_TIMEOUT_MS)
        logCommandResult("getenforce（Root）", selinux)

        val directory = RootShell.run("ls -ld " + RootShell.shellQuote(Config.BDP_DIR), Config.CMD_TIMEOUT_MS, requireDouyinBdp = true)
        logCommandResult("ls -ld " + Config.BDP_DIR, directory)
        if (!directory.success) {
            rootState = "Root已授权，BDP不可访问"
            Logger.log("Root UID 0 已确认，但 BDP 父目录访问探测失败；已停止扫描，避免反复以错误命名空间运行：" + Config.BDP_DIR)
            return false
        }
        return true
    }

    private fun logCommandResult(name: String, result: RootResult) {
        Logger.log("$name => exit=${result.exitCode}, timedOut=${result.timedOut}, stdout=${result.stdout.trim()}, stderr=${result.stderr.trim()}")
    }

    private fun scanLaunchCache(): Map<String, Long>? {
        val d = RootShell.shellQuote(Config.LAUNCH_DIR)
        val command = listOf(
            "d=$d",
            "if [ ! -d \"\$d\" ]; then",
            "  echo \"launchcache directory missing or inaccessible: \$d\" >&2",
            "  exit 2",
            "fi",
            "for x in \"\$d\"/appid_*; do",
            "  [ -d \"\$x\" ] || continue",
            "  name=\$(basename \"\$x\")",
            "  mtime=\$(find \"\$x\" -maxdepth 5 -print | xargs stat -c %Y 2>/dev/null | awk 'BEGIN { m=0 } \$1 > m { m=\$1 } END { print m }')",
            "  [ -n \"\$mtime\" ] && [ \"\$mtime\" -gt 0 ] || exit 4",
            "  printf '%s|%s\\n' \"\$name\" \"\$mtime\"",
            "done"
        ).joinToString("\n")

        val result = RootShell.run(command, Config.CMD_TIMEOUT_MS, requireDouyinBdp = true)
        if (!result.success) {
            Logger.log("launchcache 扫描失败：exit=${result.exitCode} timedOut=${result.timedOut} stdout=${result.stdout.trim()} stderr=${result.stderr.trim()}")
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

    private fun pollGameDataChanges() {
        val current = GameDataInspector.snapshot() ?: return
        val previous = gameDataBaseline
        if (previous == null) {
            gameDataBaseline = current.files
            Logger.log(
                "《我的快递人生》本地数据监测重新建立基线：候选文件=${current.files.size}，" +
                    "可访问目录=${current.roots.size}。"
            )
            if (current.roots.isNotEmpty()) {
                Logger.log("已监测目录：" + current.roots.joinToString("；"))
            }
            return
        }

        val added = current.files.keys.filter { it !in previous }
        val changed = current.files.keys.filter { it in previous && current.files[it] != previous[it] }
        val removed = previous.keys.filter { it !in current.files }
        if (added.isEmpty() && changed.isEmpty() && removed.isEmpty()) return

        Logger.log(
            "《我的快递人生》候选本地文件发生变化：新增=${added.size}，修改=${changed.size}，消失=${removed.size}。" +
                "这只是文件元数据变化，需结合游戏内操作确认是否为存档。"
        )
        (added + changed).take(20).forEach { path ->
            Logger.log("候选文件变化：${if (path in added) "新增" else "修改"} | $path | ${current.files[path]}")
        }
        removed.take(10).forEach { path -> Logger.log("候选文件消失：$path") }
        if (added.size + changed.size > 20 || removed.size > 10) {
            Logger.log("其余变化已汇总，避免运行日志过长。")
        }
        gameDataBaseline = current.files
    }

    private fun pollOnce() {
        pollGameDataChanges()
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
        started = false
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
