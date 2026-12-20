package com.jiwenhui.audiencecounter

import android.os.Handler
import android.os.Looper
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import com.google.gson.JsonParser
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.random.Random

class DouyinAudienceClient(
    private val signer: SignWebView,
    private val listener: Listener
) {
    interface Listener {
        fun onStatus(message: String)
        fun onRoom(title: String, liveId: String, roomId: String)
        fun onCount(countText: String, method: String, details: String)
        fun onError(message: String)
    }

    private data class RoomContext(
        val liveId: String,
        val roomId: String,
        val title: String,
        val ttwid: String,
        val userUniqueId: String
    )

    private val main = Handler(Looper.getMainLooper())
    private val io = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val http = OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(true)
        .callTimeout(25, TimeUnit.SECONDS)
        .build()
    // Short links may return HTML/JavaScript redirects, so resolve each hop explicitly.
    private val shortLinkHttp = http.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .callTimeout(15, TimeUnit.SECONDS)
        .build()
    private val wsHttp = OkHttpClient.Builder()
        .pingInterval(10, TimeUnit.SECONDS)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    @Volatile private var stopped = true
    private var receivedFrames = 0L
    private var parsedFrames = 0L
    private var receivedSamples = 0L
    private var heartbeatCount = 0L
    private var lastInput = ""
    private var socket: WebSocket? = null
    private var heartbeatTask: Runnable? = null
    private var reconnectTask: Runnable? = null

    fun start(input: String, fromReconnect: Boolean = false) {
        val normalized = input.trim()
        if (!fromReconnect) {
            DiagnosticLog.beginSession(signer.context.applicationContext, normalized)
            DiagnosticLog.info(signer.context, "START", "connect button tapped")
        } else {
            DiagnosticLog.info(signer.context, "RECONNECT", "automatic reconnect attempt")
        }
        if (normalized.isBlank()) {
            listener.onError("先粘贴直播间分享文案、链接或直播间 ID。")
            return
        }
        stop()
        receivedFrames = 0
        parsedFrames = 0
        receivedSamples = 0
        heartbeatCount = 0
        lastInput = normalized
        stopped = false
        DiagnosticLog.info(signer.context, "START", "begin resolving share link")
        listener.onStatus("正在解析直播间链接…")

        io.execute {
            try {
                DiagnosticLog.info(signer.context, "FLOW", "begin short-link resolution")
                val liveId = resolveLiveId(normalized)
                DiagnosticLog.info(signer.context, "FLOW", "short-link resolved; web_rid=" + liveId)
                DiagnosticLog.info(signer.context, "FLOW", "begin room metadata lookup")
                val room = resolveRoom(liveId)
                DiagnosticLog.info(signer.context, "FLOW", "room metadata resolved; room_id=" + room.roomId + "; title=" + room.title)
                val params = buildWsParams(room)
                DiagnosticLog.info(signer.context, "WS_PARAMS", "built " + params.size + " params for room_id=" + room.roomId)
                val signInput = signatureInput(params)
                val md5 = md5Hex(signInput)
                DiagnosticLog.info(signer.context, "SIGN", "signature input ready; md5=" + md5 + "; signer_ready=" + signer.isPageReady())
                main.post {
                    if (stopped) return@post
                    listener.onRoom(room.title, room.liveId, room.roomId)
                    listener.onStatus("直播间已识别，正在本机生成连接签名…")
                    signer.sign(md5) { result ->
                        if (stopped) return@sign
                        result.fold(
                            onSuccess = { signature ->
                                DiagnosticLog.info(signer.context, "SIGN", "WebView signature succeeded; chars=" + signature.length)
                                connect(room, params, signature)
                            },
                            onFailure = { error ->
                                DiagnosticLog.error(signer.context, "SIGN", error)
                                fail("本机签名失败：" + (error.message ?: "未知错误"))
                            }
                        )
                    }
                }
            } catch (error: Exception) {
                DiagnosticLog.error(signer.context, "START_FLOW", error)
                fail(error.message ?: "解析直播间失败")
            }
        }
    }

    fun stop() {
        stopped = true
        heartbeatTask?.let(main::removeCallbacks)
        reconnectTask?.let(main::removeCallbacks)
        heartbeatTask = null
        reconnectTask = null
        socket?.close(1000, "user stopped")
        socket = null
    }

    fun destroy() {
        stop()
        io.shutdownNow()
        wsHttp.dispatcher.executorService.shutdown()
        wsHttp.connectionPool.evictAll()
        http.dispatcher.executorService.shutdown()
        http.connectionPool.evictAll()
    }

    private fun fail(message: String) {
        DiagnosticLog.error(signer.context, "FAIL", IllegalStateException(message))
        main.post {
            if (!stopped) listener.onError(message)
        }
    }

    private fun status(message: String) {
        DiagnosticLog.info(signer.context, "STATUS", message)
        main.post { if (!stopped) listener.onStatus(message) }
    }

    private fun resolveLiveId(input: String): String {
        LiveShareParser.extractLiveId(input)?.let {
            DiagnosticLog.info(signer.context, "SHARE_PARSE", "输入内容直接提取 room id=" + it)
            return it
        }

        val shareUrl = LiveShareParser.findShareUrl(input)
            ?: throw IllegalArgumentException("没有识别到抖音直播链接或数字 ID。")
        DiagnosticLog.info(signer.context, "SHARE_PARSE", "提取分享链接成功; url=" + shareUrl)

        var currentUrl = try {
            Request.Builder().url(shareUrl).build().url
        } catch (_: Exception) {
            throw IllegalArgumentException("识别到了分享链接，但链接格式无效。")
        }
        var lastAddress = currentUrl.toString()
        val visited = HashSet<String>()

        for (hop in 0 until 10) {
            if (!visited.add(currentUrl.toString())) break
            DiagnosticLog.info(signer.context, "SHORT_HOP", "hop=" + (hop + 1) + "; request=" + currentUrl)
            status("正在展开抖音分享短链（第 ${hop + 1} 跳）…")

            val request = Request.Builder()
                .url(currentUrl)
                .header("User-Agent", USER_AGENT)
                .header("Referer", "https://www.douyin.com/")
                .header("Accept", "text/html,application/xhtml+xml,application/json;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
                .get()
                .build()

            val response = try {
                shortLinkHttp.newCall(request).execute()
            } catch (error: Exception) {
                throw IllegalStateException("短链接访问失败：${error.message ?: "网络错误"}")
            }

            val responseUrl = response.request.url
            val responseCode = response.code
            val location = response.header("Location")
            val contentType = response.header("Content-Type").orEmpty()
            val body = try { response.body?.string().orEmpty() } finally { response.close() }
            lastAddress = responseUrl.toString()
            DiagnosticLog.info(
                signer.context,
                "SHORT_RESPONSE",
                "hop=" + (hop + 1) + "; code=" + responseCode +
                    "; final=" + responseUrl + "; location=" + (location ?: "(none)") +
                    "; type=" + contentType + "; body_chars=" + body.length +
                    "; has_web_rid=" + body.contains("web_rid", true) +
                    "; has_live_url=" + body.contains("live.douyin.com", true) +
                    "; clues=" + bodyClues(body)
            )

            LiveShareParser.extractLiveId(lastAddress)?.let {
                DiagnosticLog.info(signer.context, "SHORT_RESULT", "room id extracted from final URL=" + it)
                return it
            }
            LiveShareParser.extractLiveId(body)?.let {
                DiagnosticLog.info(signer.context, "SHORT_RESULT", "room id extracted from response body=" + it)
                return it
            }

            val redirectText = location
                ?: LiveShareParser.extractRedirectTarget(body)
                ?: LiveShareParser.findShareUrl(body)
            DiagnosticLog.info(signer.context, "SHORT_REDIRECT", "redirect_candidate=" + (redirectText ?: "(none)"))

            if (!redirectText.isNullOrBlank()) {
                val decodedTarget = LiveShareParser.decodeRepeated(redirectText)
                DiagnosticLog.info(signer.context, "SHORT_REDIRECT", "decoded_target=" + decodedTarget)
                LiveShareParser.extractLiveId(decodedTarget)?.let {
                    DiagnosticLog.info(signer.context, "SHORT_RESULT", "room id extracted from redirect target=" + it)
                    return it
                }
                val resolved = responseUrl.resolve(decodedTarget)
                    ?: try { Request.Builder().url(decodedTarget).build().url } catch (_: Exception) { null }
                if (resolved != null) {
                    DiagnosticLog.info(signer.context, "SHORT_REDIRECT", "resolved_url=" + resolved)
                    LiveShareParser.extractLiveId(resolved.toString())?.let {
                        DiagnosticLog.info(signer.context, "SHORT_RESULT", "room id extracted from resolved URL=" + it)
                        return it
                    }
                    currentUrl = resolved
                    continue
                } else {
                    DiagnosticLog.warn(signer.context, "SHORT_REDIRECT", "redirect candidate could not be parsed as URL")
                }
            }

            // Some share pages put the live room id in JSON or a script variable
            // without using a conventional HTTP Location header.
            LiveShareParser.extractLiveId(LiveShareParser.decodeRepeated(body))?.let { return it }
            if (responseCode !in 300..399) break
        }

        DiagnosticLog.warn(signer.context, "SHORT_FAIL", "no live room id after 10 hops; last=" + lastAddress)
        throw IllegalArgumentException(
            "短链接已访问，但抖音没有返回可识别的 live.douyin.com 房间号。最后跳转地址：$lastAddress。请确认分享链接仍有效。"
        )
    }

    private fun bodyClues(body: String): String {
        val markers = listOf("location", "web_rid", "live.douyin.com", "redirect", "error_code", "status_code", "room_id")
        val snippets = ArrayList<String>()
        for (marker in markers) {
            val index = body.indexOf(marker, ignoreCase = true)
            if (index >= 0) {
                val start = (index - 80).coerceAtLeast(0)
                val end = (index + marker.length + 140).coerceAtMost(body.length)
                snippets += body.substring(start, end).replace(Regex("""\s+"""), " ")
            }
            if (snippets.size >= 5) break
        }
        return if (snippets.isEmpty()) "(no known markers)" else snippets.joinToString(" || ").take(700)
    }

    private fun resolveRoom(liveId: String): RoomContext {
        val homeRequest = Request.Builder()
            .url("https://live.douyin.com/")
            .header("User-Agent", USER_AGENT)
            .get()
            .build()
        val ttwid = http.newCall(homeRequest).execute().use { response ->
            val setCookies = response.headers.values("Set-Cookie")
            DiagnosticLog.info(
                signer.context,
                "COOKIE_BOOTSTRAP",
                "home_http=" + response.code + "; set_cookie_headers=" + setCookies.size +
                    "; ttwid_present=" + setCookies.any { it.contains("ttwid=") }
            )
            setCookies.firstNotNullOfOrNull { cookie ->
                Regex("""(?:^|;\s*)ttwid=([^;]+)""").find(cookie)?.groupValues?.getOrNull(1)
            }
        } ?: throw IllegalStateException("无法取得临时 ttwid，抖音可能已调整网页访问验证。")
        DiagnosticLog.info(signer.context, "COOKIE_BOOTSTRAP", "ttwid cookie acquired; chars=" + ttwid.length)

        val pageCookie = "ttwid=$ttwid; msToken=${randomToken(32)}; __ac_nonce=0123407cc00a9e438deb4"
        val pageRequest = Request.Builder()
            .url("https://live.douyin.com/$liveId")
            .header("User-Agent", USER_AGENT)
            .header("Cookie", pageCookie)
            .get()
            .build()
        val pageResponse = http.newCall(pageRequest).execute()
        val resolvedPageUrl = pageResponse.request.url.toString()
        val pageCode = pageResponse.code
        val pageType = pageResponse.header("Content-Type").orEmpty()
        val pageBody = try { pageResponse.body?.string().orEmpty() } finally { pageResponse.close() }
        DiagnosticLog.info(
            signer.context,
            "LIVE_PAGE",
            "http=" + pageCode + "; final_url=" + resolvedPageUrl + "; content_type=" + pageType +
                "; body_chars=" + pageBody.length + "; has_room_marker=" + pageBody.contains("roomId", true) +
                "; has_live_state=" + pageBody.contains("LIVE", true)
        )
        val finalLiveId = LiveShareParser.extractLiveId(resolvedPageUrl) ?: liveId

        val enterUrl = HttpUrl.Builder()
            .scheme("https")
            .host("live.douyin.com")
            .addPathSegments("webcast/room/web/enter/")
            .addQueryParameter("aid", "6383")
            .addQueryParameter("app_name", "douyin_web")
            .addQueryParameter("live_id", "1")
            .addQueryParameter("device_platform", "web")
            .addQueryParameter("language", "zh-CN")
            .addQueryParameter("enter_from", "web_live")
            .addQueryParameter("cookie_enabled", "true")
            .addQueryParameter("screen_width", "1920")
            .addQueryParameter("screen_height", "1080")
            .addQueryParameter("browser_language", "zh-CN")
            .addQueryParameter("browser_platform", "Win32")
            .addQueryParameter("browser_name", "Mozilla")
            .addQueryParameter("browser_version", USER_AGENT)
            .addQueryParameter("browser_online", "true")
            .addQueryParameter("tz_name", "Asia/Shanghai")
            .addQueryParameter("web_rid", finalLiveId)
            .build()

        val enterRequest = Request.Builder()
            .url(enterUrl)
            .header("User-Agent", USER_AGENT)
            .header("Referer", "https://live.douyin.com/$finalLiveId")
            .header("Cookie", "ttwid=$ttwid")
            .get()
            .build()

        val jsonText = http.newCall(enterRequest).execute().use { response ->
            val responseBody = response.body?.string().orEmpty()
            DiagnosticLog.info(
                signer.context,
                "ROOM_ENTER",
                "http=" + response.code + "; content_type=" + response.header("Content-Type") +
                    "; body_chars=" + responseBody.length + "; success=" + response.isSuccessful
            )
            if (!response.isSuccessful) {
                DiagnosticLog.warn(signer.context, "ROOM_ENTER", "body_preview=" + responseBody.take(500))
                throw IllegalStateException("直播间信息请求失败：HTTP ${response.code}")
            }
            responseBody.ifBlank { throw IllegalStateException("抖音没有返回直播间信息。") }
        }
        val root = JsonParser.parseString(jsonText).asJsonObject
        DiagnosticLog.info(
            signer.context,
            "ROOM_ENTER_JSON",
            "root_keys=" + root.keySet().joinToString(",") + "; status_code=" + root.get("status_code")
        )
        val data = root.getAsJsonObject("data") ?: throw IllegalStateException("返回数据中没有 data 字段。")
        DiagnosticLog.info(signer.context, "ROOM_ENTER_JSON", "data_keys=" + data.keySet().joinToString(","))
        val roomId = data.get("enter_room_id")?.asString
            ?.takeIf { it.isNotBlank() && it != "0" }
            ?: data.getAsJsonArray("data")?.firstOrNull()?.asJsonObject?.get("id_str")?.asString
            ?: throw IllegalStateException("无法从分享链接解析直播 room_id。")
        DiagnosticLog.info(signer.context, "ROOM_ENTER_JSON", "room_id parsed=" + roomId)
        val firstRoom = data.getAsJsonArray("data")?.firstOrNull()?.asJsonObject
        val title = firstRoom?.get("title")?.asString?.takeIf { it.isNotBlank() } ?: "抖音直播间"
        val userUniqueId = (7_300_000_000_000_000_000L + Random.nextLong(0L, 100_000_000_000_000L)).toString()
        return RoomContext(finalLiveId, roomId, title, ttwid, userUniqueId)
    }

    private fun buildWsParams(room: RoomContext): LinkedHashMap<String, String> {
        val now = System.currentTimeMillis()
        val wrds = "${now}${Random.nextInt(100_000, 999_999)}"
        val ext = listOf(
            "internal_src:dim",
            "wss_push_room_id:${room.roomId}",
            "wss_push_did:${room.userUniqueId}",
            "first_req_ms:$now",
            "fetch_time:$now",
            "seq:1",
            "wss_info:0-$now-0-0",
            "wrds_v:$wrds"
        ).joinToString("|")

        return linkedMapOf(
            "app_name" to "douyin_web",
            "version_code" to "180800",
            "webcast_sdk_version" to "1.0.14-beta.0",
            "update_version_code" to "1.0.14-beta.0",
            "compress" to "gzip",
            "device_platform" to "web",
            "cookie_enabled" to "true",
            "screen_width" to "1920",
            "screen_height" to "1080",
            "browser_language" to "zh-CN",
            "browser_platform" to "Win32",
            "browser_name" to "Mozilla",
            "browser_version" to USER_AGENT,
            "browser_online" to "true",
            "tz_name" to "Asia/Shanghai",
            "cursor" to "d-1_u-1_fh-${room.userUniqueId}_t-${now}_r-1",
            "internal_ext" to ext,
            "host" to "https://live.douyin.com",
            "aid" to "6383",
            "live_id" to "1",
            "did_rule" to "3",
            "endpoint" to "live_pc",
            "support_wrds" to "1",
            "user_unique_id" to room.userUniqueId,
            "im_path" to "/webcast/im/fetch/",
            "identity" to "audience",
            "need_persist_msg_count" to "15",
            "room_id" to room.roomId,
            "heartbeatDuration" to "0",
            "sub_room_id" to "",
            "sub_channel_id" to "",
            "device_type" to "",
            "ac" to ""
        )
    }

    private fun signatureInput(params: Map<String, String>): String {
        val keys = listOf(
            "live_id", "aid", "version_code", "webcast_sdk_version", "room_id",
            "sub_room_id", "sub_channel_id", "did_rule", "user_unique_id",
            "device_platform", "device_type", "ac", "identity"
        )
        return keys.joinToString(",") { key -> "$key=${params[key].orEmpty()}" }
    }

    private fun md5Hex(input: String): String =
        MessageDigest.getInstance("MD5")
            .digest(input.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun connect(room: RoomContext, params: Map<String, String>, signature: String) {
        if (stopped) return
        val base = HttpUrl.Builder()
            .scheme("https")
            .host("webcast100-ws-web-lq.douyin.com")
            .addPathSegments("webcast/im/push/v2/")
            .build()
        val urlBuilder = base.newBuilder()
        params.forEach { (key, value) -> urlBuilder.addQueryParameter(key, value) }
        val url = urlBuilder.addQueryParameter("signature", signature).build()

        DiagnosticLog.info(
            signer.context,
            "WS_CONNECT",
            "opening wss://webcast100-ws-web-lq.douyin.com/webcast/im/push/v2/; room_id=" +
                room.roomId + "; live_id=" + room.liveId + "; query_param_count=" + params.size +
                "; signature_chars=" + signature.length
        )
        listener.onStatus("已生成连接签名，正在连接直播数据…")
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Origin", "https://live.douyin.com")
            .header("Referer", "https://live.douyin.com/${room.liveId}")
            .header("Cookie", "ttwid=${room.ttwid}")
            .build()

        socket = wsHttp.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (stopped) {
                    webSocket.close(1000, "stopped")
                    return
                }
                DiagnosticLog.info(
                    signer.context,
                    "WS_OPEN",
                    "connected; http=" + response.code + "; protocol=" + response.header("Sec-WebSocket-Protocol") +
                        "; server=" + response.header("Server")
                )
                status("WebSocket 已连接，等待在线人数统计消息…")
                startHeartbeat(webSocket)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                DiagnosticLog.warn(signer.context, "WS_TEXT", "received text frame; chars=" + text.length + "; preview=" + text.take(240))
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                receivedFrames++
                if (receivedFrames <= 5 || receivedFrames % 30L == 0L) {
                    DiagnosticLog.info(signer.context, "WS_FRAME", "binary frame #" + receivedFrames + "; bytes=" + bytes.size)
                }
                try {
                    val decoded = ProtoWire.decodePushFrame(bytes.toByteArray())
                    if (decoded == null) {
                        if (receivedFrames <= 10) {
                            val head = bytes.toByteArray().take(24).joinToString(" ") { "%02x".format(it) }
                            DiagnosticLog.warn(signer.context, "PROTO", "frame envelope not recognized; head_hex=" + head)
                        }
                        return
                    }
                    parsedFrames++
                    receivedSamples += decoded.samples.size
                    DiagnosticLog.info(
                        signer.context,
                        "PROTO",
                        "decoded frame #" + parsedFrames + "; need_ack=" + decoded.needAck +
                            "; samples=" + decoded.samples.size +
                            "; methods=" + decoded.samples.joinToString(",") { it.method }
                    )
                    if (decoded.needAck) {
                        webSocket.send(ByteString.of(*ProtoWire.ackFrame(decoded.logId, decoded.internalExt)))
                    }
                    decoded.samples.forEach { sample ->
                        DiagnosticLog.info(signer.context, "PROTO_SAMPLE", sample.method + "; " + sample.rawSummary)
                        val count = ProtoWire.onlineViewerCount(sample)
                        if (count != null) {
                            DiagnosticLog.info(signer.context, "COUNT", "accepted online count=" + count + "; method=" + sample.method)
                            val source = when (sample.method) {
                                "WebcastRoomUserSeqMessage" -> "WebcastRoomUserSeqMessage.total"
                                else -> "WebcastRoomStatsMessage.onlineCount"
                            }
                            main.post {
                                if (!stopped) listener.onCount(count.toString(), source, sample.rawSummary)
                            }
                        } else if (sample.method == "WebcastRoomUserSeqMessage") {
                            status("收到在线用户序列消息，但当前在线人数值为空；等待下一次实时统计…")
                        } else if (sample.method == "WebcastRoomStatsMessage") {
                            status("收到辅助统计消息，但不是明确的在线人数指标；不作为人数显示")
                        }
                    }
                } catch (error: Exception) {
                    DiagnosticLog.error(signer.context, "PROTO_ERROR", error, "frame_bytes=" + bytes.size)
                    status("收到数据帧，但解析失败：${error.message ?: "未知错误"}")
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                DiagnosticLog.warn(signer.context, "WS_CLOSED", "code=" + code + "; reason=" + reason)
                if (socket !== webSocket) return
                if (!stopped) scheduleReconnect("连接已关闭（$code），准备重连…")
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val bodyPreview = runCatching { response?.peekBody(1024)?.string().orEmpty() }.getOrDefault("")
                DiagnosticLog.error(
                    signer.context,
                    "WS_FAILURE",
                    t,
                    "http=" + (response?.code ?: "no-response") +
                        "; message=" + (response?.message ?: "") +
                        "; body=" + bodyPreview.take(500)
                )
                if (socket !== webSocket) return
                if (!stopped) scheduleReconnect("连接失败：${t.message ?: "未知错误"}；3 秒后重试")
            }
        })
    }

    private fun startHeartbeat(webSocket: WebSocket) {
        heartbeatTask?.let(main::removeCallbacks)
        val task = object : Runnable {
            override fun run() {
                if (stopped || socket !== webSocket) return
                val sent = webSocket.send(ByteString.of(*ProtoWire.heartbeatFrame()))
                heartbeatCount++
                if (heartbeatCount <= 3 || heartbeatCount % 12L == 0L) {
                    DiagnosticLog.info(signer.context, "HEARTBEAT", "count=" + heartbeatCount + "; send_accepted=" + sent)
                }
                main.postDelayed(this, 5_000L)
            }
        }
        heartbeatTask = task
        main.post(task)
    }

    private fun scheduleReconnect(message: String) {
        DiagnosticLog.warn(signer.context, "RECONNECT", message)
        status(message)
        reconnectTask?.let(main::removeCallbacks)
        val task = Runnable {
            if (!stopped && lastInput.isNotBlank()) start(lastInput, fromReconnect = true)
        }
        reconnectTask = task
        main.postDelayed(task, 3_000L)
    }

    private fun randomToken(length: Int): String {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        return buildString(length) { repeat(length) { append(alphabet[Random.nextInt(alphabet.length)]) } }
    }

    companion object {
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36"
    }
}
