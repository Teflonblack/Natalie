package com.example.momoguard

/**
 * Hands the number of an outgoing call from [GuardCallRedirectionService] (which runs just before
 * the call is placed) to [PhoneStateReceiver] (which sees the call go OFFHOOK but gets no number).
 */
object OutgoingCallTracker {

    /** A recorded number is only trusted for the call that goes OFFHOOK shortly afterwards. */
    const val MAX_AGE_MS = 30_000L

    private var pendingNumber: String? = null
    private var recordedAtMs: Long = 0L

    @Synchronized
    fun record(number: String, nowMs: Long) {
        val trimmed = number.trim()
        if (trimmed.isEmpty()) return
        pendingNumber = trimmed
        recordedAtMs = nowMs
    }

    /**
     * Returns the number recorded for the call that just went OFFHOOK, if it is fresh, and clears
     * it either way so a stale number can never be applied to a later call.
     */
    @Synchronized
    fun consume(nowMs: Long): String? {
        val number = pendingNumber
        val age = nowMs - recordedAtMs
        pendingNumber = null
        return number?.takeIf { age in 0..MAX_AGE_MS }
    }

    /**
     * Network short codes (e.g. 100, 112, 419, 292) are run by the operator or emergency services,
     * not individuals, so Guard stays invisible when the user calls them. USSD strings (`*170#`)
     * and full phone numbers are not short codes.
     */
    fun isNetworkShortCode(number: String): Boolean {
        val trimmed = number.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("+")) return false
        if (trimmed.any { it == '*' || it == '#' }) return false
        val digits = trimmed.filter { it.isDigit() }
        return digits.isNotEmpty() && digits.length <= SHORT_CODE_MAX_DIGITS
    }

    private const val SHORT_CODE_MAX_DIGITS = 6
}
