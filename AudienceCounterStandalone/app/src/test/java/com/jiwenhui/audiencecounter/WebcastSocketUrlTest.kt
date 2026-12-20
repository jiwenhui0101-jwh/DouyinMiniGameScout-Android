package com.jiwenhui.audiencecounter

import org.junit.Assert.assertEquals
import org.junit.Test

class WebcastSocketUrlTest {
    @Test fun buildsHttpsUrlForSecureWebSocketUpgrade() {
        val url = WebcastSocketUrl.build(
            host = "webcast100-ws-web-lq.douyin.com",
            params = linkedMapOf("room_id" to "7721383953554852623", "identity" to "audience"),
            signature = "test-signature"
        )

        assertEquals("https", url.scheme)
        assertEquals("webcast100-ws-web-lq.douyin.com", url.host)
        assertEquals("/webcast/im/push/v2/", url.encodedPath)
        assertEquals("7721383953554852623", url.queryParameter("room_id"))
        assertEquals("audience", url.queryParameter("identity"))
        assertEquals("test-signature", url.queryParameter("signature"))
    }
}
