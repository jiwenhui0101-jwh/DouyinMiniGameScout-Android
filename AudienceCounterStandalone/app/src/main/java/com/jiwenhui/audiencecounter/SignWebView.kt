package com.jiwenhui.audiencecounter

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONArray
import org.json.JSONObject

@SuppressLint("SetJavaScriptEnabled")
class SignWebView(context: Context) : WebView(context) {
    private var pageReady = false
    private val pending = mutableListOf<Pair<String, (Result<String>) -> Unit>>()

    init {
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.userAgentString = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36"
        webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                pageReady = true
                val queued = pending.toList()
                pending.clear()
                queued.forEach { (md5, callback) -> evaluateSign(md5, callback) }
            }
        }
        loadUrl("file:///android_asset/sign.html")
    }

    fun sign(md5: String, callback: (Result<String>) -> Unit) {
        if (!pageReady) {
            pending += md5 to callback
        } else {
            evaluateSign(md5, callback)
        }
    }

    private fun evaluateSign(md5: String, callback: (Result<String>) -> Unit) {
        val argument = JSONObject.quote(md5)
        evaluateJavascript("window.douyinSign($argument)") { raw ->
            try {
                if (raw == null || raw == "null") {
                    callback(Result.failure(IllegalStateException("签名脚本没有返回结果")))
                } else {
                    val signature = JSONArray("[$raw]").getString(0)
                    if (signature.isBlank()) {
                        callback(Result.failure(IllegalStateException("签名结果为空")))
                    } else {
                        callback(Result.success(signature))
                    }
                }
            } catch (error: Exception) {
                callback(Result.failure(error))
            }
        }
    }
}
