package com.dhananjaytech.messages.telephony.receive

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.provider.Telephony.Sms.Intents
import com.dhananjaytech.messages.telephony.R
import com.dhananjaytech.messages.telephony.TelephonyHost
import com.dhananjaytech.messages.telephony.alarm.SystemAlarms
import com.dhananjaytech.messages.telephony.bootCount
import com.dhananjaytech.messages.telephony.db.TelephonyDb
import com.dhananjaytech.messages.telephony.inBackground
import com.dhananjaytech.messages.telephony.mms.MmsInbound
import com.dhananjaytech.messages.telephony.notify.Notifier
import kotlinx.coroutines.delay
import java.io.File

/** The one thing that must happen before anything else: the message on our disk. It needs no other part of the app. */
private fun journal(context: Context) = Journal(TelephonyDb.of(context), System::currentTimeMillis) { bootCount(context) }

/** A real allocation, not a sparse file. Replenish only when there is room to spare. */
private fun reserve(context: Context) = File(context.noBackupFilesDir, "incoming.reserve")

internal fun reserveJournalSpace(context: Context) {
    val file = reserve(context)
    if (!file.exists() && file.parentFile!!.usableSpace > 4L * 1024 * 1024) file.writeBytes(ByteArray(256 * 1024))
}

private fun note(context: Context, message: IncomingSms, kind: IncomingKind, push: ByteArray?) =
    Recovery.note(SystemAlarms(context).recovery) {
        try { journal(context).add(message, kind, push) } catch (e: Exception) {
            if (!reserve(context).delete()) throw e
            journal(context).add(message, kind, push)
        }
    }

/**
 * Android deletes its own copy after this broadcast, whatever we answer. So a refusal of the small storage is tried again as
 * long as a receiver may work. When the phone is unlocked in the meantime, the message takes the normal way: [unlocked].
 */
private suspend fun keep(context: Context, message: IncomingSms, kind: IncomingKind, content: ByteArray?, unlocked: suspend () -> Unit) {
    // The unlock receiver may already have adopted the last early message while this job was starting.
    fun kept() = runCatching { keepLocked(context, message, kind, content) }.getOrDefault(false)
    val done = kept()
    if (!done && !BeforeUnlock.isLocked(context)) return unlocked()
    Notifier.beforeUnlock(context)
    if (!done) {
        repeat(KEEP_TRIES) {
            delay(KEEP_PAUSE)
            if (!BeforeUnlock.isLocked(context)) return unlocked()
            if (kept()) return
        }
        Notifier.lostMessage(context)
    }
}

private fun keepLocked(context: Context, message: IncomingSms, kind: IncomingKind, content: ByteArray?) = synchronized(BeforeUnlock) {
    if (!BeforeUnlock.isLocked(context)) return@synchronized false
    BeforeUnlock.keep(context, message, kind, content, System::currentTimeMillis)
    true
}

private const val KEEP_TRIES = 3
private const val KEEP_PAUSE = 2_000L

/** An SMS for the default SMS app. Only Android can send this broadcast. */
class SmsDeliverReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val begin = SystemClock.elapsedRealtime()
        if (intent.action != Intents.SMS_DELIVER_ACTION) return
        val sms = SmsIntentReader.read(intent, context.getString(R.string.tel_unreadable), context.getString(R.string.tel_unknown_sender)) ?: return
        inBackground(begin) {
            suspend fun take() {
                val added = note(context, sms, IncomingKind.SMS, null)
                val trace = Trace(begin).apply { step(if (added != null) "journal" else "journal failed") }
                TelephonyHost.of(context).inbound.also { trace.step("app") }.take(sms, added, trace)
            }
            if (BeforeUnlock.isLocked(context)) keep(context, sms, IncomingKind.SMS, null, ::take) else take()
        }
    }
}

private suspend fun Inbound.take(sms: IncomingSms, added: Journal.Added?, trace: Trace) =
    if (added != null) receive(added, trace) else receiveWithoutJournal(sms, System.currentTimeMillis(), trace)

/** The announcement of a picture message, or the delivery report for one. Only Android can send this broadcast. */
class MmsDeliverReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val begin = SystemClock.elapsedRealtime()
        if (intent.action != Intents.WAP_PUSH_DELIVER_ACTION) return
        val push = intent.getByteArrayExtra("data") ?: return
        val now = System.currentTimeMillis()
        val sub = SmsIntentReader.subscription(intent)
        val unknown = context.getString(R.string.tel_unknown_sender)
        val announced = MmsInbound.announcement(push, sub, now, unknown)
        // Nobody can fetch it, but the user learns that somebody sent something. It goes the way of an SMS.
        val message = announced ?: MmsInbound.unreadable(push, sub, now, context.getString(R.string.tel_picture_unreadable), unknown)
        val kind = if (announced != null) IncomingKind.MMS else IncomingKind.SMS
        val content = push.takeIf { announced != null }
        suspend fun take() {
            val added = message?.let { note(context, it, kind, content) }
            val telephony = TelephonyHost.of(context)
            when {
                message == null -> telephony.mmsInbound.report(push, sub)
                announced == null -> telephony.inbound.take(message, added, Trace(begin))
                added != null -> telephony.mmsInbound.receive(added)
                else -> telephony.mmsInbound.receiveWithoutJournal(announced, push, now)
            }
        }
        inBackground(begin) {
            if (!BeforeUnlock.isLocked(context)) return@inBackground take()
            if (message != null) return@inBackground keep(context, message, kind, content, ::take)
            // The user hears nothing of a delivery report. After the unlock the outbox can say whose it is.
            val report = MmsInbound.heldReport(push, sub, now) ?: return@inBackground
            if (!keepLocked(context, report, IncomingKind.MMS, push)) take()
        }
    }
}
