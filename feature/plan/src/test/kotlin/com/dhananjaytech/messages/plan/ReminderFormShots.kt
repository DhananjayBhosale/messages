package com.dhananjaytech.messages.plan

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.LayoutDirection
import com.dhananjaytech.messages.design.theme.DesignSpec
import com.dhananjaytech.messages.model.ReminderId
import com.dhananjaytech.messages.model.settings.AppSettings
import com.dhananjaytech.messages.model.settings.LockScope
import com.dhananjaytech.messages.testing.intoView
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Test
import org.robolectric.annotation.Config

/** Pictures of the form of a reminder: over the list, as a page, and with its sheets. All windows are in the picture. */
@OptIn(ExperimentalRoborazziApi::class)
class ReminderFormShots : Stage() {
    private fun screen(name: String) {
        rule.waitForIdle()
        captureScreenRoboImage("build/outputs/roborazzi/$name.png")
    }

    private fun sheet(card: String, spec: DesignSpec) {
        val graph = graph()
        show(spec, "Desk lamp", tab = 1) { RemindersScreen(graph, reminders, contentPadding = bars) }
        if (card == "Desk lamp") openLamp() else rule.onNode(hasContentDescription(card) or hasText(card)).performClick()
        await("Save")
    }

    private fun page(spec: DesignSpec, id: String? = null) {
        val graph = graph()
        show(spec, "Save") { if (id == null) ReminderEditScreen(graph, {}, fromMessage = message("m2")) else ReminderEditScreen(graph, {}, reminderId = ReminderId(id)) }
    }

    private fun tap(text: String, waitFor: String) {
        rule.onAllNodes(hasText(text, substring = true)).onLast().performClick()
        await(waitFor)
    }

    private fun parcel(name: String, spec: DesignSpec) { sheet("Desk lamp", spec); screen(name) }
    private fun bill(name: String, spec: DesignSpec) { sheet("Tata Power", spec); screen(name) }
    private fun time(name: String, spec: DesignSpec) { sheet("Desk lamp", spec); tap("7:00", "Done"); screen(name) }

    @Test fun parcelLight() = parcel("form_parcel_light", Light)
    @Test fun parcelDark() = parcel("form_parcel_dark", Dark)
    @Test fun billLight() = bill("form_bill_light", Light)
    @Test fun billDark() = bill("form_bill_dark", Dark)
    @Test fun newLight() { sheet("New reminder", Light); screen("form_new_light") }
    @Test fun newDark() { sheet("New reminder", Dark); screen("form_new_dark") }
    @Test fun timeLight() = time("form_time_light", Light)
    @Test fun timeDark() = time("form_time_dark", Dark)
    @Test fun pageNewLight() { page(Light); screen("form_page_new_light") }
    @Test fun pageNewDark() { page(Dark); screen("form_page_new_dark") }
    @Test fun pageEditLight() { page(Light, "r5"); screen("form_page_edit_light") }
    @Test fun pageEditDark() { page(Dark, "r5"); screen("form_page_edit_dark") }

    /** The sheet behind the row [row], over the form of [card]. */
    private fun choice(name: String, card: String, row: String, spec: DesignSpec, and: () -> Unit = {}) {
        sheet(card, spec)
        open(row)
        and()
        screen(name)
    }
    private fun open(row: String) { rule.onAllNodes(hasText(row) and hasClickAction()).onLast().intoView().performClick(); rule.waitForIdle() }
    private fun press(text: String) { rule.onAllNodes(hasText(text) and hasClickAction()).onLast().performClick(); rule.waitForIdle() }

    @Test fun parcelBlack() = parcel("form_parcel_black", Black)
    @Test fun parcelMoving() = parcel("form_parcel_moving", Moving)
    @Test fun parcelBig() = parcel("form_parcel_big", Big)
    @Test @Config(qualifiers = NARROW) fun parcelNarrow() = parcel("form_parcel_narrow", Light)
    @Test @Config(qualifiers = NARROW) fun billNarrowBig() { page(Big, "r1"); screen("form_bill_narrow_big") }
    @Test fun rightToLeft() {
        val graph = graph()
        show(Light, "Save") { CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) { ReminderEditScreen(graph, {}, reminderId = ReminderId("r1")) } }
        screen("form_page_rtl")
        open("Due")
        screen("form_date_rtl")
    }
    @Test fun moneyLocked() {
        val graph = graph(AppSettings(startDone = true).let { it.copy(lock = it.lock.copy(scope = LockScope.MONEY)) })
        graph.lock.lockNow()
        show(Light, "Save") { ReminderEditScreen(graph, {}, reminderId = ReminderId("r1")) }
        screen("form_page_locked")
    }
    @Test @Config(qualifiers = "hi-rIN-w390dp-h844dp-xhdpi") fun pageHindi() = pageIn("hi")
    @Test @Config(qualifiers = "ta-rIN-w390dp-h844dp-xhdpi") fun pageTamil() = pageIn("ta")
    private fun pageIn(language: String) {
        val graph = graph()
        show(Light, rule.activity.getString(com.dhananjaytech.messages.design.R.string.common_save)) { ReminderEditScreen(graph, {}, reminderId = ReminderId("r1")) }
        screen("form_page_$language")
    }

    @Test fun alertLight() = choice("form_alert_light", "Tata Power", "Alert", Light)
    @Test fun alertDark() = choice("form_alert_dark", "Tata Power", "Alert", Dark)
    @Test fun alertHours() = choice("form_alert_hours", "Desk lamp", "Alert", Light) { press("3 hours before") }
    @Test fun alertBig() { page(Big, "r1"); open("Alert"); screen("form_alert_big") }
    @Test @Config(qualifiers = NARROW) fun alertNarrow() = choice("form_alert_narrow", "Desk lamp", "Alert", Light) { press("1 day before") }
    @Test fun alertTime() = choice("form_alert_time", "Tata Power", "Alert", Light) { press("9:00 AM") }
    @Test fun alertsInFull() = choice("form_alerts_in_full", "Desk lamp", "Alert", Light) { listOf("3 hours before", "1 day before", "3 days before", "7 days before", "Done").forEach(::press) }
    @Test @Config(qualifiers = NARROW) fun alertsInFullNarrow() = choice("form_alerts_in_full_narrow", "Desk lamp", "Alert", Light) { listOf("1 day before", "3 days before", "Done").forEach(::press) }
    @Test fun repeatLight() = choice("form_repeat_light", "Tata Power", "Repeat", Light)
    @Test fun repeatDark() = choice("form_repeat_dark", "Tata Power", "Repeat", Dark)
    @Test fun snoozeLight() = choice("form_snooze_light", "Tata Power", "Snooze", Light)
    @Test fun snoozeDark() = choice("form_snooze_dark", "Tata Power", "Snooze", Dark)
    @Test fun dateLight() = choice("form_date_light", "Desk lamp", "Date", Light)
    @Test fun dateDark() = choice("form_date_dark", "Desk lamp", "Date", Dark)
    @Test @Config(qualifiers = NARROW) fun dateNarrow() = choice("form_date_narrow", "Desk lamp", "Date", Light)
    @Test fun timeBlack() = time("form_time_black", Black)
    @Test fun timeNone() = choice("form_time_none", "Tata Power", "Time", Light)
    @Test fun timeQuick() = choice("form_time_quick", "Desk lamp", "Time", Light) { press("6:00 PM") }
    @Test fun timeBig() = time("form_time_big", Big)
    @Test @Config(qualifiers = NARROW) fun timeNarrow() = time("form_time_narrow", Light)
}

private const val NARROW = "en-rIN-w320dp-h640dp-xhdpi"
