package com.dhananjaytech.messages.telephony.notify

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.database.SQLException
import android.os.Build
import androidx.core.app.RemoteInput
import com.dhananjaytech.messages.model.ConversationAction
import com.dhananjaytech.messages.model.MessageAction
import com.dhananjaytech.messages.model.Reminder
import com.dhananjaytech.messages.model.ReminderId
import com.dhananjaytech.messages.model.ReminderKind
import com.dhananjaytech.messages.telephony.R
import com.dhananjaytech.messages.telephony.Store
import com.dhananjaytech.messages.telephony.StoredRef
import com.dhananjaytech.messages.telephony.TelephonyHost
import com.dhananjaytech.messages.telephony.TelephonyPorts
import com.dhananjaytech.messages.telephony.inBackground
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.time.ZoneId

/** A tap on a notification button. Closed to other apps. */
class ButtonReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val press = ButtonPress.read(intent) ?: return
        // From Android 12 the notification itself asks for the unlock.
        if (Build.VERSION.SDK_INT < 31 && press.button in Buttons.AFTER_UNLOCK && context.getSystemService(KeyguardManager::class.java)?.isDeviceLocked == true) return
        val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(ButtonPress.REPLY_TEXT)?.toString()
        // At once: the user is already on the way to the other app.
        // Not copied: the button stays "Copy" and the message unread.
        if (press.button == Button.COPY && !intent.getBooleanExtra(ALREADY_COPIED, false) && press.code?.let { Copy.code(context, it) } != true) return
        inBackground { TelephonyHost.of(context).buttons.press(press, text) }
    }

    companion object { const val ALREADY_COPIED = "copied" }
}

/** What each button does. The notification changes only after the action really worked. */
class Buttons(
    private val ports: TelephonyPorts?,
    private val notifier: Notifier,
    /** Writes "read" into Android's store and tells the index. */
    private val markRead: suspend (List<StoredRef>) -> Unit,
    /** Sends an answer. The operation makes a repeated tap harmless. */
    private val reply: suspend (press: ButtonPress, text: String, operation: String) -> Unit,
    private val retry: suspend (StoredRef) -> Boolean,
    private val download: suspend (storeId: Long) -> Boolean,
    private val now: () -> Long,
    private val zone: () -> ZoneId,
) {
    suspend fun press(press: ButtonPress, text: String? = null) {
        when (press.button) {
            Button.COPY -> { notifier.copied(press); markRead(press.refs) }
            Button.READ -> { markRead(press.refs); notifier.cancel(press) }
            Button.REPLY -> {
                val answer = text?.trim()?.ifEmpty { null } ?: return
                try {
                    reply(press, answer, "reply:${press.nonce}:${answer.hashCode()}")
                } catch (_: SQLException) {
                    return notifier.notKept(press.recipients, answer, press.conversation, press)
                }
                notifier.replied(press, answer)
                markRead(press.refs)
            }
            Button.DELETE -> {
                val ports = ports ?: return
                ports.messages.apply(press.refs.map(ports::messageId).toSet(), MessageAction.DELETE)
                notifier.cancel(press)
            }
            Button.ARCHIVE -> organise(press, ConversationAction.ARCHIVE)
            Button.BLOCK -> organise(press, ConversationAction.BLOCK)
            Button.PAID -> {
                // Nobody knows whether there is a reminder: the button stays, and says nothing that is not true.
                val found = reminder(press) ?: return
                found.reminder?.let { ports?.reminders?.setDone(it.id, true) }
                notifier.done(press) { it.context.getString(if (press.reminder == null) R.string.tel_paid_done else R.string.tel_action_done) }
                markRead(press.refs)
            }
            Button.REMIND -> notifier.askWhen(press)
            Button.TONIGHT -> remind(press, daysLater = 0, hour = Notifier.EVENING)
            Button.TOMORROW -> remind(press, daysLater = 1, hour = Notifier.MORNING)
            Button.DOWNLOAD -> if (press.refs.firstOrNull()?.let { download(it.id) } == true) notifier.done(press) { it.context.getString(R.string.tel_downloading) }
            Button.RETRY -> press.refs.firstOrNull()?.let { if (retry(it)) notifier.cancel(press.tag) }
            // These open the app or the dialler; they never come here.
            Button.CALL, Button.WHY -> Unit
        }
    }

    private suspend fun organise(press: ButtonPress, action: ConversationAction) {
        ports?.conversations?.apply(setOf(press.conversation ?: return), action) ?: return
        markRead(press.refs)
        // Nothing of a blocked sender stays.
        if (action == ConversationAction.BLOCK) notifier.cancel(press.tag) else notifier.cancel(press)
    }

    /** [reminder] null = there is none. */
    private class Found(val reminder: Reminder?)

    /** Null = nobody knows. The notification may be out before the index has written the reminder of its bill. */
    private suspend fun reminder(press: ButtonPress): Found? {
        val ports = ports ?: return Found(null)
        val ref = press.refs.firstOrNull { it.store != Store.OUTBOX }
        suspend fun look() = withTimeoutOrNull(READ_LIMIT) {
            Found(press.reminder?.let { ports.reminders.reminder(it).first() } ?: ref?.let { ports.reminders.forMessage(ports.messageId(it)).first() })
        }
        val found = look() ?: return null
        if (found.reminder != null || press.reminder != null || ref == null) return found
        return if (withTimeoutOrNull(READ_LIMIT) { ports.index(ref) } != null) look() else null
    }

    private suspend fun remind(press: ButtonPress, daysLater: Long, hour: Int) {
        val ports = ports ?: return
        val at = Instant.ofEpochMilli(now()).atZone(zone()).toLocalDate().plusDays(daysLater).atTime(hour, 0).atZone(zone()).toInstant().toEpochMilli()
        val known = (reminder(press) ?: return).reminder
        if (known != null) ports.reminders.snooze(known.id, at)
        else {
            val title = press.conversation?.let { id -> withTimeoutOrNull(READ_LIMIT) { ports.conversations.conversation(id).first() } }?.title ?: press.recipients.firstOrNull() ?: return
            ports.reminders.save(Reminder(ReminderId(""), ReminderKind.OWN, title, at, allDay = false, snoozedUntil = at, sourceMessageId = press.refs.firstOrNull()?.let(ports::messageId)))
        }
        notifier.done(press) { words -> words.context.getString(R.string.tel_reminder_set, words.day(at)) }
        markRead(press.refs)
    }

    companion object {
        /** These do nothing on the locked phone. */
        val AFTER_UNLOCK = setOf(Button.DELETE, Button.BLOCK, Button.RETRY, Button.DOWNLOAD)
        private const val READ_LIMIT = 3_000L
    }
}
