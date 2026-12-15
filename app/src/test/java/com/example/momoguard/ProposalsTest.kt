package com.example.momoguard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProposalsTest {

    // --- Proposal 1: Fight Warning Fatigue ---

    @Test
    fun warningFatiguePolicyKeepsSavedContactsInvisibleByDefault() {
        assertEquals(
            WarningFatiguePolicy.CallUiTier.Invisible,
            WarningFatiguePolicy.decideCallUi(
                label = RiskLabel.Safe,
                knownContact = true,
                showSafeConfirmationForPilot = false
            )
        )
        assertEquals(
            WarningFatiguePolicy.CallUiTier.QuietHandleOnly,
            WarningFatiguePolicy.decideCallUi(
                label = RiskLabel.Safe,
                knownContact = true,
                showSafeConfirmationForPilot = true
            )
        )
    }

    @Test
    fun warningFatiguePolicyShowsQuietHandleForWatchAndInterruptsOnlyForDanger() {
        assertEquals(
            WarningFatiguePolicy.CallUiTier.QuietHandleOnly,
            WarningFatiguePolicy.decideCallUi(label = RiskLabel.Watch, knownContact = false)
        )
        assertEquals(
            WarningFatiguePolicy.CallUiTier.InterruptingAlert,
            WarningFatiguePolicy.decideCallUi(label = RiskLabel.Danger, knownContact = false)
        )
    }

    @Test
    fun dangerIconsVaryByScamType() {
        assertEquals(R.drawable.ic_hand_stop, ScamType.PinOrOtpRequest.dangerIconRes)
        assertEquals(R.drawable.ic_phone_fake, ScamType.FakeTelcoClaim.dangerIconRes)
        assertEquals(R.drawable.ic_warning, ScamType.FakeReversal.dangerIconRes)
    }

    // --- Proposal 2: Act at the Decision Point ---

    @Test
    fun decisionPointMonitorMatchesDialerAndGhanaianMoMoAppsOnly() {
        assertTrue(DecisionPointMonitor.isHighRiskDecisionApp("com.google.android.dialer"))
        assertTrue(DecisionPointMonitor.isHighRiskDecisionApp("com.sh.smart.caller"))
        assertTrue(DecisionPointMonitor.isHighRiskDecisionApp("com.mtn.momo"))
        assertTrue(DecisionPointMonitor.isHighRiskDecisionApp("com.telecel.cash"))
        assertTrue(DecisionPointMonitor.isHighRiskDecisionApp("com.airteltigo.money"))

        assertFalse(DecisionPointMonitor.isHighRiskDecisionApp("com.example.momoguard"))
        assertFalse(DecisionPointMonitor.isHighRiskDecisionApp("com.whatsapp"))
        assertFalse(DecisionPointMonitor.isHighRiskDecisionApp("com.android.chrome"))
        assertFalse(DecisionPointMonitor.isHighRiskDecisionApp(""))
        assertFalse(DecisionPointMonitor.isHighRiskDecisionApp("com.samsung.android.incallui"))

        // Activity-aware check: stay quiet on the live call screen (InCallActivity),
        // fire only when the user opens the Dialer keypad (*170#) or a MoMo app.
        assertFalse(
            DecisionPointMonitor.isHighRiskDecisionTarget(
                "com.google.android.dialer",
                "com.android.dialer.incall.activity.ui.InCallActivity"
            )
        )
        assertTrue(
            DecisionPointMonitor.isHighRiskDecisionTarget(
                "com.google.android.dialer",
                "com.android.dialer.main.impl.MainActivity"
            )
        )
        assertTrue(
            DecisionPointMonitor.isHighRiskDecisionTarget(
                "com.mtn.momo",
                "com.mtn.momo.MainActivity"
            )
        )
        // Android's system USSD dialog (*170#) must classify as DecisionStage.Ussd.
        assertEquals(
            DecisionPointMonitor.DecisionStage.Ussd,
            DecisionPointMonitor.classifyDecisionTarget(
                "com.android.phone",
                "com.android.phone.MMIDialogActivity"
            )
        )
        assertEquals(
            DecisionPointMonitor.DecisionStage.Dialer,
            DecisionPointMonitor.classifyDecisionTarget(
                "com.google.android.dialer",
                "com.android.dialer.main.impl.MainActivity"
            )
        )
        assertEquals(
            DecisionPointMonitor.DecisionStage.MoMoApp,
            DecisionPointMonitor.classifyDecisionTarget(
                "com.mtn.momo",
                "com.mtn.momo.MainActivity"
            )
        )
        // SIM Toolkit (MoMo cash-out push pop-up) & mid-call USSD AlertDialog must classify as DecisionStage.Ussd.
        assertEquals(
            DecisionPointMonitor.DecisionStage.Ussd,
            DecisionPointMonitor.classifyDecisionTarget(
                "com.android.stk",
                "com.android.stk.StkInputActivity"
            )
        )
        assertEquals(
            DecisionPointMonitor.DecisionStage.Ussd,
            DecisionPointMonitor.classifyDecisionTarget(
                "com.android.phone",
                "android.app.AlertDialog"
            )
        )
        assertEquals(
            DecisionPointMonitor.DecisionStage.Ussd,
            DecisionPointMonitor.classifyDecisionTarget(
                "com.android.stk2",
                "com.android.stk.StkDialogActivity"
            )
        )
        // Transient in-call popup menus inside Google Phone must NOT false-fire as reopening the Dialer.
        assertNull(
            DecisionPointMonitor.classifyDecisionTarget(
                "com.google.android.dialer",
                "android.widget.PopupWindow"
            )
        )
        // Reopening Google Phone from the launcher during a call (class captured on the emulator).
        assertEquals(
            DecisionPointMonitor.DecisionStage.Dialer,
            DecisionPointMonitor.classifyDecisionTarget(
                "com.google.android.dialer",
                "com.google.android.dialer.extensions.GoogleDialtactsActivity"
            )
        )
        // The live in-call screen itself must stay silent.
        assertNull(
            DecisionPointMonitor.classifyDecisionTarget(
                "com.google.android.dialer",
                "com.android.incallui.InCallActivity"
            )
        )
    }

    // --- Proposal 3: Clean Text + Name the Local Scam Type ---

    @Test
    fun normalizerReplacesAmountsPhoneNumbersAndUssdCodesWithFixedTokens() {
        val raw = "You wrongly credited GHS 450.00 to 0241234567. Dial *170# or call +233 50 267 9402 now."
        val normalized = ScamTextNormalizer.normalize(raw)

        assertTrue("Expected [AMOUNT] in: $normalized", normalized.contains("[AMOUNT]"))
        assertTrue("Expected [PHONE] in: $normalized", normalized.contains("[PHONE]"))
        assertTrue("Expected [USSD] in: $normalized", normalized.contains("[USSD]"))
        assertFalse(normalized.contains("450.00"))
        assertFalse(normalized.contains("*170#"))
        assertFalse(normalized.contains("0241234567"))
    }

    @Test
    fun localGhanaianPhrasesClassifyIntoNamedScamTypes() {
        val reversal = RiskSignalScorer.fallbackAnalysis(
            "Sorry boss I wrongly credited GHC 200 to your wallet, please send give me back now."
        )
        assertEquals(ScamType.FakeReversal, reversal.scamType)
        assertEquals("Fake Reversal", reversal.scamType.label(twi = false))
        assertTrue(reversal.scamType.label(twi = true).isNotBlank())

        val cashout = RiskSignalScorer.fallbackAnalysis(
            "MTN staff here, please do cashout approval immediately to clear the error."
        )
        assertEquals(ScamType.PinOrOtpRequest, cashout.scamType)
        assertEquals(RiskLabel.Danger, cashout.label)

        val simBlock = RiskSignalScorer.fallbackAnalysis(
            "Your SIM will be blocked within 10 minutes unless you verify at https://mtn-verify.example"
        )
        assertEquals(ScamType.SimBlockThreat, simBlock.scamType)

        val family = RiskSignalScorer.fallbackAnalysis(
            "Maame please I am at the hospital, send sika on this number urgently."
        )
        assertEquals(ScamType.FamilyEmergency, family.scamType)

        val prize = RiskSignalScorer.fallbackAnalysis(
            "Congratulations! You won a GHS 5000 MoMo prize, claim your reward now."
        )
        assertEquals(ScamType.FakePrize, prize.scamType)
    }

    @Test
    fun datasetGroundedLegitimateCashInStaysSafeWhileForgedScamsFlagCorrectly() {
        // Real legitimate MTN Cash In SMS from guard_unified_dataset.csv must stay Safe (zero false positive).
        val legitCashIn = RiskSignalScorer.fallbackAnalysis(
            "Cash In received for GHS 400.00 from ADOM TRADING HUB. Current Balance GHS 400.00 " +
                "Available Balance GHS 400.00. Transaction ID: 83655818522. Fee charged: GHS 0. " +
                "Cash in (Deposit) is a free transaction on MTN Mobile Money. Please do not pay any fees for it"
        )
        assertEquals(RiskLabel.Safe, legitCashIn.label)
        assertEquals(ScamType.None, legitCashIn.scamType)

        // Comma-formatted GHS amount from dataset normalizes cleanly to [AMOUNT].
        val normalizedComma = ScamTextNormalizer.normalize(
            "You have won GHS 5,000.00 from MTN anniversary promo. Call 0598821345."
        )
        assertTrue("Expected [AMOUNT] in: $normalizedComma", normalizedComma.contains("[AMOUNT]"))
        assertFalse(normalizedComma.contains("5,000"))

        // Real OCR-garbled fake_cash_in from guard_unified_dataset.csv flags as FakeReversal.
        val forgedCashIn = RiskSignalScorer.fallbackAnalysis(
            "Cash in reicevied for GHS300.00 from GOD IS LOVE ENT .CurenBalan GHS800.97AalibleBalanGHS800.97TRANSATION. id-287458574"
        )
        assertEquals(ScamType.FakeReversal, forgedCashIn.scamType)
        assertTrue(forgedCashIn.label != RiskLabel.Safe)

        // Real missing-balance fake_cash_in from guard_unified_dataset.csv flags as FakeReversal.
        val missingBalance = RiskSignalScorer.fallbackAnalysis(
            "Cash In received for GHS 350.50 from CLEMENT BOAKYE VENTURES. Current Balance GHS Available Balance GHS Transaction ID: 31017575272."
        )
        assertEquals(ScamType.FakeReversal, missingBalance.scamType)
        assertTrue(missingBalance.label != RiskLabel.Safe)

        // Real account_block from guard_unified_dataset.csv flags as SimBlockThreat (Danger with urgency).
        val accountBlock = RiskSignalScorer.fallbackAnalysis(
            "Sorry your MTN MobileMoney account has been BLOCKED due to suspicious activity. Call immediately 0554382910 to reactivate."
        )
        assertEquals(ScamType.SimBlockThreat, accountBlock.scamType)
        assertTrue(accountBlock.label != RiskLabel.Safe)
    }

    // --- Proposal 4: One-Tap Callback ---

    @Test
    fun oneTapCallbackResolvesOfficialNca100ForGhanaianTelcosAndDialerForBank() {
        val mtn = OneTapCallbackHelper.resolveTarget(InCallGuardSidebar.Claim.Mtn, simOperatorName = "MTN-GH")
        assertNotNull(mtn)
        assertEquals("100", mtn?.dialNumber)
        assertEquals("Hang up and call MTN", mtn?.buttonTitleEn)
        assertTrue(mtn!!.subtitleEn.contains("100"))

        val crossNet = OneTapCallbackHelper.resolveTarget(InCallGuardSidebar.Claim.Telecel, simOperatorName = "MTN-GH")
        assertNotNull(crossNet)
        assertEquals("0505555111", crossNet?.dialNumber)
        assertTrue(crossNet!!.subtitleEn.contains("your own network"))

        val unknownSim = OneTapCallbackHelper.resolveTarget(InCallGuardSidebar.Claim.Mtn, simOperatorName = "T-Mobile")
        assertNotNull(unknownSim)
        assertEquals("100", unknownSim?.dialNumber)

        val bank = OneTapCallbackHelper.resolveTarget(InCallGuardSidebar.Claim.Bank)
        assertNotNull(bank)
        assertEquals("", bank?.dialNumber)
        assertFalse(bank!!.directCallSupported)

        assertNull(OneTapCallbackHelper.resolveTarget(InCallGuardSidebar.Claim.Relative))
        assertNull(OneTapCallbackHelper.resolveTarget(InCallGuardSidebar.Claim.Other))
    }
}
