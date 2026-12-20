package com.jiwenhui.audiencecounter

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class MainActivity : Activity() {
    private lateinit var input: EditText
    private lateinit var status: TextView
    private lateinit var roomInfo: TextView
    private lateinit var count: TextView
    private lateinit var details: TextView
    private lateinit var freshness: TextView
    private lateinit var signer: SignWebView
    private lateinit var client: DouyinAudienceClient
    private lateinit var overlayButton: Button
    private var floatingIsland: FloatingIsland? = null
    private var lastCountText = "—"
    private var lastCountAtMs = 0L
    private val freshnessHandler = Handler(Looper.getMainLooper())
    private val freshnessTicker = object : Runnable {
        override fun run() {
            refreshCountFreshness()
            freshnessHandler.postDelayed(this, 1_000L)
        }
    }
    private var pendingOverlayPermission = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(16, 22, 32)
        window.navigationBarColor = Color.rgb(16, 22, 32)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(246, 248, 251))
            setPadding(dp(20), dp(18), dp(20), dp(12))
        }

        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(content, FrameLayout.LayoutParams(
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
        countCard.addView(text("直播间在线人数（UserSeq total 优先）", 13f, Color.rgb(104, 115, 129), false))
        count = text("—", 52f, Color.rgb(28, 104, 190), true).apply {
            setPadding(0, dp(8), 0, dp(2))
        }
        countCard.addView(count)
        freshness = text("尚未收到在线人数消息", 12f, Color.rgb(180, 95, 45), false)
        freshness.setPadding(0, dp(4), 0, dp(8))
        countCard.addView(freshness)
        countCard.addView(text("来源：仅使用 WebcastRoomUserSeqMessage，不以热度字段冒充人数", 11f,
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

        val exportLogButton = Button(this).apply {
            text = "导出运行诊断日志"
            setOnClickListener {
                RuntimeDiagnostics.log(this@MainActivity, "diagnostic_export_requested")
                val share = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, "抖音在线人数插件运行诊断")
                    putExtra(Intent.EXTRA_TEXT, RuntimeDiagnostics.export(this@MainActivity))
                }
                startActivity(Intent.createChooser(share, "分享运行诊断日志"))
            }
        }
        content.addView(exportLogButton, matchWidthWrap())

        val overlayButtons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, dp(12))
        }
        overlayButton = Button(this).apply {
            text = "开启可拖动灵动岛"
            setOnClickListener {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
                    !Settings.canDrawOverlays(this@MainActivity)) {
                    pendingOverlayPermission = true
                    val intent = Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                    startActivity(intent)
                    status.text = "状态：请在系统设置中允许本应用显示在其他应用上层"
                } else {
                    showFloatingIsland()
                }
            }
        }
        val hideOverlayButton = Button(this).apply {
            text = "收起灵动岛"
            setOnClickListener {
                floatingIsland?.hide()
                floatingIsland = null
                overlayButton.text = "开启可拖动灵动岛"
                status.text = "状态：灵动岛已收起"
            }
        }
        overlayButtons.addView(overlayButton, LinearLayout.LayoutParams(0, dp(50), 1f).apply {
            marginEnd = dp(8)
        })
        overlayButtons.addView(hideOverlayButton, LinearLayout.LayoutParams(0, dp(50), 1f))
        content.addView(overlayButtons)

        signer = SignWebView(this).apply {
            alpha = 0f
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        root.addView(signer, LinearLayout.LayoutParams(dp(1), dp(1)))
        setContentView(root)
        RuntimeDiagnostics.log(this, "app_started version=0.3.1-app-share-reflow")
        refreshCountFreshness()
        freshnessHandler.post(freshnessTicker)

        client = DouyinAudienceClient(signer, object : DouyinAudienceClient.Listener {
            override fun onStatus(message: String) {
                RuntimeDiagnostics.log(this@MainActivity, "status=$message")
                status.text = "状态：$message"
            }

            override fun onRoom(title: String, liveId: String, roomId: String) {
                RuntimeDiagnostics.log(this@MainActivity, "room_identified web_rid=$liveId room_id=$roomId")
                roomInfo.text = if (liveId.isBlank()) {
                    "直播间：$title\nApp 分享解析 room_id：$roomId"
                } else {
                    "直播间：$title\nweb_rid：$liveId\nroom_id：$roomId"
                }
            }

            override fun onCount(countText: String, method: String, detailsText: String) {
                lastCountText = countText
                lastCountAtMs = System.currentTimeMillis()
                RuntimeDiagnostics.log(this@MainActivity, "audience_update count=$countText method=$method fields=$detailsText")
                floatingIsland?.updateCount(countText)
                floatingIsland?.setStale(false)
                count.text = countText
                details.text = "消息类型：$method\n$detailsText\n\n人数来自 UserSeq.total（缺失时回退 totalUser）；尚未与 DouX 的 right_real_count 完成同房间实测对照。"
                status.text = "状态：已收到在线人数消息"
                refreshCountFreshness()
            }

            override fun onError(message: String) {
                RuntimeDiagnostics.log(this@MainActivity, "error=$message")
                status.text = "状态：$message"
            }
        })

        startButton.setOnClickListener {
            count.text = "—"
            lastCountText = "—"
            lastCountAtMs = 0L
            details.text = "正在建立数据链路…"
            refreshCountFreshness()
            RuntimeDiagnostics.log(this, "connect_requested input_length=${input.text.length}")
            client.start(input.text.toString())
        }
        stopButton.setOnClickListener {
            client.stop()
            RuntimeDiagnostics.log(this, "user_stopped_connection")
            status.text = "状态：已停止"
        }
    }

    override fun onResume() {
        super.onResume()
        if (pendingOverlayPermission) {
            pendingOverlayPermission = false
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(this)) {
                showFloatingIsland()
            }
        }
    }

    private fun refreshCountFreshness() {
        val ageMs = if (lastCountAtMs > 0L) {
            (System.currentTimeMillis() - lastCountAtMs).coerceAtLeast(0L)
        } else {
            Long.MAX_VALUE
        }
        val stale = ageMs > 30_000L
        freshness.text = when {
            lastCountAtMs == 0L -> "尚未收到在线人数消息"
            stale -> "数据可能已过期 · ${ageMs / 1_000L} 秒未更新"
            else -> "最近更新：${ageMs / 1_000L} 秒前"
        }
        freshness.setTextColor(if (stale) Color.rgb(190, 75, 55) else Color.rgb(75, 125, 95))
        floatingIsland?.setStale(stale)
    }

    private fun showFloatingIsland() {
        val island = floatingIsland ?: FloatingIsland(this).also { floatingIsland = it }
        island.setStale(lastCountAtMs == 0L || System.currentTimeMillis() - lastCountAtMs > 30_000L)
        if (island.show(lastCountText)) {
            overlayButton.text = "灵动岛已开启（可拖动）"
            status.text = "状态：灵动岛已显示，可拖动调整位置"
        } else {
            status.text = "状态：系统未授予悬浮窗权限"
        }
    }

    override fun onDestroy() {
        freshnessHandler.removeCallbacks(freshnessTicker)
        RuntimeDiagnostics.log(this, "app_destroyed")
        floatingIsland?.hide()
        floatingIsland = null
        if (::client.isInitialized) client.destroy()
        if (::signer.isInitialized) signer.destroy()
        super.onDestroy()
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
