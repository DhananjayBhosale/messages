package com.dhananjaytech.messages.chat.talk

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.dhananjaytech.messages.chat.R
import com.dhananjaytech.messages.chat.text.LocalTimeText
import com.dhananjaytech.messages.chat.text.TextLink
import com.dhananjaytech.messages.chat.text.withCoveredAmounts
import com.dhananjaytech.messages.intel.Detail
import com.dhananjaytech.messages.model.AppClock
import com.dhananjaytech.messages.model.Conversation
import com.dhananjaytech.messages.model.ConversationKind
import com.dhananjaytech.messages.model.Message
import com.dhananjaytech.messages.model.MessageId
import com.dhananjaytech.messages.model.MessagePart
import com.dhananjaytech.messages.model.ReminderId
import com.dhananjaytech.messages.model.Sim
import com.dhananjaytech.messages.model.settings.ChatOptions
import com.dhananjaytech.messages.model.settings.CodeGrouping
import java.time.LocalDate
import kotlinx.coroutines.delay

/** What every message on the screen needs to know. It changes only when a setting or the day changes. */
@Immutable
internal data class ChatUi(
    val chat: Conversation,
    /** Money is locked: payments are covered. */
    val moneyClosed: Boolean,
    val sims: List<Sim>,
    val options: ChatOptions,
    /** A moment of today, for "Today" and "Yesterday". */
    val today: Long,
    val scale: Float,
    val scamWarnings: Boolean,
    val hideAmounts: Boolean,
    val grouping: CodeGrouping,
    val labelGround: Boolean,
    /** The colour of the chat's tab. */
    val tint: Color,
    val clock: AppClock,
    val actions: MessageActions,
)

/** "Hide amounts" covers what a company writes, not what people write to each other. */
internal fun ChatUi.hidesAmounts(message: Message): Boolean = hideAmounts && !message.outgoing && chat.kind == ConversationKind.COMPANY

/** What can be done with one message. */
@Stable
internal class MessageActions(
    val hold: (Message, Rect) -> Unit,
    val open: (MessageId) -> Unit,
    val link: (Message, TextLink) -> Unit,
    val part: (Message, MessagePart) -> Unit,
    val remind: (Message) -> Unit,
    val editReminder: (ReminderId, MessageId) -> Unit,
    val retry: (Message) -> Unit,
    val cancel: (Message) -> Unit,
    val download: (Message) -> Unit,
    val changeTime: (Message) -> Unit,
    val copyCode: (String) -> Unit,
    val paid: (ReminderId) -> Unit,
    val unlockMoney: () -> Unit,
    /** The message that is drawn above its menu now. */
    val held: () -> MessageId?,
    /** The chosen messages, or null while nothing is being chosen. */
    val picked: () -> Set<MessageId>?,
    val pick: (Message) -> Unit,
)

/** The words of a message as the chat shows them. "Hide amounts" also covers the amounts in what a company writes. */
@Composable
internal fun shownText(message: Message, ui: ChatUi): String {
    val hides = ui.hidesAmounts(message)
    val cover = stringResource(R.string.chat_hidden_amount)
    return remember(message.body, message.insight, hides) { if (hides) message.body.withCoveredAmounts(cover, message.insight?.detail) else message.body }
}

/** Today's date, checked each minute while the screen is open. Nothing redraws until the day changes. */
@Composable
internal fun rememberToday(clock: AppClock): Long {
    val text = LocalTimeText.current
    fun noon(day: LocalDate) = day.atTime(12, 0).atZone(text.zone).toInstant().toEpochMilli()
    var today by remember(text) { mutableLongStateOf(noon(text.date(clock.now()))) }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner, text) {
        owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                today = noon(text.date(clock.now()))
                delay(60_000)
            }
        }
    }
    return today
}

/** The time, each second until [until], for a code that runs out. After that it stands still. */
@Composable
internal fun rememberSeconds(clock: AppClock, until: Long?): Long {
    var now by remember(clock, until) { mutableLongStateOf(clock.now()) }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner, clock, until) {
        if (until == null) return@LaunchedEffect
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            now = clock.now()
            while (now < until) {
                // Wakes on the second, so the figures and the dots change together.
                delay(((until - now) % 1000).let { if (it <= 0) 1000 else it })
                now = clock.now()
            }
        }
    }
    return now
}

/** False until [at], then true. Wakes up for that moment only. */
@Composable
internal fun rememberPassed(clock: AppClock, at: Long): Boolean {
    var passed by remember(clock, at) { mutableStateOf(clock.now() >= at) }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner, clock, at) {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val left = at - clock.now()
                passed = left <= 0
                if (passed) break
                delay(left.coerceAtLeast(1_000))
            }
        }
    }
    return passed
}

/** What a chat offers first: its newest code that still works, and its newest message with a time still to come. */
@Immutable
internal data class FirstChoice(val code: MessageId?, val remind: MessageId?, val until: Long)

internal fun firstChoice(newestFirst: List<Message>, scamWarnings: Boolean, now: Long): FirstChoice {
    fun Message.fine() = !outgoing && !(scamWarnings && insight?.scamReasons?.isNotEmpty() == true)
    fun Message.codeEnd() = (insight?.detail as? Detail.Otp)?.endFor(this) ?: 0
    fun Message.remindAt() = insight?.reminderHint?.at ?: 0
    val code = newestFirst.firstOrNull { it.codeEnd() > now && it.fine() }
    val remind = newestFirst.firstOrNull { it.remindAt() > now && it.fine() }
    return FirstChoice(code?.id, remind?.id, minOf(code?.codeEnd() ?: Long.MAX_VALUE, remind?.remindAt() ?: Long.MAX_VALUE))
}

/** Looks again when a message comes or goes, and when the code or the time it found is over. */
@Composable
internal fun rememberFirstChoice(newestFirst: List<Message>, scamWarnings: Boolean, clock: AppClock): FirstChoice {
    var now by remember(clock, newestFirst) { mutableLongStateOf(clock.now()) }
    val first = remember(newestFirst, scamWarnings, now) { firstChoice(newestFirst, scamWarnings, now) }
    val over = rememberPassed(clock, first.until)
    LaunchedEffect(over, first) { if (over) now = clock.now() }
    return first
}

/** Words that were just sent and lift into their bubble: the first new message after [after] that starts with [text]. */
@Immutable
internal class Sent(val text: String, private val after: MessageId?) {
    fun isIn(message: Message): Boolean = message.outgoing && message.id != after && message.body.startsWith(text)
}
