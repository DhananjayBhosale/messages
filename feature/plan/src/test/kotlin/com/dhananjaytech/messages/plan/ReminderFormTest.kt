package com.dhananjaytech.messages.plan

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import com.dhananjaytech.messages.design.R as DesignR
import com.dhananjaytech.messages.design.theme.AppTheme
import com.dhananjaytech.messages.design.theme.DesignSpec
import com.dhananjaytech.messages.fake.FakeData
import com.dhananjaytech.messages.model.AppGraph
import com.dhananjaytech.messages.model.AppClock
import com.dhananjaytech.messages.model.Reminder
import com.dhananjaytech.messages.model.ReminderAlert
import com.dhananjaytech.messages.model.ReminderId
import com.dhananjaytech.messages.model.Repeat
import com.dhananjaytech.messages.model.settings.AppSettings
import com.dhananjaytech.messages.model.settings.LockScope
import com.dhananjaytech.messages.plan.edit.EditForm
import com.dhananjaytech.messages.plan.edit.EditStart
import com.dhananjaytech.messages.testing.assertSizes
import com.dhananjaytech.messages.testing.intoView
import java.time.ZoneId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config

/** The form of a reminder: a row for each thing, and a sheet behind each row. */
class ReminderFormTest : Stage() {
    private val zone = ZoneId.of("Asia/Kolkata")
    private fun AppGraph.get(id: String): Reminder? = runBlocking { reminders.reminder(ReminderId(id)).first() }

    private fun open(id: String, graph: AppGraph = graph(), spec: DesignSpec = Light): AppGraph {
        show(spec, "Save") { ReminderEditScreen(graph, {}, reminderId = ReminderId(id)) }
        return graph
    }

