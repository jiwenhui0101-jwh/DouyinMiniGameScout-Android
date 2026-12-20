package com.jiwenhui.audiencecounter

import org.junit.Assert.assertEquals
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
}
