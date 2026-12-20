package com.jiwenhui.audiencecounter

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebChromeClient
import android.webkit.ConsoleMessage
import android.webkit.WebResourceRequest
import android.webkit.WebResourceError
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
            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                DiagnosticLog.error(
                    this@SignWebView.context,
                    "SIGN_WEBVIEW_LOAD",
                    IllegalStateException(error?.description?.toString() ?: "web resource error"),
                    "url=" + request?.url + "; main_frame=" + request?.isForMainFrame
                )
            }

            override fun onReceivedHttpError(view: WebView?, request: WebResourceRequest?, errorResponse: android.webkit.WebResourceResponse?) {
                DiagnosticLog.warn(
                    this@SignWebView.context,
                    "SIGN_WEBVIEW_HTTP",
                    "http=" + errorResponse?.statusCode + "; reason=" + errorResponse?.reasonPhrase +
                        "; url=" + request?.url
                )
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                pageReady = true
                DiagnosticLog.info(this@SignWebView.context, "SIGN_WEBVIEW", "sign page loaded; url=" + url)
                val queued = pending.toList()
                pending.clear()
                queued.forEach { (md5, callback) -> evaluateSign(md5, callback) }
            }
        }
        webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                DiagnosticLog.warn(
                    this@SignWebView.context,
                    "SIGN_JS_CONSOLE",
                    message.message() + "; line=" + message.lineNumber() + "; source=" + message.sourceId()
                )
                return true
            }
        }
        DiagnosticLog.info(this.context, "SIGN_WEBVIEW", "loading local sign.html asset")
        loadUrl("file:///android_asset/sign.html")
    }

    fun isPageReady(): Boolean = pageReady

    fun sign(md5: String, callback: (Result<String>) -> Unit) {
        DiagnosticLog.info(this@SignWebView.context, "SIGN_WEBVIEW", "sign requested; page_ready=" + pageReady + "; md5=" + md5)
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
                        DiagnosticLog.warn(this@SignWebView.context, "SIGN_WEBVIEW", "JS returned blank signature; raw=" + raw.take(180))
                        callback(Result.failure(IllegalStateException("签名结果为空")))
                    } else {
                        DiagnosticLog.info(this@SignWebView.context, "SIGN_WEBVIEW", "JS signature generated; chars=" + signature.length)
                        callback(Result.success(signature))
                    }
                }
            } catch (error: Exception) {
                DiagnosticLog.error(this@SignWebView.context, "SIGN_WEBVIEW", error, "raw=" + (raw ?: "null").take(180))
                callback(Result.failure(error))
            }
        }
    }
}
