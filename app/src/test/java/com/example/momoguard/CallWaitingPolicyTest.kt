package com.example.momoguard

import android.telecom.Call
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallWaitingPolicyTest {

    @Test
    fun highestRiskPrefersMoreSevereCallInEitherOrder() {
        assertEquals(RiskLabel.Danger, CallWaitingPolicy.highestRisk(RiskLabel.Safe, RiskLabel.Danger))
        assertEquals(RiskLabel.Danger, CallWaitingPolicy.highestRisk(RiskLabel.Danger, RiskLabel.Safe))
        assertEquals(RiskLabel.Watch, CallWaitingPolicy.highestRisk(RiskLabel.Safe, RiskLabel.Watch))
        assertEquals(RiskLabel.Danger, CallWaitingPolicy.highestRisk(RiskLabel.Watch, RiskLabel.Danger))
        assertEquals(RiskLabel.Watch, CallWaitingPolicy.highestRisk(RiskLabel.Watch, null))
        assertEquals(RiskLabel.Safe, CallWaitingPolicy.highestRisk(RiskLabel.Safe, RiskLabel.Safe))
    }

    @Test
    fun pickPrimaryPrefersActiveOverWaitingAndHeld() {
        val states = listOf(Call.STATE_RINGING, Call.STATE_HOLDING, Call.STATE_ACTIVE)
        assertEquals(2, CallWaitingPolicy.pickPrimaryIndex(states))
        assertEquals(0, CallWaitingPolicy.pickWaitingIndex(states, primaryIndex = 2))
        assertEquals(1, CallWaitingPolicy.pickHeldIndex(states, primaryIndex = 2))
    }

    @Test
    fun pickPrimaryFallsBackToHeldWhenActiveEnds() {
        val states = listOf(Call.STATE_HOLDING, Call.STATE_RINGING)
        val primary = CallWaitingPolicy.pickPrimaryIndex(states)
        assertEquals(0, primary)
        assertEquals(1, CallWaitingPolicy.pickWaitingIndex(states, primary))
        assertEquals(-1, CallWaitingPolicy.pickHeldIndex(states, primary))
    }

    @Test
    fun singleRingingCallIsPrimaryWithNoWaitingCall() {
        val states = listOf(Call.STATE_RINGING)
        val primary = CallWaitingPolicy.pickPrimaryIndex(states)
        assertEquals(0, primary)
        assertEquals(-1, CallWaitingPolicy.pickWaitingIndex(states, primary))
        assertEquals(-1, CallWaitingPolicy.pickHeldIndex(states, primary))
    }

    @Test
    fun emptyCallListReturnsMinusOne() {
        assertEquals(-1, CallWaitingPolicy.pickPrimaryIndex(emptyList()))
        assertEquals(-1, CallWaitingPolicy.pickWaitingIndex(emptyList(), -1))
        assertEquals(-1, CallWaitingPolicy.pickHeldIndex(emptyList(), -1))
    }

    // --- Overlay mode (stock dialer stays default) ---

    @Test
    fun ringingAfterOffhookIsCallWaiting() {
        assertTrue(CallWaitingPolicy.isWaitingRing(PhoneCallState.Offhook, previousRingWasWaiting = false))
        assertFalse(CallWaitingPolicy.isWaitingRing(PhoneCallState.Idle, previousRingWasWaiting = false))
        // Stale flag from an earlier call must not leak into a fresh call from idle.
        assertFalse(CallWaitingPolicy.isWaitingRing(PhoneCallState.Idle, previousRingWasWaiting = true))
    }

    @Test
    fun repeatedRingingBroadcastKeepsWaitingStatus() {
        // With READ_CALL_LOG Android sends RINGING twice (without, then with the number).
        assertTrue(CallWaitingPolicy.isWaitingRing(PhoneCallState.Ringing, previousRingWasWaiting = true))
        assertFalse(CallWaitingPolicy.isWaitingRing(PhoneCallState.Ringing, previousRingWasWaiting = false))
    }

    @Test
    fun scamCallBehindHiddenSavedContactCallIsWaiting() {
        // Guard was invisible for the saved-contact call, so the overlay has no active call or number.
        assertTrue(
            CallWaitingPolicy.isIncomingWaitingCall(
                forcedWaiting = true,
                overlayCallActive = false,
                activeNumber = "",
                incomingNumber = "+233502679402"
            )
        )
    }

    @Test
    fun scamCallBehindGenericHandleIsWaiting() {
        // Outgoing call shows a generic handle with no number; the ringing flag must still win.
        assertTrue(
            CallWaitingPolicy.isIncomingWaitingCall(
                forcedWaiting = true,
                overlayCallActive = true,
                activeNumber = "",
                incomingNumber = "+233502679402"
            )
        )
    }

    @Test
    fun differentNumberWhileGuardingACallIsWaitingEvenWithoutFlag() {
        assertTrue(
            CallWaitingPolicy.isIncomingWaitingCall(
                forcedWaiting = false,
                overlayCallActive = true,
                activeNumber = "+233 24 111 2233",
                incomingNumber = "+233502679402"
            )
        )
    }

    @Test
    fun duplicateAlertForSameCallIsNotWaiting() {
        // Screening service and PHONE_STATE receiver both report the same first call.
        assertFalse(
            CallWaitingPolicy.isIncomingWaitingCall(
                forcedWaiting = false,
                overlayCallActive = true,
                activeNumber = "+233 50 267 9402",
                incomingNumber = "+233502679402"
            )
        )
        assertFalse(
            CallWaitingPolicy.isIncomingWaitingCall(
                forcedWaiting = false,
                overlayCallActive = false,
                activeNumber = "",
                incomingNumber = "+233502679402"
            )
        )
    }

    @Test
    fun savedContactRingingBehindRiskyCallNeverHidesGuard() {
        // Flagged as call waiting by PHONE_STATE / screening.
        assertFalse(
            CallWaitingPolicy.shouldSilenceForSavedContact(
                isWaitingCall = true,
                overlayCallActive = true,
                activeNumber = "+233502679402",
                incomingNumber = "+233241234567"
            )
        )
        // Not flagged, but Guard is already protecting a different number.
        assertFalse(
            CallWaitingPolicy.shouldSilenceForSavedContact(
                isWaitingCall = false,
                overlayCallActive = true,
                activeNumber = "+233502679402",
                incomingNumber = "+233241234567"
            )
        )
    }

    @Test
    fun savedContactSilencesGuardForItsOwnCall() {
        // No overlay yet: stay invisible.
        assertTrue(
            CallWaitingPolicy.shouldSilenceForSavedContact(
                isWaitingCall = false,
                overlayCallActive = false,
                activeNumber = "",
                incomingNumber = "+233241234567"
            )
        )
        // Premature generic handle for this same call: tear it down.
        assertTrue(
            CallWaitingPolicy.shouldSilenceForSavedContact(
                isWaitingCall = false,
                overlayCallActive = true,
                activeNumber = "",
                incomingNumber = "+233241234567"
            )
        )
        // Overlay already showing this same saved contact (e.g. pilot Safe confirmation).
        assertTrue(
            CallWaitingPolicy.shouldSilenceForSavedContact(
                isWaitingCall = false,
                overlayCallActive = true,
                activeNumber = "+233 24 123 4567",
                incomingNumber = "+233241234567"
            )
        )
    }

    @Test
    fun resolvedWaitingCallKeepsRiskButDropsRingingActions() {
        val waiting = CallUiSnapshot(
            displayName = "+233502679402",
            number = "+233502679402",
            stateLabel = "Waiting call",
            state = Call.STATE_RINGING,
            knownContact = false,
            repeatedUnknownCaller = false,
            warningTitle = "Fake reversal trap",
            warningDetail = "Check your real MoMo balance first.",
            warningLabel = RiskLabel.Danger,
            riskScore = 82,
            recentContext = "",
            canAnswer = true,
            canDecline = true,
            canEnd = false,
            canToggleAudio = false,
            muted = false,
            audioRoutes = emptyList(),
            scamType = ScamType.FakeReversal
        )

        val resolved = CallWaitingPolicy.afterWaitingResolved(waiting)

        assertEquals(CallWaitingPolicy.SECOND_CALL_LABEL, resolved.stateLabel)
        assertTrue(resolved.state != Call.STATE_RINGING)
        assertFalse(resolved.canAnswer)
        assertFalse(resolved.canDecline)
        assertEquals(RiskLabel.Danger, resolved.warningLabel)
        assertEquals(ScamType.FakeReversal, resolved.scamType)
        assertEquals(RiskLabel.Danger, CallWaitingPolicy.highestRisk(RiskLabel.Safe, resolved.warningLabel))
    }

    // --- Detecting when the second call ends (call-log rows are written when a call ends) ---

    @Test
    fun callLogNumbersMatchAcrossGhanaianFormats() {
        assertTrue(CallWaitingPolicy.isSamePhoneNumber("+233 50 267 9402", "0502679402"))
        assertTrue(CallWaitingPolicy.isSamePhoneNumber("233502679402", "+233-50-267-9402"))
        assertTrue(CallWaitingPolicy.isSamePhoneNumber("100", "100"))
        assertFalse(CallWaitingPolicy.isSamePhoneNumber("0502679402", "0241234567"))
        assertFalse(CallWaitingPolicy.isSamePhoneNumber("100", "0502679100"))
    }

    @Test
    fun withheldOrBlankNumbersNeverMatch() {
        assertFalse(CallWaitingPolicy.isSamePhoneNumber("", ""))
        assertFalse(CallWaitingPolicy.isSamePhoneNumber("-2", "-2"))
        assertFalse(CallWaitingPolicy.isSamePhoneNumber("Unknown number", ""))
        // Placeholder for a hidden saved-contact call has no number, so it is never "ended" by mistake.
        assertFalse(CallWaitingPolicy.hasCallEnded("", listOf("", "-2", "0241234567")))
    }

    @Test
    fun declinedWaitingCallIsDetectedFromNewCallLogRow() {
        val scamNumber = "+233502679402"
        // Declined / missed waiting call: its row is written immediately.
        assertTrue(CallWaitingPolicy.hasCallEnded(scamNumber, listOf("0502679402")))
        // Answered and still talking: no row yet, so the second call stays.
        assertFalse(CallWaitingPolicy.hasCallEnded(scamNumber, emptyList()))
        // Unrelated call ended (e.g. a third number): the waiting call stays.
        assertFalse(CallWaitingPolicy.hasCallEnded(scamNumber, listOf("0241234567")))
    }

    @Test
    fun secondCallBecomesCurrentWhenFirstCallEnds() {
        val second = CallWaitingPolicy.afterWaitingResolved(
            CallUiSnapshot(
                displayName = "+233502679402",
                number = "+233502679402",
                stateLabel = "Waiting call",
                state = Call.STATE_RINGING,
                knownContact = false,
                repeatedUnknownCaller = false,
                warningTitle = "Fake reversal trap",
                warningDetail = "",
                warningLabel = RiskLabel.Danger,
                riskScore = 82,
                recentContext = "",
                canAnswer = true,
                canDecline = true,
                canEnd = false,
                canToggleAudio = false,
                muted = false,
                audioRoutes = emptyList(),
                scamType = ScamType.FakeReversal
            )
        )

        val current = CallWaitingPolicy.promoteToCurrentCall(second)

        assertEquals("On call", current.stateLabel)
        assertEquals(Call.STATE_ACTIVE, current.state)
        assertTrue(current.canEnd)
        assertEquals(RiskLabel.Danger, current.warningLabel)
        assertEquals(ScamType.FakeReversal, current.scamType)
    }
}
