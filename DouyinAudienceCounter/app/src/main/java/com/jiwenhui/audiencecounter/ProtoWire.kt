package com.jiwenhui.audiencecounter

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream

data class AudienceSample(
    val method: String,
    val total: Long?,
    val totalUser: Long?,
    val displayValue: Long?,
    val totalUserText: String?,
    val totalText: String?,
    val displayText: String?,
    val rawSummary: String,
    val displayType: Long? = null
)

data class DecodedPush(
    val logId: Long,
    val needAck: Boolean,
    val internalExt: String,
    val samples: List<AudienceSample>
)

/**
 * Small protobuf wire reader for only the Webcast envelope and room-stat fields
 * used by this app. Unknown fields are skipped rather than interpreted.
 */
object ProtoWire {
    data class Field(
        val number: Int,
        val wireType: Int,
        val varint: Long? = null,
        val bytes: ByteArray? = null
    )

    /**
     * Returns only protocol fields documented as current online audience.
     * totalUser is cumulative unique viewers, not the current room population.
     */
    fun onlineViewerCount(sample: AudienceSample): Long? {
        val value = when {
            sample.method == "WebcastRoomUserSeqMessage" -> sample.total
            sample.method == "WebcastRoomStatsMessage" && sample.displayType == 1L ->
                sample.displayValue ?: sample.total
            else -> null
        }
        return value?.takeIf { it > 0L }
    }

    fun decodePushFrame(frameBytes: ByteArray): DecodedPush? {
        val frame = parseFields(frameBytes)
        val payload = frame.firstOrNull { it.number == 8 && it.wireType == 2 }?.bytes ?: return null
        val logId = frame.firstOrNull { it.number == 2 && it.wireType == 0 }?.varint ?: 0L

        val unpacked = try {
            GZIPInputStream(ByteArrayInputStream(payload)).use { it.readBytes() }
        } catch (_: Exception) {
            payload
        }
        val response = parseFields(unpacked)
        val needAck = response.firstOrNull { it.number == 9 && it.wireType == 0 }?.varint == 1L
        val internalExt = response.firstOrNull { it.number == 5 && it.wireType == 2 }
            ?.bytes?.toString(Charsets.UTF_8).orEmpty()

        val samples = response
            .filter { it.number == 1 && it.wireType == 2 }
            .mapNotNull { it.bytes?.let(::parseMessage) }
            .filterNotNull()
        return DecodedPush(logId, needAck, internalExt, samples)
    }

    private fun parseMessage(messageBytes: ByteArray): AudienceSample? {
        val message = parseFields(messageBytes)
        val method = message.firstOrNull { it.number == 1 && it.wireType == 2 }
            ?.bytes?.toString(Charsets.UTF_8) ?: return null
        val payload = message.firstOrNull { it.number == 2 && it.wireType == 2 }?.bytes ?: return null
        val fields = parseFields(payload)

        return when (method) {
            "WebcastRoomUserSeqMessage" -> {
                val total = fields.firstVarint(3)
                val totalUser = fields.firstVarint(7)
                val totalUserText = fields.firstString(8)
                val totalText = fields.firstString(9)
                val displayText = fields.firstString(10)
                if (total == null && totalUser == null && totalUserText == null) null
                else AudienceSample(
                    method, total, totalUser, null,
                    totalUserText, totalText, displayText,
                    "total=$total; totalUser=$totalUser; totalUserStr=$totalUserText; totalStr=$totalText; onlineUserForAnchor=$displayText"
                )
            }
            "WebcastRoomStatsMessage" -> {
                val displayValue = fields.firstVarint(5)
                val total = fields.firstVarint(9)
                val displayText = listOf(2, 3, 4).mapNotNull { fields.firstString(it) }.joinToString(" / ")
                    .ifBlank { null }
                val displayType = fields.firstVarint(10)
                if (displayValue == null && total == null && displayText == null) null
                else AudienceSample(
                    method, total, null, displayValue,
                    null, null, displayText,
                    "displayValue=$displayValue; total=$total; displayType=$displayType; displayText=$displayText",
                    displayType
                )
            }
            else -> null
        }
    }

    private fun List<Field>.firstVarint(number: Int): Long? =
        firstOrNull { it.number == number && it.wireType == 0 }?.varint

    private fun List<Field>.firstString(number: Int): String? =
        firstOrNull { it.number == number && it.wireType == 2 }?.bytes?.toString(Charsets.UTF_8)

    fun parseFields(data: ByteArray): List<Field> {
        val result = ArrayList<Field>()
        var index = 0
        while (index < data.size) {
            val tagRead = readVarint(data, index) ?: break
            index = tagRead.second
            val tag = tagRead.first
            val number = (tag ushr 3).toInt()
            val wire = (tag and 7L).toInt()
            if (number <= 0) break

            when (wire) {
                0 -> {
                    val value = readVarint(data, index) ?: break
                    index = value.second
                    result += Field(number, wire, varint = value.first)
                }
                1 -> {
                    if (index + 8 > data.size) break
                    index += 8
                    result += Field(number, wire)
                }
                2 -> {
                    val lengthRead = readVarint(data, index) ?: break
                    index = lengthRead.second
                    val length = lengthRead.first
                    if (length < 0 || length > (data.size - index).toLong()) break
                    val end = index + length.toInt()
                    result += Field(number, wire, bytes = data.copyOfRange(index, end))
                    index = end
                }
                5 -> {
                    if (index + 4 > data.size) break
                    index += 4
                    result += Field(number, wire)
                }
                else -> break
            }
        }
        return result
    }

    private fun readVarint(data: ByteArray, start: Int): Pair<Long, Int>? {
        var value = 0L
        var shift = 0
        var index = start
        while (index < data.size && shift < 64) {
            val b = data[index].toInt() and 0xff
            value = value or ((b and 0x7f).toLong() shl shift)
            index++
            if ((b and 0x80) == 0) return value to index
            shift += 7
        }
        return null
    }

    private fun writeVarint(value: Long): ByteArray {
        val out = ByteArrayOutputStream()
        var v = value
        while ((v and -128L) != 0L) {
            out.write(((v and 0x7fL) or 0x80L).toInt())
            v = v ushr 7
        }
        out.write(v.toInt())
        return out.toByteArray()
    }

    private fun writeVarintField(number: Int, value: Long): ByteArray =
        writeVarint((number shl 3).toLong()) + writeVarint(value)

    private fun writeBytesField(number: Int, bytes: ByteArray): ByteArray =
        writeVarint(((number shl 3) or 2).toLong()) + writeVarint(bytes.size.toLong()) + bytes

    fun heartbeatFrame(): ByteArray =
        writeBytesField(7, "hb".toByteArray(Charsets.UTF_8))

    fun ackFrame(logId: Long, internalExt: String): ByteArray =
        writeVarintField(2, logId) +
            writeBytesField(7, "ack".toByteArray(Charsets.UTF_8)) +
            writeBytesField(8, internalExt.toByteArray(Charsets.UTF_8))
}
