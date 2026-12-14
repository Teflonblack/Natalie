package com.example.momoguard

import android.Manifest
import android.app.role.RoleManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import android.util.Log
import androidx.core.content.ContextCompat

class PhoneStateReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return

        val state = intent.getStringExtra(TelephonyManager.EXTRA_STATE).orEmpty()
        if (state.isBlank()) return
        val previous = lastState
        lastState = state

        @Suppress("DEPRECATION")
        val rawIncoming = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER).orEmpty().trim()
        Log.d("MoMoGuard", "Phone state broadcast received: $previous -> $state (hasNumber=${rawIncoming.isNotEmpty()})")

        val appContext = context.applicationContext
        val isDefaultDialer =
            appContext.getSystemService(TelecomManager::class.java)?.defaultDialerPackage == appContext.packageName
        val hasCallLogPerm = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.READ_CALL_LOG
        ) == PackageManager.PERMISSION_GRANTED

        when (state) {
            TelephonyManager.EXTRA_STATE_IDLE -> {
                // All calls ended: remove floating UI immediately; if the user opted into Proposal 2
                // Decision-Point monitoring and the call was unknown/risky, transition silently to the
                // 5-minute post-call window.
                GuardOverlayService.onAllCallsEnded(appContext)
            }

            TelephonyManager.EXTRA_STATE_RINGING -> {
                if (isDefaultDialer || !GuardOverlayService.canDrawOverlays(appContext)) return

                if (rawIncoming.isNotEmpty()) {
                    handleIncomingWithNumber(appContext, rawIncoming)
                } else if (!hasCallLogPerm && !hasCallScreeningRole(appContext)) {
                    // Android sends two RINGING broadcasts when READ_CALL_LOG is granted (first empty,
                    // second with the number). Only fall back to a generic handle if we cannot read the number.
                    if (!GuardOverlayService.isSilentSavedContactCall) {
                        GuardOverlayService.showCallHandleIfIdle(appContext)
                    }
                }
            }

            TelephonyManager.EXTRA_STATE_OFFHOOK -> {
                if (!isDefaultDialer &&
                    GuardOverlayService.canDrawOverlays(appContext) &&
                    !OneTapCallbackHelper.isOfficialCallbackInFlight()
                ) {
                    if (previous == TelephonyManager.EXTRA_STATE_RINGING && GuardOverlayService.hasWaitingCall) {
                        GuardOverlayService.onWaitingCallResolved(appContext)
                    } else if (!GuardOverlayService.isSilentSavedContactCall) {
                        GuardOverlayService.showCallHandleIfIdle(appContext)
                    }
                }
            }
        }
    }

    private fun handleIncomingWithNumber(context: Context, rawNumber: String) {
        val canonicalNumber = PhoneDirectory.findContact(context, rawNumber)?.address ?: rawNumber
        val knownContact = PhoneDirectory.trustedContact(context, canonicalNumber)
        val timestamp = System.currentTimeMillis()
        val pattern = GuardPatternDetector.patternForIncomingCall(context, canonicalNumber, timestamp)
        val effectiveLabel = pattern?.severity ?: if (knownContact) RiskLabel.Safe else RiskLabel.Watch
        val tier = WarningFatiguePolicy.decideCallUi(
            label = effectiveLabel,
            knownContact = knownContact,
            showSafeConfirmationForPilot = GuardPreferences.showSafeCallConfirmationForPilot(context)
        )

        Log.d(
            "MoMoGuard",
            "Incoming call fatigue tier=$tier known=$knownContact label=$effectiveLabel pattern=${pattern != null}"
        )

        when (tier) {
            WarningFatiguePolicy.CallUiTier.Invisible -> {
                // Proposal 1: Saved contact with no Danger pattern stays 100% invisible.
                GuardOverlayService.noteSavedContactCallStarted(context)
            }

            WarningFatiguePolicy.CallUiTier.InterruptingAlert -> {
                if (pattern != null) {
                    GuardAlertDispatcher.dispatchCallPatternAlert(context, canonicalNumber, pattern)
                } else {
                    GuardOverlayService.showCallAlert(
                        context = context,
                        number = canonicalNumber,
                        displayName = PhoneDirectory.displayName(context, canonicalNumber),
                        knownContact = knownContact,
                        label = RiskLabel.Danger,
                        score = 85,
                        title = ScamType.GeneralScam.headline(twi = false),
                        detail = ScamType.GeneralScam.rule(twi = false),
                        showBanner = true,
                        scamType = ScamType.GeneralScam
                    )
                }
            }

            WarningFatiguePolicy.CallUiTier.QuietHandleOnly -> {
                GuardOverlayService.showCallAlert(
                    context = context,
                    number = canonicalNumber,
                    displayName = PhoneDirectory.displayName(context, canonicalNumber),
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
                    scamType = pattern?.scamType ?: ScamType.None
                )
            }
        }
    }

    private fun hasCallScreeningRole(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        val roleManager = context.getSystemService(RoleManager::class.java) ?: return false
        return roleManager.isRoleAvailable(RoleManager.ROLE_CALL_SCREENING) &&
            roleManager.isRoleHeld(RoleManager.ROLE_CALL_SCREENING)
    }

    private companion object {
        @Volatile
        var lastState: String = TelephonyManager.EXTRA_STATE_IDLE
    }
}
