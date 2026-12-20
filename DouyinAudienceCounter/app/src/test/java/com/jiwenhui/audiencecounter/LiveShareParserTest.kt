package com.jiwenhui.audiencecounter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class LiveShareParserTest {
    @Test
    fun extractsShortLinkFromFullDouyinShareTextWithoutTrailingShareMetadata() {
        val text = "1- #在抖音，记录美好生活#【陈泽】正在直播，来和我一起支持Ta吧。复制下方链接，打开【抖音】，直接观看直播！ https://v.douyin.com/7ET8IDnbFNM/ 8@4.com:8pm"
        assertEquals(
            "https://v.douyin.com/7ET8IDnbFNM/",
            LiveShareParser.findShareUrl(text)
        )
    }

    @Test
    fun extractsNumericRoomIdFromLiveUrl() {
        assertEquals(
            "1234567890",
            LiveShareParser.extractLiveId("https://live.douyin.com/1234567890?enter_from=share")
        )
    }

    @Test
    fun extractsWebRidFromRedirectPayload() {
        assertEquals(
            "1234567890",
            LiveShareParser.extractLiveId("""{"web_rid":"1234567890"}""")
        )
    }

    @Test
    fun extractsJavascriptRedirectFromSharePage() {
        assertEquals(
            "https://live.douyin.com/1234567890/",
            LiveShareParser.extractRedirectTarget(
                """<script>window.location.href = "https://live.douyin.com/1234567890/";</script>"""
            )
        )
    }

    @Test
    fun decodesEscapedLiveUrl() {
        assertEquals(
            "1234567890",
            LiveShareParser.extractLiveId("""https:\/\/live.douyin.com\/1234567890\/""")
        )
    }
}
