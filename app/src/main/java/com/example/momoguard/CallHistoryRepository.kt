package com.example.momoguard

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CallLog
import android.telecom.TelecomManager
import androidx.core.content.ContextCompat
import java.util.concurrent.TimeUnit

enum class RecentCallType {
    Incoming,
    Outgoing,
    Missed,
    Rejected,
    Blocked,
    Voicemail,
    Unknown
}

data class RecentCallEntry(
    val id: Long,
    val timestamp: Long,
    val number: String,
    val displayName: String,
    val type: RecentCallType,
    val durationSeconds: Long,
    val knownContact: Boolean,
    val source: String,
    val repeatedCount: Int = 1
)

data class CallSignal(
    val totalCalls: Int,
    val missedCalls: Int
)

object CallHistoryRepository {
    private const val fallbackMergeWindowMs = 120_000L

    fun loadRecentCalls(context: Context, limit: Int = 40): List<RecentCallEntry> {
        val systemEntries = loadSystemCallLog(context, limit)
        val localEntries = GuardStore.loadCalls(context).map {
            RecentCallEntry(
                id = it.id,
                timestamp = it.timestamp,
                number = it.number,
                displayName = PhoneDirectory.displayName(context, it.number),
                type = it.type,
                durationSeconds = 0L,
                knownContact = it.knownContact,
                source = "guard"
            )
        }

        val merged = if (systemEntries.isEmpty()) {
            localEntries
        } else {
            val dedupedLocal = localEntries.filterNot { local ->
                systemEntries.any { system ->
                    PhoneDirectory.normalizeAddress(system.number) == PhoneDirectory.normalizeAddress(local.number) &&
                        kotlin.math.abs(system.timestamp - local.timestamp) <= fallbackMergeWindowMs
                }
            }
            (systemEntries + dedupedLocal)
        }

        val repeatedCounts = merged.groupingBy { PhoneDirectory.normalizeAddress(it.number) }.eachCount()
        return merged
            .sortedByDescending { it.timestamp }
            .take(limit)
            .map { entry ->
                val normalized = PhoneDirectory.normalizeAddress(entry.number)
                entry.copy(repeatedCount = repeatedCounts[normalized] ?: 1)
            }
    }

    fun loadSignal(context: Context, number: String, windowMs: Long = TimeUnit.DAYS.toMillis(7)): CallSignal {
        if (number.isBlank()) return CallSignal(totalCalls = 0, missedCalls = 0)
        val normalized = PhoneDirectory.normalizeAddress(number)
        val cutoff = System.currentTimeMillis() - windowMs
        val matching = loadRecentCalls(context, 80).filter {
            it.timestamp >= cutoff && PhoneDirectory.normalizeAddress(it.number) == normalized
        }
        return CallSignal(
            totalCalls = matching.size,
            missedCalls = matching.count {
                it.type == RecentCallType.Missed || it.type == RecentCallType.Rejected || it.type == RecentCallType.Blocked
            }
        )
    }

    fun hasCallLogAccess(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED ||
            context.getSystemService(TelecomManager::class.java)?.defaultDialerPackage == context.packageName
    }

    /** Newest system call-log row id, or -1 if the call log cannot be read. */
    fun latestCallLogId(context: Context): Long {
        if (!hasCallLogAccess(context)) return -1L
        return runCatching {
            context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                arrayOf(CallLog.Calls._ID),
                null,
                null,
                "${CallLog.Calls._ID} DESC"
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getLong(0) else 0L
            } ?: -1L
        }.getOrDefault(-1L)
    }

    /**
     * Numbers of call-log rows added after [afterId]. Android writes a call's row when that call
     * ends, so a new row for a number means that call is over (declined, missed, or hung up).
     */
    fun numbersLoggedAfter(context: Context, afterId: Long): List<String> {
        if (afterId < 0L || !hasCallLogAccess(context)) return emptyList()
        return runCatching {
            context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                arrayOf(CallLog.Calls.NUMBER),
                "${CallLog.Calls._ID} > ?",
                arrayOf(afterId.toString()),
                "${CallLog.Calls._ID} DESC"
            )?.use { cursor ->
                buildList {
                    while (cursor.moveToNext()) add(cursor.getString(0).orEmpty())
                }
            }.orEmpty()
        }.getOrDefault(emptyList())
    }

    private fun loadSystemCallLog(context: Context, limit: Int): List<RecentCallEntry> {
        val projection = arrayOf(
            CallLog.Calls._ID,
            CallLog.Calls.NUMBER,
            CallLog.Calls.CACHED_NAME,
            CallLog.Calls.TYPE,
            CallLog.Calls.DATE,
            CallLog.Calls.DURATION
        )

        return runCatching {
            context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                projection,
                null,
                null,
                "${CallLog.Calls.DATE} DESC"
            )?.use { cursor ->
                val idIndex = cursor.getColumnIndexOrThrow(CallLog.Calls._ID)
                val numberIndex = cursor.getColumnIndexOrThrow(CallLog.Calls.NUMBER)
                val cachedNameIndex = cursor.getColumnIndexOrThrow(CallLog.Calls.CACHED_NAME)
                val typeIndex = cursor.getColumnIndexOrThrow(CallLog.Calls.TYPE)
                val dateIndex = cursor.getColumnIndexOrThrow(CallLog.Calls.DATE)
                val durationIndex = cursor.getColumnIndexOrThrow(CallLog.Calls.DURATION)

                buildList {
                    while (cursor.moveToNext() && size < limit) {
                        val rawNumber = cursor.getString(numberIndex).orEmpty()
                        val number = rawNumber.ifBlank { "Private number" }
                        val fallbackContact = PhoneDirectory.findContact(context, number)
                        val cachedName = cursor.getString(cachedNameIndex).orEmpty()
                        add(
                            RecentCallEntry(
                                id = cursor.getLong(idIndex),
                                timestamp = cursor.getLong(dateIndex),
                                number = number,
                                displayName = cachedName.ifBlank {
                                    fallbackContact?.name ?: number
                                },
                                type = mapCallType(cursor.getInt(typeIndex)),
                                durationSeconds = cursor.getLong(durationIndex),
                                knownContact = fallbackContact?.trusted == true || cachedName.isNotBlank(),
                                source = "system"
                            )
                        )
                    }
                }
            }.orEmpty()
        }.getOrDefault(emptyList())
    }

    private fun mapCallType(type: Int): RecentCallType {
        return when (type) {
            CallLog.Calls.INCOMING_TYPE -> RecentCallType.Incoming
            CallLog.Calls.OUTGOING_TYPE -> RecentCallType.Outgoing
            CallLog.Calls.MISSED_TYPE -> RecentCallType.Missed
            CallLog.Calls.REJECTED_TYPE -> RecentCallType.Rejected
            CallLog.Calls.BLOCKED_TYPE -> RecentCallType.Blocked
            CallLog.Calls.VOICEMAIL_TYPE -> RecentCallType.Voicemail
            else -> RecentCallType.Unknown
        }
    }
}
