package com.jiwenhui.audiencecounter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProtoWireTest {
    @Test
    fun readsVarintField() {
        // Protobuf field 3 (wire type 0), value 123.
        val fields = ProtoWire.parseFields(byteArrayOf(0x18, 0x7b))
        assertEquals(1, fields.size)
        assertEquals(3, fields[0].number)
        assertEquals(123L, fields[0].varint)
    }

    @Test
    fun encodesHeartbeatPayloadType() {
        val fields = ProtoWire.parseFields(ProtoWire.heartbeatFrame())
        assertEquals(1, fields.size)
        assertEquals(7, fields[0].number)
        assertEquals("hb", fields[0].bytes?.toString(Charsets.UTF_8))
    }
    @Test
    fun usesCurrentOnlineTotalNotCumulativeUniqueUsers() {
        val current = AudienceSample(
            "WebcastRoomUserSeqMessage", 42L, 900L, null,
            null, null, null, "total=42; totalUser=900"
        )
        val cumulativeOnly = AudienceSample(
            "WebcastRoomUserSeqMessage", null, 900L, null,
            null, "900", null, "total=null; totalUser=900"
        )
        assertEquals(42L, ProtoWire.onlineViewerCount(current))
        assertNull(ProtoWire.onlineViewerCount(cumulativeOnly))
    }

    @Test
    fun acceptsRoomStatsOnlyWhenMetricIsOnlineCount() {
        val online = AudienceSample(
            "WebcastRoomStatsMessage", 77L, null, 77L,
            null, null, "77", "displayType=1", 1L
        )
        val popularity = AudienceSample(
            "WebcastRoomStatsMessage", 999L, null, 999L,
            null, null, "999", "displayType=2", 2L
        )
        assertEquals(77L, ProtoWire.onlineViewerCount(online))
        assertNull(ProtoWire.onlineViewerCount(popularity))
    }

}
