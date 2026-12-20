package com.jiwenhui.audiencecounter

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Share-link parser aligned with the resolver used by DouyinPkMobile. */
internal object ShareLinkParser {
    private val urlInText = Regex(
        """https?://[^\s<>"'，。！？；]+""",
        RegexOption.IGNORE_CASE
    )
    private val liveIdPatterns = listOf(
        Regex("""live\.douyin\.com/(\d{5,20})""", RegexOption.IGNORE_CASE),
        Regex("""douyin\.com/follow/live/(\d{5,20})""", RegexOption.IGNORE_CASE),
        Regex("""(?:web_rid|room_id|room_id_str)=(\d{5,20})""", RegexOption.IGNORE_CASE)
    )

    fun extractUrlsFromShareText(raw: String): List<String> {
        val extracted = urlInText.findAll(raw)
            .map { it.value.trim().trimEnd('.', ',', ';', ':', '。', '，', '！', '？', ')', '）', '】', ']') }
            .filter { it.isNotBlank() }
            .toList()
        if (extracted.isNotEmpty()) return extracted.distinct()

        val trimmed = raw.trim().trimEnd('.', ',', ';', ':', '。', '，', '！', '？', ')', '）', '】', ']')
        if (trimmed.isBlank() || trimmed.any { it.isWhitespace() }) return emptyList()
        val candidate = when {
            trimmed.startsWith("https://", true) || trimmed.startsWith("http://", true) -> trimmed
            trimmed.startsWith("v.douyin.com/", true) ||
                trimmed.startsWith("iesdouyin.com/", true) ||
                trimmed.startsWith("www.douyin.com/", true) ||
                trimmed.startsWith("live.douyin.com/", true) -> "https://$trimmed"
            else -> return emptyList()
        }
        return listOf(candidate)
    }

    fun extractLiveIdFromText(raw: String): String? {
        val value = raw.trim()
        if (value.matches(Regex("""\d{5,20}"""))) return value
        liveIdPatterns.forEach { pattern ->
            pattern.find(value)?.groupValues?.getOrNull(1)?.let { return it }
        }
        return null
    }

    fun extractRoomIdFromUrl(url: String): String? {
        val parsed = url.toHttpUrlOrNull() ?: return null
        if (!parsed.host.equals("amemv.com", true) && !parsed.host.endsWith(".amemv.com", true)) return null
        val segments = parsed.pathSegments
        val reflowIndex = segments.indexOfLast { it.equals("reflow", true) }
        val roomId = segments.getOrNull(reflowIndex + 1) ?: return null
        return roomId.takeIf { it.matches(Regex("""\d{15,20}""")) }
    }

    fun extractRoomIdFromText(raw: String): String? {
        extractRoomIdFromUrl(raw)?.let { return it }
        return extractUrlsFromShareText(raw).firstNotNullOfOrNull(::extractRoomIdFromUrl)
    }

    fun isAllowedDouyinHost(host: String): Boolean =
        host.equals("douyin.com", true) ||
            host.endsWith(".douyin.com", true) ||
            host.equals("iesdouyin.com", true) ||
            host.endsWith(".iesdouyin.com", true)
}
