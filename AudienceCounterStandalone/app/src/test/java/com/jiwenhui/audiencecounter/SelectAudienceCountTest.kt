package com.jiwenhui.audiencecounter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SelectAudienceCountTest {
    @Test
    fun prefersLiveTotalAndDoesNotUseCumulativeRoomUsers() {
        val sample = AudienceSample(
            method = "WebcastRoomUserSeqMessage",
            total = 1_695L,
            totalUser = 44_179L,
            displayValue = null,
            totalUserText = "4万+",
            totalText = "1695",
            displayText = "1695",
            rawSummary = ""
        )

        assertEquals("1695", selectAudienceCount(sample))
    }

    @Test
    fun fallsBackToLiveTotalTextRatherThanCumulativeTotalUser() {
        val sample = AudienceSample(
            method = "WebcastRoomUserSeqMessage",
            total = null,
            totalUser = 84_051L,
            displayValue = null,
            totalUserText = "8万+",
            totalText = "8894",
            displayText = "8894",
            rawSummary = ""
        )

        assertEquals("8894", selectAudienceCount(sample))
    }

    @Test
    fun usesAnchorLiveCountAsLastFallback() {
        val sample = AudienceSample(
            method = "WebcastRoomUserSeqMessage",
            total = null,
            totalUser = 0L,
            displayValue = null,
            totalUserText = null,
            totalText = null,
            displayText = "1725",
            rawSummary = ""
        )

        assertEquals("1725", selectAudienceCount(sample))
    }

    @Test
    fun ignoresOtherMessageTypes() {
        val sample = AudienceSample(
            method = "WebcastRoomStatsMessage",
            total = 1_000L,
            totalUser = null,
            displayValue = 2_000L,
            totalUserText = null,
            totalText = null,
            displayText = "2千",
            rawSummary = ""
        )

        assertNull(selectAudienceCount(sample))
    }
}
