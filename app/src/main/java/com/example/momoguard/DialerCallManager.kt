package com.example.momoguard

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.OutcomeReceiver
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.CallEndpoint
import android.telecom.CallEndpointException
import android.telecom.InCallService
import android.telecom.VideoProfile
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat

data class AudioRouteOption(
    val key: String,
    val label: String,
    val selected: Boolean
)

/** Compact snapshot of a second call (either ringing via call waiting or currently on hold). */
data class SecondaryCallSnapshot(
    val displayName: String,
    val number: String,
    val knownContact: Boolean,
    val warningTitle: String,
    val warningDetail: String,
    val warningLabel: RiskLabel,
    val riskScore: Int,
    val isRinging: Boolean,
    val scamType: ScamType = ScamType.None
) {
    fun toCallUiSnapshot(): CallUiSnapshot = CallUiSnapshot(
        displayName = displayName,
        number = number,
        stateLabel = if (isRinging) "Waiting call" else "On hold",
        state = if (isRinging) Call.STATE_RINGING else Call.STATE_HOLDING,
        knownContact = knownContact,
        repeatedUnknownCaller = false,
        warningTitle = warningTitle,
        warningDetail = warningDetail,
        warningLabel = warningLabel,
        riskScore = riskScore,
        recentContext = warningDetail,
        canAnswer = isRinging,
        canDecline = isRinging,
        canEnd = !isRinging,
        canToggleAudio = false,
        muted = false,
        audioRoutes = emptyList(),
        scamType = scamType
    )
}

data class CallUiSnapshot(
    val displayName: String,
    val number: String,
    val stateLabel: String,
    val state: Int,
    val knownContact: Boolean,
    val repeatedUnknownCaller: Boolean,
    val warningTitle: String,
    val warningDetail: String,
    val warningLabel: RiskLabel,
    val riskScore: Int,
    val recentContext: String,
    val canAnswer: Boolean,
    val canDecline: Boolean,
    val canEnd: Boolean,
    val canToggleAudio: Boolean,
    val muted: Boolean,
    val audioRoutes: List<AudioRouteOption>,
    val waitingCall: SecondaryCallSnapshot? = null,
    val heldCall: SecondaryCallSnapshot? = null,
    val scamType: ScamType = ScamType.None
)

/** PHONE_STATE broadcast states, decoupled from TelephonyManager strings so policy is unit-testable. */
enum class PhoneCallState {
    Idle,
    Ringing,
    Offhook;

    companion object {
        fun fromExtra(extraState: String?): PhoneCallState? = when (extraState) {
            TelephonyManager.EXTRA_STATE_IDLE -> Idle
            TelephonyManager.EXTRA_STATE_RINGING -> Ringing
            TelephonyManager.EXTRA_STATE_OFFHOOK -> Offhook
            else -> null
        }
    }
}

/**
 * Pure multi-call risk & priority rules, kept separate from Android Telecom so they are unit-tested.
 */
object CallWaitingPolicy {
    /** Returns the higher severity between an active call and an incoming waiting call. */
    fun highestRisk(first: RiskLabel, second: RiskLabel?): RiskLabel {
        if (second == null) return first
        return if (second.ordinal > first.ordinal) second else first
    }

    /**
     * Picks the primary call index from a list of Telecom call states:
     * prefers ACTIVE, then DIALING/CONNECTING, then HOLDING, then RINGING.
     */
    fun pickPrimaryIndex(states: List<Int>): Int {
        if (states.isEmpty()) return -1
        val priority = listOf(
            Call.STATE_ACTIVE,
            Call.STATE_DIALING,
            Call.STATE_CONNECTING,
            Call.STATE_HOLDING,
            Call.STATE_RINGING
        )
        for (target in priority) {
            val idx = states.indexOfFirst { it == target }
            if (idx >= 0) return idx
        }
        return 0
    }

