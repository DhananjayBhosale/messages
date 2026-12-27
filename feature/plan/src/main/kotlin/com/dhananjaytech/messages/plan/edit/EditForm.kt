package com.dhananjaytech.messages.plan.edit

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import com.dhananjaytech.messages.intel.Detail
import com.dhananjaytech.messages.intel.MessageKind
import com.dhananjaytech.messages.model.AppGraph
import com.dhananjaytech.messages.model.ConversationKind
import com.dhananjaytech.messages.model.Message
import com.dhananjaytech.messages.model.MessageId
import com.dhananjaytech.messages.model.Reminder
import com.dhananjaytech.messages.model.ReminderAlert
import com.dhananjaytech.messages.model.ReminderId
import com.dhananjaytech.messages.model.ReminderKind
import com.dhananjaytech.messages.model.Repeat
import com.dhananjaytech.messages.model.reminderTitle
import com.dhananjaytech.messages.model.isMoney
import com.dhananjaytech.messages.plan.common.Load
import com.dhananjaytech.messages.plan.reminders.dayOnly
import com.dhananjaytech.messages.plan.text.parseAmount
import com.dhananjaytech.messages.plan.text.plain
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

internal const val MORNING = 9 * 60

/** What the form begins with. [payment] = its words come from a payment or a bill: they stay covered while Money is locked. */
internal data class EditStart(
    val reminder: Reminder, val isNew: Boolean, val payment: Boolean = false,
    /** What it was made from, newest first. Read with the reminder, so the sheet does not grow while it rises. */
    val sms: List<Message> = emptyList(),
)

/**
 * The values while the user edits them. They live through a rotation. [home] is the currency of a new amount. [shown]
 * is the name on the card, when it says more than the stored title; untouched it changes nothing.
 */
@Stable
internal class EditForm(val start: EditStart, private val zone: ZoneId, home: String = "INR", private val shown: String? = null) {
    private val old = start.reminder
    private val oldTime = old.at?.let { Instant.ofEpochMilli(it).atZone(zone) }
    private val oldDayOnly = old.dayOnly(zone)
    val currency: String = (old.amount ?: old.minimumDue)?.currency ?: home

    var title by mutableStateOf(shown ?: old.title)
    var amount by mutableStateOf(old.amount?.plain().orEmpty())
    var date: LocalDate? by mutableStateOf(oldTime?.toLocalDate())
    /** Null = any time of the day. */
    var time: LocalTime? by mutableStateOf(oldTime?.toLocalTime()?.takeIf { !oldDayOnly })
    /** Days before to the minute of the day. */
    var alerts by mutableStateOf(old.alerts.byDay())
    /** Alerts that ring some minutes before the time. */
    var early by mutableStateOf(old.alerts.mapNotNull { it.minutesBefore }.toSet())
    var repeat by mutableStateOf(old.repeat)
    var snooze: Long? by mutableStateOf(old.snoozedUntil)

    val alertMinute: Int get() = alerts.values.firstOrNull() ?: MORNING
    val amountWrong: Boolean get() = amount.isNotBlank() && parseAmount(amount, currency) == null
    val canSave: Boolean get() = title.isNotBlank() && !amountWrong

    fun toggleEarly(minutes: Int) { early = if (minutes in early) early - minutes else early + minutes }
    fun toggleAlert(days: Int) { alerts = if (days in alerts) alerts - days else alerts + (days to alertMinute) }
    fun setAlertTime(minute: Int) { alerts = alerts.mapValues { minute } }

    /** The alert rings at the reminder's own time until the user gives it another one. */
    fun chooseTime(value: LocalTime?) {
        if (alertMinute == minute(time)) setAlertTime(minute(value))
        time = value
    }

    /** An alert that the user left alone stays the app's own, so it may still be moved. */
    private fun alertsNow(): List<ReminderAlert> = chosenAlerts().map { now -> old.alerts.firstOrNull { it.copy(automatic = false) == now } ?: now }

