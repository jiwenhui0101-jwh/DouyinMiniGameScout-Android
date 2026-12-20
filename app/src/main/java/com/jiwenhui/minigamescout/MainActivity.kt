package com.jiwenhui.minigamescout

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private lateinit var statusView: TextView
    private lateinit var logView: TextView
    private var rootState = "未检查"
    private var monitorState = "未启动"
    private var recentAppId = "—"
    private var recentOutput = "—"
    private var receiverRegistered = false

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != MonitorService.ACTION_STATUS) return
            rootState = intent.getStringExtra(MonitorService.EXTRA_ROOT) ?: rootState
            monitorState = intent.getStringExtra(MonitorService.EXTRA_MONITOR) ?: monitorState
            recentAppId = intent.getStringExtra(MonitorService.EXTRA_APPID) ?: recentAppId
            recentOutput = intent.getStringExtra(MonitorService.EXTRA_OUTPUT) ?: recentOutput
            renderStatus()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        Logger.initialize(this)
        buildUi()
        Logger.setUiListener { line ->
            runOnUiThread {
                logView.append(line + "\n")
                val parent = logView.parent
                if (parent is ScrollView) parent.post { parent.fullScroll(View.FOCUS_DOWN) }
            }
        }
        val history = Logger.readExisting()
        if (history.isNotBlank()) logView.text = history
        val packageInfo = try {
    @Suppress("DEPRECATION")
    packageManager.getPackageInfo(packageName, 0)
} catch (error: Exception) {
    Logger.log("读取安装包版本失败：" + (error.message ?: error.javaClass.simpleName))
    null
}
val versionName = packageInfo?.versionName ?: "unknown"
val versionCode = packageInfo?.longVersionCode ?: -1L
Logger.log("DouyinMiniGameScout $versionName（versionCode=$versionCode）已启动。")
Logger.log("版本信息直接读取自 Android 已安装 APK，不使用硬编码版本文字。")
        Logger.log("Root 探测恢复 0.4.x 历史 su 路径并枚举 PATH；UID 0 未确认时不会执行目录扫描或导出。")
        Logger.log("KernelSU 默认采用主动授权：不会因本应用调用 su 自动弹出授权框，需在管理器超级用户列表手动允许。")
        Logger.log("本工具不申请 INTERNET，不上传缓存；源目录只读，复制到 Download。")
        Logger.log("当前应用 UID=${Process.myUid()}，Android API=${Build.VERSION.SDK_INT}。")
        renderStatus()
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(12))
            setBackgroundColor(0xFFF4F6FA.toInt())
        }

        val title = TextView(this).apply {
            text = "小游戏资源与本地数据监测"
            textSize = 24f
            setTextColor(0xFF172033.toInt())
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(6))
        }
        root.addView(title, LinearLayout.LayoutParams(-1, -2))

        val intro = TextView(this).apply {
            text = "先请求 Root，再开始监控。除捕获小游戏缓存外，还会每 3 秒只读监测《我的快递人生》相关沙箱、WebView 本地存储和数据库候选文件的变化（路径、修改时间、大小）；不读取文件内容、不修改源数据、不上传信息。目标 AppID：" + Config.COURIER_GAME_APPID
            textSize = 13f
            setTextColor(0xFF536176.toInt())
            setPadding(0, 0, 0, dp(10))
        }
        root.addView(intro, LinearLayout.LayoutParams(-1, -2))

        statusView = TextView(this).apply {
            textSize = 14f
            setTextColor(0xFF174A83.toInt())
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setBackgroundColor(0xFFE5EEF9.toInt())
        }
        root.addView(statusView, LinearLayout.LayoutParams(-1, -2))

        addButton(root, "检查 Root 授权", ::requestRoot)
        addButton(root, "打开 KernelSU 管理器（手动授权）", ::openKernelSUManager)
        addButton(root, "开始缓存 + 本地数据监测", ::startMonitoring)
        addButton(root, "停止监控", ::stopMonitoring)
        addButton(root, "选择/查看导出目录", ::openExportDirectory)
        addButton(root, "加入电池优化白名单", ::requestBatteryWhitelist)

        val utilityRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val copyButton = Button(this).apply {
            text = "复制运行日志"
            isAllCaps = false
            setOnClickListener { copyLogs() }
        }
        utilityRow.addView(copyButton, LinearLayout.LayoutParams(0, -2, 1f))

        val clearButton = Button(this).apply {
            text = "清空运行日志"
            isAllCaps = false
            setOnClickListener { confirmClearLogs() }
        }
        utilityRow.addView(clearButton, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(utilityRow, LinearLayout.LayoutParams(-1, -2))

        val logTitle = TextView(this).apply {
            text = "运行日志（同时保存到 filesDir/monitor.log）"
            textSize = 14f
            setTextColor(0xFF172033.toInt())
            setPadding(0, dp(8), 0, dp(5))
        }
        root.addView(logTitle, LinearLayout.LayoutParams(-1, -2))

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            logView = TextView(this@MainActivity).apply {
                textSize = 11.5f
                setTextColor(0xFF263247.toInt())
                setPadding(dp(10), dp(9), dp(10), dp(9))
                setBackgroundColor(0xFFFFFFFF.toInt())
            }
            addView(logView)
        }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }

    private fun addButton(parent: LinearLayout, label: String, action: () -> Unit) {
        val button = Button(this).apply {
            text = label
            isAllCaps = false
            setOnClickListener { action() }
        }
        parent.addView(button, LinearLayout.LayoutParams(-1, -2))
    }

    private fun requestRoot() {
        rootState = "请求授权中"
        renderStatus()
        Logger.log("用户点击“请求 Root”，执行标准 Root UID 0 验证。")
        Logger.log("当前 package=$packageName，UID=${Process.myUid()}。")

        Thread({
            val id = RootShell.checkRoot(Config.CMD_TIMEOUT_MS)
            logRootResult("Root UID 0 验证", id)
            val granted = id.success && Regex("""(?:^|\s)uid=0(?:\(|\s|$)""")
                .containsMatchIn(id.stdout + "\n" + id.stderr)

            if (!granted) {
                RootShell.logEnvironmentDiagnostics(Process.myUid(), packageName)
                Logger.log("Root 未确认：已停止后续 getenforce、launchcache 检查；避免把 Root 探测失败伪装成目录不存在。")
                Logger.log("KernelSU 授权机制：不会自动弹出允许/拒绝窗口；请打开管理器，在“超级用户”中主动允许小游戏资源捕获（com.jiwenhui.minigamescout，UID " + Process.myUid() + "）。")
                runOnUiThread {
                    rootState = "等待 KernelSU 手动授权"
                    renderStatus()
                    Toast.makeText(
                        this,
                        "KernelSU 不会自动弹授权框，马上打开管理器，请在“超级用户”中允许本应用。",
                        Toast.LENGTH_LONG
                    ).show()
                    openKernelSUManager()
                }
                return@Thread
            }

            val selinux = RootShell.run("getenforce", Config.CMD_TIMEOUT_MS)
            logRootResult("getenforce（Root）", selinux)

            val listing = RootShell.run(
                "ls -ld " + RootShell.shellQuote(Config.BDP_DIR),
                Config.CMD_TIMEOUT_MS,
                requireDouyinBdp = true
            )
            logRootResult("BDP 目录访问（KernelSU mount-master 优先）", listing)
            if (!listing.success) {
                Logger.log("Root 已通过，但 BDP 目录访问探测失败；监控服务仍会单独验证并停止不安全扫描。")
            }

            runOnUiThread {
                rootState = "已授权 UID 0"
                renderStatus()
                Toast.makeText(this, "Root 授权成功，UID 0 已验证。", Toast.LENGTH_LONG).show()
            }
        }, "root-request").start()
    }

    private fun openKernelSUManager() {
        val managerPackages = listOf(
            "me.weishu.kernelsu",
            "com.rifsxd.ksunext",
            "me.weishu.kernelsu.pr"
        )
        for (managerPackage in managerPackages) {
            try {
                val launchIntent = packageManager.getLaunchIntentForPackage(managerPackage)
                if (launchIntent != null) {
                    launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(launchIntent)
                    Logger.log("已打开 KernelSU 管理器：$managerPackage。请进入“超级用户”，允许本应用。")
                    return
                }
            } catch (error: Exception) {
                Logger.log("尝试打开管理器 $managerPackage 失败：" +
                    (error.message ?: error.javaClass.simpleName))
            }
        }
        Logger.log("未找到受支持包名的 KernelSU 管理器。请手动打开已安装的 KernelSU/KernelSU Next 管理器。")
        Toast.makeText(
            this,
            "没有找到 KernelSU 管理器，请手动打开管理器并进入“超级用户”授权本应用。",
            Toast.LENGTH_LONG
        ).show()
    }

    private fun logRootResult(name: String, result: RootResult) {
        Logger.log(
            "$name => exit=${result.exitCode}, timedOut=${result.timedOut}, stdout=${result.stdout.trim()}, stderr=${result.stderr.trim()}"
        )
    }

    private fun startMonitoring() {
        if (rootState != "已授权 UID 0") {
            Toast.makeText(this, "请先点“请求 Root”，确认 UID 0。", Toast.LENGTH_LONG).show()
            requestRoot()
            return
        }

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATIONS)
            return
        }
        launchMonitorService()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_NOTIFICATIONS) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                Logger.log("POST_NOTIFICATIONS 已允许。")
            } else {
                Logger.log("POST_NOTIFICATIONS 未允许；系统仍可能在任务管理器中显示前台服务，通知栏显示会受限。")
            }
            launchMonitorService()
        }
    }

    private fun launchMonitorService() {
        val intent = Intent(this, MonitorService::class.java)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent)
            else startService(intent)
            monitorState = "启动中"
            renderStatus()
            Logger.log("已请求启动前台监控服务。")
        } catch (error: Exception) {
            Logger.log("启动监控服务失败：" + (error.message ?: error.javaClass.simpleName))
            Toast.makeText(this, "启动服务失败，请查看日志。", Toast.LENGTH_LONG).show()
        }
    }

    private fun stopMonitoring() {
        val stopped = stopService(Intent(this, MonitorService::class.java))
        monitorState = if (stopped) "正在停止" else "未运行"
        renderStatus()
        Logger.log("用户请求停止监控，stopService=$stopped。")
    }

    private fun openExportDirectory() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        try {
            startActivityForResult(intent, REQUEST_EXPORT_DIRECTORY)
        } catch (error: Exception) {
            Logger.log("无法打开系统目录选择器：" + (error.message ?: error.javaClass.simpleName))
            Toast.makeText(this, "无法打开系统文件夹选择器。", Toast.LENGTH_LONG).show()
        }
    }

    @Deprecated("Deprecated in Android API; retained for broad device compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_EXPORT_DIRECTORY || resultCode != RESULT_OK) return
        val treeUri = data?.data ?: return
        try {
            val flags = data.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            contentResolver.takePersistableUriPermission(treeUri, flags)
            Logger.log("已获得用户选择的文件夹访问授权：" + treeUri)
            Toast.makeText(this, "文件夹授权成功。", Toast.LENGTH_LONG).show()
        } catch (error: Exception) {
            Logger.log("保存文件夹授权失败：" + (error.message ?: error.javaClass.simpleName))
            Toast.makeText(this, "文件夹已选择，但授权保存失败。", Toast.LENGTH_LONG).show()
        }
    }

    private fun requestBatteryWhitelist() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            Toast.makeText(this, "当前 Android 版本不需要此设置。", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val power = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            if (power.isIgnoringBatteryOptimizations(packageName)) {
                Toast.makeText(this, "本应用已在电池优化白名单中。", Toast.LENGTH_SHORT).show()
                return
            }
            startActivity(
                Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:$packageName")
                )
            )
        } catch (error: Exception) {
            Logger.log("打开电池优化设置失败：" + (error.message ?: error.javaClass.simpleName))
            try {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            } catch (_: Exception) {
            }
        }
    }

    private fun confirmClearLogs() {
        AlertDialog.Builder(this)
            .setTitle("清空运行日志")
            .setMessage("将清空屏幕上显示的日志和内部 monitor.log 文件。不会删除已导出的小游戏缓存，也不会停止正在运行的监控服务。确定继续吗？")
            .setNegativeButton("取消", null)
            .setPositiveButton("清空") { _, _ ->
                Logger.clearLogs {
                    logView.text = ""
                    Logger.log("运行日志已由用户清空；从此条记录开始新的测试。")
                    Toast.makeText(this, "运行日志已清空。", Toast.LENGTH_SHORT).show()
                }
            }
            .show()
    }

    private fun copyLogs() {
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as? ClipboardManager
        if (clipboard == null) {
            Toast.makeText(this, "剪贴板不可用。", Toast.LENGTH_SHORT).show()
            return
        }
        clipboard.setPrimaryClip(ClipData.newPlainText("DouyinMiniGameScout log", logView.text.toString()))
        Toast.makeText(this, "日志已复制。", Toast.LENGTH_SHORT).show()
    }

    private fun renderStatus() {
        if (!::statusView.isInitialized) return
        statusView.text = "Root 状态：$rootState\n监控状态：$monitorState\n最近 AppID：$recentAppId\n最近输出目录：$recentOutput"
    }

    override fun onStart() {
        super.onStart()
        if (!receiverRegistered) {
            val filter = IntentFilter(MonitorService.ACTION_STATUS)
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(statusReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                registerReceiver(statusReceiver, filter)
            }
            receiverRegistered = true
        }
    }

    override fun onStop() {
        if (receiverRegistered) {
            unregisterReceiver(statusReceiver)
            receiverRegistered = false
        }
        super.onStop()
    }

    override fun onDestroy() {
        Logger.setUiListener(null)
        super.onDestroy()
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density + 0.5f).toInt()

    companion object {
        private const val REQUEST_NOTIFICATIONS = 7001
        private const val REQUEST_EXPORT_DIRECTORY = 7002
    }
}