    /** Picks the index of a second ringing call (call waiting) distinct from [primaryIndex]. */
    fun pickWaitingIndex(states: List<Int>, primaryIndex: Int): Int {
        return states.indices.firstOrNull { it != primaryIndex && states[it] == Call.STATE_RINGING } ?: -1
    }

    /** Picks the index of a second held call distinct from [primaryIndex]. */
    fun pickHeldIndex(states: List<Int>, primaryIndex: Int): Int {
        return states.indices.firstOrNull { it != primaryIndex && states[it] == Call.STATE_HOLDING } ?: -1
    }

    // --- Overlay mode (MoMoGuard is NOT the default dialer; only PHONE_STATE broadcasts are visible) ---

    /**
     * True when a RINGING broadcast is a second call ringing behind a call already in progress.
     * Android reports call waiting as OFFHOOK -> RINGING. With READ_CALL_LOG it sends two RINGING
     * broadcasts per call (first without, then with the number), so a RINGING -> RINGING repeat
     * keeps the waiting status of the first one.
     */
    fun isWaitingRing(previousState: PhoneCallState, previousRingWasWaiting: Boolean): Boolean {
        return when (previousState) {
            PhoneCallState.Offhook -> true
            PhoneCallState.Ringing -> previousRingWasWaiting
            PhoneCallState.Idle -> false
        }
    }

    /**
     * Whether the overlay should show an incoming call as a waiting (second) call rather than
     * replacing the call it is already guarding.
     */
    fun isIncomingWaitingCall(
        forcedWaiting: Boolean,
        overlayCallActive: Boolean,
        activeNumber: String,
        incomingNumber: String
    ): Boolean {
        if (forcedWaiting) return true
        if (!overlayCallActive || activeNumber.isBlank()) return false
        return PhoneDirectory.normalizeAddress(activeNumber) != PhoneDirectory.normalizeAddress(incomingNumber)
    }

    /**
     * Proposal 1: whether a saved-contact call may hide Guard. A saved contact ringing in as a
     * second call must never hide Guard, because the call already in progress may be a scam.
     * If the overlay is already up for this same call (a premature generic handle), hide it.
     */
    fun shouldSilenceForSavedContact(
        isWaitingCall: Boolean,
        overlayCallActive: Boolean,
        activeNumber: String,
        incomingNumber: String
    ): Boolean {
        if (isWaitingCall) return false
        if (!overlayCallActive) return true
        return activeNumber.isBlank() ||
            PhoneDirectory.normalizeAddress(activeNumber) == PhoneDirectory.normalizeAddress(incomingNumber)
    }

    /**
     * After a waiting call stops ringing, PHONE_STATE cannot tell whether it was answered or
     * declined. Keep it as a "Second call" (never drop it or downgrade its risk) until all calls end.
     */
    fun afterWaitingResolved(waiting: CallUiSnapshot): CallUiSnapshot {
        return waiting.copy(
            stateLabel = SECOND_CALL_LABEL,
            state = Call.STATE_ACTIVE,
            canAnswer = false,
            canDecline = false,
            canEnd = false
        )
    }

    /**
     * Loose phone-number match for call-log rows: compares the last 9 digits so `+233 24 123 4567`
     * and `0241234567` match. Withheld numbers (no digits, or Android's negative placeholders such
     * as "-2") never match, so a withheld call is never treated as ended by mistake.
     */
    fun isSamePhoneNumber(a: String, b: String): Boolean {
        val da = phoneDigits(a)
        val db = phoneDigits(b)
        if (da.isEmpty() || db.isEmpty()) return false
        if (da.length >= 9 && db.length >= 9) return da.takeLast(9) == db.takeLast(9)
        return da == db
    }

    /** A tracked call has ended if a call-log row for its number was written after it started ringing. */
    fun hasCallEnded(callNumber: String, newlyLoggedNumbers: List<String>): Boolean {
        return newlyLoggedNumbers.any { isSamePhoneNumber(it, callNumber) }
    }