    private fun chosenAlerts(): List<ReminderAlert> = alerts.toSortedMap().map { (days, minute) -> ReminderAlert(days, minute) } +
        (if (time == null) emptyList() else early.sorted()).map { ReminderAlert(0, minute(time), minutesBefore = it) }

    /** The reminder as the user left it. */
    fun result(): Reminder {
        val at = date?.atTime(time ?: LocalTime.MIDNIGHT)?.atZone(zone)?.toInstant()?.toEpochMilli()
        val sameDay = time == null && oldDayOnly && date == oldTime?.toLocalDate()
        return old.copy(
            title = title.trim().let { if (it == shown) old.title else it },
            amount = if (amount.isBlank()) null else parseAmount(amount, currency),
            // A day without a time keeps the moment it had.
            at = if (sameDay) old.at else at,
            allDay = if (sameDay) old.allDay else time == null,
            alerts = alertsNow().let { now -> if (now.toSet() == old.alerts.toSet()) old.alerts else now },
            repeat = repeat,
            snoozedUntil = snooze,
        )
    }

    companion object {
        fun saver(start: EditStart, zone: ZoneId, home: String, shown: String?) = Saver<EditForm, List<Any?>>(
            save = { listOf(it.title, it.amount, it.date?.toEpochDay(), it.time?.toSecondOfDay(), it.alerts.flatMap { (a, b) -> listOf(a, b) }.toIntArray(), it.repeat.name, it.snooze, it.early.toIntArray()) },
            restore = { v ->
                EditForm(start, zone, home, shown).apply {
                    title = v[0] as String
                    amount = v[1] as String
                    date = (v[2] as Long?)?.let(LocalDate::ofEpochDay)
                    time = (v[3] as Int?)?.let { LocalTime.ofSecondOfDay(it.toLong()) }
                    early = (v[7] as IntArray).toSet()
                    alerts = (v[4] as IntArray).toList().chunked(2).associate { (a, b) -> a to b }
                    repeat = Repeat.valueOf(v[5] as String)
                    snooze = v[6] as Long?
                }
            },
        )
    }
}

/** Saves only what changed. A snooze alone does not count as an edit, so later messages may still update the reminder. */
internal suspend fun AppGraph.keep(form: EditForm) {
    val old = form.start.reminder
    val new = form.result()
    val later = new.snoozedUntil
    if (form.start.isNew || new.copy(snoozedUntil = null) != old.copy(snoozedUntil = null) || (later == null && old.snoozedUntil != null)) {
        val id = reminders.save(new)
        if (later != null && later != old.snoozedUntil) reminders.snooze(id, later)
    } else if (later != null && later != old.snoozedUntil) reminders.snooze(new.id, later)
}

/** Finds what to edit: a reminder, the one already made from [fromMessage], or a new one filled from it. */
@Composable
internal fun rememberEditStart(graph: AppGraph, id: ReminderId?, fromMessage: MessageId?, day: LocalDate?, zone: ZoneId, retry: Int): Load<EditStart> =
    produceState<Load<EditStart>>(Load.Loading, id, fromMessage, day, retry) {
        value = try {
            find(graph, id, fromMessage, day, zone)?.let { Load.Ready(it) } ?: Load.Failed
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Load.Failed
        }
    }.value

