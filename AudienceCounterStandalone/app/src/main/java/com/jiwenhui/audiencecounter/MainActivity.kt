package com.jiwenhui.audiencecounter

import android.app.Activity
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private lateinit var input: EditText
    private lateinit var statusLabel: TextView
    private lateinit var statusDot: View
    private lateinit var statusPill: LinearLayout
    private lateinit var signer: SignWebView
    private lateinit var client: DouyinAudienceClient
    private var floatingIsland: FloatingIsland? = null
    private var latestCount = "—"
    private var pendingConnectAfterPermission = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(8, 13, 23)
        window.navigationBarColor = Color.rgb(8, 13, 23)

        val root = FrameLayout(this)
        val backgroundBitmap = try {
            assets.open("main_background.jpg").use { stream ->
                BitmapFactory.decodeStream(stream)
            }
        } catch (_: Exception) { null }

        // Soft same-image fill occupies the full screen; the original image remains uncropped.
        val backgroundFill = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            contentDescription = null
            if (backgroundBitmap != null) {
                setImageBitmap(backgroundBitmap)
                alpha = 0.38f
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    setRenderEffect(
                        RenderEffect.createBlurEffect(
                            dp(24).toFloat(),
                            dp(24).toFloat(),
                            Shader.TileMode.CLAMP
                        )
                    )
                }
            } else {
                setBackgroundColor(Color.rgb(8, 13, 23))
            }
        }
        root.addView(backgroundFill, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))

        val backgroundImage = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = null
            if (backgroundBitmap != null) {
                setImageBitmap(backgroundBitmap)
            } else {
                setBackgroundColor(Color.rgb(8, 13, 23))
            }
        }
        root.addView(backgroundImage, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))

        val shade = View(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    Color.argb(8, 4, 8, 16),
                    Color.argb(16, 4, 9, 18),
                    Color.argb(30, 4, 9, 18)
                )
            )
        }
        root.addView(shade, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            setPadding(0, 0, 0, dp(12))
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(24), dp(22), dp(28))
        }
        scroll.addView(page, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        root.addView(scroll, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))

        val topLine = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topLine.addView(tag("LIVE AUDIENCE"), wrapParams())
        val topSpacer = View(this)
        topLine.addView(topSpacer, LinearLayout.LayoutParams(0, 1, 1f))
        topLine.addView(tag("NO ROOT"), wrapParams())
        page.addView(topLine)

        page.addView(makeText(
            "抖音直播真实人数显示",
            28f,
            Color.WHITE,
            true
        ).apply {
            setPadding(0, dp(20), 0, dp(6))
            letterSpacing = 0.01f
        })
        page.addView(makeText(
            "LIVE ROOM · REAL-TIME AUDIENCE",
            11f,
            Color.rgb(255, 204, 143),
            true
        ).apply {
            letterSpacing = 0.12f
            setPadding(0, 0, 0, dp(18))
        })

        statusPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(13), dp(8), dp(15), dp(8))
            background = rounded(Color.argb(105, 9, 18, 31), Color.argb(115, 255, 255, 255), dp(30))
        }
        statusDot = View(this).apply {
            background = rounded(Color.rgb(255, 190, 105), null, dp(99))
        }
        statusPill.addView(statusDot, LinearLayout.LayoutParams(dp(8), dp(8)).apply {
            marginEnd = dp(9)
        })
        statusLabel = makeText("已停止", 12f, Color.rgb(235, 241, 249), true)
        statusPill.addView(statusLabel, wrapParams())
        page.addView(statusPill, wrapParams().apply { bottomMargin = dp(18) })

        val tutorial = makeCard()
        tutorial.addView(makeText("使用教程", 17f, Color.WHITE, true))
        tutorial.addView(makeText(
            "复制抖音直播间分享文案，回来点按钮即可自动连接",
            12f,
            Color.rgb(235, 239, 246),
            false
        ).apply { setPadding(0, dp(4), 0, dp(14)) })
        addStep(tutorial, "01", "打开抖音直播间", "点击分享，复制完整的直播间分享文案。")
        addStep(tutorial, "02", "回到本软件", "点击下方按钮，自动粘贴剪贴板中的分享内容。")
        addStep(tutorial, "03", "自动获取人数", "灵动岛显示人数后，点一下即可返回本软件。")
        page.addView(tutorial, matchParams().apply { bottomMargin = dp(14) })

        val linkCard = makeCard()
        linkCard.addView(makeText("直播间分享链接", 16f, Color.WHITE, true))
        linkCard.addView(makeText(
            "支持抖音完整分享文案、直播链接或数字直播间 ID",
            11f,
            Color.rgb(183, 198, 217),
            false
        ).apply { setPadding(0, dp(5), 0, dp(12)) })

        input = EditText(this).apply {
            hint = "复制分享文案后点下方按钮自动粘贴，也可在此手动输入…"
            textSize = 14f
            minLines = 3
            maxLines = 5
            gravity = Gravity.TOP or Gravity.START
            setTextColor(Color.WHITE)
            setHintTextColor(Color.rgb(150, 165, 186))
            setPadding(dp(14), dp(13), dp(14), dp(13))
            background = rounded(
                Color.argb(62, 7, 15, 27),
                Color.argb(100, 180, 201, 229),
                dp(15)
            )
        }
        linkCard.addView(input, matchParams())
        page.addView(linkCard, matchParams().apply { bottomMargin = dp(14) })

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val startButton = actionButton(
            "粘贴链接并获取人数",
            Color.rgb(255, 184, 106),
            Color.rgb(38, 27, 22),
            null
        )
        val stopButton = actionButton(
            "停止",
            Color.argb(205, 8, 17, 30),
            Color.WHITE,
            Color.argb(130, 255, 255, 255)
        )
        actions.addView(startButton, LinearLayout.LayoutParams(0, dp(54), 1.2f).apply {
            marginEnd = dp(10)
        })
        actions.addView(stopButton, LinearLayout.LayoutParams(0, dp(54), 0.8f))
        page.addView(actions, matchParams().apply { bottomMargin = dp(20) })

        val signature = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = rounded(
                Color.argb(52, 7, 14, 25),
                Color.argb(125, 255, 255, 255),
                dp(18)
            )
        }
        signature.addView(makeText(
            "本作品由旭旭宝宝超级女粉制作",
            13f,
            Color.rgb(245, 235, 225),
            true
        ).apply { gravity = Gravity.CENTER })
        signature.addView(makeText(
            "抖音 ID  ·  meet2018.01.27",
            11f,
            Color.rgb(255, 192, 126),
            true
        ).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(7), 0, 0)
            letterSpacing = 0.04f
        })
        page.addView(signature, matchParams())

        signer = SignWebView(this).apply {
            alpha = 0f
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        root.addView(signer, FrameLayout.LayoutParams(dp(1), dp(1)))
        setContentView(root)

        RuntimeDiagnostics.log(this, "app_started version=0.5.1-fit-blur-background")
        setStatus("已停止", Color.rgb(255, 158, 135))

        client = DouyinAudienceClient(signer, object : DouyinAudienceClient.Listener {
            override fun onStatus(message: String) {
                RuntimeDiagnostics.log(this@MainActivity, "status=" + message)
            }

            override fun onRoom(title: String, liveId: String, roomId: String) {
                RuntimeDiagnostics.log(
                    this@MainActivity,
                    "room_identified web_rid=" + liveId + " room_id=" + roomId
                )
            }

            override fun onCount(countText: String, method: String, details: String) {
                latestCount = countText
                RuntimeDiagnostics.log(
                    this@MainActivity,
                    "audience_update count=" + countText + " method=" + method + " fields=" + details
                )
                setStatus("已获取", Color.rgb(65, 226, 164))
                val island = floatingIsland ?: FloatingIsland(this@MainActivity).also {
                    floatingIsland = it
                }
                island.setStale(false)
                if (!island.show(latestCount)) {
                    floatingIsland = null
                    setStatus("已停止", Color.rgb(255, 158, 135))
                    Toast.makeText(
                        this@MainActivity,
                        "灵动岛未能显示，请检查悬浮窗权限。",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }

            override fun onError(message: String) {
                RuntimeDiagnostics.log(this@MainActivity, "error=" + message)
                setStatus("已停止", Color.rgb(255, 158, 135))
                Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
            }
        })

        startButton.setOnClickListener {
            pasteClipboardAndConnect()
        }
        stopButton.setOnClickListener {
            client.stop()
            floatingIsland?.hide()
            floatingIsland = null
            latestCount = "—"
            RuntimeDiagnostics.log(this, "user_stopped_connection")
            setStatus("已停止", Color.rgb(255, 158, 135))
        }
    }

    private fun pasteClipboardAndConnect() {
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        val copiedText = clipboard.primaryClip
            ?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)
            ?.coerceToText(this)
            ?.toString()
            ?.trim()
            .orEmpty()
        val textToConnect = when {
            copiedText.isNotBlank() -> copiedText
            input.text.isNotBlank() -> input.text.toString().trim()
            else -> ""
        }
        if (textToConnect.isBlank()) {
            Toast.makeText(
                this,
                "请先在抖音直播间点击分享并复制完整文案，再回来点此按钮。",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        input.setText(textToConnect)
        input.setSelection(input.text.length)
        requestPermissionOrConnect()
    }

    private fun requestPermissionOrConnect() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            pendingConnectAfterPermission = true
            val permissionIntent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:" + packageName)
            )
            startActivity(permissionIntent)
            Toast.makeText(
                this,
                "请允许悬浮窗权限，返回后会自动开始连接。",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        beginConnection()
    }

    override fun onResume() {
        super.onResume()
        if (pendingConnectAfterPermission) {
            pendingConnectAfterPermission = false
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(this)) {
                beginConnection()
            } else {
                setStatus("已停止", Color.rgb(255, 158, 135))
            }
        }
    }

    private fun beginConnection() {
        floatingIsland?.hide()
        floatingIsland = null
        latestCount = "—"
        setStatus("已停止", Color.rgb(255, 158, 135))
        RuntimeDiagnostics.log(this, "connect_requested input_length=" + input.text.length)
        client.start(input.text.toString())
    }

    private fun setStatus(value: String, tone: Int) {
        statusLabel.text = value
        statusDot.background = rounded(tone, null, dp(99))
        statusPill.background = rounded(
            Color.argb(190, 9, 18, 31),
            Color.argb(95, tone ushr 16 and 0xff, tone ushr 8 and 0xff, tone and 0xff),
            dp(30)
        )
    }

    private fun addStep(parent: LinearLayout, number: String, heading: String, description: String) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(5), 0, dp(8))
        }
        val numberView = makeText(number, 12f, Color.rgb(255, 190, 105), true).apply {
            gravity = Gravity.CENTER
            background = rounded(Color.argb(45, 255, 184, 106), null, dp(11))
        }
        row.addView(numberView, LinearLayout.LayoutParams(dp(36), dp(36)).apply {
            marginEnd = dp(12)
        })
        val words = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        words.addView(makeText(heading, 13f, Color.WHITE, true))
        words.addView(makeText(description, 11f, Color.rgb(183, 198, 217), false).apply {
            setPadding(0, dp(3), 0, 0)
        })
        row.addView(words, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        parent.addView(row, matchParams())
    }

    private fun makeCard(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(17), dp(17), dp(17), dp(17))
        background = rounded(
            Color.argb(54, 8, 17, 30),
            Color.argb(115, 220, 232, 248),
            dp(22)
        )
        elevation = dp(3).toFloat()
    }

    private fun actionButton(label: String, fill: Int, textColor: Int, stroke: Int?): TextView =
        makeText(label, 14f, textColor, true).apply {
            gravity = Gravity.CENTER
            background = rounded(fill, stroke, dp(16))
            isClickable = true
            isFocusable = true
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }

    private fun tag(label: String): TextView = makeText(
        label,
        9f,
        Color.rgb(255, 211, 166),
        true
    ).apply {
        gravity = Gravity.CENTER
        letterSpacing = 0.10f
        setPadding(dp(10), dp(7), dp(10), dp(7))
        background = rounded(
            Color.argb(115, 16, 29, 46),
            Color.argb(95, 255, 193, 133),
            dp(30)
        )
    }

    private fun makeText(value: String, size: Float, color: Int, bold: Boolean): TextView =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            includeFontPadding = false
            setShadowLayer(dp(2).toFloat(), 0f, dp(1).toFloat(), Color.argb(180, 0, 0, 0))
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun rounded(fill: Int, stroke: Int?, radius: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(fill)
            cornerRadius = radius.toFloat()
            if (stroke != null) setStroke(dp(1), stroke)
        }

    private fun matchParams() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    )

    private fun wrapParams() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    )

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        RuntimeDiagnostics.log(this, "app_destroyed")
        floatingIsland?.hide()
        floatingIsland = null
        if (::client.isInitialized) client.destroy()
        if (::signer.isInitialized) signer.destroy()
        super.onDestroy()
    }
}