    /** The first call ended while the second continues: the second call becomes the current call. */
    fun promoteToCurrentCall(second: CallUiSnapshot): CallUiSnapshot {
        return second.copy(
            stateLabel = "On call",
            state = Call.STATE_ACTIVE,
            canAnswer = false,
            canDecline = false,
            canEnd = true
        )
    }

    private fun phoneDigits(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.startsWith("-")) return ""
        return trimmed.filter { it.isDigit() }
    }

    const val SECOND_CALL_LABEL = "Second call"
}

object DialerCallManager {

    interface Listener {
        fun onCallChanged(snapshot: CallUiSnapshot?)
    }

    private var appContext: Context? = null
    private var inCallService: InCallService? = null
    private val trackedCalls = mutableListOf<Call>()
    private var callAudioState: CallAudioState? = null
    private var currentEndpoint: CallEndpoint? = null
    private var availableEndpoints: List<CallEndpoint> = emptyList()
    private val listeners = linkedSetOf<Listener>()

    private val callCallback = object : Call.Callback() {
        override fun onStateChanged(call: Call, state: Int) {
            notifyListeners()
        }

        override fun onDetailsChanged(call: Call, details: Call.Details) {
            notifyListeners()
        }

        override fun onCallDestroyed(call: Call) {
            onCallRemoved(call)
        }
    }

    fun attachService(service: InCallService) {
        inCallService = service
        appContext = service.applicationContext
        notifyListeners()
    }

    fun detachService(service: InCallService) {
        if (inCallService === service) {
            inCallService = null
            callAudioState = null
            currentEndpoint = null
            availableEndpoints = emptyList()
        }
    }

    fun onCallAdded(call: Call) {
        if (trackedCalls.none { it === call }) {
            call.registerCallback(callCallback)
            trackedCalls += call
        }

        val context = appContext
        val number = canonicalNumber(call)
        if (context != null && number.isNotBlank()) {
            val callType = when (call.details.callDirection) {
                Call.Details.DIRECTION_OUTGOING -> RecentCallType.Outgoing
                else -> RecentCallType.Incoming
            }
            GuardStore.saveCallIfFresh(
                context,
                GuardCall(
                    id = System.currentTimeMillis(),
                    timestamp = System.currentTimeMillis(),
                    number = number,
                    knownContact = PhoneDirectory.trustedContact(context, number),
                    type = callType
                )
            )
        }

        showCallUi()
        notifyListeners()
    }

    fun onCallRemoved(call: Call) {
        val removed = trackedCalls.removeAll { it === call }
        if (removed) {
            call.unregisterCallback(callCallback)
            if (trackedCalls.isEmpty()) {
                callAudioState = null
                currentEndpoint = null
                availableEndpoints = emptyList()
            }
            notifyListeners()
        }
    }

    fun updateAudioState(state: CallAudioState?) {
        callAudioState = state
        notifyListeners()
    }

    fun updateCurrentEndpoint(endpoint: CallEndpoint?) {
        currentEndpoint = endpoint
        notifyListeners()
    }

    fun updateAvailableEndpoints(endpoints: List<CallEndpoint>) {
        availableEndpoints = endpoints
        notifyListeners()
    }

    fun showCallUi() {
        val context = appContext ?: return
        context.startActivity(Intent(context, CallSessionActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        })
    }

    fun registerListener(listener: Listener) {
        listeners += listener
        listener.onCallChanged(snapshot())
    }

    fun unregisterListener(listener: Listener) {
        listeners -= listener
    }

    fun hasActiveCall(): Boolean = trackedCalls.isNotEmpty()

    fun answer() {
        primaryCall()?.answer(VideoProfile.STATE_AUDIO_ONLY)
    }

    fun decline() {
        primaryCall()?.reject(false, null)
    }

    fun end() {
        primaryCall()?.disconnect()
    }

    /** Answers a second ringing call; Telecom automatically places the active call on hold. */
    fun answerWaitingCall() {
        waitingCall()?.answer(VideoProfile.STATE_AUDIO_ONLY)
    }

