package com.jiwenhui.audiencecounter

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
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
        scroll.addView(content, ScrollView.LayoutParams(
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
        countCard.addView(text("在线人数协议字段（待与 DouX 对照）", 13f, Color.rgb(104, 115, 129), false))
        count = text("—", 52f, Color.rgb(28, 104, 190), true).apply {
            setPadding(0, dp(8), 0, dp(2))
        }
        countCard.addView(count)
        countCard.addView(text("来源：WebcastRoomUserSeqMessage / WebcastRoomStatsMessage", 11f,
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

        signer = SignWebView(this).apply {
            alpha = 0f
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        root.addView(signer, LinearLayout.LayoutParams(dp(1), dp(1)))
        setContentView(root)

        client = DouyinAudienceClient(signer, object : DouyinAudienceClient.Listener {
            override fun onStatus(message: String) {
                status.text = "状态：$message"
            }

            override fun onRoom(title: String, liveId: String, roomId: String) {
                roomInfo.text = "直播间：$title\nweb_rid：$liveId\nroom_id：$roomId"
            }

            override fun onCount(countText: String, method: String, detailsText: String) {
                count.text = countText
                details.text = "消息类型：$method\n$detailsText\n\n提示：当前显示的是协议原始统计字段，尚未通过与 DouX 同屏对照确认口径。"
                status.text = "状态：正在接收直播统计消息"
            }

            override fun onError(message: String) {
                status.text = "状态：$message"
            }
        })

        startButton.setOnClickListener {
            count.text = "—"
            details.text = "正在建立数据链路…"
            client.start(input.text.toString())
        }
        stopButton.setOnClickListener {
            client.stop()
            status.text = "状态：已停止"
        }
    }

    override fun onDestroy() {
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
