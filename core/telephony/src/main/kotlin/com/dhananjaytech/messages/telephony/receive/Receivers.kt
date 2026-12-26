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

/** The one thing that must happen before anything else: the message on our disk. It needs no other part of the app. */
private fun journal(context: Context) = Journal(TelephonyDb.of(context), System::currentTimeMillis) { bootCount(context) }

/**
 * Android deletes its own copy after this broadcast, whatever we answer. So a refusal of the small storage is tried again as
 * long as a receiver may work. When the phone is unlocked in the meantime, the message takes the normal way: [unlocked].
 */
private fun BroadcastReceiver.keep(context: Context, begin: Long, message: IncomingSms, kind: IncomingKind, content: ByteArray?, unlocked: suspend () -> Unit) {
    fun kept() = runCatching { BeforeUnlock.keep(context, message, kind, content, System::currentTimeMillis) }.isSuccess
    val done = kept()
    Notifier.beforeUnlock(context)
    if (!done) inBackground(begin) {
        repeat(KEEP_TRIES) {
            delay(KEEP_PAUSE)
            if (!BeforeUnlock.isLocked(context)) return@inBackground unlocked()
            if (kept()) return@inBackground
        }
        Notifier.lostMessage(context)
    }
}

private const val KEEP_TRIES = 3
private const val KEEP_PAUSE = 2_000L

/** An SMS for the default SMS app. Only Android can send this broadcast. */
class SmsDeliverReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val begin = SystemClock.elapsedRealtime()
        if (intent.action != Intents.SMS_DELIVER_ACTION) return
        val sms = SmsIntentReader.read(intent, context.getString(R.string.tel_unreadable), context.getString(R.string.tel_unknown_sender)) ?: return
        fun note() = Recovery.note(SystemAlarms(context).recovery) { journal(context).add(sms) }
        if (BeforeUnlock.isLocked(context)) return keep(context, begin, sms, IncomingKind.SMS, null) { TelephonyHost.of(context).inbound.take(sms, note(), Trace(begin)) }
        val added = note()
        val trace = Trace(begin).apply { step(if (added != null) "journal" else "journal failed") }
        inBackground(begin) { TelephonyHost.of(context).inbound.also { trace.step("app") }.take(sms, added, trace) }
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
        fun note() = message?.let { Recovery.note(SystemAlarms(context).recovery) { journal(context).add(it, kind, content) } }
        suspend fun take(added: Journal.Added?) {
            val telephony = TelephonyHost.of(context)
            when {
                message == null -> telephony.mmsInbound.report(push)
                announced == null -> telephony.inbound.take(message, added, Trace(begin))
                added != null -> telephony.mmsInbound.receive(added)
                else -> telephony.mmsInbound.receiveWithoutJournal(announced, push, now)
            }
        }
        if (BeforeUnlock.isLocked(context)) return keep(context, begin, message ?: return, kind, content) { take(note()) }
        val added = note()
        inBackground(begin) { take(added) }
    }
}
