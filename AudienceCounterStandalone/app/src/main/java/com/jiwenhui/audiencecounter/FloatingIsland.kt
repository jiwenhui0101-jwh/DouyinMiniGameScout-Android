package com.jiwenhui.audiencecounter

import android.content.Context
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

/** Draggable, always-on-top audience pill. Requires explicit Android overlay permission. */
class FloatingIsland(private val context: Context) {
    private val windowManager =
        context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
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
            setPadding(dp(15), dp(9), dp(17), dp(9))
            background = GradientDrawable().apply {
                setColor(Color.argb(242, 15, 22, 34))
                cornerRadius = dp(28).toFloat()
                setStroke(dp(1), Color.argb(150, 107, 181, 255))
            }
            elevation = dp(8).toFloat()
        }
        val dot = TextView(context).apply {
            text = "●"
            textSize = 10f
            setTextColor(if (staleState) Color.rgb(255, 174, 72) else Color.rgb(56, 220, 150))
            setPadding(0, 0, dp(7), 0)
        }
        val label = TextView(context).apply {
            text = "在线"
            textSize = 12f
            setTextColor(Color.rgb(200, 213, 230))
            setPadding(0, 0, dp(9), 0)
        }
        val number = TextView(context).apply {
            text = latestCount
            textSize = 18f
            setTextColor(Color.WHITE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        countView = number
        dotView = dot
        container.addView(dot)
        container.addView(label)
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
            if (stale) Color.rgb(255, 174, 72) else Color.rgb(56, 220, 150)
        )
    }

    fun hide() {
        val view = root ?: return
        try {
            windowManager.removeView(view)
        } catch (_: Exception) {
            // System may already have removed the overlay.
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
        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = params.x
                    startY = params.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = startX + (event.rawX - downX).toInt()
                    params.y = startY + (event.rawY - downY).toInt()
                    try { windowManager.updateViewLayout(view, params) } catch (_: Exception) { }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> true
                else -> false
            }
        }
    }

    private fun dp(value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()
}
