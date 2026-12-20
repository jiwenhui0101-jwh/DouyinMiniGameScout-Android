package com.jiwenhui.audiencecounter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ProtoWireTest {
    @Test fun readsVarintField() {
        val fields = ProtoWire.parseFields(byteArrayOf(0x18, 0x7b))
        assertEquals(1, fields.size)
        assertEquals(3, fields[0].number)
        assertEquals(123L, fields[0].varint)
    }

    @Test fun encodesHeartbeatPayloadType() {
        val fields = ProtoWire.parseFields(ProtoWire.heartbeatFrame())
        assertEquals(1, fields.size)
        assertEquals(7, fields[0].number)
        assertEquals("hb", fields[0].bytes?.toString(Charsets.UTF_8))
    }

    @Test fun decodesRoomUserSequenceTotalFieldAsAudienceCount() {
        // RoomUserSeqMessage: total=581 (field 3), totalUser=642 (field 7).
        val roomPayload = varintField(3, 581) + varintField(7, 642)
        val message = bytesField(1, "WebcastRoomUserSeqMessage".toByteArray()) +
            bytesField(2, roomPayload)
        val frame = bytesField(8, bytesField(1, message))
        val decoded = ProtoWire.decodePushFrame(frame)
        assertNotNull(decoded)
        val sample = decoded!!.samples.first()
        assertEquals("581", selectAudienceCount(sample))
        assertEquals(642L, sample.totalUser)
    }

    @Test fun roomStatsDisplayValueIsNotSelectedAsViewerCount() {
        // RoomStatsMessage field 5 is a display/popularity value, not the UserSeq count.
        val roomPayload = varintField(5, 9999) + varintField(9, 12000)
        val message = bytesField(1, "WebcastRoomStatsMessage".toByteArray()) +
            bytesField(2, roomPayload)
        val frame = bytesField(8, bytesField(1, message))
        val sample = ProtoWire.decodePushFrame(frame)!!.samples.first()
        assertNull(selectAudienceCount(sample))
    }

    private fun varintField(number: Int, value: Long): ByteArray =
        varint((number shl 3).toLong()) + varint(value)

    private fun bytesField(number: Int, bytes: ByteArray): ByteArray =
        varint(((number shl 3) or 2).toLong()) + varint(bytes.size.toLong()) + bytes

    private fun varint(input: Long): ByteArray {
        var value = input
        val out = ArrayList<Byte>()
        while ((value and -128L) != 0L) {
            out.add(((value and 0x7fL) or 0x80L).toByte())
            value = value ushr 7
        }
        out.add(value.toByte())
        return out.toByteArray()
    }
}