    /** What TalkBack reads of the row: its name and its value. */
    private fun value(name: String): String = rule.onNode(row(name)).fetchSemanticsNode().config[SemanticsProperties.Text].drop(1).joinToString { it.text }.replace('\u00a0', ' ')
    private fun row(name: String) = SemanticsMatcher("the row $name") { node -> (node.config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text == name) && node.config.contains(SemanticsActions.OnClick) }
    private fun tapRow(name: String) { rule.onNode(row(name)).performClick(); rule.waitForIdle() }
    /** The one that is on top: a row behind the sheet can have the same words. */
    private fun top(text: String): SemanticsNodeInteraction = rule.onAllNodes(hasText(text) and hasClickAction()).onLast()
    private fun tap(text: String) { top(text).performClick(); rule.waitForIdle() }
    private fun save() { tap("Save"); rule.waitForIdle() }
    /** Back, a tap outside or a drag down. */
    private fun dismiss() { rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss)).onLast().performSemanticsAction(SemanticsActions.Dismiss); rule.waitForIdle() }
    private fun gone(text: String) = rule.onNodeWithText(text).assertDoesNotExist()

    // ---- The rows

    @Test fun aBillAndAParcelSayWhatIsSet() {
        open("r1")
        assertEquals(listOf("Mon, 28 Dec", "Any time", "1 day before, 9:00 AM", "Monthly", "Off"), listOf("Due", "Time", "Alert", "Repeat", "Snooze").map(::value))
        rule.onNodeWithContentDescription("Amount").assertIsDisplayed()
        rule.onNodeWithText("Ignore").assertIsDisplayed()
    }

    @Test fun aNewOneHasNoSnoozeAndNoIgnore() {
        val graph = graph()
        show(waitFor = "Save") { ReminderEditScreen(graph, {}) }
        assertEquals("On the day, 9:00 AM", value("Alert"))
        listOf("Snooze", "Ignore").forEach(::gone)
        rule.onNodeWithContentDescription("Delete").assertDoesNotExist()
        rule.onNodeWithText("Save").assertIsNotEnabled()
        // The date is called Due as soon as there is an amount.
        rule.onNodeWithContentDescription("Amount").performTextReplacement("450")
        assertEquals("Sat, 26 Dec", value("Due"))
    }

    /** Back right after the tap on a row comes before the window of its sheet has the keys. It closes the sheet, not the form with what was typed. */
    @Test fun anEarlyBackClosesTheSheetAndNotTheForm() {
        var keys: OnBackPressedDispatcher? = null
        var left = false
        val graph = graph()
        show(waitFor = "Save") {
            keys = LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            BackHandler { left = true }
            ReminderEditScreen(graph, {})
        }
        rule.onNodeWithContentDescription("Title").performTextReplacement("Call the plumber")
        for (row in listOf("Date", "Alert")) {
            tapRow(row)
            rule.runOnUiThread { keys!!.onBackPressed() }
            rule.waitForIdle()
            assertFalse("$row: the form was left", left)
            rule.onNodeWithText("Call the plumber").assertIsDisplayed()
        }
        rule.runOnUiThread { keys!!.onBackPressed() }
        rule.runOnIdle { assertTrue("without a sheet Back leaves the form", left) }
    }

    @Test fun aWrongAmountCannotBeSaved() {
        open("r1")
        rule.onNodeWithContentDescription("Amount").performTextReplacement("0")
        rule.waitForIdle()
        rule.onNodeWithText("Save").assertIsNotEnabled()
    }

    @Test fun anAmountStaysCoveredWhileMoneyIsLocked() {
        val graph = graph(AppSettings(startDone = true).let { it.copy(lock = it.lock.copy(scope = LockScope.MONEY)) })
        graph.lock.lockNow()
        open("r1", graph)
        rule.onNodeWithContentDescription("Unlock Money").assertIsDisplayed()
        assertFalse("2084" in spoken() || "2,084" in spoken())
        assertEquals("the rows are there", "Mon, 28 Dec", value("Due"))
    }

    // ---- Alert

    @Test fun severalAlertsAreTickedAndSaidInFull() {
        val graph = open("r1")
        tapRow("Alert")
        listOf("1 hour before", "3 hours before").forEach(::gone)
        top("1 day before").assertIsOn()
        tap("3 days before")
        top("3 days before").assertIsOn()
        rule.onNodeWithText("Done").assertIsDisplayed()
        tap("Done")
        assertEquals("1 day before, 3 days before, 9:00 AM", value("Alert"))
        save()
        assertEquals(listOf(1 to 540, 3 to 540), graph.get("r1")!!.alerts.map { it.daysBefore to it.minuteOfDay })
    }

    /** The app itself rings the evening before a journey and in the morning of the day. */
    @Test fun alertsAtTwoTimesSayBoth() {
        val graph = graph()
        val two = listOf(ReminderAlert(1, 18 * 60, automatic = true), ReminderAlert(0, 7 * 60, automatic = true))
        runBlocking { graph.reminders.save(graph.get("r1")!!.copy(alerts = two)) }
        open("r1", graph)
        assertEquals("On the day 7:00 AM, 1 day before 6:00 PM", value("Alert"))
        tapRow("Alert")
        rule.onNodeWithContentDescription("Alert, 7:00 AM, 6:00 PM").performClick()
        rule.waitForIdle()
        tap("9:00 PM")
        rule.onAllNodes(hasText("Done")).onLast().performClick()
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Alert, 9:00 PM").assertIsDisplayed()
        tap("Done")
        assertEquals("On the day, 1 day before, 9:00 PM", value("Alert"))
    }

    @Test fun allDayAlertsShareOneTime() {
        val graph = open("r1")
        tapRow("Alert")
        tap("7 days before")
        rule.onNodeWithContentDescription("Alert, 9:00 AM").performClick()
        rule.waitForIdle()
        rule.onNode(hasText("Any time") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected)).assertDoesNotExist()
        tap("6:00 PM")
        rule.onAllNodes(hasText("Done")).onLast().performClick()
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Alert, 6:00 PM").assertIsDisplayed()
        tap("1 day before")
        tap("7 days before")
        rule.onNodeWithContentDescription("Alert, 9:00 AM").assertDoesNotExist()
        rule.onNodeWithContentDescription("Alert, 6:00 PM").assertDoesNotExist()
        tap("On the day")
        tap("Done")
        assertEquals("On the day, 9:00 AM", value("Alert"))
        save()
        assertEquals(listOf(ReminderAlert(0, 540)), graph.get("r1")!!.alerts.map { it.copy(automatic = false) })
    }

    @Test fun withATimeThereAreHoursToo() {
        val graph = open("r6")
        assertEquals("None", value("Alert"))
        tapRow("Alert")
        top("3 hours before").assertIsOff()
        rule.onNodeWithContentDescription("Alert, 9:00 AM").assertDoesNotExist()
        tap("3 hours before")
        tap("Done")
        assertEquals("the hours count from the time", "3 hours before", value("Alert"))
        // Without a time they mean nothing, and are not saved.
        tapRow("Time")
        tap("Any time")
        tap("Done")
        assertEquals("None", value("Alert"))
        save()
        assertEquals(emptyList<ReminderAlert>(), graph.get("r6")!!.alerts)
    }

    @Test fun anUnusualAlertCanBeTickedAgain() {
        val bill = FakeData.reminders.first { it.id.value == "r1" }.copy(at = time(28, 18), allDay = false, edited = true, alerts = listOf(ReminderAlert(2, 600), ReminderAlert(0, 1080, minutesBefore = 90)))
        val form = EditForm(EditStart(bill, false), zone)
        assertEquals(listOf(0, 1, 2, 3, 7) to listOf(60, 90, 180), form.dayChoices to form.hourChoices)
        assertEquals(2, form.alertCount)
        form.toggleAlert(2)
        form.toggleEarly(90)
        assertEquals(listOf(0, 1, 2, 3, 7) to listOf(60, 90, 180), form.dayChoices to form.hourChoices)
        assertEquals(0, form.alertCount)
        form.toggleEarly(60)
        form.chooseTime(null)
        assertEquals(emptyList<Int>() to 0, form.hourChoices to form.alertCount)
    }

    // ---- Repeat and Snooze

    @Test fun repeatClosesAtTheTap() {
        val graph = open("r6")
        tapRow("Repeat")
        top("Never").assertIsSelected()
        tap("Every 84 days")
        gone("Yearly")
        assertEquals("Every 84 days", value("Repeat"))
        save()
        assertEquals(Repeat.EVERY_84_DAYS, graph.get("r6")!!.repeat)
    }

    @Test fun anHourCountsFromTheTap() {
        val fake = graph()
        var now = fake.clock.now()
        open("r1", object : AppGraph by fake { override val clock = object : AppClock by fake.clock { override fun now() = now } })
        tapRow("Snooze")
        top("Off").assertIsSelected()
        now += 25 * 60_000
        tap("1 hour")
        gone("Next week")
        assertTrue(value("Snooze").startsWith("Today, "))
        save()
        assertEquals(now + 3_600_000, fake.get("r1")!!.snoozedUntil)
        assertFalse("a snooze is no edit", fake.get("r1")!!.edited)
    }

    @Test fun snoozeCanBeOffAgain() {
        val graph = graph()
        runBlocking { graph.reminders.snooze(ReminderId("r1"), time(26, 18)) }
        open("r1", graph)
        assertEquals("Tomorrow, 6:00 PM", value("Snooze"))
        tapRow("Snooze")
        top("Tomorrow, 6:00 PM").assertIsSelected()
        tap("Off")
        assertEquals("Off", value("Snooze"))
        save()
        assertNull(graph.get("r1")!!.snoozedUntil)
    }

    /** The reminder rang again long ago. "Other time" starts from now, not from a time that is over. */
    @Test fun anotherTimeAfterAnOldSnoozeStartsFromNow() {
        val graph = graph()
        runBlocking { graph.reminders.snooze(ReminderId("r1"), time(24, 18)) }
        open("r1", graph)
        assertEquals("Off", value("Snooze"))
        tapRow("Snooze")
        tap("Other time")
        await("Snooze until", substring = true)
        rule.onNodeWithText("Snooze until", substring = true).performClick()
        rule.waitForIdle()
        save()
        assertTrue(graph.get("r1")!!.snoozedUntil!! > graph.clock.now())
    }

    // ---- Time and Date

    @Test fun anyTimeTakesTheTimeAway() {
        val graph = open("r6")
        tapRow("Time")
        tap("Any time")
        top("Any time").assertIsSelected()
        tap("Done")
        assertEquals("Any time", value("Time"))
        save()
        assertTrue(graph.get("r6")!!.allDay)
    }

    @Test fun aQuickTimeIsTwoTaps() {
        val graph = open("r1")
        tapRow("Time")
        top("Any time").assertIsSelected()
        tap("1:00 PM")
        tap("Done")
        assertEquals("1:00 PM", value("Time"))
        assertEquals("the alert that rang at the time of the reminder goes with it", "1 day before, 1:00 PM", value("Alert"))
        save()
        assertEquals(time(28, 13), graph.get("r1")!!.at)
    }

    @Test fun leavingTheTimeSheetChangesNothing() {
        open("r6")
        tapRow("Time")
        tap("9:00 AM")
        dismiss()
        assertEquals("7:00 PM", value("Time"))
    }

    @Test fun theArrowsMoveTheChosenDayOfTheCalendar() {
        val graph = open("r6")
        tapRow("Date")
        rule.onNode(hasContentDescription("25 December", substring = true)).assertIsSelected()
        repeat(7) { rule.onNodeWithContentDescription("One day later").performClick(); rule.waitForIdle() }
        rule.onNodeWithText("January 2027").assertIsDisplayed()
        rule.onNodeWithContentDescription("One day earlier").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("December 2026").assertIsDisplayed()
        rule.onNode(hasContentDescription("31 December", substring = true)).assertIsSelected()
        tap("Done")
        save()
        assertEquals(time(31, 19), graph.get("r6")!!.at)
    }

    // ---- State, TalkBack, sizes

    @Test fun aSheetAndItsTicksLiveThroughARotation() {
        val graph = graph()
        val restore = StateRestorationTester(rule)
        restore.setContent { AppTheme(Light) { ReminderEditScreen(graph, {}, reminderId = ReminderId("r1")) } }
        await("Save")
        rule.onNodeWithContentDescription("Title").performTextReplacement("Power")
        tapRow("Alert")
        tap("3 days before")
        restore.emulateSavedInstanceStateRestore()
        await("Done")
        top("3 days before").assertIsOn()
        tap("Done")
        assertEquals("1 day before, 3 days before, 9:00 AM", value("Alert"))
        assertTrue("Power" in spoken())
    }

    @Test fun ticksAreCheckboxesAndChoicesAreRadioButtons() {
        open("r1")
        tapRow("Alert")
        with(top("1 day before").fetchSemanticsNode().config) {
            assertEquals(Role.Checkbox to ToggleableState.On, get(SemanticsProperties.Role) to get(SemanticsProperties.ToggleableState))
        }
        tap("Done")
        tapRow("Repeat")
        with(top("Yearly").fetchSemanticsNode().config) { assertEquals(Role.RadioButton to false, get(SemanticsProperties.Role) to get(SemanticsProperties.Selected)) }
    }

    private fun word(id: Int) = rule.activity.getString(id)

    /** The form and each of its sheets: nothing is cut, no word breaks, a finger hits everything. */
    private fun fits(spec: DesignSpec, id: String = "r1") {
        val graph = graph()
        val bill = graph.get(id)!!
        runBlocking { graph.reminders.save(bill.copy(at = time(28, 18), allDay = false, edited = true, alerts = listOf(ReminderAlert(1, 540), ReminderAlert(3, 540), ReminderAlert(0, 1080, minutesBefore = 180)))) }
        show(spec, word(DesignR.string.common_save)) { ReminderEditScreen(graph, {}, reminderId = ReminderId(id)) }
        // The day of a month is as wide as a seventh of the page, and the number of a clock lies between its two arrows.
        val small = setOf("2026") + listOf(DesignR.string.design_hour, DesignR.string.design_minute).map { "\"${word(it)}\"" }
        fun look(name: String) {
            rule.waitForIdle()
            assertEquals(name, emptyList<String>(), brokenWords())
            assertEquals(name, emptyList<String>(), cutTexts())
            rule.assertSizes(except = small)
        }
        look("form")
        listOf(DesignR.string.common_due, DesignR.string.common_time, R.string.plan_alert, R.string.plan_repeat, R.string.plan_snooze).forEach { name ->
            rule.onNode(row(word(name))).intoView().performClick()
            look(word(name))
            dismiss()
        }
    }

    @Test fun normal() = fits(Light)
    @Test fun big() = fits(Big)
    @Test @Config(qualifiers = "en-rIN-w320dp-h640dp-xhdpi") fun narrow() = fits(Light)
    @Test @Config(qualifiers = "en-rIN-w320dp-h640dp-xhdpi") fun narrowAndBig() = fits(Big)
    @Test @Config(qualifiers = "hi-rIN-w360dp-h780dp-xhdpi") fun hindi() = fits(Light)
    @Test @Config(qualifiers = "mr-rIN-w360dp-h780dp-xhdpi") fun marathi() = fits(Light)
    @Test @Config(qualifiers = "gu-rIN-w360dp-h780dp-xhdpi") fun gujarati() = fits(Light)
    @Test @Config(qualifiers = "ta-rIN-w360dp-h780dp-xhdpi") fun tamil() = fits(Light)
    @Test @Config(qualifiers = "te-rIN-w360dp-h780dp-xhdpi") fun telugu() = fits(Light)
    @Test @Config(qualifiers = "bn-rIN-w360dp-h780dp-xhdpi") fun bengali() = fits(Light)
    @Test @Config(qualifiers = "kn-rIN-w360dp-h780dp-xhdpi") fun kannada() = fits(Light)
    @Test @Config(qualifiers = "ml-rIN-w360dp-h780dp-xhdpi") fun malayalam() = fits(Light)
    @Test @Config(qualifiers = "pa-rIN-w360dp-h780dp-xhdpi") fun punjabi() = fits(Light)
}
