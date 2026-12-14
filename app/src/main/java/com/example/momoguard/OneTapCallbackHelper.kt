package com.example.momoguard

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import android.util.Log
import android.widget.Toast
import androidx.core.content.ContextCompat
import java.util.Locale

data class CallbackTarget(
    val providerName: String,
    val dialNumber: String,
    val buttonTitleEn: String,
    val buttonTitleTwi: String,
    val subtitleEn: String,
    val subtitleTwi: String,
    val directCallSupported: Boolean = true
)

/**
 * One-Tap Callback helper (Proposal 4).
 *
 * Only runs when the user explicitly taps the button (MoMoGuard never blocks calls automatically):
 *  1. Ends the live call (via DialerCallManager if default dialer, or TelecomManager.endCall()
 *     when ANSWER_PHONE_CALLS is granted on API 28+).
 *  2. Waits until the previous call disconnects (CALL_STATE_IDLE), then automatically places a
 *     call to the provider's official line (NCA short code 100 on the same network, or the
 *     provider's cross-network Ghanaian helpline when SIM operator differs) via
 *     TelecomManager.placeCall / ACTION_CALL, falling back to ACTION_DIAL if CALL_PHONE is denied.
 */
object OneTapCallbackHelper {

    private const val TAG = "MoMoGuard"
    private const val NCA_CALL_CENTRE_CODE = "100"
    private const val MTN_CROSS_NETWORK_SUPPORT = "0244300000"
    private const val TELECEL_CROSS_NETWORK_SUPPORT = "0505555111"
    private const val AT_CROSS_NETWORK_SUPPORT = "0277551000"
    private const val IDLE_POLL_INTERVAL_MS = 250L
    private const val IDLE_SETTLE_DELAY_MS = 350L
    private const val MAX_IDLE_WAIT_MS = 3_500L
    private const val OFFICIAL_CALLBACK_SUPPRESS_MS = 15_000L

    @Volatile
    private var officialCallbackSuppressUntilMs: Long = 0L

    fun isOfficialCallbackInFlight(): Boolean {
        return System.currentTimeMillis() < officialCallbackSuppressUntilMs
    }

    fun resolveTarget(
        claim: InCallGuardSidebar.Claim,
        simOperatorName: String? = null
    ): CallbackTarget? {
        val op = simOperatorName.orEmpty().lowercase(Locale.US)
        val simIsMtn = op.contains("mtn")
        val simIsTelecel = op.contains("telecel") || op.contains("vodafone")
        val simIsAt = op.contains("airtel") || op.contains("tigo") || op == "at" || op.startsWith("at ") || op.startsWith("at-")
        val detectedGhanaCarrier = simIsMtn || simIsTelecel || simIsAt

        val simMatchesClaim = when (claim) {
            InCallGuardSidebar.Claim.Mtn -> !detectedGhanaCarrier || simIsMtn
            InCallGuardSidebar.Claim.Telecel -> !detectedGhanaCarrier || simIsTelecel
            InCallGuardSidebar.Claim.At -> !detectedGhanaCarrier || simIsAt
            else -> true
        }

        return when (claim) {
            InCallGuardSidebar.Claim.Mtn -> {
                val dialNum = if (simMatchesClaim) NCA_CALL_CENTRE_CODE else MTN_CROSS_NETWORK_SUPPORT
                CallbackTarget(
                    providerName = "MTN",
                    dialNumber = dialNum,
                    buttonTitleEn = "Hang up and call MTN",
                    buttonTitleTwi = "Twa frɛ na frɛ MTN",
                    subtitleEn = if (simMatchesClaim) {
                        "Ends this call, then calls 100"
                    } else {
                        "100 dials your own network; calls MTN support ($dialNum)"
                    },
                    subtitleTwi = if (simMatchesClaim) {
                        "Twa frɛ yi na frɛ 100"
                    } else {
                        "100 frɛ wo ankasa network; ɛbɛfrɛ MTN ($dialNum)"
                    }
                )
            }

            InCallGuardSidebar.Claim.Telecel -> {
                val dialNum = if (simMatchesClaim) NCA_CALL_CENTRE_CODE else TELECEL_CROSS_NETWORK_SUPPORT
                CallbackTarget(
                    providerName = "Telecel",
                    dialNumber = dialNum,
                    buttonTitleEn = "Hang up and call Telecel",
                    buttonTitleTwi = "Twa frɛ na frɛ Telecel",
                    subtitleEn = if (simMatchesClaim) {
                        "Ends this call, then calls 100"
                    } else {
                        "100 dials your own network; calls Telecel support ($dialNum)"
                    },
                    subtitleTwi = if (simMatchesClaim) {
                        "Twa frɛ yi na frɛ 100"
                    } else {
                        "100 frɛ wo ankasa network; ɛbɛfrɛ Telecel ($dialNum)"
                    }
                )
            }

            InCallGuardSidebar.Claim.At -> {
                val dialNum = if (simMatchesClaim) NCA_CALL_CENTRE_CODE else AT_CROSS_NETWORK_SUPPORT
                CallbackTarget(
                    providerName = "AT",
                    dialNumber = dialNum,
                    buttonTitleEn = "Hang up and call AT",
                    buttonTitleTwi = "Twa frɛ na frɛ AT",
                    subtitleEn = if (simMatchesClaim) {
                        "Ends this call, then calls 100"
                    } else {
                        "100 dials your own network; calls AT support ($dialNum)"
                    },
                    subtitleTwi = if (simMatchesClaim) {
                        "Twa frɛ yi na frɛ 100"
                    } else {
                        "100 frɛ wo ankasa network; ɛbɛfrɛ AT ($dialNum)"
                    }
                )
            }

            InCallGuardSidebar.Claim.Bank -> CallbackTarget(
                providerName = "your bank",
                dialNumber = "",
                buttonTitleEn = "Hang up and open Dialer",
                buttonTitleTwi = "Twa frɛ na bue Dialer",
                subtitleEn = "Ends this call so you can dial the number on your bank card",
                subtitleTwi = "Twa frɛ yi na frɛ nɔma a ɛwɔ wo bank card so",
                directCallSupported = false
            )

            InCallGuardSidebar.Claim.Relative, InCallGuardSidebar.Claim.Other -> null
        }
    }

