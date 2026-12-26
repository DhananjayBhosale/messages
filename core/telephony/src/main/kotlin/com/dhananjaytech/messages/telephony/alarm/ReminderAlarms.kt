package com.dhananjaytech.messages.telephony.alarm

import com.dhananjaytech.messages.model.Reminder
import com.dhananjaytech.messages.model.ReminderFilter
import com.dhananjaytech.messages.model.ReminderId
import com.dhananjaytech.messages.model.ReminderRepository
import com.dhananjaytech.messages.model.alertTimes
import com.dhananjaytech.messages.telephony.db.TelephonyDb
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.time.ZoneId

/**
 * Shows each alert of a reminder once. The time of the last check is on disk, so an alert that was due while the phone
 * was off comes late instead of never.
 */
class ReminderAlarms(
    private val source: ReminderRepository?,
    private val alarm: ReminderAlarm,
    private val db: TelephonyDb,
    private val show: suspend (Reminder) -> Unit,
    /** The open reminders: a notification for any other one goes away. */
    private val keep: suspend (Set<ReminderId>) -> Unit,
    private val now: () -> Long,
    private val zone: () -> ZoneId,
) {
    private val lock = Mutex()
    /** See [pauseAfter]. */
    private var failures = 0
    /** The last check of this process: when it cannot be noted on disk, the same alert still comes only once. */
    private var lastCheck = 0L

    /** [failuresBefore] = what the alarm says about earlier processes. */
    suspend fun tick(failuresBefore: Int = 0): Unit = lock.withLock {
        failures = maxOf(failures, failuresBefore)
        try {
            check()
            failures = 0
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            alarm.set(now() + pauseAfter(failures), ++failures)
        }
    }

    private suspend fun check() {
        val open = withTimeoutOrNull(READ_LIMIT) { source?.reminders(ReminderFilter.UPCOMING)?.first() }?.filter { !it.done }
        // The index does not answer. Without an alarm no reminder would come any more.
        if (open == null) return alarm.set(now() + LATER)
        val now = now()
        val checked = maxOf(db.note(CHECKED)?.toLongOrNull() ?: now, lastCheck).coerceIn(now - MAX_LATE, now)
        // In the phone's present time zone: "9:00" stays 9:00 on a journey.
        val times = open.associateWith { it.alertTimes(zone()) }
        for ((reminder, at) in times) if (at.any { it > checked && it <= now }) show(reminder)
        lastCheck = now
        db.setNote(CHECKED, now.toString())
        keep(open.map { it.id }.toSet())
        val next = times.values.flatten().filter { it > now }.minOrNull()
        if (next != null) alarm.set(next) else alarm.cancel()
    }

    private companion object {
        const val CHECKED = "reminders-checked"
        const val MAX_LATE = 86_400_000L
        const val READ_LIMIT = 5_000L
        const val LATER = 900_000L
    }
}
