package com.example.momoguard

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityEvent

/**
 * Opt-in research prototype Accessibility helper for Proposal 2 ("Act at the Decision Point").
 *
 * Strictly scoped for privacy:
 *  - Off by default; must be explicitly enabled by the user in Android Accessibility Settings.
 *  - `canRetrieveWindowContent="false"` and `typeWindowStateChanged` ONLY — physically incapable
 *    of reading any on-screen text, buttons, PINs, OTPs, or balances, and stores ZERO history.
 *  - Package-filtered in XML ONLY to Phone/Dialer, USSD/STK (`com.android.phone`, `com.android.stk`),
 *    and Ghanaian MoMo apps — never receives events from WhatsApp, browsers, or keyboards.
 *  - Immediate no-op outside an active unknown/risky call (or its 5-minute post-call window).
 *  - Detects ONLY the 3 real Ghanaian MoMo decision points (never the in-call DTMF keypad):
 *      1. Reopening the Phone/Dialer app to dial a USSD code (`*170#`),
 *      2. Opening a Ghanaian MoMo app,
 *      3. A USSD, SIM Toolkit, or Flash-SMS popup appearing during or right after the call.
 */
class GuardDecisionAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        // User explicitly opted in via Android Accessibility Settings.
        GuardPreferences.setDecisionPointEnabled(applicationContext, true)
        Log.d(TAG, "GuardDecisionAccessibilityService connected (Proposal 2 armed)")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        // Fast-path privacy gate: do nothing unless Proposal 2 is enabled AND an unknown/risky call
        // (or its 5-minute post-call window) is currently active.
        if (!GuardPreferences.isDecisionPointEnabled(applicationContext)) return
        if (!GuardOverlayService.isDecisionPointWindowActive && !GuardOverlayService.isCallActive) return

        val pkg = event.packageName?.toString().orEmpty()
        if (pkg.isEmpty() || pkg == packageName) return

        val cls = event.className?.toString()
        val stage = DecisionPointMonitor.classifyDecisionTarget(pkg, cls)
        if (stage != null) {
            Log.d(TAG, "Accessibility detected decision stage=$stage (pkg=$pkg, cls=$cls)")
            GuardOverlayService.notifyDecisionPointReached(applicationContext, stage)
        }
    }

    override fun onInterrupt() {
        // No continuous state to clean up.
    }

    companion object {
        private const val TAG = "MoMoGuard"

        fun isEnabled(context: Context): Boolean {
            val enabledServices = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ).orEmpty()
            if (enabledServices.isBlank()) return false
            val expected = ComponentName(context, GuardDecisionAccessibilityService::class.java)
            return enabledServices
                .split(':')
                .mapNotNull { ComponentName.unflattenFromString(it) }
                .any { it == expected }
        }

        fun accessibilitySettingsIntent(): Intent {
            return Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }
}
