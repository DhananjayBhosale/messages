package com.dhananjaytech.messages.plan.reminders

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.dhananjaytech.messages.design.R as DesignR
import com.dhananjaytech.messages.design.component.AppCard
import com.dhananjaytech.messages.design.component.AppText
import com.dhananjaytech.messages.design.component.CopyChip
import com.dhananjaytech.messages.design.component.IconTile
import com.dhananjaytech.messages.design.component.SmallButton
import com.dhananjaytech.messages.design.component.StepLine
import com.dhananjaytech.messages.design.component.ref
import com.dhananjaytech.messages.design.icon.CategoryIcon
import com.dhananjaytech.messages.design.motion.StrikeText
import com.dhananjaytech.messages.design.motion.underStamp
import com.dhananjaytech.messages.design.theme.AppTheme
import com.dhananjaytech.messages.intel.Detail
import com.dhananjaytech.messages.intel.Detail.Parcel.Stage
import com.dhananjaytech.messages.model.Reminder
import com.dhananjaytech.messages.plan.R
import com.dhananjaytech.messages.plan.common.WholeWords
import com.dhananjaytech.messages.plan.common.copy
import kotlinx.coroutines.delay

private val stops = listOf(DesignR.string.common_parcel_packed, DesignR.string.common_parcel_on_the_way, DesignR.string.common_parcel_out, DesignR.string.common_parcel_delivered)

private fun Stage.label() = when (this) {
    Stage.ORDERED -> DesignR.string.common_parcel_packed
    Stage.SHIPPED -> DesignR.string.common_parcel_on_the_way
    Stage.OUT_FOR_DELIVERY -> DesignR.string.common_parcel_out
    Stage.DELIVERED -> DesignR.string.common_parcel_delivered
    Stage.DELAYED -> DesignR.string.common_parcel_delayed
    Stage.RETURNED -> DesignR.string.common_parcel_returned
}

/** A parcel: what it is, how far it is, and the code for the door, as large as the code on a code ticket. */
@Composable
internal fun ParcelCard(reminder: Reminder, parcel: Detail.Parcel, world: CardWorld, struck: () -> Float, enabled: Boolean, opens: Modifier) {
    val colors = AppTheme.colors
    val type = AppTheme.type
    val big = AppTheme.bigText
    val trouble = parcel.stage == Stage.DELAYED || parcel.stage == Stage.RETURNED
    val code = parcel.deliveryCode
    // What went back does not come any more.
    val late = reminder.at?.let { world.dates.date(it) < world.today } == true
    // Of a day that has passed the hour says nothing any more.
    val by = reminder.at?.takeIf { parcel.stage != Stage.RETURNED }?.let { world.dates.by(it, world.today, reminder.allDay || late) }
    // With a code the steps have no names, so the line under the title says the step. Without one the steps say it.
    val names = !big && code == null && !trouble
    // The brown of the Orders tab, as on Home.
    val brown = world.colours.of(reminder.kind)
    AppCard {
        Column(opens.padding(12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(11.dp), verticalAlignment = Alignment.CenterVertically) {
                IconTile(CategoryIcon.Shopping.ref, color = brown, size = 38.dp)
                Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) {
                    val item = parcel.item ?: reminder.title
                    WholeWords(item, type.cardTitle) { StrikeText(item, struck, style = it, maxLines = 3) }
                    val stage = stringResource(parcel.stage.label())
                    val small = type.sub
                    if (!names) AppText(
                        if (big && by != null) stringResource(DesignR.string.common_pair, stage, by.inside()) else stage,
                        { if (big && late) colors.error else if (trouble) colors.warn else colors.inkSoft }, style = small,
                    )
                    reminder.snoozed(world)?.let { AppText(it, { colors.inkSoft }, style = small) }
                }
                if (!big) Column(Modifier.widthIn(max = 132.dp), Arrangement.spacedBy(4.dp), Alignment.End) {
                    if (by != null) AppText(by, { if (late) colors.error else colors.ink }, style = type.cardFigure, maxLines = 2, align = TextAlign.End)
                    ReceivedButton(reminder, world, struck, enabled)
                }
            }
            // The line above says the step already, for TalkBack and at 200% text.
            if (!trouble) StepLine(
                stops.map { stringResource(it) }, parcel.stage.ordinal, if (names) Modifier.padding(top = 4.dp) else Modifier.padding(top = 4.dp).clearAndSetSemantics { },
                rider = CategoryIcon.Shopping.ref, showNames = names,
            )
            if (code != null) DoorCode(code, brown, Modifier.padding(top = 8.dp))
            if (big) Row(Modifier.fillMaxWidth().padding(top = 6.dp), Arrangement.End) { ReceivedButton(reminder, world, struck, enabled) }
        }
    }
}

@Composable
private fun ReceivedButton(reminder: Reminder, world: CardWorld, struck: () -> Float, enabled: Boolean) {
    val haptics = AppTheme.haptics
    val spoken = stringResource(if (reminder.returned) R.string.plan_mark_done_named else R.string.plan_mark_received_named, reminder.title)
    SmallButton(reminder.finishWord(), { if (enabled) { haptics.confirm(); world.onFinish(reminder) } }, Modifier.underStamp(struck), soft = true, spoken = spoken)
}

/** The delivery code. A tap anywhere copies it; a long press shows it large, for the person at the door. */
@Composable
private fun DoorCode(code: String, color: Color, modifier: Modifier) {
    val context = LocalContext.current
    val haptics = AppTheme.haptics
    var copied by remember(code) { mutableStateOf(0) }
    var shown by rememberSaveable(code) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied > 0) {
            delay(1_600)
            copied = 0
        }
    }
    val spoken = stringResource(if (copied > 0) R.string.plan_copied_code else R.string.plan_copy_code, code.toList().joinToString(" "))
    val large = stringResource(R.string.plan_show_code)
    CopyChip(
        code, color, { if (context.copy(code, secret = true)) copied++ },
        modifier.onHold { haptics.hold(); shown = true }.semantics { contentDescription = spoken; onLongClick(large) { shown = true; true } },
        copied = copied > 0, large = true, label = stringResource(DesignR.string.common_delivery_code),
    )
    if (shown) BigCode(code) { shown = false }
}

/** A long press on something that has a tap of its own. The tap does not follow. */
@Composable
private fun Modifier.onHold(onHold: () -> Unit): Modifier {
    val hold by rememberUpdatedState(onHold)
    return pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            // Null = the finger still rests there.
            val lifted = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) { waitForUpOrCancellation(PointerEventPass.Initial); true }
            if (lifted != null) return@awaitEachGesture
            hold()
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                event.changes.forEach { it.consume() }
            } while (event.changes.any { it.pressed })
        }
    }
}
