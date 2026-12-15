package com.example.momoguard

import android.telecom.Call
import android.telecom.CallScreeningService
import android.telecom.TelecomManager

class GuardCallScreeningService : CallScreeningService() {

    override fun onScreenCall(callDetails: Call.Details) {
        val rawNumber = callDetails.handle?.schemeSpecificPart.orEmpty()
        if (rawNumber.isNotBlank()) {
            val canonicalNumber = PhoneDirectory.findContact(applicationContext, rawNumber)?.address ?: rawNumber
            val knownContact = PhoneDirectory.trustedContact(applicationContext, canonicalNumber)
            val timestamp = System.currentTimeMillis()

            GuardStore.saveCallIfFresh(
                applicationContext,
                GuardCall(
                    id = timestamp,
                    timestamp = timestamp,
                    number = canonicalNumber,
                    knownContact = knownContact,
                    type = RecentCallType.Incoming
                )
            )

            val isDefaultDialer = getSystemService(TelecomManager::class.java)?.defaultDialerPackage == packageName
            val pattern = GuardPatternDetector.patternForIncomingCall(applicationContext, canonicalNumber, timestamp)

            if (!isDefaultDialer) {
                // Screening runs before the RINGING broadcast, so an OFFHOOK state means call waiting.
                val isCallWaiting = PhoneStateReceiver.isAnotherCallInProgress(applicationContext)
                val effectiveLabel = pattern?.severity ?: if (knownContact) RiskLabel.Safe else RiskLabel.Watch
                val tier = WarningFatiguePolicy.decideCallUi(
                    label = effectiveLabel,
                    knownContact = knownContact,
                    showSafeConfirmationForPilot = GuardPreferences.showSafeCallConfirmationForPilot(applicationContext)
                )

                when {
                    // Proposal 1: Safe / saved contact stays completely invisible by default.
                    tier == WarningFatiguePolicy.CallUiTier.Invisible -> {
                        GuardOverlayService.noteSavedContactCallStarted(applicationContext, canonicalNumber, isCallWaiting)
                    }
                    // High-confidence Danger: interrupting alert varied by local scam type.
                    tier == WarningFatiguePolicy.CallUiTier.InterruptingAlert && pattern != null -> {
                        GuardAlertDispatcher.dispatchCallPatternAlert(applicationContext, canonicalNumber, pattern, isCallWaiting)
                    }
                    // Unknown / Watch (or pilot Safe comparison): quiet right-edge handle only, no banner.
                    GuardOverlayService.canDrawOverlays(applicationContext) -> {
                        GuardOverlayService.showCallAlert(
                            context = applicationContext,
                            number = canonicalNumber,
                            displayName = PhoneDirectory.displayName(applicationContext, canonicalNumber),
                            knownContact = knownContact,
                            label = effectiveLabel,
                            score = pattern?.spamScore ?: if (knownContact) 10 else 52,
                            title = pattern?.title ?: if (knownContact) "Saved contact" else "Unknown caller",
                            detail = pattern?.detail ?: if (knownContact) {
                                "Saved in your contacts. Stay cautious only if they ask for a PIN or urgent transfer."
                            } else {
                                "Not in your contacts. Tap the Guard handle if they ask for a PIN, code, or reversal."
                            },
                            showBanner = false,
                            isCallWaiting = isCallWaiting,
                            scamType = pattern?.scamType ?: ScamType.None
                        )
                    }
                }
            }
        }

        if (callDetails.callDirection == Call.Details.DIRECTION_INCOMING) {
            respondToCall(
                callDetails,
                CallResponse.Builder()
                    .setDisallowCall(false)
                    .setRejectCall(false)
                    .setSilenceCall(false)
                    .setSkipCallLog(false)
                    .setSkipNotification(false)
                    .build()
            )
        }
    }
}
