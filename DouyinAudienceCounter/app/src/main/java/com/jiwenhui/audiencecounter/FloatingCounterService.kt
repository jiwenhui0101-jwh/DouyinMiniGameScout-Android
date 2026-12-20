package com.jiwenhui.audiencecounter

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

class FloatingCounterService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var windowManager: WindowManager
    private var island: LinearLayout? = null
    private var countView: TextView? = null
    private var labelView: TextView? = null
    private var dotView: TextView? = null
    private var lastUpdateAt = 0L
    private val freshnessTask = object : Runnable {
        override fun run() {
            render()
            main.postDelayed(this, 1_000L)
        }
    }
    private var title = "抖音直播"
    private var count = "—"
    private var expanded = false
    private lateinit var layoutParams: WindowManager.LayoutParams
    private var attached = false

    override fun onCreate() {
        super.onCreate()
        instance = this
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        createNotificationChannel()
        startAsForeground()
        if (Settings.canDrawOverlays(this)) {
            attachIsland()
            main.post(freshnessTask)
        } else stopSelf()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        intent?.getStringExtra(EXTRA_TITLE)?.let { title = it }
        intent?.getStringExtra(EXTRA_COUNT)?.let {
            count = it
            if (it != "—") lastUpdateAt = System.currentTimeMillis()
        }
        render()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startAsForeground() {
        val openIntent = Intent(this, MainActivity::class.java)
        val pending = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.presence_online)
                .setContentTitle("抖音在线人数悬浮窗运行中")
                .setContentText("点击返回人数监控")
                .setContentIntent(pending)
                .setOngoing(true)
                .build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
                .setSmallIcon(android.R.drawable.presence_online)
                .setContentTitle("抖音在线人数悬浮窗运行中")
                .setContentIntent(pending)
                .setOngoing(true)
                .build()
        }
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "直播人数悬浮窗",
                    NotificationManager.IMPORTANCE_LOW
                ).apply { description = "保持直播在线人数悬浮窗运行" }
            )
        }
    }

    private fun attachIsland() {
        if (attached || !Settings.canDrawOverlays(this)) return

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(13), dp(9), dp(16), dp(9))
            background = GradientDrawable().apply {
                setColor(Color.rgb(18, 23, 33))
                cornerRadius = dp(28).toFloat()
                setStroke(dp(1), Color.rgb(65, 76, 91))
            }
            elevation = dp(9).toFloat()
        }

        dotView = TextView(this).apply {
            text = "●"
            textSize = 9f
            setTextColor(Color.rgb(145, 158, 174))
            setPadding(0, 0, dp(6), 0)
        }
        root.addView(dotView)

        labelView = TextView(this).apply {
            text = "LIVE"
            textSize = 11f
            setTextColor(Color.rgb(190, 202, 218))
            setPadding(0, 0, dp(9), 0)
        }
        root.addView(labelView)

        countView = TextView(this).apply {
            text = count
            textSize = 19f
            setTextColor(Color.WHITE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        root.addView(countView)
        root.addView(TextView(this).apply {
            text = " 人"
            textSize = 11f
            setTextColor(Color.rgb(190, 202, 218))
        })

        layoutParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(12)
            y = dp(180)
        }

        root.setOnTouchListener(createDragListener(root))
        island = root
        try {
            windowManager.addView(root, layoutParams)
            attached = true
            render()
        } catch (_: Exception) {
            attached = false
            stopSelf()
        }
    }

    private fun createDragListener(view: View): View.OnTouchListener {
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        val threshold = dp(6)
        return View.OnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = layoutParams.x
                    startY = layoutParams.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (abs(dx) > threshold || abs(dy) > threshold) moved = true
                    if (moved) {
                        val metrics = resources.displayMetrics
                        val maxX = (metrics.widthPixels - view.width).coerceAtLeast(0)
                        val maxY = (metrics.heightPixels - view.height).coerceAtLeast(0)
                        layoutParams.x = (startX + dx.toInt()).coerceIn(0, maxX)
                        layoutParams.y = (startY + dy.toInt()).coerceIn(0, maxY)
                        try {
                            windowManager.updateViewLayout(view, layoutParams)
                        } catch (_: Exception) { }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        expanded = !expanded
                        render()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> true
                else -> false
            }
        }
    }

    fun updateData(newCount: String, newTitle: String) {
        count = newCount
        title = newTitle
        lastUpdateAt = System.currentTimeMillis()
        render()
    }

    private fun render() {
        main.post {
            countView?.text = count
            val fresh = count != "—" && System.currentTimeMillis() - lastUpdateAt <= 15_000L
            labelView?.text = if (expanded) title.take(10) else if (count == "—") "WAIT" else if (fresh) "LIVE" else "STALE"
            dotView?.setTextColor(if (fresh) Color.rgb(51, 220, 143) else Color.rgb(145, 158, 174))
            island?.alpha = 1f
        }
    }

    override fun onDestroy() {
        if (attached) {
            try { island?.let { windowManager.removeView(it) } } catch (_: Exception) { }
        }
        main.removeCallbacks(freshnessTask)
        attached = false
        island = null
        instance = null
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE)
        else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        super.onDestroy()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val CHANNEL_ID = "audience_counter_overlay"
        private const val NOTIFICATION_ID = 7381
        private const val EXTRA_COUNT = "count"
        private const val EXTRA_TITLE = "title"
        @Volatile private var instance: FloatingCounterService? = null

        fun isRunning(): Boolean = instance?.attached == true

        fun start(context: Context, count: String = "—", title: String = "抖音直播") {
            if (!Settings.canDrawOverlays(context)) return
            val intent = Intent(context, FloatingCounterService::class.java).apply {
                putExtra(EXTRA_COUNT, count)
                putExtra(EXTRA_TITLE, title)
            }
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent)
            else context.startService(intent)
        }

        fun update(context: Context, count: String, title: String) {
            val current = instance ?: return
            current.main.post { current.updateData(count, title) }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, FloatingCounterService::class.java))
        }
    }
}
