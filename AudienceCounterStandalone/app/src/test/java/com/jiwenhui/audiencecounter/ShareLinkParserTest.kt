package com.jiwenhui.audiencecounter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShareLinkParserTest {
    @Test fun extractsShortUrlFromFullDouyinShareText() {
        val text = "复制此链接，打开抖音，直接观看！ https://v.douyin.com/AbCdEf123/  复制后打开抖音"
        assertEquals(listOf("https://v.douyin.com/AbCdEf123/"), ShareLinkParser.extractUrlsFromShareText(text))
    }

    @Test fun extractsInternalRoomIdFromExpandedAppShareReflowUrl() {
        val url = "https://webcast.amemv.com/douyin/webcast/reflow/7450012345678901234?sec_user_id=MS4wLjABAAAAexample"
        assertEquals("7450012345678901234", ShareLinkParser.extractRoomIdFromUrl(url))
    }

    @Test fun findsReflowUrlEmbeddedInShareText() {
        val text = "直播分享 https://webcast.amemv.com/douyin/webcast/reflow/7450012345678901234?sec_user_id=abc，快来看看"
        assertEquals("7450012345678901234", ShareLinkParser.extractRoomIdFromText(text))
    }

    @Test fun extractsCanonicalLiveWebRid() {
        assertEquals("123456789012345", ShareLinkParser.extractLiveIdFromText("https://live.douyin.com/123456789012345"))
        assertEquals("123456789012345", ShareLinkParser.extractLiveIdFromText("room_id=123456789012345"))
    }

    @Test fun doesNotTreatUnrelatedAmemvPathsAsRoomIds() {
        assertNull(ShareLinkParser.extractRoomIdFromUrl("https://webcast.amemv.com/douyin/webcast/reflow/not-a-number"))
        assertNull(ShareLinkParser.extractRoomIdFromUrl("https://example.com/douyin/webcast/reflow/7450012345678901234"))
    }
}
