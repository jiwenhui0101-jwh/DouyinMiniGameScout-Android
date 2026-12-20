package com.jiwenhui.audiencecounter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AudienceCountSelectionTest {
    @Test fun prefersTotalFromUserSequence() {
        val sample = AudienceSample("WebcastRoomUserSeqMessage", 581, 642, null,
            "642", "581", null, "total=581; totalUser=642")
        assertEquals("581", selectAudienceCount(sample))
    }

    @Test fun fallsBackToTotalUserWhenTotalIsAbsent() {
        val sample = AudienceSample("WebcastRoomUserSeqMessage", null, 642, null,
            "642", null, null, "total=null; totalUser=642")
        assertEquals("642", selectAudienceCount(sample))
    }

    @Test fun ignoresRoomStatsDisplayValue() {
        val sample = AudienceSample("WebcastRoomStatsMessage", 10000, null, 7777,
            null, null, "热度", "displayValue=7777")
        assertNull(selectAudienceCount(sample))
    }
}
