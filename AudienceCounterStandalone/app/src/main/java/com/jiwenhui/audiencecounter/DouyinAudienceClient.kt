package com.jiwenhui.audiencecounter

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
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

    private enum class CountEndpoint { APP_SHARE_ROOM_ID, WEB_RID }

    private data class RoomContext(
        val liveId: String,
        val roomId: String,
        val title: String,
        val ttwid: String,
        val userUniqueId: String,
        val countEndpoint: CountEndpoint,
        val initialCount: Long?
    )

    private val main = Handler(Looper.getMainLooper())
    private val io = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val countIo = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val http = OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(true)
        .callTimeout(25, TimeUnit.SECONDS)
        .build()
    private val countHttp = OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(true)
        .callTimeout(8, TimeUnit.SECONDS)
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()
    private val wsHttp = OkHttpClient.Builder()
        .pingInterval(10, TimeUnit.SECONDS)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    @Volatile private var stopped = true
    private var lastInput = ""
    @Volatile private var socket: WebSocket? = null
    private var heartbeatTask: Runnable? = null
    private var watchdogTask: Runnable? = null
    private var countPollTask: Runnable? = null
    private var reconnectTask: Runnable? = null
    private var reconnectAttempt = 0
    @Volatile private var lastInboundAtMs = 0L
    @Volatile private var lastApiCountAtMs = 0L
    @Volatile private var lastApiCountText: String? = null
    private var connectionOpenedAtMs = 0L

    fun start(input: String) {
        val normalized = input.trim()
        if (normalized.isBlank()) {
            listener.onError("先粘贴直播间分享文案、链接或直播间 ID。")
            return
        }
        reconnectAttempt = 0
        startInternal(normalized)
    }

    private fun startInternal(normalized: String) {
        stop()
        lastInput = normalized
        stopped = false
        listener.onStatus("正在解析直播间链接…")

        io.execute {
            try {
                val room = resolveRoom(normalized)
                val params = buildWsParams(room)
                val signInput = signatureInput(params)
                val md5 = md5Hex(signInput)
                main.post {
                    if (stopped) return@post
                    listener.onRoom(room.title, room.liveId, room.roomId)
                    room.initialCount?.let { count ->
                        lastApiCountAtMs = SystemClock.elapsedRealtime()
                        lastApiCountText = count.toString()
                        listener.onCount(
                            count.toString(),
                            if (room.countEndpoint == CountEndpoint.APP_SHARE_ROOM_ID) {
                                "DouyinReflowRoomUserCount"
                            } else {
                                "DouyinWebEnterRoomViewStats"
                            },
                            "initial_count=$count; source=${room.countEndpoint}"
                        )
                    }
                    startCountPolling(room)
                    listener.onStatus("直播间已识别，正在本机生成连接签名…")
                    signer.sign(md5) { result ->
                        if (stopped) return@sign
                        result.fold(
                            onSuccess = { signature ->
                                try {
                                    connect(room, params, signature)
                                } catch (error: Exception) {
                                    fail("WebSocket 连接准备失败：${error.message ?: "未知错误"}")
                                }
                            },
                            onFailure = { error -> fail("本机签名失败：${error.message ?: "未知错误"}") }
                        )
                    }
                }
            } catch (error: Exception) {
                fail(error.message ?: "解析直播间失败")
            }
        }
    }

    fun stop() {
        stopped = true
        heartbeatTask?.let(main::removeCallbacks)
        watchdogTask?.let(main::removeCallbacks)
        countPollTask?.let(main::removeCallbacks)
        reconnectTask?.let(main::removeCallbacks)
        heartbeatTask = null
        watchdogTask = null
        countPollTask = null
        reconnectTask = null
        lastApiCountAtMs = 0L
        lastApiCountText = null
        connectionOpenedAtMs = 0L
        socket?.close(1000, "user stopped")
        socket = null
    }

    fun destroy() {
        stop()
        io.shutdownNow()
        wsHttp.dispatcher.executorService.shutdown()
        wsHttp.connectionPool.evictAll()
        countHttp.dispatcher.executorService.shutdown()
        countHttp.connectionPool.evictAll()
        countIo.shutdownNow()
        http.dispatcher.executorService.shutdown()
        http.connectionPool.evictAll()
    }

    private fun fail(message: String) {
        main.post {
            if (!stopped) listener.onError(message)
        }
    }

    private fun status(message: String) {
        main.post { if (!stopped) listener.onStatus(message) }
    }

    private fun resolveLiveId(input: String): String {
        ShareLinkParser.extractLiveIdFromText(input)?.let { return it }
        val candidates = ShareLinkParser.extractUrlsFromShareText(input)
        if (candidates.isEmpty()) {
            throw IllegalArgumentException("没有在输入内容中找到抖音直播链接。请粘贴完整分享文案、短链接或数字直播间 ID。")
        }

        var lastProblem = "短链接跳转后没有发现可识别的直播间编号"
        for (candidate in candidates) {
            val parsed = candidate.toHttpUrlOrNull()
            if (parsed == null) {
                lastProblem = "分享链接格式无效"
                continue
            }
            if (!ShareLinkParser.isAllowedDouyinHost(parsed.host)) {
                lastProblem = "分享链接不是抖音域名"
                continue
            }
            try {
                val request = Request.Builder()
                    .url(parsed)
                    .header("User-Agent", USER_AGENT)
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    .header("Referer", "https://www.douyin.com/")
                    .get()
                    .build()
                http.newCall(request).execute().use { response ->
                    val finalUrl = response.request.url.toString()
                    ShareLinkParser.extractLiveIdFromText(finalUrl)?.let { return it }
                    val body = response.body?.string().orEmpty()
                    ShareLinkParser.extractLiveIdFromText(body)?.let { return it }
                    Regex(""""web_rid"\s*:\s*"(\d{5,20})"""")
                        .find(body)?.groupValues?.getOrNull(1)?.let { return it }
                    lastProblem = "跳转后仍未识别到 web_rid（HTTP ${response.code}）"
                }
            } catch (error: Exception) {
                lastProblem = "展开分享链接失败：${error.message ?: error.javaClass.simpleName}"
            }
        }
        throw IllegalArgumentException("无法从抖音分享链接识别 live_id。$lastProblem。请确认分享的是直播间，而不是主播主页或短视频。")
    }

    private fun resolveRoom(input: String): RoomContext {
        // App-share links carry an internal room_id, not the web_rid used by the PC web endpoint.
        val sharedRoomId = ShareLinkParser.extractRoomIdFromText(input)
            ?: resolveRoomIdFromShortLink(input)
        val liveId = if (sharedRoomId == null) resolveLiveId(input) else ""

        val homeRequest = Request.Builder()
            .url("https://live.douyin.com/")
            .header("User-Agent", USER_AGENT)
            .get()
            .build()
        val ttwid = http.newCall(homeRequest).execute().use { response ->
            response.headers.values("Set-Cookie")
                .firstNotNullOfOrNull { cookie ->
                    Regex("""(?:^|;\s*)ttwid=([^;]+)""").find(cookie)?.groupValues?.getOrNull(1)
                }
        } ?: throw IllegalStateException("无法取得临时 ttwid，抖音可能已调整网页访问验证。")

        val userUniqueId = (7_300_000_000_000_000_000L + Random.nextLong(0L, 100_000_000_000_000L)).toString()
        if (sharedRoomId != null) {
            status("已识别 App 分享 room_id，正在读取当前在线人数…")
            val info = try {
                fetchReflowRoomInfo(sharedRoomId, ttwid, http)
            } catch (_: Exception) {
                status("房间资料接口暂不可用，将继续使用 WebSocket 推送")
                null
            }
            return RoomContext(
                liveId = info?.webRid.orEmpty(),
                roomId = sharedRoomId,
                title = info?.title?.takeIf { it.isNotBlank() } ?: "抖音直播间",
                ttwid = ttwid,
                userUniqueId = userUniqueId,
                countEndpoint = CountEndpoint.APP_SHARE_ROOM_ID,
                initialCount = info?.onlineCount
            )
        }

        val pageCookie = "ttwid=$ttwid; msToken=${randomToken(48)}; __ac_nonce=0123407cc00a9e438deb4"
        val pageRequest = Request.Builder()
            .url("https://live.douyin.com/$liveId")
            .header("User-Agent", USER_AGENT)
            .header("Cookie", pageCookie)
            .get()
            .build()
        val pageResponse = http.newCall(pageRequest).execute()
        val resolvedPageUrl = pageResponse.request.url.toString()
        pageResponse.close()
        val finalLiveId = ShareLinkParser.extractLiveIdFromText(resolvedPageUrl) ?: liveId
        val info = fetchWebEnterRoomInfo(finalLiveId, ttwid, http)
            ?: throw IllegalStateException("无法从网页直播接口取得直播间信息。")
        val roomId = info.roomId
            ?: throw IllegalStateException("无法从网页直播接口解析内部 room_id。")
        return RoomContext(
            liveId = finalLiveId,
            roomId = roomId,
            title = info.title?.takeIf { it.isNotBlank() } ?: "抖音直播间",
            ttwid = ttwid,
            userUniqueId = userUniqueId,
            countEndpoint = CountEndpoint.WEB_RID,
            initialCount = info.onlineCount
        )
    }

    private fun reflowRoomUrl(roomId: String): HttpUrl =
        HttpUrl.Builder()
            .scheme("https")
            .host("webcast.amemv.com")
            .addPathSegments("webcast/room/reflow/info/")
            .addQueryParameter("type_id", "0")
            .addQueryParameter("live_id", "1")
            .addQueryParameter("room_id", roomId)
            .addQueryParameter("app_id", "1128")
            .build()

    private fun webEnterRoomUrl(webRid: String): HttpUrl =
        HttpUrl.Builder()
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
            .addQueryParameter("web_rid", webRid)
            .build()

    private fun fetchReflowRoomInfo(
        roomId: String,
        ttwid: String,
        client: OkHttpClient
    ): DouyinRoomCountInfo? {
        val request = Request.Builder()
            .url(reflowRoomUrl(roomId))
            .header("User-Agent", USER_AGENT)
            .header("Referer", "https://www.douyin.com/")
            .header("Cookie", "ttwid=$ttwid")
            .header("Accept", "application/json, text/plain, */*")
            .get()
            .build()
        return client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IllegalStateException("分享房间资料请求 HTTP ${response.code}")
            DouyinRoomCountParser.parseReflowInfo(response.body?.string().orEmpty())
        }
    }

    private fun fetchWebEnterRoomInfo(
        webRid: String,
        ttwid: String,
        client: OkHttpClient
    ): DouyinRoomCountInfo? {
        val request = Request.Builder()
            .url(webEnterRoomUrl(webRid))
            .header("User-Agent", USER_AGENT)
            .header("Referer", "https://live.douyin.com/$webRid")
            .header("Cookie", "ttwid=$ttwid")
            .header("Accept", "application/json, text/plain, */*")
            .get()
            .build()
        return client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IllegalStateException("网页直播资料请求 HTTP ${response.code}")
            DouyinRoomCountParser.parseWebEnterInfo(response.body?.string().orEmpty())
        }
    }

    private fun fetchCurrentApiCount(room: RoomContext): Pair<Long, String>? {
        val info = when (room.countEndpoint) {
            CountEndpoint.APP_SHARE_ROOM_ID ->
                fetchReflowRoomInfo(room.roomId, room.ttwid, countHttp)
            CountEndpoint.WEB_RID ->
                fetchWebEnterRoomInfo(room.liveId, room.ttwid, countHttp)
        } ?: return null
        val count = info.onlineCount ?: return null
        val source = if (room.countEndpoint == CountEndpoint.APP_SHARE_ROOM_ID) {
            "DouyinReflowRoomUserCount"
        } else {
            "DouyinWebEnterRoomViewStats"
        }
        return count to source
    }

    private fun startCountPolling(room: RoomContext) {
        countPollTask?.let(main::removeCallbacks)
        val task = object : Runnable {
            override fun run() {
                if (stopped) return
                try {
                    countIo.execute {
                        try {
                            val latest = fetchCurrentApiCount(room)
                            if (latest != null && !stopped) {
                                val (count, source) = latest
                                lastApiCountAtMs = SystemClock.elapsedRealtime()
                                val value = count.toString()
                                val changed = lastApiCountText != value
                                lastApiCountText = value
                                if (changed) {
                                    main.post {
                                        if (!stopped) {
                                            listener.onCount(
                                                value,
                                                source,
                                                "count=$value; interval=3500ms; source=$source"
                                            )
                                        }
                                    }
                                }
                            }
                        } catch (_: Exception) {
                            // The socket remains the fallback when the room-info endpoint is temporarily unavailable.
                        } finally {
                            main.post {
                                if (!stopped) main.postDelayed(this, 3_500L)
                            }
                        }
                    }
                } catch (_: Exception) {
                    if (!stopped) main.postDelayed(this, 3_500L)
                }
            }
        }
        countPollTask = task
        main.post(task)
    }

    private fun resolveRoomIdFromShortLink(raw: String): String? {
        for (candidate in ShareLinkParser.extractUrlsFromShareText(raw)) {
            val parsed = candidate.toHttpUrlOrNull() ?: continue
            if (!ShareLinkParser.isAllowedDouyinHost(parsed.host)) continue
            try {
                val request = Request.Builder()
                    .url(parsed)
                    .header("User-Agent", USER_AGENT)
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    .header("Referer", "https://www.douyin.com/")
                    .get()
                    .build()
                http.newCall(request).execute().use { response ->
                    val finalUrl = response.request.url.toString()
                    ShareLinkParser.extractRoomIdFromUrl(finalUrl)?.let { return it }
                    val body = response.body?.string().orEmpty()
                    ShareLinkParser.extractRoomIdFromText(body)?.let { return it }
                }
            } catch (error: Exception) {
                status("短链展开遇到网络问题，正在尝试其他分享地址…")
            }
        }
        return null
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
        // OkHttp HttpUrl only accepts http/https as canonical URL schemes.
        // newWebSocket performs the TLS WebSocket upgrade over this HTTPS URL.
        val url = WebcastSocketUrl.build(
            host = "webcast100-ws-web-lq.douyin.com",
            params = params,
            signature = signature
        )

        listener.onStatus("签名已生成，正在发起安全 WebSocket 握手…")
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Origin", "https://live.douyin.com")
            .header("Referer", room.liveId.takeIf { it.isNotBlank() }?.let { "https://live.douyin.com/$it" } ?: "https://live.douyin.com/")
            .header("Cookie", "ttwid=${room.ttwid}")
            .build()

        socket = wsHttp.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                connectionOpenedAtMs = SystemClock.elapsedRealtime()
                lastInboundAtMs = connectionOpenedAtMs
                if (stopped) {
                    webSocket.close(1000, "stopped")
                    return
                }
                status("WebSocket 已连接，等待在线人数统计消息…")
                startHeartbeat(webSocket)
                startWatchdog(webSocket)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                lastInboundAtMs = SystemClock.elapsedRealtime()
                try {
                    val decoded = ProtoWire.decodePushFrame(bytes.toByteArray()) ?: return
                    if (decoded.needAck) {
                        webSocket.send(ByteString.of(*ProtoWire.ackFrame(decoded.logId, decoded.internalExt)))
                    }
                    decoded.samples.forEach { sample ->
                        val countText = selectAudienceCount(sample) ?: return@forEach
                        val apiFresh = SystemClock.elapsedRealtime() - lastApiCountAtMs < 12_000L
                        if (apiFresh) {
                            status("WebSocket 候选人数=$countText；API 房间人数保持主显示")
                        } else {
                            main.post {
                                if (!stopped) listener.onCount(countText, sample.method, sample.rawSummary)
                            }
                        }
                    }
                } catch (error: Exception) {
                    status("收到数据帧，但解析失败：${error.message ?: "未知错误"}")
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                lastInboundAtMs = SystemClock.elapsedRealtime()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (socket !== webSocket) return
                socket = null
                if (!stopped) scheduleReconnect("连接已关闭（$code / $reason）")
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (socket !== webSocket) return
                socket = null
                if (!stopped) scheduleReconnect("连接失败：${t.message ?: "未知错误"}；HTTP=${response?.code ?: "无响应码"}")
            }
        })
    }

    private fun startHeartbeat(webSocket: WebSocket) {
        heartbeatTask?.let(main::removeCallbacks)
        val task = object : Runnable {
            override fun run() {
                if (stopped || socket !== webSocket) return
                val sent = webSocket.send(ByteString.of(*ProtoWire.heartbeatFrame()))
                if (!sent) {
                    socket = null
                    webSocket.cancel()
                    scheduleReconnect("应用层心跳发送失败")
                    return
                }
                main.postDelayed(this, 5_000L)
            }
        }
        heartbeatTask = task
        main.post(task)
    }

    private fun startWatchdog(webSocket: WebSocket) {
        watchdogTask?.let(main::removeCallbacks)
        lastInboundAtMs = SystemClock.elapsedRealtime()
        val task = object : Runnable {
            override fun run() {
                if (stopped || socket !== webSocket) return
                val silentFor = SystemClock.elapsedRealtime() - lastInboundAtMs
                if (silentFor >= 90_000L) {
                    socket = null
                    webSocket.cancel()
                    scheduleReconnect("服务端数据通道超过 90 秒没有收到数据，正在恢复连接")
                    return
                }
                main.postDelayed(this, 15_000L)
            }
        }
        watchdogTask = task
        main.postDelayed(task, 15_000L)
    }

    private fun scheduleReconnect(message: String) {
        if (stopped || reconnectTask != null) return
        val now = SystemClock.elapsedRealtime()
        if (connectionOpenedAtMs > 0L && now - connectionOpenedAtMs >= 120_000L) {
            reconnectAttempt = 0
        }
        connectionOpenedAtMs = 0L
        reconnectAttempt = (reconnectAttempt + 1).coerceAtMost(5)
        val delaySeconds = minOf(30L, 3L shl (reconnectAttempt - 1))
        status("$message；${delaySeconds} 秒后第 ${reconnectAttempt} 次重连")
        val task = Runnable {
            reconnectTask = null
            if (!stopped && lastInput.isNotBlank()) startInternal(lastInput)
        }
        reconnectTask = task
        main.postDelayed(task, delaySeconds * 1_000L)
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
