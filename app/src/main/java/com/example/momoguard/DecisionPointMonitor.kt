package com.example.momoguard

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.provider.Settings
import android.util.Log
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Opt-in research prototype for Proposal 2 ("Act at the Decision Point").
 *
 * Privacy guardrails:
 *  - Off by default ([GuardPreferences.isDecisionPointEnabled] must be true).
 *  - Requires Android Usage Access (user must grant it explicitly in System Settings).
 *  - Only polls while an unknown/risky call is active OR for up to 5 minutes after it ends.
 *  - Stores ZERO app-usage history — it only checks whether a fresh foreground transition after
 *    the call/settle start is a Dialer keypad (*170#), Android's USSD dialog (MMIDialogActivity),
 *    or a Ghanaian MoMo app, triggers at most once per stage, and stops when the window expires.
 */
class DecisionPointMonitor(
    context: Context,
    private val onDecisionPointReached: (DecisionStage) -> Unit,
    private val onWindowExpired: () -> Unit
) {
    enum class DecisionStage {
        Dialer,
        Ussd,
        MoMoApp
    }

    private val appContext = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())

    private var active = false
    private val triggeredStages = mutableSetOf<DecisionStage>()
    private var windowStartMs = 0L
    private var expiresAtMs = 0L
    private var inLiveCall = false

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (!active) return
            val now = System.currentTimeMillis()
            if (!inLiveCall && now >= expiresAtMs) {
                Log.d(TAG, "Decision-Point 5-min post-call window expired")
                stop()
                onWindowExpired()
                return
            }

            if (now >= windowStartMs &&
                GuardPreferences.isDecisionPointEnabled(appContext) &&
                hasUsageStatsAccess(appContext)
            ) {
                val target = currentForegroundTarget(appContext, now, windowStartMs)
                if (target != null) {
                    val stage = classifyDecisionTarget(target.packageName, target.className)
                    if (stage != null) {
                        reportExternalDecisionPoint(stage)
                        if (!active) return
                    }
                }
            }

            handler.postDelayed(this, POLL_INTERVAL_MS)
        }
    }

    /** Called by either Usage Access polling or [GuardDecisionAccessibilityService]. */
    fun reportExternalDecisionPoint(stage: DecisionStage) {
        if (!active) return
        val now = System.currentTimeMillis()
        if (!inLiveCall && now >= expiresAtMs) {
            stop()
            onWindowExpired()
            return
        }
        // Only apply the brief post-call settle delay to generic Dialer resumes (never block USSD/MoMo).
        if (!inLiveCall && stage == DecisionStage.Dialer && now < windowStartMs) {
            return
        }
        if (triggeredStages.add(stage)) {
            Log.d(TAG, "Decision-Point triggered for stage=$stage")
            onDecisionPointReached(stage)
            if (!inLiveCall && stage != DecisionStage.Dialer) {
                stop()
            }
        }
    }

    /** Starts monitoring while on an unknown/risky call (no expiry until the call ends). */
    fun startForActiveRiskyCall() {
        val enabled = GuardPreferences.isDecisionPointEnabled(appContext)
        val usage = hasUsageStatsAccess(appContext)
        val a11y = GuardDecisionAccessibilityService.isEnabled(appContext)
        if (!enabled || (!usage && !a11y)) {
            Log.d(TAG, "Decision-Point NOT armed: enabled=$enabled usageAccess=$usage accessibility=$a11y")
            return
        }
        inLiveCall = true
        triggeredStages.clear()
        windowStartMs = System.currentTimeMillis()
        expiresAtMs = Long.MAX_VALUE
        Log.d(TAG, "Decision-Point armed for active unknown/risky call (usageAccess=$usage, accessibility=$a11y)")
        if (!active) {
            active = true
            handler.removeCallbacks(pollRunnable)
            handler.postDelayed(pollRunnable, POLL_INTERVAL_MS)
        }
    }

    /** Transitions to the 5-minute post-call protection window when a risky call ends. */
    fun startPostCallWindow() {
        if (!GuardPreferences.isDecisionPointEnabled(appContext) || !hasAnyMonitorPermission(appContext)) {
            stop()
            onWindowExpired()
            return
        }
        if (DecisionStage.Ussd in triggeredStages || DecisionStage.MoMoApp in triggeredStages) {
            // Already caught the user at USSD or MoMo during the call; stop cleanly.
            stop()
            onWindowExpired()
            return
        }
        val now = System.currentTimeMillis()
        inLiveCall = false
        // Brief settle so the activity revealed underneath InCallActivity upon hang-up doesn't false-fire.
        windowStartMs = now + POST_CALL_SETTLE_MS
        expiresAtMs = now + POST_CALL_WINDOW_MS
        Log.d(TAG, "Decision-Point entered 5-min post-call window (after settle)")
        if (!active) {
            active = true
            handler.removeCallbacks(pollRunnable)
            handler.postDelayed(pollRunnable, POLL_INTERVAL_MS)
        }
    }

    fun isActive(): Boolean = active

    fun stop() {
        active = false
        inLiveCall = false
        triggeredStages.clear()
        handler.removeCallbacks(pollRunnable)
    }

    data class ForegroundTarget(
        val packageName: String,
        val className: String?
    )

    companion object {
        private const val TAG = "MoMoGuard"
        val POST_CALL_WINDOW_MS: Long = TimeUnit.MINUTES.toMillis(5)
        private const val POST_CALL_SETTLE_MS = 1_500L
        private const val POLL_INTERVAL_MS = 1_000L
        private const val LOOKBACK_MS = 8_000L

        private val dialerPackages = setOf(
            // Stock / OEM Phone apps (where victims reopen the dialer to enter *170# / *110#)
            "com.google.android.dialer",
            "com.android.dialer",
            "com.samsung.android.dialer",
            "com.sh.smart.caller",       // Tecno / Infinix / Itel HiOS Dialer
            "com.transsion.dialer"
        )

        private val momoPackages = setOf(
            // Ghanaian Mobile Money & payment apps
            "com.mtn.momo",
            "com.mtn.momoconsumer",
            "com.my.mtn",
            "com.mtn.gh.mymtn",
            "com.mtn.ghana",
            "com.mtn.mymtn",
            "com.vodafone.cash",
            "com.telecel.play",
            "com.telecel.cash",
            "com.airteltigo.money",
            "com.at.money",
            "com.hubtel.app",
            "com.zeepay.mobile",
            "com.expresspaygh.app",
            "com.slydepay.app"
        )

        private val momoKeywords = listOf(
            "momo",
            "mymtn",
            "telecel",
            "vodafonecash",
            "airteltigo",
            "atmoney",
            "mobilemoney",
            "zeepay",
            "hubtel",
            "expresspay"
        )

        private val inCallClassKeywords = listOf(
            "incall",
            "answeractivity",
            "callactivity",
            "manageconference"
        )

        private val transientWidgetKeywords = listOf(
            "popupwindow",
            "framelayout",
            "linearlayout",
            "toast",
            "bottomsheetdialog"
        )

        private val ussdClassKeywords = listOf(
            "mmidialog",
            "ussd",
            "stkdialog",
            "stkinput",
            "stkmenu",
            "classzero",
            "flashsms",
            "flashmessage"
        )

        private val phonePopupClassKeywords = listOf(
            "dialog",
            "alert",
            "mmi",
            "ussd",
            "stk",
            "flash",
            "classzero"
        )

        /**
         * Pure activity-aware classifier for the 3 real Ghanaian MoMo decision points:
         *  - Stays silent (`null`) on the live call screen (`InCallActivity`, `incallui`, and its
         *    in-call DTMF keypad/menus).
         *  - Returns [DecisionStage.Ussd] when a USSD / SIM Toolkit / Flash-SMS popup appears
         *    during or after a call (`com.android.phone` dialog/MMI, `com.android.stk`/`stk2`,
         *    `ClassZeroActivity`).
         *  - Returns [DecisionStage.MoMoApp] when the user opens a Ghanaian Mobile Money app.
         *  - Returns [DecisionStage.Dialer] when the user reopens the Phone/Dialer app to enter
         *    a USSD code like `*170#`.
         */
        fun classifyDecisionTarget(packageName: String, className: String? = null): DecisionStage? {
            val pkg = packageName.trim().lowercase(Locale.US)
            val cls = className?.trim()?.lowercase(Locale.US).orEmpty()
            if (pkg.isEmpty() || pkg == "com.example.momoguard") return null
            if (pkg.contains("incallui")) return null
            if (cls.isNotEmpty() && inCallClassKeywords.any { cls.contains(it) }) return null

            // 1) Mid-call or post-call USSD / SIM Toolkit / Flash-SMS popup.
            if (pkg == "com.android.stk" ||
                pkg == "com.android.stk2" ||
                pkg.contains("stkselection") ||
                (cls.isNotEmpty() && ussdClassKeywords.any { cls.contains(it) }) ||
                (pkg == "com.android.phone" && (cls.isEmpty() || phonePopupClassKeywords.any { cls.contains(it) }))
            ) {
                return DecisionStage.Ussd
            }

            // 2) Opening a Ghanaian Mobile Money app.
            if (pkg in momoPackages || momoKeywords.any { pkg.contains(it) }) {
                return DecisionStage.MoMoApp
            }

            // 3) Reopening the Phone / Dialer app (e.g. to dial *170#), ignoring transient in-call widgets.
            if (pkg in dialerPackages || pkg.contains("dialer")) {
                if (cls.isNotEmpty() && transientWidgetKeywords.any { cls.contains(it) }) return null
                return DecisionStage.Dialer
            }
            return null
        }

        /** Pure package classifier retained for convenience & unit tests. */
        fun isHighRiskDecisionApp(packageName: String): Boolean {
            return classifyDecisionTarget(packageName, null) != null
        }

        /** Pure activity-aware boolean helper used in unit tests. */
        fun isHighRiskDecisionTarget(packageName: String, className: String? = null): Boolean {
            return classifyDecisionTarget(packageName, className) != null
        }

        fun hasAnyMonitorPermission(context: Context): Boolean {
            return hasUsageStatsAccess(context) || GuardDecisionAccessibilityService.isEnabled(context)
        }

        fun hasUsageStatsAccess(context: Context): Boolean {
            val appOps = context.getSystemService(AppOpsManager::class.java) ?: return false
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                appOps.unsafeCheckOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(),
                    context.packageName
                )
            } else {
                @Suppress("DEPRECATION")
                appOps.checkOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(),
                    context.packageName
                )
            }
            return mode == AppOpsManager.MODE_ALLOWED
        }

        fun usageAccessSettingsIntent(): Intent {
            return Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }

        private fun currentForegroundTarget(
            context: Context,
            nowMs: Long,
            sinceMs: Long
        ): ForegroundTarget? {
            val usm = context.getSystemService(UsageStatsManager::class.java) ?: return null
            val queryStart = maxOf(sinceMs, nowMs - LOOKBACK_MS)
            if (queryStart >= nowMs) return null
            val events = runCatching { usm.queryEvents(queryStart, nowMs) }.getOrNull() ?: return null
            val event = UsageEvents.Event()
            var latest: ForegroundTarget? = null
            var latestTime = sinceMs
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                val isResumed = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                    event.eventType == UsageEvents.Event.ACTIVITY_RESUMED) ||
                    @Suppress("DEPRECATION")
                    (event.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND)
                if (isResumed && event.timeStamp > latestTime && !event.packageName.isNullOrBlank()) {
                    latestTime = event.timeStamp
                    latest = ForegroundTarget(event.packageName, event.className)
                }
            }
            return latest
        }
    }
}
