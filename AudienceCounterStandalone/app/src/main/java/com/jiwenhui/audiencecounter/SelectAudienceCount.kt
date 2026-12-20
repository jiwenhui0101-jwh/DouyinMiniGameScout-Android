package com.jiwenhui.audiencecounter

internal fun selectAudienceCount(sample: AudienceSample): String? {
    if (sample.method != "WebcastRoomUserSeqMessage") return null

    // UserSeq.total / totalText / onlineUserForAnchor are the live audience
    // values observed in diagnostics. totalUser and totalUserText are the
    // cumulative room-user figures and must never be presented as online count.
    return sample.total?.takeIf { it >= 0L }?.toString()
        ?: sample.totalText?.trim()?.takeIf { it.isNotEmpty() }
        ?: sample.displayText?.trim()?.takeIf { it.isNotEmpty() }
}
