package com.jiwenhui.audiencecounter

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/** Draggable live audience pill. The app asks for overlay permission before connecting. */
class FloatingIsland(private val context: Context) {
    private val windowManager =
        context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        x = dp(16)
        y = dp(110)
    }

    private var root: LinearLayout? = null
    private var countView: TextView? = null
    private var dotView: TextView? = null
    private var latestCount = "—"
    private var staleState = true

    fun show(count: String): Boolean {
        latestCount = count
        if (!Settings.canDrawOverlays(context)) return false
        if (root != null) {
            updateCount(count)
            return true
        }

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(15), dp(10), dp(17), dp(10))
            background = GradientDrawable().apply {
                setColor(Color.argb(246, 8, 16, 29))
                cornerRadius = dp(30).toFloat()
                setStroke(dp(1), Color.argb(190, 255, 185, 112))
            }
            elevation = dp(10).toFloat()
        }

        val live = TextView(context).apply {
            text = "LIVE"
            textSize = 10f
            setTextColor(Color.rgb(255, 196, 136))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, 0, dp(10), 0)
            includeFontPadding = false
        }
        val dot = TextView(context).apply {
            text = "●"
            textSize = 9f
            setTextColor(if (staleState) Color.rgb(255, 177, 82) else Color.rgb(58, 225, 157))
            setPadding(0, 0, dp(7), 0)
            includeFontPadding = false
        }
        val label = TextView(context).apply {
            text = "在线人数"
            textSize = 11f
            setTextColor(Color.rgb(198, 211, 229))
            setPadding(0, 0, dp(9), 0)
            includeFontPadding = false
        }
        val divider = View(context).apply {
            setBackgroundColor(Color.argb(90, 255, 255, 255))
        }
        val number = TextView(context).apply {
            text = latestCount
            textSize = 19f
            setTextColor(Color.WHITE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            includeFontPadding = false
        }

        countView = number
        dotView = dot
        container.addView(live)
        container.addView(dot)
        container.addView(label)
        container.addView(divider, LinearLayout.LayoutParams(dp(1), dp(20)).apply {
            marginEnd = dp(10)
        })
        container.addView(number)
        installDrag(container)

        return try {
            windowManager.addView(container, params)
            root = container
            true
        } catch (_: Exception) {
            root = null
            countView = null
            dotView = null
            false
        }
    }

    fun updateCount(count: String) {
        latestCount = count
        countView?.text = count
    }

    fun setStale(stale: Boolean) {
        staleState = stale
        dotView?.setTextColor(
            if (stale) Color.rgb(255, 177, 82) else Color.rgb(58, 225, 157)
        )
    }

    fun hide() {
        val view = root ?: return
        try {
            windowManager.removeView(view)
        } catch (_: Exception) {
            // The system may already have removed the overlay.
        } finally {
            root = null
            countView = null
            dotView = null
        }
    }

    @Suppress("ClickableViewAccessibility")
    private fun installDrag(view: View) {
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = params.x
                    startY = params.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (kotlin.math.abs(dx) > dp(8) || kotlin.math.abs(dy) > dp(8)) {
                        moved = true
                        params.x = startX + dx.toInt()
                        params.y = startY + dy.toInt()
                        try {
                            windowManager.updateViewLayout(view, params)
                        } catch (_: Exception) { }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        val intent = Intent(context, MainActivity::class.java).apply {
                            addFlags(
                                Intent.FLAG_ACTIVITY_NEW_TASK or
                                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                                    Intent.FLAG_ACTIVITY_SINGLE_TOP
                            )
                        }
                        try {
                            context.startActivity(intent)
                        } catch (_: Exception) { }
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> true
                else -> false
            }
        }
    }

    private fun dp(value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()
}
