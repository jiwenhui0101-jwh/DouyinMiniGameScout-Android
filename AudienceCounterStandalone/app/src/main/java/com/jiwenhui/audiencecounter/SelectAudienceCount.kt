package com.jiwenhui.audiencecounter

internal fun selectAudienceCount(sample: AudienceSample): String? {
    if (sample.method != "WebcastRoomUserSeqMessage") return null
    return sample.total?.takeIf { it >= 0L }?.toString()
        ?: sample.totalUser?.takeIf { it >= 0L }?.toString()
        ?: sample.totalUserText?.trim()?.takeIf { it.isNotEmpty() }
        ?: sample.totalText?.trim()?.takeIf { it.isNotEmpty() }
}