    /** Declines only the incoming call waiting without touching the ongoing active call. */
    fun declineWaitingCall() {
        waitingCall()?.reject(false, null)
    }

    /** Swaps the held call back to active (Telecom puts the current active call on hold). */
    fun swapCalls() {
        heldCall()?.unhold()
    }

    fun toggleMute() {
        val service = inCallService ?: return
        val muted = callAudioState?.isMuted ?: false
        service.setMuted(!muted)
        notifyListeners()
    }

    fun selectAudioRoute(routeKey: String) {
        val service = inCallService ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && availableEndpoints.isNotEmpty()) {
            val endpoint = availableEndpoints.firstOrNull { endpointKey(it) == routeKey } ?: return
            service.requestCallEndpointChange(
                endpoint,
                ContextCompat.getMainExecutor(service),
                object : OutcomeReceiver<Void, CallEndpointException> {
                    override fun onResult(result: Void?) {
                        updateCurrentEndpoint(endpoint)
                    }

                    override fun onError(error: CallEndpointException) {
                        notifyListeners()
                    }
                }
            )
            return
        }

        val routeMask = legacyRouteMask(routeKey) ?: return
        @Suppress("DEPRECATION")
        service.setAudioRoute(routeMask)
        notifyListeners()
    }

    private fun notifyListeners() {
        val snapshot = snapshot()
        listeners.toList().forEach { it.onCallChanged(snapshot) }
    }

    @Suppress("DEPRECATION")
    private fun callStates(): List<Int> = trackedCalls.map { it.state }

    private fun primaryCall(): Call? {
        val idx = CallWaitingPolicy.pickPrimaryIndex(callStates())
        return trackedCalls.getOrNull(idx)
    }

    private fun waitingCall(): Call? {
        val states = callStates()
        val primaryIdx = CallWaitingPolicy.pickPrimaryIndex(states)
        val waitingIdx = CallWaitingPolicy.pickWaitingIndex(states, primaryIdx)
        return trackedCalls.getOrNull(waitingIdx)
    }

    private fun heldCall(): Call? {
        val states = callStates()
        val primaryIdx = CallWaitingPolicy.pickPrimaryIndex(states)
        val heldIdx = CallWaitingPolicy.pickHeldIndex(states, primaryIdx)
        return trackedCalls.getOrNull(heldIdx)
    }

    private data class CallerRiskInfo(
        val displayName: String,
        val number: String,
        val knownContact: Boolean,
        val repeatedUnknownCaller: Boolean,
        val warningLabel: RiskLabel,
        val warningTitle: String,
        val warningDetail: String,
        val riskScore: Int,
        val recentContext: String,
        val scamType: ScamType
    )

    private fun assessCall(call: Call): CallerRiskInfo {
        val context = appContext
        val number = canonicalNumber(call)
        val contact = context?.let { PhoneDirectory.findContact(it, number) } ?: PhoneDirectory.findContact(number)
        val knownContact = context?.let { PhoneDirectory.trustedContact(it, number) } ?: PhoneDirectory.trustedContact(number)
        val signal = context?.let { CallHistoryRepository.loadSignal(it, number) } ?: CallSignal(0, 0)
        val messagePattern = context?.let {
            GuardPatternDetector.patternForIncomingCall(it, number, System.currentTimeMillis())
        }
        val repeatedUnknownCaller = !knownContact && signal.totalCalls > 1

        val warningLabel = when {
            messagePattern != null -> messagePattern.severity
            knownContact -> RiskLabel.Safe
            signal.missedCalls >= 2 -> RiskLabel.Danger
            repeatedUnknownCaller -> RiskLabel.Watch
            else -> RiskLabel.Watch
        }
        val warningTitle = when {
            messagePattern != null -> messagePattern.title
            knownContact -> "Saved contact"
            signal.missedCalls >= 2 -> "Repeated missed-call pattern"
            repeatedUnknownCaller -> "Repeated unknown caller"
            else -> "Unsaved number"
        }
        val warningDetail = when {
            messagePattern != null -> messagePattern.detail
            knownContact -> "This caller is saved in your contacts. Stay cautious only if the conversation suddenly turns into a money, OTP, or account-recovery request."
            signal.missedCalls >= 2 -> "This number has generated repeated missed or rejected calls recently. Treat callback pressure and reversal stories as high-risk until verified elsewhere."
            repeatedUnknownCaller -> "This number has already tried to reach you recently. Let the caller prove context before you trust urgent instructions."
            else -> "MoMoGuard does not recognize this caller. Be careful with reversal claims, OTP requests, and transfer pressure."
        }
        val riskScore = when {
            messagePattern != null -> messagePattern.spamScore
            knownContact -> 10
            signal.missedCalls >= 2 -> 76
            repeatedUnknownCaller -> 60
            else -> 52
        }
        val scamType = when {
            messagePattern != null -> messagePattern.scamType
            warningLabel == RiskLabel.Danger -> ScamType.GeneralScam
            else -> ScamType.None
        }

        return CallerRiskInfo(
            displayName = contact?.name ?: number.ifBlank { "Unknown caller" },
            number = number.ifBlank { "Private number" },
            knownContact = knownContact,
            repeatedUnknownCaller = repeatedUnknownCaller,
            warningLabel = warningLabel,
            warningTitle = warningTitle,
            warningDetail = warningDetail,
            riskScore = riskScore,
            recentContext = recentContext(signal, messagePattern),
            scamType = scamType
        )
    }

    private fun toSecondary(call: Call, isRinging: Boolean): SecondaryCallSnapshot {
        val info = assessCall(call)
        return SecondaryCallSnapshot(
            displayName = info.displayName,
            number = info.number,
            knownContact = info.knownContact,
            warningTitle = info.warningTitle,
            warningDetail = info.warningDetail,
            warningLabel = info.warningLabel,
            riskScore = info.riskScore,
            isRinging = isRinging,
            scamType = info.scamType
        )
    }

    private fun snapshot(): CallUiSnapshot? {
        val call = primaryCall() ?: return null
        val info = assessCall(call)

        @Suppress("DEPRECATION")
        val state = call.state
        val stateLabel = when (state) {
            Call.STATE_RINGING -> "Incoming call"
            Call.STATE_DIALING -> "Dialing"
            Call.STATE_CONNECTING -> "Connecting"
            Call.STATE_ACTIVE -> "On call"
            Call.STATE_HOLDING -> "On hold"
            Call.STATE_DISCONNECTED -> "Call ended"
            Call.STATE_DISCONNECTING -> "Ending call"
            else -> "Call"
        }

        val waiting = waitingCall()?.let { toSecondary(it, isRinging = true) }
        val held = heldCall()?.let { toSecondary(it, isRinging = false) }

        return CallUiSnapshot(
            displayName = info.displayName,
            number = info.number,
            stateLabel = stateLabel,
            state = state,
            knownContact = info.knownContact,
            repeatedUnknownCaller = info.repeatedUnknownCaller,
            warningTitle = info.warningTitle,
            warningDetail = info.warningDetail,
            warningLabel = info.warningLabel,
            riskScore = info.riskScore,
            recentContext = info.recentContext,
            canAnswer = state == Call.STATE_RINGING,
            canDecline = state == Call.STATE_RINGING,
            canEnd = state != Call.STATE_DISCONNECTED,
            canToggleAudio = state == Call.STATE_ACTIVE || state == Call.STATE_DIALING || state == Call.STATE_CONNECTING,
            muted = callAudioState?.isMuted == true,
            audioRoutes = buildAudioRoutes(),
            waitingCall = waiting,
            heldCall = held,
            scamType = info.scamType
        )
    }

    private fun recentContext(signal: CallSignal, messagePattern: CrossChannelPattern?): String {
        if (messagePattern != null) {
            val typeName = messagePattern.scamType.label(twi = false).ifBlank { "suspicious" }
            return "Guard matched this call with a recent $typeName SMS from the same number."
        }
        if (signal.totalCalls <= 0) return "No recent call history for this number yet."
        if (signal.missedCalls <= 0) return "${signal.totalCalls} recent calls from this number."
        return "${signal.totalCalls} recent calls, ${signal.missedCalls} missed or rejected."
    }

    private fun buildAudioRoutes(): List<AudioRouteOption> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && availableEndpoints.isNotEmpty()) {
            val selectedKey = currentEndpoint?.let { endpointKey(it) }
            return availableEndpoints
                .distinctBy { endpointKey(it) }
                .map { endpoint ->
                    AudioRouteOption(
                        key = endpointKey(endpoint),
                        label = endpointLabel(endpoint),
                        selected = endpointKey(endpoint) == selectedKey
                    )
                }
        }

        val routeMask = callAudioState?.supportedRouteMask ?: return emptyList()
        val activeRoute = callAudioState?.route ?: 0
        val routes = mutableListOf<AudioRouteOption>()
        if (routeMask and CallAudioState.ROUTE_WIRED_HEADSET != 0) {
            routes += AudioRouteOption("wired", "Wired", activeRoute and CallAudioState.ROUTE_WIRED_HEADSET != 0)
        }
        if (routeMask and CallAudioState.ROUTE_BLUETOOTH != 0) {
            routes += AudioRouteOption("bluetooth", "Bluetooth", activeRoute and CallAudioState.ROUTE_BLUETOOTH != 0)
        }
        if (routeMask and CallAudioState.ROUTE_SPEAKER != 0) {
            routes += AudioRouteOption("speaker", "Speaker", activeRoute and CallAudioState.ROUTE_SPEAKER != 0)
        }
        if (routeMask and CallAudioState.ROUTE_EARPIECE != 0 || routes.isEmpty()) {
            routes += AudioRouteOption("earpiece", "Phone", activeRoute and CallAudioState.ROUTE_EARPIECE != 0 || activeRoute == 0)
        }
        return routes
    }

    private fun endpointKey(endpoint: CallEndpoint): String {
        return when (endpoint.endpointType) {
            CallEndpoint.TYPE_EARPIECE -> "earpiece"
            CallEndpoint.TYPE_BLUETOOTH -> "bluetooth"
            CallEndpoint.TYPE_WIRED_HEADSET -> "wired"
            CallEndpoint.TYPE_SPEAKER -> "speaker"
            CallEndpoint.TYPE_STREAMING -> "streaming"
            else -> "other-${endpoint.endpointName}"
        }
    }

    private fun endpointLabel(endpoint: CallEndpoint): String {
        return when (endpoint.endpointType) {
            CallEndpoint.TYPE_EARPIECE -> "Phone"
            CallEndpoint.TYPE_BLUETOOTH -> endpoint.endpointName.toString().ifBlank { "Bluetooth" }
            CallEndpoint.TYPE_WIRED_HEADSET -> "Wired"
            CallEndpoint.TYPE_SPEAKER -> "Speaker"
            CallEndpoint.TYPE_STREAMING -> "Cast"
            else -> endpoint.endpointName.toString().ifBlank { "Audio" }
        }
    }

    private fun legacyRouteMask(routeKey: String): Int? {
        return when (routeKey) {
            "earpiece" -> CallAudioState.ROUTE_WIRED_OR_EARPIECE
            "bluetooth" -> CallAudioState.ROUTE_BLUETOOTH
            "wired" -> CallAudioState.ROUTE_WIRED_HEADSET
            "speaker" -> CallAudioState.ROUTE_SPEAKER
            else -> null
        }
    }

    private fun canonicalNumber(call: Call): String {
        val raw = call.details.handle?.schemeSpecificPart.orEmpty()
        val context = appContext
        return context?.let { PhoneDirectory.findContact(it, raw)?.address } ?: PhoneDirectory.findContact(raw)?.address ?: raw
    }
}