private suspend fun find(graph: AppGraph, id: ReminderId?, fromMessage: MessageId?, day: LocalDate?, zone: ZoneId): EditStart? {
    suspend fun old(reminder: Reminder) = EditStart(reminder, isNew = false, sms = graph.ignored.messages(reminder.id).first())
    if (id != null) return graph.reminders.reminder(id).first()?.let { old(it) }
    if (fromMessage != null) {
        graph.reminders.forMessage(fromMessage).first()?.let { return old(it) }
        graph.messages.message(fromMessage).first()?.let { message ->
            val chat = graph.conversations.conversation(message.conversationId).first()
            val hides = graph.settings.settings.value.money.hideAmounts && !message.outgoing && chat?.kind == ConversationKind.COMPANY
            return EditStart(draftFrom(message, graph.clock.now(), zone, chat?.title.orEmpty(), hides), isNew = true, payment = message.isPayment)
        }
    }
    val today = Instant.ofEpochMilli(graph.clock.now()).atZone(zone).toLocalDate()
    // The morning alert of today has already passed: begin with tomorrow.
    val next = if (Instant.ofEpochMilli(graph.clock.now()).atZone(zone).hour < MORNING / 60) today else today.plusDays(1)
    return EditStart(blank((day ?: next).atStartOfDay(zone).toInstant().toEpochMilli()), isNew = true)
}

/** The same rule as in the inbox and in a chat. */
private val Message.isPayment: Boolean get() = insight?.isMoney == true

private fun minute(time: LocalTime?) = time?.let { it.hour * 60 + it.minute } ?: MORNING

private fun List<ReminderAlert>.byDay(): Map<Int, Int> = filter { it.minutesBefore == null }.associate { it.daysBefore to it.minuteOfDay }

private fun blank(at: Long) = Reminder(ReminderId(""), ReminderKind.OWN, "", at, alerts = listOf(ReminderAlert(0, MORNING)))

/** Without a type (stored before the engine knew it) seats come first: the engine calls every booking an appointment, a film too. */
private fun Message.eventKind(event: Detail.Event) = when (event.type) {
    Detail.Event.Type.FILM, Detail.Event.Type.SHOW -> ReminderKind.FILM
    Detail.Event.Type.DOCTOR -> ReminderKind.DOCTOR
    null -> if (event.seats.isNotEmpty()) ReminderKind.FILM else if (insight?.kind == MessageKind.APPOINTMENT) ReminderKind.DOCTOR else ReminderKind.EVENT
    else -> ReminderKind.EVENT
}

/** A new reminder with everything the message already says. [sender] is its title when the text holds a code or an amount that [hidesAmounts] covers. */
internal fun draftFrom(message: Message, now: Long, zone: ZoneId, sender: String = "", hidesAmounts: Boolean = false): Reminder {
    val detail = message.insight?.detail
    val hint = message.insight?.reminderHint?.at
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
    val base = blank(hint ?: today).copy(title = message.reminderTitle(60, hidesAmounts) ?: sender, allDay = hint == null, sourceMessageId = message.id,
        alerts = listOf(ReminderAlert(0, minute(hint?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalTime() }))),
    )
    return when (detail) {
        is Detail.Bill -> base.copy(kind = ReminderKind.BILL, title = detail.biller ?: base.title, at = detail.dueAt ?: today, allDay = true, amount = detail.amount, minimumDue = detail.minimumDue, detail = detail)
        is Detail.Trip -> base.copy(
            kind = when (detail.mode) {
                Detail.Trip.Mode.TRAIN, Detail.Trip.Mode.METRO -> ReminderKind.TRAIN
                Detail.Trip.Mode.FLIGHT -> ReminderKind.FLIGHT
                Detail.Trip.Mode.BUS -> ReminderKind.BUS
                else -> ReminderKind.OWN
            },
            title = detail.name ?: detail.number ?: base.title, at = detail.departsAt ?: today, allDay = detail.departsAt == null, detail = detail,
        )
        is Detail.Event -> base.copy(kind = message.eventKind(detail), title = detail.title ?: base.title, at = detail.at ?: today, allDay = detail.at == null || detail.dayOnly, detail = detail)
        is Detail.Parcel -> base.copy(kind = ReminderKind.PARCEL, title = detail.item ?: base.title, at = detail.expectedAt ?: today, allDay = detail.expectedAt == null, detail = detail)
        else -> base
    }.let { it.copy(allDay = it.dayOnly(zone)) }
}
