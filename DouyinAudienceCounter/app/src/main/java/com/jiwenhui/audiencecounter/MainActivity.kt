package com.jiwenhui.audiencecounter

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class MainActivity : Activity() {
    private lateinit var input: EditText
    private lateinit var status: TextView
    private lateinit var roomInfo: TextView
    private lateinit var count: TextView
    private lateinit var details: TextView
    private lateinit var signer: SignWebView
    private lateinit var client: DouyinAudienceClient
    private lateinit var islandButton: Button
    private var latestCount = "—"
    private var currentRoomTitle = "抖音直播"
    private var pendingOverlayPermission = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DiagnosticLog.info(this, "UI", "MainActivity created; overlay_permission=" + Settings.canDrawOverlays(this))
        window.statusBarColor = Color.rgb(16, 22, 32)
        window.navigationBarColor = Color.rgb(16, 22, 32)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(246, 248, 251))
            setPadding(dp(20), dp(18), dp(20), dp(12))
        }

        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(content, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        content.addView(text("抖音在线人数测试", 25f, Color.rgb(24, 34, 48), true))
        content.addView(text(
            "粘贴直播间分享文案、直播链接或数字 ID。无需 Root，也不需要修改抖音。",
            14f, Color.rgb(94, 105, 120), false
        ).apply { setPadding(0, dp(8), 0, dp(16)) })

        input = EditText(this).apply {
            hint = "复制抖音直播间分享内容，粘贴到这里"
            textSize = 14f
            minLines = 3
            maxLines = 5
            gravity = Gravity.TOP or Gravity.START
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setBackgroundColor(Color.WHITE)
        }
        content.addView(input, matchWidthWrap())

        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(12), 0, dp(18))
        }
        val startButton = Button(this).apply { text = "连接并获取人数" }
        val stopButton = Button(this).apply { text = "停止" }
        buttons.addView(startButton, LinearLayout.LayoutParams(0, dp(50), 1f).apply {
            marginEnd = dp(8)
        })
        buttons.addView(stopButton, LinearLayout.LayoutParams(0, dp(50), 1f))
        content.addView(buttons)

        islandButton = Button(this).apply {
            text = "开启独立悬浮灵动岛（可拖动）"
        }
        content.addView(islandButton, matchWidthWrap().apply {
            bottomMargin = dp(14)
        })

        status = text("状态：等待输入直播间", 14f, Color.rgb(45, 57, 72), false)
        status.setPadding(0, 0, 0, dp(12))
        content.addView(status)

        roomInfo = text("尚未识别直播间", 14f, Color.rgb(77, 88, 103), false)
        content.addView(roomInfo)

        val countCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(16))
            setBackgroundColor(Color.WHITE)
        }
        countCard.addView(text("实时在线人数（在线用户序列）", 13f, Color.rgb(104, 115, 129), false))
        count = text("—", 52f, Color.rgb(28, 104, 190), true).apply {
            setPadding(0, dp(8), 0, dp(2))
        }
        countCard.addView(count)
        countCard.addView(text("数据来源：WebcastRoomUserSeqMessage.total", 11f,
            Color.rgb(130, 140, 153), false))
        val cardParams = matchWidthWrap().apply {
            topMargin = dp(18)
            bottomMargin = dp(16)
        }
        content.addView(countCard, cardParams)

        content.addView(text("原始字段诊断", 16f, Color.rgb(30, 42, 57), true))
        details = text("连接成功后，这里会显示协议消息类型和字段。", 12f,
            Color.rgb(91, 102, 117), false).apply {
            setPadding(0, dp(8), 0, dp(14))
        }
        content.addView(details)

        val copyButton = Button(this).apply {
            text = "复制当前人数"
            setOnClickListener {
                val value = count.text.toString()
                if (value != "—") {
                    val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("在线人数", value))
                    status.text = "状态：人数已复制"
                }
            }
        }
        content.addView(copyButton, matchWidthWrap())

        val logButtons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, dp(14))
        }
        val copyLogButton = Button(this).apply {
            text = "复制诊断日志"
            setOnClickListener {
                val logText = DiagnosticLog.snapshot(this@MainActivity)
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("抖音在线人数诊断日志", logText))
                status.text = "状态：诊断日志已复制，请粘贴发送给宝宝"
                DiagnosticLog.info(this@MainActivity, "LOG_EXPORT", "diagnostic log copied to clipboard")
            }
        }
        val shareLogButton = Button(this).apply {
            text = "分享诊断日志"
            setOnClickListener {
                val logText = DiagnosticLog.snapshot(this@MainActivity)
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, "抖音在线人数诊断日志")
                    putExtra(Intent.EXTRA_TEXT, logText)
                }
                DiagnosticLog.info(this@MainActivity, "LOG_EXPORT", "diagnostic log share sheet opened")
                startActivity(Intent.createChooser(send, "分享诊断日志"))
            }
        }
        logButtons.addView(copyLogButton, LinearLayout.LayoutParams(0, dp(52), 1f).apply {
            marginEnd = dp(8)
        })
        logButtons.addView(shareLogButton, LinearLayout.LayoutParams(0, dp(52), 1f))
        content.addView(logButtons)

        signer = SignWebView(this).apply {
            alpha = 0f
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        root.addView(signer, LinearLayout.LayoutParams(dp(1), dp(1)))
        setContentView(root)

        client = DouyinAudienceClient(signer, object : DouyinAudienceClient.Listener {
            override fun onStatus(message: String) {
                DiagnosticLog.info(this@MainActivity, "UI_STATUS", message)
                status.text = "状态：$message"
            }

            override fun onRoom(title: String, liveId: String, roomId: String) {
                DiagnosticLog.info(this@MainActivity, "UI_ROOM", "title=" + title + "; live_id=" + liveId + "; room_id=" + roomId)
                currentRoomTitle = title
                roomInfo.text = "直播间：$title\nweb_rid：$liveId\nroom_id：$roomId"
                FloatingCounterService.update(applicationContext, latestCount, currentRoomTitle)
            }

            override fun onCount(countText: String, method: String, detailsText: String) {
                DiagnosticLog.info(this@MainActivity, "UI_COUNT", "count=" + countText + "; source=" + method)
                latestCount = countText
                count.text = countText
                details.text = "实时数据源：$method\n$detailsText\n\n人数取自在线用户序列消息；每次收到抖音推送都会刷新。"
                status.text = "状态：正在实时接收在线人数"
                FloatingCounterService.update(applicationContext, countText, currentRoomTitle)
            }

            override fun onError(message: String) {
                DiagnosticLog.warn(this@MainActivity, "UI_ERROR", message)
                status.text = "状态：$message"
            }
        })

        startButton.setOnClickListener {
            latestCount = "—"
            count.text = "—"
            details.text = "正在解析分享链接并建立实时数据链路…"
            client.start(input.text.toString())
            ensureOverlayPermission()
        }
        stopButton.setOnClickListener {
            client.stop()
            FloatingCounterService.stop(this)
            islandButton.text = "开启独立悬浮灵动岛（可拖动）"
            status.text = "状态：已停止"
        }
        islandButton.setOnClickListener {
            if (FloatingCounterService.isRunning()) {
                FloatingCounterService.stop(this)
                islandButton.text = "开启独立悬浮灵动岛（可拖动）"
            } else {
                ensureOverlayPermission()
            }
        }
    }

    override fun onDestroy() {
        if (::client.isInitialized) client.destroy()
        if (::signer.isInitialized) signer.destroy()
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        if (pendingOverlayPermission) {
            pendingOverlayPermission = false
            if (Settings.canDrawOverlays(this)) {
                startFloatingOverlay()
            } else {
                status.text = "状态：尚未授予悬浮窗权限；在线人数连接仍可继续"
            }
        }
        if (::islandButton.isInitialized) {
            islandButton.text = if (FloatingCounterService.isRunning())
                "关闭独立悬浮灵动岛"
            else
                "开启独立悬浮灵动岛（可拖动）"
        }
    }

    private fun ensureOverlayPermission() {
        DiagnosticLog.info(this, "OVERLAY_PERMISSION", "request; currently_granted=" + Settings.canDrawOverlays(this))
        if (Settings.canDrawOverlays(this)) {
            startFloatingOverlay()
            return
        }
        pendingOverlayPermission = true
        status.text = "状态：请在系统设置中允许本应用显示在其他应用上层"
        try {
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
        } catch (_: Exception) {
            status.text = "状态：请到系统设置为本应用开启悬浮窗权限"
        }
    }

    private fun startFloatingOverlay() {
        if (!Settings.canDrawOverlays(this)) return
        FloatingCounterService.start(this, latestCount, currentRoomTitle)
        islandButton.text = "关闭独立悬浮灵动岛"
        status.text = "状态：独立悬浮灵动岛已开启，可拖动位置"
    }

    private fun text(value: String, size: Float, color: Int, bold: Boolean): TextView =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        }

    private fun matchWidthWrap() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    )

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
