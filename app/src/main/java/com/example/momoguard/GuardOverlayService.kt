package com.example.momoguard

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.ColorStateList
import android.database.ContentObserver
import android.graphics.PixelFormat
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.CallLog
import android.provider.Settings
import android.telecom.Call
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import com.google.android.material.button.MaterialButton
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * Context-aware floating overlay service that hovers over the default Phone and SMS apps.
 *
 * Implements Proposals 1–4 while remaining strictly event-driven (never idle/always-on):
 *  - Proposal 1 (Fight Warning Fatigue): Saved contacts stay invisible by default; Unknown/Watch
 *    shows only a quiet right-edge handle; High-confidence Danger shows an interrupting top banner
 *    with a threat-specific icon ([ScamType.dangerIconRes]) alongside the constant MoMoGuard shield.
 *  - Proposal 2 (Act at the Decision Point, opt-in): When enabled with Accessibility or Usage Access,
 *    monitors ONLY during an unknown/risky call and for up to 5 minutes after it ends; if the user
 *    reopens the Phone app for USSD (*170#), opens a MoMo app, or receives a USSD/STK popup,
 *    surfaces the one-rule RAIL-teal Decision-Point card once.
 *  - Proposal 3 (Name the Local Scam Type + Twi Audio): Replaces raw "%" scores with local scam
 *    names (PIN or OTP request, Fake Reversal, Fake Prize, Family Emergency, SIM Block Threat)
 *    with inline English/Twi toggling and a 1-tap Twi audio alert on Danger banners & Decision-Point cards.
 *  - Proposal 4 (One-Tap Callback): Ends the live call (when permitted) and dials 100 (or the
 *    provider's cross-network helpline) from both the sidebar and the Decision-Point card.
 */
class GuardOverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var themedContext: Context
    private lateinit var twiAudioPlayer: TwiAudioAlertPlayer
    private lateinit var decisionPointMonitor: DecisionPointMonitor

    private var handleView: View? = null
    private var handleParams: WindowManager.LayoutParams? = null
    private var handlePill: View? = null
    private var handleIcon: ImageView? = null

    private var bannerView: View? = null
    private var bannerParams: WindowManager.LayoutParams? = null
    private var bannerIsCallWaiting: Boolean = false

    private var decisionPointView: View? = null
    private var sidebarHostView: View? = null
    private var sidebarController: InCallGuardSidebar? = null

    private var primaryCallSnapshot: CallUiSnapshot = defaultCallSnapshot()
    private var secondaryCallSnapshot: CallUiSnapshot? = null
    private var currentBannerSourceAddress: String = ""
    private var callSessionActive: Boolean = false
    private var callWasRiskyOrUnknown: Boolean = false

    // Overlay mode: watches the system call log to learn when the second call ends (declined,
    // missed, or hung up), since PHONE_STATE broadcasts cannot tell answered from declined.
    private val mainHandler = Handler(Looper.getMainLooper())
    private val callLogExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private var callLogBaselineId: Long = -1L
    private var callLogObserver: ContentObserver? = null

    /** True when the first call is a hidden saved-contact call shown only as a placeholder. */
    private var primaryIsHiddenSavedContact: Boolean = false

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WindowManager::class.java)
        themedContext = ContextThemeWrapper(applicationContext, R.style.Theme_Momoguard)
        twiAudioPlayer = TwiAudioAlertPlayer(applicationContext)
        decisionPointMonitor = DecisionPointMonitor(
            context = applicationContext,
            onDecisionPointReached = { stage ->
                showDecisionPointCard(
                    scamType = effectiveActiveScamType(),
                    isPreview = false,
                    stage = stage
                )
            },
            onWindowExpired = {
                isDecisionPointWindowActive = false
                stopIfNothingActive()
            }
        )
        startForegroundSafely()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }

        when (intent?.action) {
            ACTION_STOP -> {
                decisionPointMonitor.stop()
                isDecisionPointWindowActive = false
                clearCallState()
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_SAVED_CONTACT_SILENT -> {
                // Proposal 1: Saved contact confirmed — tear down any premature handle/monitor
                // so the call stays 100% invisible. Never tear down Guard for a different call that
                // is already in progress (a saved contact ringing in as call waiting).
                val savedNumber = intent.getStringExtra(EXTRA_NUMBER).orEmpty()
                if (!CallWaitingPolicy.shouldSilenceForSavedContact(
                        isWaitingCall = false,
                        overlayCallActive = callSessionActive,
                        activeNumber = primaryCallSnapshot.number,
                        incomingNumber = savedNumber
                    )
                ) {
                    return START_NOT_STICKY
                }
                returnToSilentSavedContactCall()
                return START_NOT_STICKY
            }

            ACTION_END_CALL -> {
                val shouldKeepPostCallWindow = callWasRiskyOrUnknown &&
                    GuardPreferences.isDecisionPointEnabled(applicationContext) &&
                    DecisionPointMonitor.hasAnyMonitorPermission(applicationContext)
                clearCallState()
                removeBanner()
                removeSidebarHost()
                removeHandle()

                if (shouldKeepPostCallWindow) {
                    // Proposal 2: keep invisible 5-min post-call monitor active (zero UI on screen)
                    // so reopening the Phone app (*170#), USSD/STK, or MoMo app right after hanging up still fires.
                    decisionPointMonitor.startPostCallWindow()
                    isDecisionPointWindowActive = decisionPointMonitor.isActive()
                } else {
                    decisionPointMonitor.stop()
                    isDecisionPointWindowActive = false
                    stopIfNothingActive()
                }
                return START_NOT_STICKY
            }

            ACTION_DECISION_POINT_STAGE -> {
                val stageName = intent.getStringExtra(EXTRA_DECISION_STAGE).orEmpty()
                val stage = runCatching {
                    DecisionPointMonitor.DecisionStage.valueOf(stageName)
                }.getOrNull()
                if (stage != null) {
                    if (!decisionPointMonitor.isActive() && callSessionActive && callWasRiskyOrUnknown) {
                        decisionPointMonitor.startForActiveRiskyCall()
                    }
                    decisionPointMonitor.reportExternalDecisionPoint(stage)
                    isDecisionPointWindowActive = decisionPointMonitor.isActive()
                }
            }

            ACTION_WAITING_CALL_RESOLVED -> {
                hasWaitingCall = false
                if (bannerIsCallWaiting) {
                    removeBanner()
                }
                // Overlay mode cannot tell if the waiting call was answered or declined, so keep it
                // as a "Second call" and leave the handle at the highest risk until all calls end.
                val waiting = secondaryCallSnapshot
                if (callSessionActive && waiting != null && waiting.state == Call.STATE_RINGING) {
                    secondaryCallSnapshot = CallWaitingPolicy.afterWaitingResolved(waiting)
                    sidebarController?.updateCalls(
                        primary = primaryCallSnapshot,
                        secondary = secondaryCallSnapshot
                    )
                    // A declined or missed waiting call is logged immediately: drop its tab if so.
                    checkCallLogForEndedCalls()
                }
                if (!callSessionActive) {
                    stopIfNothingActive()
                }
            }

            ACTION_SHOW_DECISION_POINT -> {
                val scamType = ScamType.fromNameOrNull(intent.getStringExtra(EXTRA_SCAM_TYPE))
                    ?: ScamType.PinOrOtpRequest
                showDecisionPointCard(scamType = scamType, isPreview = true)
            }

            ACTION_SHOW_CALL_ALERT -> {
                val number = intent.getStringExtra(EXTRA_NUMBER).orEmpty().ifBlank { "Unknown number" }
                val displayName = intent.getStringExtra(EXTRA_DISPLAY_NAME).orEmpty().ifBlank { number }
                val known = intent.getBooleanExtra(EXTRA_KNOWN, false)
                val score = intent.getIntExtra(EXTRA_SCORE, if (known) 10 else 55)
                val label = parseLabel(intent.getStringExtra(EXTRA_LABEL), if (known) RiskLabel.Safe else RiskLabel.Watch)
                val scamType = ScamType.fromNameOrNull(intent.getStringExtra(EXTRA_SCAM_TYPE))
                    ?: if (label == RiskLabel.Danger) ScamType.GeneralScam else ScamType.None
                val title = intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank {
                    when {
                        label == RiskLabel.Danger && scamType != ScamType.None -> scamType.headline(twi = false)
                        label == RiskLabel.Danger -> "Likely scam"
                        label == RiskLabel.Watch -> "Unknown caller"
                        else -> "Saved contact"
                    }
                }
                val detail = intent.getStringExtra(EXTRA_DETAIL).orEmpty().ifBlank {
                    if (label == RiskLabel.Danger) {
                        scamType.rule(twi = false)
                    } else {
                        "Tap the Guard handle if they ask for a PIN, code, or reversal."
                    }
                }
                val explicitShowBanner = if (intent.hasExtra(EXTRA_SHOW_BANNER)) {
                    intent.getBooleanExtra(EXTRA_SHOW_BANNER, false)
                } else {
                    // Proposal 1 default: only Danger interrupts with a banner; Watch uses quiet handle only.
                    label == RiskLabel.Danger
                }
                val openSidebar = intent.getBooleanExtra(EXTRA_OPEN_SIDEBAR, false)
                val forceCallWaiting = intent.getBooleanExtra(EXTRA_IS_CALL_WAITING, false)

                val overlayWasActive = callSessionActive
                val wasSilentSavedContactCall = isSilentSavedContactCall
                val isCallWaiting = CallWaitingPolicy.isIncomingWaitingCall(
                    forcedWaiting = forceCallWaiting,
                    overlayCallActive = overlayWasActive,
                    activeNumber = primaryCallSnapshot.number,
                    incomingNumber = number
                )

                val incomingSnapshot = CallUiSnapshot(
                    displayName = displayName,
                    number = number,
                    stateLabel = if (isCallWaiting) "Waiting call" else "On call",
                    state = if (isCallWaiting) Call.STATE_RINGING else Call.STATE_ACTIVE,
                    knownContact = known,
                    repeatedUnknownCaller = false,
                    warningTitle = title,
                    warningDetail = detail,
                    warningLabel = label,
                    riskScore = score,
                    recentContext = detail,
                    canAnswer = isCallWaiting,
                    canDecline = isCallWaiting,
                    canEnd = !isCallWaiting,
                    canToggleAudio = false,
                    muted = false,
                    audioRoutes = emptyList(),
                    scamType = scamType
                )

                isSilentSavedContactCall = false
                callSessionActive = true
                isCallActive = true
                currentBannerSourceAddress = number
                if (!known || label != RiskLabel.Safe) {
                    callWasRiskyOrUnknown = true
                    decisionPointMonitor.startForActiveRiskyCall()
                    isDecisionPointWindowActive = decisionPointMonitor.isActive()
                } else if (!isCallWaiting) {
                    callWasRiskyOrUnknown = false
                    decisionPointMonitor.stop()
                    isDecisionPointWindowActive = false
                }

                if (isCallWaiting) {
                    if (!overlayWasActive) {
                        // Guard was hidden for the first call (saved contact) or had no details for it:
                        // keep a placeholder so the sidebar shows both calls.
                        primaryCallSnapshot = if (wasSilentSavedContactCall) {
                            savedContactCallSnapshot()
                        } else {
                            defaultCallSnapshot()
                        }
                        primaryIsHiddenSavedContact = wasSilentSavedContactCall
                    }
                    secondaryCallSnapshot = incomingSnapshot
                    hasWaitingCall = true
                    startWatchingCallLog()
                } else {
                    primaryCallSnapshot = incomingSnapshot
                    primaryIsHiddenSavedContact = false
                    secondaryCallSnapshot = null
                    hasWaitingCall = false
                    stopWatchingCallLog()
                }

                ensureHandleAttached()
                val effectiveHandleRisk = CallWaitingPolicy.highestRisk(
                    primaryCallSnapshot.warningLabel,
                    secondaryCallSnapshot?.warningLabel
                )
                updateHandleTone(effectiveHandleRisk)
                sidebarController?.updateCalls(
                    primary = primaryCallSnapshot,
                    secondary = secondaryCallSnapshot,
                    focusSecondary = isCallWaiting
                )

                removeDecisionPointCard()
                if (explicitShowBanner || (isCallWaiting && label == RiskLabel.Danger)) {
                    showBanner(
                        label = label,
                        scamType = scamType,
                        sourceText = number,
                        title = title,
                        body = detail,
                        isCallWaiting = isCallWaiting
                    )
                } else {
                    removeBanner()
                }
                if (label == RiskLabel.Danger) vibrateDanger()
                if (openSidebar) openFloatingSidebar(focusSecondary = isCallWaiting)
            }

            ACTION_SHOW_CALL_HANDLE -> {
                if (!callSessionActive && !isSilentSavedContactCall) {
                    callSessionActive = true
                    isCallActive = true
                    callWasRiskyOrUnknown = true
                    primaryCallSnapshot = defaultCallSnapshot()
                    secondaryCallSnapshot = null
                    hasWaitingCall = false
                    ensureHandleAttached()
                    updateHandleTone(RiskLabel.Watch)
                    decisionPointMonitor.startForActiveRiskyCall()
                    isDecisionPointWindowActive = decisionPointMonitor.isActive()
                }
            }

            ACTION_SHOW_SMS_ALERT -> {
                // High-confidence Danger SMS: float only the top scam card (no idle edge handle).
                val sender = intent.getStringExtra(EXTRA_DISPLAY_NAME).orEmpty().ifBlank { "Unknown sender" }
                val address = intent.getStringExtra(EXTRA_NUMBER).orEmpty().ifBlank { sender }
                val score = intent.getIntExtra(EXTRA_SCORE, 78)
                val label = parseLabel(intent.getStringExtra(EXTRA_LABEL), RiskLabel.Danger)
                val scamType = ScamType.fromNameOrNull(intent.getStringExtra(EXTRA_SCAM_TYPE))
                    ?: ScamType.GeneralScam
                val title = intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank {
                    scamType.headline(twi = false).ifBlank { "Likely scam SMS" }
                }
                val detail = intent.getStringExtra(EXTRA_DETAIL).orEmpty().ifBlank {
                    scamType.rule(twi = false)
                }

                currentBannerSourceAddress = address
                val smsSnapshot = CallUiSnapshot(
                    displayName = sender,
                    number = address,
                    stateLabel = "SMS alert",
                    state = Call.STATE_DISCONNECTED,
                    knownContact = PhoneDirectory.trustedContact(applicationContext, address),
                    repeatedUnknownCaller = false,
                    warningTitle = title,
                    warningDetail = detail,
                    warningLabel = label,
                    riskScore = score,
                    recentContext = detail,
                    canAnswer = false,
                    canDecline = false,
                    canEnd = false,
                    canToggleAudio = false,
                    muted = false,
                    audioRoutes = emptyList(),
                    scamType = scamType
                )
                if (callSessionActive) {
                    secondaryCallSnapshot = smsSnapshot
                    updateHandleTone(CallWaitingPolicy.highestRisk(primaryCallSnapshot.warningLabel, label))
                } else {
                    primaryCallSnapshot = smsSnapshot
                    secondaryCallSnapshot = null
                }
                showBanner(
                    label = label,
                    scamType = scamType,
                    sourceText = sender,
                    title = title,
                    body = detail,
                    isCallWaiting = false
                )
                if (label == RiskLabel.Danger) vibrateDanger()
            }

            else -> {
                stopIfNothingActive()
                return START_NOT_STICKY
            }
        }

        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        decisionPointMonitor.stop()
        isDecisionPointWindowActive = false
        twiAudioPlayer.release()
        clearCallState()
        mainHandler.removeCallbacksAndMessages(null)
        callLogExecutor.shutdownNow()
        removeBanner()
        removeDecisionPointCard()
        removeSidebarHost()
        removeHandle()
        super.onDestroy()
    }

    private fun clearCallState() {
        callSessionActive = false
        callWasRiskyOrUnknown = false
        isCallActive = false
        hasWaitingCall = false
        isSilentSavedContactCall = false
        secondaryCallSnapshot = null
        primaryIsHiddenSavedContact = false
        stopWatchingCallLog()
    }

    /** Proposal 1: Guard goes fully invisible for a saved-contact call (no handle, sidebar, or monitor). */
    private fun returnToSilentSavedContactCall() {
        decisionPointMonitor.stop()
        isDecisionPointWindowActive = false
        callSessionActive = false
        callWasRiskyOrUnknown = false
        isCallActive = false
        hasWaitingCall = false
        isSilentSavedContactCall = true
        primaryIsHiddenSavedContact = false
        secondaryCallSnapshot = null
        stopWatchingCallLog()
        removeHandle()
        removeSidebarHost()
        if (!bannerIsCallWaiting) {
            removeBanner()
        }
        stopIfNothingActive()
    }

    /** Starts watching the call log for the end of the waiting call (no-op without call-log access). */
    private fun startWatchingCallLog() {
        if (callLogObserver != null || !CallHistoryRepository.hasCallLogAccess(applicationContext)) return
        val observer = object : ContentObserver(mainHandler) {
            override fun onChange(selfChange: Boolean) {
                checkCallLogForEndedCalls()
            }
        }
        callLogObserver = observer
        runCatching {
            contentResolver.registerContentObserver(CallLog.Calls.CONTENT_URI, true, observer)
        }
        runCatching {
            callLogExecutor.execute {
                val baseline = CallHistoryRepository.latestCallLogId(applicationContext)
                mainHandler.post {
                    // Only keep the baseline if we are still watching this call.
                    if (callLogObserver === observer) callLogBaselineId = baseline
                }
            }
        }
    }

    private fun stopWatchingCallLog() {
        callLogObserver?.let { runCatching { contentResolver.unregisterContentObserver(it) } }
        callLogObserver = null
        callLogBaselineId = -1L
    }

    private fun checkCallLogForEndedCalls() {
        val baseline = callLogBaselineId
        if (baseline < 0L || secondaryCallSnapshot == null) return
        runCatching {
            callLogExecutor.execute {
                val loggedNumbers = CallHistoryRepository.numbersLoggedAfter(applicationContext, baseline)
                if (loggedNumbers.isNotEmpty()) {
                    mainHandler.post { applyEndedCalls(loggedNumbers) }
                }
            }
        }
    }

    /** Removes whichever of the two calls the call log shows has ended. */
    private fun applyEndedCalls(loggedNumbers: List<String>) {
        val second = secondaryCallSnapshot ?: return
        if (!callSessionActive || second.state == Call.STATE_DISCONNECTED) return
        val secondEnded = CallWaitingPolicy.hasCallEnded(second.number, loggedNumbers)
        val firstEnded = CallWaitingPolicy.hasCallEnded(primaryCallSnapshot.number, loggedNumbers)
        when {
            // Both ended: the IDLE broadcast tears everything down.
            secondEnded && firstEnded -> return
            secondEnded -> Unit
            firstEnded -> primaryCallSnapshot = CallWaitingPolicy.promoteToCurrentCall(second)
            else -> return
        }
        if (bannerIsCallWaiting) removeBanner()

        if (secondEnded && primaryIsHiddenSavedContact) {
            // Only the hidden saved-contact call is left: Guard goes invisible again (Proposal 1).
            returnToSilentSavedContactCall()
            return
        }

        secondaryCallSnapshot = null
        hasWaitingCall = false
        primaryIsHiddenSavedContact = false
        stopWatchingCallLog()

        val sidebar = sidebarController
        if (sidebar != null) {
            // The sidebar recomputes the handle colour (including any ticked red flags).
            sidebar.updateCalls(primary = primaryCallSnapshot, secondary = null)
        } else {
            updateHandleTone(primaryCallSnapshot.warningLabel)
        }
    }

    private fun effectiveActiveScamType(): ScamType {
        val secondary = secondaryCallSnapshot?.scamType
        if (secondary != null && secondary != ScamType.None) return secondary
        if (primaryCallSnapshot.scamType != ScamType.None) return primaryCallSnapshot.scamType
        return ScamType.PinOrOtpRequest
    }

    private fun startForegroundSafely() {
        ensureNotificationChannel()
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun ensureHandleAttached() {
        if (handleView != null) return

        val view = LayoutInflater.from(themedContext).inflate(R.layout.view_overlay_handle, null)
        handlePill = view.findViewById(R.id.overlayHandlePill)
        handleIcon = view.findViewById(R.id.ivOverlayHandleIcon)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = 0
            y = (resources.displayMetrics.heightPixels * 0.42f).toInt()
        }

        var initialY = 0
        var initialTouchY = 0f
        var moved = false

        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    initialY = params.y
                    initialTouchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (abs(dy) > dp(6)) moved = true
                    val maxY = (resources.displayMetrics.heightPixels - dp(120)).coerceAtLeast(dp(60))
                    params.y = (initialY + dy).coerceIn(dp(60), maxY)
                    runCatching { windowManager.updateViewLayout(view, params) }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        openFloatingSidebar(focusSecondary = hasWaitingCall && secondaryCallSnapshot != null)
                    }
                    true
                }
                else -> false
            }
        }

        runCatching {
            windowManager.addView(view, params)
            handleView = view
            handleParams = params
        }
    }

    private fun showBanner(
        label: RiskLabel,
        scamType: ScamType,
        sourceText: String,
        title: String,
        body: String,
        isCallWaiting: Boolean
    ) {
        removeBanner()
        bannerIsCallWaiting = isCallWaiting

        val view = LayoutInflater.from(themedContext).inflate(R.layout.view_overlay_banner, null)
        val card = view.findViewById<LinearLayout>(R.id.overlayBannerCard)
        val badgeCircle = view.findViewById<View>(R.id.overlayBadgeCircle)
        val iconView = view.findViewById<ImageView>(R.id.ivOverlayBannerIcon)
        val tvLabel = view.findViewById<TextView>(R.id.tvOverlayBannerLabel)
        val tvSource = view.findViewById<TextView>(R.id.tvOverlayBannerSource)
        val btnToggleLang = view.findViewById<TextView>(R.id.btnOverlayBannerLang)
        val tvTitle = view.findViewById<TextView>(R.id.tvOverlayBannerTitle)
        val tvBody = view.findViewById<TextView>(R.id.tvOverlayBannerBody)
        val btnListenTwi = view.findViewById<MaterialButton>(R.id.btnOverlayListenTwi)
        val btnDismiss = view.findViewById<MaterialButton>(R.id.btnOverlayBannerDismiss)
        val btnOpen = view.findViewById<MaterialButton>(R.id.btnOverlayBannerOpen)

        val accentRes = when (label) {
            RiskLabel.Danger -> R.color.guard_danger
            RiskLabel.Watch -> R.color.guard_warning
            RiskLabel.Safe -> R.color.guard_safe
        }
        val bgRes = when (label) {
            RiskLabel.Danger -> R.drawable.bg_verdict_danger
            RiskLabel.Watch -> R.drawable.bg_verdict_warning
            RiskLabel.Safe -> R.drawable.bg_verdict_safe
        }
        // Proposal 1: Danger icon varies by ScamType while the constant MoMoGuard shield stays in header.
        val iconRes = when (label) {
            RiskLabel.Danger -> scamType.dangerIconRes
            RiskLabel.Watch -> R.drawable.ic_warning
            RiskLabel.Safe -> R.drawable.ic_shield_check
        }
        val accent = ContextCompat.getColor(themedContext, accentRes)

        card.setBackgroundResource(bgRes)
        ViewCompat.setBackgroundTintList(badgeCircle, ColorStateList.valueOf(accent))
        iconView.setImageResource(iconRes)

        val baseLabel = if (isCallWaiting) {
            getString(R.string.overlay_banner_waiting_label)
        } else {
            "MoMoGuard"
        }
        tvSource.text = sourceText

        // Proposal 3: show named local scam type instead of raw "%", with inline English/Twi toggle.
        var showingTwi = false
        fun renderBannerCopy() {
            val typeName = scamType.label(twi = showingTwi)
            tvLabel.text = if (typeName.isNotBlank() && label != RiskLabel.Safe) {
                "$baseLabel · $typeName"
            } else {
                baseLabel
            }
            if (showingTwi && scamType != ScamType.None) {
                tvTitle.text = scamType.headline(twi = true)
                tvBody.text = scamType.rule(twi = true)
            } else {
                tvTitle.text = title
                tvBody.text = body
            }
            btnToggleLang.text = if (showingTwi) {
                getString(R.string.sidebar_lang_en)
            } else {
                getString(R.string.sidebar_lang_twi)
            }
        }
        renderBannerCopy()

        // Proposal 3: 1-tap Twi audio warning + English/Twi toggle on Danger banners.
        if (label == RiskLabel.Danger) {
            btnToggleLang.visibility = View.VISIBLE
            btnToggleLang.setOnClickListener {
                showingTwi = !showingTwi
                renderBannerCopy()
            }
            btnListenTwi.visibility = View.VISIBLE
            twiAudioPlayer.setOnSpeakingChangedListener { isSpeaking ->
                btnListenTwi.setText(
                    if (isSpeaking) R.string.listen_twi_speaking else R.string.listen_twi_action
                )
            }
            btnListenTwi.setOnClickListener {
                if (twiAudioPlayer.isSpeaking()) {
                    twiAudioPlayer.stop()
                } else {
                    twiAudioPlayer.speakDanger(scamType)
                }
            }
        } else {
            btnToggleLang.visibility = View.GONE
            btnListenTwi.visibility = View.GONE
        }

        btnDismiss.setTextColor(accent)
        btnOpen.backgroundTintList = ColorStateList.valueOf(accent)

        btnDismiss.setOnClickListener {
            twiAudioPlayer.stop()
            removeBanner()
            stopIfNothingActive()
        }
        btnOpen.setOnClickListener {
            twiAudioPlayer.stop()
            val openOnWaiting = isCallWaiting && secondaryCallSnapshot != null
            removeBanner()
            openFloatingSidebar(focusSecondary = openOnWaiting)
        }

        // Swipe up on the banner to dismiss it quickly.
        var downY = 0f
        card.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downY = event.rawY
                    false
                }
                MotionEvent.ACTION_UP -> {
                    if (downY - event.rawY > dp(36)) {
                        twiAudioPlayer.stop()
                        removeBanner()
                        stopIfNothingActive()
                        true
                    } else {
                        false
                    }
                }
                else -> false
            }
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(12)
        }

        runCatching {
            windowManager.addView(view, params)
            bannerView = view
            bannerParams = params
        }
    }

    /**
     * Proposal 2: Deep RAIL-teal one-rule Decision-Point card that opens automatically when the
     * user reopens the Phone app for USSD (*170#), opens a MoMo app, or receives a USSD/STK popup
     * during or within 5 min after an unknown/risky call.
     */
    private fun showDecisionPointCard(
        scamType: ScamType,
        isPreview: Boolean,
        stage: DecisionPointMonitor.DecisionStage? = null
    ) {
        removeDecisionPointCard()
        removeBanner()

        val view = LayoutInflater.from(themedContext).inflate(R.layout.view_overlay_decision_point, null)
        val tvRule = view.findViewById<TextView>(R.id.tvDecisionRule)
        val tvSubnote = view.findViewById<TextView>(R.id.tvDecisionSubnote)
        val btnToggleLang = view.findViewById<TextView>(R.id.btnDecisionToggleLang)
        val btnListenTwi = view.findViewById<MaterialButton>(R.id.btnDecisionListenTwi)
        val btnDismiss = view.findViewById<MaterialButton>(R.id.btnDecisionDismiss)
        val btnCallOfficial = view.findViewById<MaterialButton>(R.id.btnDecisionCallOfficial)

        var showingTwi = false
        fun renderRuleCopy() {
            tvRule.text = if (showingTwi) {
                "“${ScamType.CATEGORICAL_RULE_TWI}”"
            } else {
                "“${ScamType.CATEGORICAL_RULE_EN}”"
            }
            btnToggleLang.text = if (showingTwi) "English" else "Twi"
        }
        renderRuleCopy()

        tvSubnote.text = when {
            isPreview -> "Decision-Point preview · Triggered when you reopen the Phone app for USSD (*170#), open a MoMo app, or get a USSD/STK popup during or after an unknown call."
            stage == DecisionPointMonitor.DecisionStage.Ussd -> "A USSD / SIM Toolkit popup appeared during or just after an unknown call."
            stage == DecisionPointMonitor.DecisionStage.MoMoApp -> "You opened a Mobile Money app during or just after an unknown call."
            stage == DecisionPointMonitor.DecisionStage.Dialer -> "You reopened the Phone app during or just after an unknown call."
            else -> getString(R.string.decision_point_subnote)
        }

        btnToggleLang.setOnClickListener {
            showingTwi = !showingTwi
            renderRuleCopy()
        }

        twiAudioPlayer.setOnSpeakingChangedListener { isSpeaking ->
            btnListenTwi.setText(
                if (isSpeaking) R.string.listen_twi_speaking else R.string.listen_twi_action
            )
        }
        btnListenTwi.setOnClickListener {
            if (twiAudioPlayer.isSpeaking()) {
                twiAudioPlayer.stop()
            } else {
                twiAudioPlayer.speakDanger(scamType, customTwiText = ScamType.CATEGORICAL_RULE_TWI)
            }
        }

        btnCallOfficial.setOnClickListener {
            twiAudioPlayer.stop()
            callWasRiskyOrUnknown = false
            decisionPointMonitor.stop()
            isDecisionPointWindowActive = false
            removeDecisionPointCard()
            OneTapCallbackHelper.hangUpAndDial(applicationContext, "100")
            stopIfNothingActive()
        }

        btnDismiss.setOnClickListener {
            twiAudioPlayer.stop()
            removeDecisionPointCard()
            stopIfNothingActive()
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(48)
        }

        runCatching {
            windowManager.addView(view, params)
            decisionPointView = view
            vibrateDanger()
        }
    }

    private fun openFloatingSidebar(focusSecondary: Boolean = false) {
        removeBanner()
        if (sidebarHostView != null) {
            sidebarController?.updateCalls(
                primary = primaryCallSnapshot,
                secondary = secondaryCallSnapshot,
                focusSecondary = focusSecondary
            )
            sidebarController?.open()
            return
        }

        val wrapper = object : FrameLayout(themedContext) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                    sidebarController?.close()
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }
        LayoutInflater.from(themedContext).inflate(R.layout.view_overlay_sidebar_host, wrapper, true)

        val controller = InCallGuardSidebar(
            context = themedContext,
            root = wrapper,
            onHangUp = {
                callWasRiskyOrUnknown = false
                decisionPointMonitor.stop()
                isDecisionPointWindowActive = false
                val ended = OneTapCallbackHelper.hangUpAndDial(applicationContext, "")
                if (!ended) {
                    Toast.makeText(applicationContext, R.string.overlay_hangup_hint, Toast.LENGTH_LONG).show()
                }
            },
            onCheckSms = { number ->
                openSmsFromOverlay(number)
            },
            onClosed = {
                removeSidebarHost()
                if (callSessionActive) {
                    handleView?.visibility = View.VISIBLE
                } else {
                    stopIfNothingActive()
                }
            },
            onEffectiveRiskChanged = { label, _ ->
                if (callSessionActive) {
                    val combined = CallWaitingPolicy.highestRisk(
                        label,
                        secondaryCallSnapshot?.warningLabel
                    )
                    updateHandleTone(combined)
                }
            },
            onOneTapCallback = { target ->
                callWasRiskyOrUnknown = false
                decisionPointMonitor.stop()
                isDecisionPointWindowActive = false
                OneTapCallbackHelper.hangUpAndDial(applicationContext, target.dialNumber)
            }
        )
        controller.updateCalls(
            primary = primaryCallSnapshot,
            secondary = secondaryCallSnapshot,
            focusSecondary = focusSecondary
        )

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )

        runCatching {
            windowManager.addView(wrapper, params)
            sidebarHostView = wrapper
            sidebarController = controller
            handleView?.visibility = View.GONE
            wrapper.post { controller.open() }
        }
    }

    private fun stopIfNothingActive() {
        if (!callSessionActive &&
            bannerView == null &&
            decisionPointView == null &&
            sidebarHostView == null &&
            !decisionPointMonitor.isActive()
        ) {
            stopSelf()
        }
    }

    private fun openSmsFromOverlay(number: String) {
        val addr = number.ifBlank { currentBannerSourceAddress }
        val hasStored = addr.isNotBlank() && GuardStore.loadConversation(applicationContext, addr).isNotEmpty()
        val intent = if (hasStored) {
            Intent(applicationContext, MessageThreadActivity::class.java).apply {
                putExtra("address", addr)
            }
        } else {
            Intent(applicationContext, GuardToolsActivity::class.java)
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        startActivity(intent)
    }

    private fun updateHandleTone(label: RiskLabel) {
        val bgRes = if (label == RiskLabel.Danger) R.color.guard_danger else R.color.guard_primary
        val bgColor = ContextCompat.getColor(themedContext, bgRes)
        handlePill?.let { ViewCompat.setBackgroundTintList(it, ColorStateList.valueOf(bgColor)) }
        handleIcon?.setColorFilter(ContextCompat.getColor(themedContext, R.color.guard_on_primary))
    }

    private fun removeBanner() {
        bannerView?.let { runCatching { windowManager.removeView(it) } }
        bannerView = null
        bannerParams = null
        bannerIsCallWaiting = false
    }

    private fun removeDecisionPointCard() {
        decisionPointView?.let { runCatching { windowManager.removeView(it) } }
        decisionPointView = null
    }

    private fun removeSidebarHost() {
        sidebarController?.release()
        sidebarHostView?.let { runCatching { windowManager.removeView(it) } }
        sidebarHostView = null
        sidebarController = null
    }

    private fun removeHandle() {
        handleView?.let { runCatching { windowManager.removeView(it) } }
        handleView = null
        handleParams = null
        handlePill = null
        handleIcon = null
    }

    private fun overlayWindowType(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
    }

    private fun vibrateDanger() {
        val vibrator = ContextCompat.getSystemService(this, Vibrator::class.java) ?: return
        if (!vibrator.hasVibrator()) return
        val pattern = longArrayOf(0, 200, 110, 200)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1))
        } else {
            @Suppress("DEPRECATION")
            vibrator.vibrate(pattern, -1)
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.overlay_notif_channel),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.overlay_notif_body)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            10,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            11,
            Intent(this, GuardOverlayService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_shield_check)
            .setColor(ContextCompat.getColor(this, R.color.guard_primary))
            .setContentTitle(getString(R.string.overlay_notif_title))
            .setContentText(getString(R.string.overlay_notif_body))
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openAppIntent)
            .addAction(0, getString(R.string.overlay_stop_action), stopIntent)
            .build()
    }

    private fun parseLabel(raw: String?, fallback: RiskLabel): RiskLabel {
        return runCatching { RiskLabel.valueOf(raw.orEmpty()) }.getOrDefault(fallback)
    }

    private fun savedContactCallSnapshot(): CallUiSnapshot = defaultCallSnapshot().copy(
        displayName = "Saved contact",
        knownContact = true,
        warningTitle = "Saved contact",
        warningDetail = "Your current call is with a saved contact.",
        warningLabel = RiskLabel.Safe,
        riskScore = 10
    )

    private fun defaultCallSnapshot(): CallUiSnapshot = CallUiSnapshot(
        displayName = "Active call",
        number = "",
        stateLabel = "On call",
        state = Call.STATE_ACTIVE,
        knownContact = false,
        repeatedUnknownCaller = false,
        warningTitle = "In-call Guard active",
        warningDetail = "Use Who? or Checks anytime if the caller asks for a PIN, code, or reversal.",
        warningLabel = RiskLabel.Watch,
        riskScore = 0,
        recentContext = "Guard appears only while you are on a call.",
        canAnswer = false,
        canDecline = false,
        canEnd = true,
        canToggleAudio = false,
        muted = false,
        audioRoutes = emptyList(),
        scamType = ScamType.None
    )

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val CHANNEL_ID = "guard_floating_overlay"
        private const val NOTIFICATION_ID = 4201

        @Volatile
        var isCallActive: Boolean = false
            private set

        @Volatile
        var hasWaitingCall: Boolean = false
            private set

        /** Proposal 1: true while a saved-contact call is active and Guard is staying invisible. */
        @Volatile
        var isSilentSavedContactCall: Boolean = false
            private set

        /** Proposal 2: true ONLY while an unknown/risky call (or its 5-min post-call window) is active. */
        @Volatile
        var isDecisionPointWindowActive: Boolean = false
            private set

        const val ACTION_SHOW_CALL_ALERT = "com.example.momoguard.overlay.CALL_ALERT"
        const val ACTION_SHOW_CALL_HANDLE = "com.example.momoguard.overlay.CALL_HANDLE"
        const val ACTION_WAITING_CALL_RESOLVED = "com.example.momoguard.overlay.WAITING_RESOLVED"
        const val ACTION_SHOW_SMS_ALERT = "com.example.momoguard.overlay.SMS_ALERT"
        const val ACTION_SHOW_DECISION_POINT = "com.example.momoguard.overlay.DECISION_POINT"
        const val ACTION_DECISION_POINT_STAGE = "com.example.momoguard.overlay.DECISION_POINT_STAGE"
        const val ACTION_SAVED_CONTACT_SILENT = "com.example.momoguard.overlay.SAVED_CONTACT_SILENT"
        const val ACTION_END_CALL = "com.example.momoguard.overlay.END_CALL"
        const val ACTION_STOP = "com.example.momoguard.overlay.STOP"

        const val EXTRA_NUMBER = "extra_number"
        const val EXTRA_DISPLAY_NAME = "extra_display_name"
        const val EXTRA_KNOWN = "extra_known"
        const val EXTRA_LABEL = "extra_label"
        const val EXTRA_SCORE = "extra_score"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_DETAIL = "extra_detail"
        const val EXTRA_SHOW_BANNER = "extra_show_banner"
        const val EXTRA_OPEN_SIDEBAR = "extra_open_sidebar"
        const val EXTRA_IS_CALL_WAITING = "extra_is_call_waiting"
        const val EXTRA_SCAM_TYPE = "extra_scam_type"
        const val EXTRA_DECISION_STAGE = "extra_decision_stage"

        fun notifyDecisionPointReached(
            context: Context,
            stage: DecisionPointMonitor.DecisionStage
        ) {
            // Also pass events through during any Guard-visible call: if the detector connected after
            // the call started (enabled mid-call, or rebound after an app update), the service arms the
            // monitor here, but only when that call is unknown/risky (never for saved contacts).
            if (!(isDecisionPointWindowActive || isCallActive) || !canDrawOverlays(context)) return
            val intent = Intent(context, GuardOverlayService::class.java).apply {
                action = ACTION_DECISION_POINT_STAGE
                putExtra(EXTRA_DECISION_STAGE, stage.name)
            }
            runCatching { context.startService(intent) }
        }

        fun canDrawOverlays(context: Context): Boolean {
            return Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)
        }

        fun overlayPermissionIntent(context: Context): Intent {
            return Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        /**
         * Proposal 1: a saved contact is calling, so Guard stays invisible for that call. If the
         * saved contact is ringing in behind another call (call waiting), do nothing: Guard keeps
         * protecting the call already in progress.
         */
        fun noteSavedContactCallStarted(context: Context, number: String, isCallWaiting: Boolean) {
            if (isCallWaiting) return
            if (!isCallActive) {
                isSilentSavedContactCall = true
                return
            }
            // Overlay already up: the service checks whether it belongs to this same call.
            val intent = Intent(context, GuardOverlayService::class.java).apply {
                action = ACTION_SAVED_CONTACT_SILENT
                putExtra(EXTRA_NUMBER, number)
            }
            runCatching { context.startService(intent) }
        }

        fun showCallAlert(
            context: Context,
            number: String,
            displayName: String,
            knownContact: Boolean,
            label: RiskLabel,
            score: Int,
            title: String,
            detail: String,
            showBanner: Boolean = (label == RiskLabel.Danger),
            openSidebar: Boolean = false,
            isCallWaiting: Boolean = false,
            scamType: ScamType = ScamType.None
        ) {
            if (!canDrawOverlays(context)) return
            val intent = Intent(context, GuardOverlayService::class.java).apply {
                action = ACTION_SHOW_CALL_ALERT
                putExtra(EXTRA_NUMBER, number)
                putExtra(EXTRA_DISPLAY_NAME, displayName)
                putExtra(EXTRA_KNOWN, knownContact)
                putExtra(EXTRA_LABEL, label.name)
                putExtra(EXTRA_SCORE, score)
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_DETAIL, detail)
                putExtra(EXTRA_SHOW_BANNER, showBanner)
                putExtra(EXTRA_OPEN_SIDEBAR, openSidebar)
                putExtra(EXTRA_IS_CALL_WAITING, isCallWaiting)
                putExtra(EXTRA_SCAM_TYPE, scamType.name)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun showCallHandleIfIdle(context: Context) {
            if (isCallActive || isSilentSavedContactCall || !canDrawOverlays(context)) return
            val intent = Intent(context, GuardOverlayService::class.java).apply {
                action = ACTION_SHOW_CALL_HANDLE
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun onWaitingCallResolved(context: Context) {
            if (!isCallActive || !hasWaitingCall) return
            val intent = Intent(context, GuardOverlayService::class.java).apply {
                action = ACTION_WAITING_CALL_RESOLVED
            }
            runCatching { context.startService(intent) }
        }

        fun showSmsAlert(
            context: Context,
            sender: String,
            address: String,
            label: RiskLabel,
            score: Int,
            title: String,
            detail: String,
            scamType: ScamType = ScamType.GeneralScam
        ) {
            if (!canDrawOverlays(context)) return
            val intent = Intent(context, GuardOverlayService::class.java).apply {
                action = ACTION_SHOW_SMS_ALERT
                putExtra(EXTRA_DISPLAY_NAME, sender)
                putExtra(EXTRA_NUMBER, address)
                putExtra(EXTRA_LABEL, label.name)
                putExtra(EXTRA_SCORE, score)
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_DETAIL, detail)
                putExtra(EXTRA_SCAM_TYPE, scamType.name)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun showDecisionPointPreview(
            context: Context,
            scamType: ScamType = ScamType.PinOrOtpRequest
        ) {
            if (!canDrawOverlays(context)) return
            val intent = Intent(context, GuardOverlayService::class.java).apply {
                action = ACTION_SHOW_DECISION_POINT
                putExtra(EXTRA_SCAM_TYPE, scamType.name)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun onAllCallsEnded(context: Context) {
            isSilentSavedContactCall = false
            if (!isCallActive) return
            val intent = Intent(context, GuardOverlayService::class.java).apply {
                action = ACTION_END_CALL
            }
            runCatching { context.startService(intent) }
        }
    }
}
