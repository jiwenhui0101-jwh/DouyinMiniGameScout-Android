package com.jiwenhui.minigamescout

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

object Logger {
    private val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "scout-log-writer").apply { isDaemon = true }
    }
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var logFile: File? = null
    @Volatile private var uiListener: ((String) -> Unit)? = null

    fun initialize(context: Context) {
        if (logFile == null) synchronized(this) {
            if (logFile == null) {
                logFile = File(context.applicationContext.filesDir, "monitor.log")
            }
        }
    }

    fun setUiListener(listener: ((String) -> Unit)?) {
        uiListener = listener
    }

    fun log(message: String) {
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val line = "[$time] $message"
        mainHandler.post { uiListener?.invoke(line) }

        val file = logFile
        if (file != null) {
            ioExecutor.execute {
                try {
                    file.parentFile?.mkdirs()
                    file.appendText(line + "\n", Charsets.UTF_8)
                } catch (_: Exception) {
                }
            }
        }
    }

    fun clearLogs(onCleared: () -> Unit) {
        val file = logFile
        ioExecutor.execute {
            try {
                if (file != null) {
                    file.parentFile?.mkdirs()
                    file.writeText("", Charsets.UTF_8)
                }
            } catch (_: Exception) {
            }
            mainHandler.post { onCleared() }
        }
    }

    fun readExisting(): String = try {
        logFile?.takeIf { it.exists() }?.readText(Charsets.UTF_8) ?: ""
    } catch (_: Exception) {
        ""
    }

    fun filePath(): String = logFile?.absolutePath ?: "monitor.log"
}