    fun detectSimOperatorName(context: Context): String {
        return runCatching {
            val tm = context.getSystemService(TelephonyManager::class.java)
            tm?.simOperatorName.orEmpty().ifBlank { tm?.networkOperatorName.orEmpty() }
        }.getOrDefault("")
    }

    fun hasEndCallPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ANSWER_PHONE_CALLS
        ) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * Ends the current call if permitted, waits for the line to disconnect cleanly, and then
     * automatically places the call to [number] (or opens the dialer when CALL_PHONE isn't granted
     * or [number] is blank). Returns true if an active call hang-up was executed automatically.
     */
    fun hangUpAndDial(context: Context, number: String = NCA_CALL_CENTRE_CODE): Boolean {
        val appContext = context.applicationContext
        if (number.isNotBlank()) {
            officialCallbackSuppressUntilMs = System.currentTimeMillis() + OFFICIAL_CALLBACK_SUPPRESS_MS
        }
        val callOngoing = isInOngoingCall(appContext)
        val ended = if (callOngoing) tryEndActiveCall(appContext) else false
        Log.d(
            TAG,
            "OneTapCallback: target=$number callOngoing=$callOngoing ended=$ended " +
                "endPerm=${hasEndCallPermission(appContext)}"
        )

        if (callOngoing && !ended && number.isNotBlank()) {
            Toast.makeText(
                appContext,
                appContext.getString(R.string.callback_fallback_toast, number),
                Toast.LENGTH_LONG
            ).show()
            launchDialOrCall(appContext, number, allowDirectCall = false)
            return false
        }

        val handler = Handler(Looper.getMainLooper())
        if (!ended) {
            launchDialOrCall(appContext, number, allowDirectCall = !callOngoing)
            return false
        }

        // Wait until Android finishes disconnecting the scammer call before placing the callback.
        val deadline = System.currentTimeMillis() + MAX_IDLE_WAIT_MS
        val pollRunnable = object : Runnable {
            override fun run() {
                val stillActive = isInOngoingCall(appContext)
                if (!stillActive || System.currentTimeMillis() >= deadline) {
                    handler.postDelayed(
                        { launchDialOrCall(appContext, number, allowDirectCall = true) },
                        IDLE_SETTLE_DELAY_MS
                    )
                } else {
                    handler.postDelayed(this, IDLE_POLL_INTERVAL_MS)
                }
            }
        }
        handler.postDelayed(pollRunnable, IDLE_POLL_INTERVAL_MS)
        return true
    }

    private fun isInOngoingCall(context: Context): Boolean {
        if (DialerCallManager.hasActiveCall()) return true
        val hasPhoneState = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasPhoneState) return GuardOverlayService.isCallActive
        return runCatching {
            val tm = context.getSystemService(TelephonyManager::class.java)
            @Suppress("DEPRECATION")
            val state = tm?.callState ?: TelephonyManager.CALL_STATE_IDLE
            state != TelephonyManager.CALL_STATE_IDLE
        }.getOrDefault(GuardOverlayService.isCallActive)
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun tryEndActiveCall(context: Context): Boolean {
        if (DialerCallManager.hasActiveCall()) {
            DialerCallManager.end()
            return true
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && hasEndCallPermission(context)) {
            val telecom = context.getSystemService(TelecomManager::class.java)
            if (telecom != null) {
                return runCatching {
                    @Suppress("DEPRECATION")
                    telecom.endCall()
                }.getOrDefault(false)
            }
        }
        return false
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun launchDialOrCall(context: Context, number: String, allowDirectCall: Boolean) {
        val trimmed = number.trim()
        if (trimmed.isEmpty()) {
            val dialerIntent = Intent(Intent.ACTION_DIAL).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(dialerIntent) }
            return
        }

        val uri = Uri.parse("tel:${Uri.encode(trimmed)}")
        val hasCallPhone = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CALL_PHONE
        ) == PackageManager.PERMISSION_GRANTED

        Log.d(TAG, "OneTapCallback: placing call number=$trimmed allowDirect=$allowDirectCall callPerm=$hasCallPhone")

        if (allowDirectCall && hasCallPhone) {
            val telecom = context.getSystemService(TelecomManager::class.java)
            if (telecom != null) {
                val placed = runCatching {
                    telecom.placeCall(uri, Bundle())
                    true
                }.getOrDefault(false)
                if (placed) return
            }

            val callIntent = Intent(Intent.ACTION_CALL, uri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val started = runCatching {
                context.startActivity(callIntent)
                true
            }.getOrDefault(false)
            if (started) return
        }

        val fallback = Intent(Intent.ACTION_DIAL, uri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(fallback) }
    }
}
