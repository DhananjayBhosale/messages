package com.dhananjaytech.messages.plan.edit

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.dhananjaytech.messages.design.R as DesignR
import com.dhananjaytech.messages.design.component.AppButton
import com.dhananjaytech.messages.design.component.AppCard
import com.dhananjaytech.messages.design.component.AppIcon
import com.dhananjaytech.messages.design.component.AppSheet
import com.dhananjaytech.messages.design.component.AppText
import com.dhananjaytech.messages.design.component.DayTimes
import com.dhananjaytech.messages.design.component.SettingRow
import com.dhananjaytech.messages.design.component.TickRow
import com.dhananjaytech.messages.design.component.TimeSheet
import com.dhananjaytech.messages.design.component.cardSurface
import com.dhananjaytech.messages.design.component.tap
import com.dhananjaytech.messages.design.icon.LineIcons
import com.dhananjaytech.messages.design.motion.FoldAway
import com.dhananjaytech.messages.design.theme.AppTheme
import com.dhananjaytech.messages.model.Repeat
import com.dhananjaytech.messages.plan.R
import com.dhananjaytech.messages.plan.text.Dates
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime

/** When the reminder rings: several can be ticked. All alerts of a day share one time. */
@Composable
internal fun AlertSheet(form: EditForm, dates: Dates, onDismiss: () -> Unit) {
    val name = stringResource(R.string.plan_alert)
    var clock by rememberSaveable { mutableStateOf(false) }
    val time = clockOf(form.alertMinute)
    val pair = stringResource(DesignR.string.common_pair)
    val times = form.alertMinutes.ifEmpty { listOf(form.alertMinute) }.map { dates.time(clockOf(it)) }.reduce { all, next -> pair.format(all, next) }
    AppSheet(onDismiss, title = name, scrolls = false) { closer ->
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            AppCard {
                val hours = form.hourChoices
                hours.forEachIndexed { i, minutes -> TickRow(hoursBefore(minutes), minutes in form.early, { form.toggleEarly(minutes) }, divider = i > 0, many = true) }
                form.dayChoices.forEachIndexed { i, days -> TickRow(daysBefore(days), days in form.alerts, { form.toggleAlert(days) }, divider = i > 0 || hours.isNotEmpty(), many = true) }
            }
            FoldAway(form.alerts.isNotEmpty()) {
                val spoken = stringResource(DesignR.string.common_pair, name, times)
                FieldButton(LineIcons.Bell, times, { clock = true }, Modifier.padding(top = 10.dp).semantics { contentDescription = spoken }) {
                    AppIcon(LineIcons.ChevronRight, size = 17.dp, tint = AppTheme.colors.inkSoft)
                }
            }
        }
        AppButton(stringResource(DesignR.string.common_done), { closer.close { } }, Modifier.padding(top = 14.dp).fillMaxWidth())
    }
    if (clock) TimeSheet(name, time, { form.setAlertTime(it.hour * 60 + it.minute) }, { clock = false }, dates.is24Hour, DayTimes)
}

@Composable
internal fun RepeatSheet(now: Repeat, onPick: (Repeat) -> Unit, onDismiss: () -> Unit) = AppSheet(onDismiss, title = stringResource(R.string.plan_repeat)) { closer ->
    AppCard { Repeat.entries.forEachIndexed { i, each -> TickRow(stringResource(each.label()), now == each, { closer.act { onPick(each) } }, divider = i > 0) } }
}

/** [snooze] in the past is over, so it is off. [onOther] opens the calendar and the clock. */
@Composable
internal fun SnoozeSheet(snooze: Long?, clock: () -> Long, dates: Dates, onPick: (Long?) -> Unit, onOther: () -> Unit, onDismiss: () -> Unit) {
    val opened = remember { clock() }
    val set = snooze?.takeIf { it > opened }
    val choices = remember(opened) { snoozes(opened, dates) }
    AppSheet(onDismiss, title = stringResource(R.string.plan_snooze)) { closer ->
        AppCard {
            TickRow(stringResource(DesignR.string.common_off), set == null, { closer.act { if (set != null) onPick(null) } })
            if (set != null && choices.none { (_, at) -> at == set }) TickRow(dates.dayAndTime(set, dates.date(opened)), true, { closer.close { } }, divider = true)
            choices.forEach { (name, at) ->
                // "1 hour" counts from the tap: the sheet can be open for long.
                TickRow(stringResource(name), at == set, { closer.act { onPick(snoozes(clock(), dates).firstOrNull { it.first == name }?.second ?: at.takeIf { it > clock() }) } }, divider = true)
            }
            SettingRow(stringResource(R.string.plan_other_time), divider = true, onClick = { closer.close(onOther) })
        }
    }
}

