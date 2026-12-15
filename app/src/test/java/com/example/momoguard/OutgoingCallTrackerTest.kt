package com.example.momoguard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class OutgoingCallTrackerTest {

    @Before
    fun clearTracker() {
        OutgoingCallTracker.consume(nowMs = Long.MAX_VALUE)
    }

    @Test
    fun freshNumberIsHandedToTheNextOffhook() {
        OutgoingCallTracker.record("0241234567", nowMs = 1_000L)
        assertEquals("0241234567", OutgoingCallTracker.consume(nowMs = 1_800L))
    }

    @Test
    fun numberIsConsumedOnlyOnce() {
        OutgoingCallTracker.record("0241234567", nowMs = 1_000L)
        OutgoingCallTracker.consume(nowMs = 1_500L)
        // A later outgoing call without a recorded number must not reuse the old one.
        assertNull(OutgoingCallTracker.consume(nowMs = 2_000L))
    }

    @Test
    fun staleNumberIsDiscarded() {
        OutgoingCallTracker.record("0241234567", nowMs = 1_000L)
        assertNull(OutgoingCallTracker.consume(nowMs = 1_000L + OutgoingCallTracker.MAX_AGE_MS + 1))
        // And it is cleared, not left for the next call.
        assertNull(OutgoingCallTracker.consume(nowMs = 1_000L + OutgoingCallTracker.MAX_AGE_MS + 2))
    }

    @Test
    fun newerCallReplacesOlderRecordedNumber() {
        OutgoingCallTracker.record("0502679402", nowMs = 1_000L)
        OutgoingCallTracker.record("0241234567", nowMs = 2_000L)
        assertEquals("0241234567", OutgoingCallTracker.consume(nowMs = 2_500L))
    }

    @Test
    fun blankNumberIsIgnored() {
        OutgoingCallTracker.record("   ", nowMs = 1_000L)
        assertNull(OutgoingCallTracker.consume(nowMs = 1_100L))
    }

    @Test
    fun networkShortCodesStayInvisible() {
        assertTrue(OutgoingCallTracker.isNetworkShortCode("100"))
        assertTrue(OutgoingCallTracker.isNetworkShortCode("112"))
        assertTrue(OutgoingCallTracker.isNetworkShortCode("419"))
        assertTrue(OutgoingCallTracker.isNetworkShortCode("292"))
    }

    @Test
    fun phoneNumbersAndUssdAreNotShortCodes() {
        assertFalse(OutgoingCallTracker.isNetworkShortCode("0502679402"))
        assertFalse(OutgoingCallTracker.isNetworkShortCode("+233502679402"))
        assertFalse(OutgoingCallTracker.isNetworkShortCode("+100"))
        assertFalse(OutgoingCallTracker.isNetworkShortCode("*170#"))
        assertFalse(OutgoingCallTracker.isNetworkShortCode(""))
    }
}
