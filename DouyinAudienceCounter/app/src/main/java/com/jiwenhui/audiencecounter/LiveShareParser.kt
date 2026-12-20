package com.jiwenhui.audiencecounter

import java.net.URLDecoder

/**
 * Extracts a Douyin live web room id from complete share text, expanded URLs,
 * or the redirect HTML returned by v.douyin.com.
 */
object LiveShareParser {
    private val urlPattern = Regex("""(?i)https?://[^\\s，。<>\\"']+""")

    fun findShareUrl(text: String): String? =
        urlPattern.findAll(text)
            .map { it.value.trimEnd(')', '）', '，', ',', '.', '。', '!', '！', ';', '；') }
            .firstOrNull { candidate ->
                candidate.contains("douyin.com", ignoreCase = true)
            }

    fun decodeRepeated(value: String): String {
        var result = value.replace("\\\\/", "/").replace("\\/", "/")
            .replace("\\u0026", "&").replace("&amp;", "&")
        repeat(3) {
            val decoded = try { URLDecoder.decode(result, "UTF-8") } catch (_: Exception) { result }
            if (decoded == result) return result
            result = decoded
        }
        return result
    }

    fun extractLiveId(value: String): String? {
        val decoded = decodeRepeated(value)
        Regex("""(?i)(?:https?://)?(?:www\\.)?live\\.douyin\\.com/(\\d{6,20})""")
            .find(decoded)?.groupValues?.getOrNull(1)?.let { return it }
        Regex("""(?i)["']?web_rid["']?\\s*[:=]\\s*["']?(\\d{6,20})""")
            .find(decoded)?.groupValues?.getOrNull(1)?.let { return it }
        Regex("""(?i)[?&]web_rid=(\\d{6,20})(?:[&#]|$)""")
            .find(decoded)?.groupValues?.getOrNull(1)?.let { return it }
        val trimmed = decoded.trim()
        if (trimmed.matches(Regex("""\\d{8,20}"""))) return trimmed
        return null
    }

    fun extractRedirectTarget(html: String): String? {
        val decoded = decodeRepeated(html)
        val patterns = listOf(
            Regex("""(?is)(?:window\\.)?location(?:\\.href)?\\s*=\\s*["']([^"']+)["']"""),
            Regex("""(?is)location\\.replace\\s*\\(\\s*["']([^"']+)["']"""),
            Regex("""(?is)<meta[^>]+url\\s*=\\s*([^"' >]+)"""),
            Regex("""(?is)["'](?:url|redirect_url|target_url|share_url)["']\\s*:\\s*["']([^"']+)["']""")
        )
        for (pattern in patterns) {
            val target = pattern.find(decoded)?.groupValues?.getOrNull(1)
            if (!target.isNullOrBlank()) return target.replace("\\\\/", "/").replace("\\u0026", "&")
        }
        // Escaped absolute links are common in server-rendered share pages.
        Regex("""(?is)https?:\\?/\\?/(?:live|v)\\.douyin\\.com/[^\\s"'<>]+""")
            .find(decoded)?.value?.replace("\\\\/", "/")?.replace("\\/", "/")?.let { return it }
        return null
    }
}