/** One day back, the day, one day on. It stands over the calendar and moves its chosen day. */
@Composable
internal fun DateStepper(date: LocalDate, dates: Dates, onDate: (LocalDate) -> Unit) {
    val colors = AppTheme.colors
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).drawBehind { drawRect(colors.track) }.padding(2.dp), verticalAlignment = Alignment.CenterVertically) {
        Step(stringResource(R.string.plan_day_earlier), forward = false) { onDate(date.minusDays(1)) }
        Box(Modifier.weight(1f).cardSurface(RoundedCornerShape(16.dp)).heightIn(min = 48.dp).padding(horizontal = 10.dp, vertical = 6.dp), Alignment.Center) {
            AppText(dates.weekdayAndDay(date), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, AppTheme.type.bodyStrong, align = TextAlign.Center)
        }
        Step(stringResource(R.string.plan_day_later), forward = true) { onDate(date.plusDays(1)) }
    }
}

@Composable
private fun Step(label: String, forward: Boolean, onClick: () -> Unit) =
    Box(Modifier.size(52.dp, 48.dp).clip(RoundedCornerShape(16.dp)).tap(label, onClick = onClick).semantics { contentDescription = label }, Alignment.Center) {
        AppIcon(LineIcons.Back, Modifier.graphicsLayer { if (forward) scaleX = -1f }, 20.dp, AppTheme.colors.inkSoft)
    }

/** What rings, in the order of the sheet: "3 hours before", "1 day before", and the time that the days share. The app's own can ring at two times: then each day has its own. */
@Composable
internal fun alertNames(form: EditForm, dates: Dates): List<String> {
    val hours = if (form.time == null) emptyList() else form.early.sorted().map { hoursBefore(it) }
    val days = form.alerts.toSortedMap()
    if (form.alertMinutes.size > 1) return hours + days.map { (day, minute) -> "${daysBefore(day)} ${dates.time(clockOf(minute))}" }
    return hours + days.keys.map { daysBefore(it) } + form.alertMinutes.map { dates.time(clockOf(it)) }
}

private fun clockOf(minute: Int): LocalTime = LocalTime.of(minute / 60, minute % 60)

/** "1 day before, 3 days before, 9:00 AM"; a line ends between two of them, not inside one. */
@Composable
internal fun List<String>.inOneLine(): String = if (isEmpty()) stringResource(R.string.plan_alert_none) else fold(null as String?) { all, next ->
    val whole = next.replace(' ', '\u00a0')
    if (all == null) whole else stringResource(DesignR.string.common_pair, all, whole)
}.orEmpty()

@Composable
private fun daysBefore(days: Int): String = if (days == 0) stringResource(DesignR.string.common_on_the_day) else pluralStringResource(R.plurals.plan_days_before, days, days)

/** "1 hour before", "3 hours before"; "90 min before" when it is no whole hour. */
@Composable
private fun hoursBefore(minutes: Int): String =
    if (minutes % 60 == 0) pluralStringResource(R.plurals.plan_hours_before, minutes / 60, minutes / 60) else pluralStringResource(R.plurals.plan_minutes_before, minutes, minutes)

internal fun Repeat.label() = when (this) {
    Repeat.NONE -> DesignR.string.common_never
    Repeat.DAILY -> DesignR.string.common_daily
    Repeat.WEEKLY -> DesignR.string.common_weekly
    Repeat.MONTHLY -> DesignR.string.common_monthly
    Repeat.YEARLY -> R.string.plan_yearly
    Repeat.EVERY_28_DAYS -> R.string.plan_every_28_days
    Repeat.EVERY_84_DAYS -> R.string.plan_every_84_days
}

/** In an hour, tonight at 7 while it is still early enough, tomorrow and next week at 9. */
internal fun snoozes(now: Long, dates: Dates): List<Pair<Int, Long>> {
    val time = ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(now), dates.zone)
    fun at(days: Long, hour: Int) = time.toLocalDate().plusDays(days).atTime(hour, 0).atZone(dates.zone).toInstant().toEpochMilli()
    return buildList {
        add(R.string.plan_hour to now + 3_600_000)
        if (time.hour < 18) add(R.string.plan_tonight to at(0, 19))
        add(DesignR.string.common_tomorrow to at(1, 9))
        add(R.string.plan_next_week to at(7, 9))
    }
}
