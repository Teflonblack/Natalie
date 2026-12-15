package com.example.momoguard

import android.net.Uri
import android.os.Build
import android.telecom.CallRedirectionService
import android.telecom.PhoneAccountHandle
import androidx.annotation.RequiresApi

/**
 * Proposal 1 (Fight Warning Fatigue) for outgoing calls.
 *
 * PHONE_STATE broadcasts never include the number of an outgoing call, so without this service
 * Guard had to show its handle on every outgoing call, even to saved contacts. Holding the
 * call-redirection role (Android 10+) lets MoMoGuard learn the dialled number just before the call
 * is placed, so [PhoneStateReceiver] can stay invisible for saved contacts and network short codes.
 *
 * This service NEVER blocks, changes, or delays a call: it records the number and immediately
 * places the call unmodified.
 */
@RequiresApi(Build.VERSION_CODES.Q)
class GuardCallRedirectionService : CallRedirectionService() {

    override fun onPlaceCall(
        handle: Uri,
        initialPhoneAccount: PhoneAccountHandle,
        allowInteractiveResponse: Boolean
    ) {
        runCatching {
            OutgoingCallTracker.record(handle.schemeSpecificPart.orEmpty(), System.currentTimeMillis())
        }
        placeCallUnmodified()
    }
}
