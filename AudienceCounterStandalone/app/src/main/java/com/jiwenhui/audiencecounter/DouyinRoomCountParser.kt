package com.jiwenhui.audiencecounter

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser

internal data class DouyinRoomCountInfo(
    val roomId: String?,
    val webRid: String?,
    val title: String?,
    val onlineCount: Long?
)

/**
 * Parse the two Douyin room-info APIs without mixing their count fields.
 * App-share reflow/info uses room.user_count for concurrent audience; its
 * room_view_stats.display_value can describe cumulative watched views.
 * The PC web/enter endpoint uses visible display_value for online count.
 */
internal object DouyinRoomCountParser {
    fun parseReflowInfo(json: String): DouyinRoomCountInfo? {
        val root = parseObject(json) ?: return null
        val room = root.obj("data")?.obj("room") ?: return null
        val status = room.long("status")
        if (status != null && status != 2L) return null
        val stats = room.obj("stats")
        val online = firstLong(
            room.long("user_count"),
            room.long("online_user_count"),
            room.long("online_user_for_anchor"),
            stats?.long("user_count"),
            stats?.long("online_user_count"),
            stats?.long("online_user_for_anchor")
        )
        val owner = room.obj("owner")
        val roomId = room.string("id_str") ?: room.long("id")?.toString()
        val webRid = owner?.string("web_rid")
        val title = room.string("title")
        if (roomId == null && webRid == null && title == null && online == null) return null
        return DouyinRoomCountInfo(roomId, webRid, title, online)
    }

    fun parseWebEnterInfo(json: String): DouyinRoomCountInfo? {
        val root = parseObject(json) ?: return null
        val data = root.obj("data") ?: return null
        val rooms = data.array("data") ?: return null
        if (rooms.size() == 0 || !rooms[0].isJsonObject) return null
        val room = rooms[0].asJsonObject
        val status = room.long("status")
        if (status != null && status != 2L) return null
        val viewStats = room.obj("room_view_stats")
        val hidden = viewStats?.bool("is_hidden") == true
        val displayType = viewStats?.long("display_type")
        val online = if (!hidden && (displayType == null || displayType == 1L)) {
            viewStats?.long("display_value")
        } else null
        val owner = room.obj("owner")
        val roomId = data.string("enter_room_id")
            ?: room.string("id_str")
            ?: room.long("id")?.toString()
        val webRid = owner?.string("web_rid")
        val title = room.string("title")
        if (roomId == null && webRid == null && title == null && online == null) return null
        return DouyinRoomCountInfo(roomId, webRid, title, online)
    }

    private fun parseObject(json: String): JsonObject? = try {
        JsonParser.parseString(json).takeIf { it.isJsonObject }?.asJsonObject
    } catch (_: Exception) {
        null
    }
    private fun firstLong(vararg values: Long?): Long? = values.firstOrNull { it != null && it >= 0L }
    private fun JsonObject.obj(name: String): JsonObject? = get(name)?.takeIf { it.isJsonObject }?.asJsonObject
    private fun JsonObject.array(name: String) = get(name)?.takeIf { it.isJsonArray }?.asJsonArray

    private fun JsonObject.string(name: String): String? {
        val value = get(name) ?: return null
        if (value.isJsonNull || !value.isJsonPrimitive) return null
        return value.asString.trim().takeIf { it.isNotEmpty() && it != "null" }
    }

    private fun JsonObject.long(name: String): Long? {
        val raw = string(name) ?: return null
        return raw.replace(",", "").replace("，", "").toLongOrNull()
    }

    private fun JsonObject.bool(name: String): Boolean? {
        val value: JsonElement = get(name) ?: return null
        if (value.isJsonNull || !value.isJsonPrimitive) return null
        return runCatching { value.asBoolean }.getOrNull()
    }
}
