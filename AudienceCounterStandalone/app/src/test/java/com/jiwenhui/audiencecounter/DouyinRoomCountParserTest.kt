package com.jiwenhui.audiencecounter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DouyinRoomCountParserTest {
    @Test
    fun appShareUsesConcurrentUserCountNotCumulativeViewStats() {
        val json = """
            {"data":{"room":{
              "id_str":"7721383953554852623","status":2,"title":"测试直播间",
              "user_count":16109,
              "stats":{"total_user":208693,"total_user_str":"10万+"},
              "room_view_stats":{"display_value":348959,"display_long":"34.9万人看过"},
              "owner":{"web_rid":"615171448842"}
            }}}
        """.trimIndent()
        val info = DouyinRoomCountParser.parseReflowInfo(json)
        assertEquals("7721383953554852623", info?.roomId)
        assertEquals("615171448842", info?.webRid)
        assertEquals("测试直播间", info?.title)
        assertEquals(16109L, info?.onlineCount)
    }

    @Test
    fun appShareNeverFallsBackToCumulativeStatsOrViewStats() {
        val json = """
            {"data":{"room":{
              "id_str":"7721383953554852623","status":2,
              "stats":{"total_user":208693,"total_user_str":"10万+"},
              "room_view_stats":{"display_value":348959}
            }}}
        """.trimIndent()
        val info = DouyinRoomCountParser.parseReflowInfo(json)
        assertEquals("7721383953554852623", info?.roomId)
        assertNull(info?.onlineCount)
    }

    @Test
    fun webEnterUsesVisibleOnlineDisplayValue() {
        val json = """
            {"data":{"enter_room_id":"7300000000000000101","data":[{
              "id_str":"7300000000000000101","status":2,"title":"网页直播间",
              "room_view_stats":{"is_hidden":false,"display_value":4474,"display_type":1}
            }]}}
        """.trimIndent()
        val info = DouyinRoomCountParser.parseWebEnterInfo(json)
        assertEquals("7300000000000000101", info?.roomId)
        assertEquals(4474L, info?.onlineCount)
    }

    @Test
    fun ignoresHiddenOrNonOnlineWebDisplayValues() {
        val hidden = """{"data":{"data":[{"id_str":"1","status":2,"room_view_stats":{"is_hidden":true,"display_value":4474,"display_type":1}}]}}"""
        val popularity = """{"data":{"data":[{"id_str":"1","status":2,"room_view_stats":{"is_hidden":false,"display_value":4474,"display_type":3}}]}}"""
        assertNull(DouyinRoomCountParser.parseWebEnterInfo(hidden)?.onlineCount)
        assertNull(DouyinRoomCountParser.parseWebEnterInfo(popularity)?.onlineCount)
    }

    @Test
    fun rejectsEndedRoom() {
        val json = """{"data":{"room":{"id_str":"1","status":4,"user_count":99}}}"""
        assertNull(DouyinRoomCountParser.parseReflowInfo(json))
    }
}
