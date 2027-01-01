package com.dhananjaytech.messages.plan.edit

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.dhananjaytech.messages.design.R as DesignR
import com.dhananjaytech.messages.design.component.AppCard
import com.dhananjaytech.messages.design.component.AppIcon
import com.dhananjaytech.messages.design.component.AppText
import com.dhananjaytech.messages.design.component.AppTextField
import com.dhananjaytech.messages.design.component.DateSheet
import com.dhananjaytech.messages.design.component.DayTimes
import com.dhananjaytech.messages.design.component.IconTile
import com.dhananjaytech.messages.design.component.SettingRow
import com.dhananjaytech.messages.design.component.TileTint
import com.dhananjaytech.messages.design.component.TimeSheet
import com.dhananjaytech.messages.design.component.WhenSheet
import com.dhananjaytech.messages.design.component.ref
import com.dhananjaytech.messages.design.component.tap
import com.dhananjaytech.messages.design.icon.LineIcons
import com.dhananjaytech.messages.design.text.rememberTextSize
import com.dhananjaytech.messages.design.theme.AppTheme
import com.dhananjaytech.messages.model.AppGraph
import com.dhananjaytech.messages.model.MessageId
import com.dhananjaytech.messages.model.ReminderKind
import com.dhananjaytech.messages.plan.R
import com.dhananjaytech.messages.plan.common.moneyLocked
import com.dhananjaytech.messages.plan.common.rememberMoneyKey
import com.dhananjaytech.messages.plan.text.Dates
import com.dhananjaytech.messages.plan.text.HIDDEN_AMOUNT
import com.dhananjaytech.messages.plan.text.cleanAmountInput
import com.dhananjaytech.messages.plan.text.currencySign

/** Everything that can be changed on a reminder. The same in the sheet and on the page. */
@Composable
internal fun EditFields(graph: AppGraph, form: EditForm, now: Long, clock: () -> Long, dates: Dates, openMessage: ((MessageId) -> Unit)?) {
    val today = remember(now) { dates.date(now) }
    val start = form.start
    var asking by rememberSaveable { mutableStateOf<String?>(null) }
    if (!start.isNew) SourceSms(graph, start, dates, openMessage)
    Field(stringResource(R.string.plan_title)) {
        val hint = stringResource(R.string.plan_title)
        AppTextField(
            form.title, { form.title = it.take(120) }, stringResource(R.string.plan_title_hint), Modifier.fillMaxWidth().semantics { contentDescription = hint },
            keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        )
    }
    if (start.isNew || start.reminder.amount != null || start.reminder.kind in Payable) Field(stringResource(DesignR.string.common_amount)) {
        val hint = stringResource(DesignR.string.common_amount)
        // An amount that was there before stays covered while Money is locked. A new one may be typed.
        if (start.reminder.amount != null && moneyLocked(graph)) {
            val unlock = stringResource(DesignR.string.common_unlock_money)
            FieldButton(LineIcons.Lock, HIDDEN_AMOUNT, rememberMoneyKey(graph), Modifier.semantics { contentDescription = unlock })
        } else AppTextField(
            form.amount, { form.amount = cleanAmountInput(it) }, "0", Modifier.fillMaxWidth().semantics { contentDescription = hint },
            error = form.amountWrong, keyboard = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            leading = { AppText(currencySign(form.currency), style = AppTheme.type.field) },
        )
    }
    val day = stringResource(if (form.amount.isNotBlank()) DesignR.string.common_due else DesignR.string.common_date)
    val time = stringResource(DesignR.string.common_time)
    val anyTime = stringResource(R.string.plan_any_time)
    val alerts = alertNames(form, dates)
    BoxWithConstraints(Modifier.padding(top = 18.dp)) {
        // What the tile, the arrow and the space between them leave.
        val room = maxWidth - 113.dp
        AppCard {
            FormRow(LineIcons.Calendar, TileTint.Violet, day, form.date?.let(dates::weekdayAndDay) ?: stringResource(DesignR.string.common_no_date), room, divider = false) { asking = "date" }
            FormRow(LineIcons.Clock, TileTint.Teal, time, form.time?.let(dates::time) ?: anyTime, room) { asking = "time" }
            FormRow(LineIcons.Bell, TileTint.Orange, stringResource(R.string.plan_alert), alerts.inOneLine(), room, under = form.alertCount > 1) { asking = "alert" }
            FormRow(LineIcons.Repeat, TileTint.Blue, stringResource(R.string.plan_repeat), stringResource(form.repeat.label()), room) { asking = "repeat" }
            if (!start.isNew && !start.reminder.done) {
                val until = form.snooze?.takeIf { it > now }?.let { dates.dayAndTime(it, today) }
                FormRow(LineIcons.AlarmClock, TileTint.Pink, stringResource(R.string.plan_snooze), until ?: stringResource(DesignR.string.common_off), room) { asking = "snooze" }
            }
        }
    }

    val close = { asking = null }
    // Until the window of the sheet has the keys, Back comes here. Without this it would leave the form.
    BackHandler(asking != null, close)
    when (asking) {
        "date" -> DateSheet(day, form.date ?: today, today, { form.date = it }, close) { shown, onShow -> DateStepper(shown, dates, onShow) }
        "time" -> TimeSheet(time, form.time, anyTime, { form.chooseTime(it); if (it != null && form.date == null) form.date = today }, close, dates.is24Hour, DayTimes)
        "alert" -> AlertSheet(form, dates, close)
        "repeat" -> RepeatSheet(form.repeat, { form.repeat = it }, close)
        "snooze" -> SnoozeSheet(form.snooze, clock, dates, { form.snooze = it }, { asking = "until" }, close)
        "until" -> {
            val until = stringResource(R.string.plan_snooze_until)
            WhenSheet(stringResource(R.string.plan_snooze), form.snooze?.takeIf { it > clock() } ?: (clock() + 3_600_000), clock, { until.format(it) }, { form.snooze = it }, close, dates.zone, dates.is24Hour)
        }
    }
}

private val Payable = setOf(ReminderKind.BILL, ReminderKind.CARD, ReminderKind.INSURANCE, ReminderKind.OWN)

/** One thing of the reminder and what it is now. A tap opens its sheet. The value goes under the name when the two do not fit in one line. */
@Composable
private fun FormRow(icon: ImageVector, color: Color, name: String, value: String, room: Dp, under: Boolean = false, divider: Boolean = true, onClick: () -> Unit) {
    val long = rememberTextSize(name, AppTheme.type.bodyMedium).width + rememberTextSize(value, AppTheme.type.value).width > room
    SettingRow(name, value = value, leading = { IconTile(icon.ref, color = color, size = 32.dp) }, divider = divider, under = under || long, onClick = onClick)
}

@Composable
internal fun Field(title: String, content: @Composable ColumnScope.() -> Unit) = Column(Modifier.fillMaxWidth().padding(top = 16.dp)) {
    AppText(title, Modifier.padding(start = 4.dp, bottom = 8.dp).semantics { heading() }, AppTheme.type.label)
    content()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Chips(content: @Composable () -> Unit) = FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }

/** A field that opens something. */
@Composable
internal fun FieldButton(icon: ImageVector, text: String, onClick: () -> Unit, modifier: Modifier = Modifier, trailing: @Composable () -> Unit = {}) {
    val colors = AppTheme.colors
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).drawBehind { drawRect(colors.track) }.tap(onClick = onClick)
            .heightIn(min = 52.dp).padding(start = 16.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        AppIcon(icon, size = 20.dp)
        AppText(text, Modifier.weight(1f), AppTheme.type.bodyStrong)
        trailing()
    }
}
