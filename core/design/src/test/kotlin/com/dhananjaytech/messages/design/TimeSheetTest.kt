package com.dhananjaytech.messages.design

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import com.dhananjaytech.messages.design.component.DateSheet
import com.dhananjaytech.messages.design.component.DayTimes
import com.dhananjaytech.messages.design.component.TextAction
import com.dhananjaytech.messages.design.component.TimeSheet
import com.dhananjaytech.messages.design.component.TimeSteps
import com.dhananjaytech.messages.design.theme.AppTheme
import com.dhananjaytech.messages.design.theme.DesignSpec
import com.dhananjaytech.messages.design.theme.MotionLevel
import com.dhananjaytech.messages.design.theme.ThemeMode
import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The sheet of a time: times that people often pick, and arrows that go on counting while a finger rests on them. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "en-rIN-w392dp-h850dp-xhdpi")
class TimeSheetTest {
    @get:Rule val rule = createComposeRule()

    private val spec = DesignSpec(mode = ThemeMode.Light, motion = MotionLevel.Off)
    private var open by mutableStateOf(true)
    private val picked = mutableListOf<LocalTime?>()

    private fun sheet(time: LocalTime?) = rule.setContent { AppTheme(spec) { if (open) TimeSheet("Time", time, "Any time", { picked += it }, { open = false }, false, DayTimes) } }
    private fun plain() = rule.setContent { AppTheme(spec) { if (open) TimeSheet("Alert", LocalTime.of(9, 0), { picked += it }, { open = false }, false, DayTimes) } }

    private fun hour() = rule.onNodeWithContentDescription("Hour").fetchSemanticsNode().config[SemanticsProperties.EditableText].text.toInt()
    private val later get() = rule.onNodeWithContentDescription(LATER)
    private fun done() { rule.onNodeWithText("Done").performClick(); rule.waitForIdle() }

    @Test fun `a quick time and any time`() {
        sheet(LocalTime.of(19, 0))
        listOf("Any time", "9:00 AM", "1:00 PM", "6:00 PM", "9:00 PM").forEach { rule.onNodeWithText(it).assertIsNotSelected() }
        rule.onNodeWithText("6:00 PM").performClick()
        rule.onNodeWithText("6:00 PM").assertIsSelected()
        assertEquals(6, hour())
        rule.onNodeWithText("Any time").performClick()
        rule.onNodeWithText("Any time").assertIsSelected()
        rule.onNodeWithText("6:00 PM").assertIsNotSelected()
        done()
        assertEquals(listOf<LocalTime?>(null), picked)
    }

    @Test fun `without a time any time is chosen until a time is`() {
        sheet(null)
        rule.onNodeWithText("Any time").assertIsSelected()
        later.performClick()
        rule.onNodeWithText("Any time").assertIsNotSelected()
        done()
        assertEquals(listOf<LocalTime?>(LocalTime.of(10, 0)), picked)
    }

    @Test fun `an alert always has a time`() {
        plain()
        rule.onNodeWithText("Any time").assertDoesNotExist()
        rule.onNodeWithText("9:00 AM").assertIsSelected()
        rule.onNodeWithText("9:00 PM").performClick()
        done()
        assertEquals(listOf<LocalTime?>(LocalTime.of(21, 0)), picked)
    }

    @Test fun `a tap is one step, for a finger and for TalkBack`() {
        plain()
        later.performClick()
        assertEquals(10, hour())
        later.performSemanticsAction(SemanticsActions.OnClick)
        rule.waitForIdle()
        assertEquals(11, hour())
    }

    @Test fun `a held arrow goes on counting until the finger leaves`() {
        plain()
        rule.mainClock.autoAdvance = false
        later.performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(300)
        assertEquals("a slow tap is still one step", 9, hour())
        rule.mainClock.advanceTimeBy(700)
        val slow = (hour() - 9 + 12) % 12
        assertTrue("$slow steps in the first second", slow in 2..5)
        later.performTouchInput { up() }
        rule.mainClock.advanceTimeBy(100)
        val stopped = hour()
        assertEquals("the lift adds none", (9 + slow - 1) % 12 + 1, stopped)
        rule.mainClock.advanceTimeBy(2_000)
        assertEquals(stopped, hour())
        later.performTouchInput { down(center); up() }
        rule.mainClock.advanceTimeBy(100)
        assertEquals("the next tap counts again", stopped % 12 + 1, hour())
    }

    @Test fun `a lift in the moment when the hold begins is one step`() {
        var steps = 0
        rule.setContent { AppTheme(spec) { TimeSteps(LocalTime.of(9, 0), { steps++ }, use24Hour = true, holds = true) } }
        rule.mainClock.autoAdvance = false
        for (time in 380L..540L step 4) {
            val before = steps
            later.performTouchInput { down(center) }
            rule.mainClock.advanceTimeBy(time, ignoreFrameDuration = true)
            later.performTouchInput { up() }
            rule.mainClock.advanceTimeBy(1_000)
            assertEquals("lifted after $time ms", before + 1, steps)
        }
    }

    /** Lift and touch can come between two frames, when the phone is busy. */
    @Test fun `a hold right after a tap still counts on`() {
        var steps = 0
        rule.setContent { AppTheme(spec) { TimeSteps(LocalTime.of(9, 0), { steps++ }, use24Hour = true, holds = true) } }
        rule.mainClock.autoAdvance = false
        later.performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(100)
        later.performTouchInput { up(); down(center) }
        assertEquals("the tap", 1, steps)
        rule.mainClock.advanceTimeBy(1_500)
        assertTrue("$steps steps", steps > 3)
        later.performTouchInput { up() }
        rule.mainClock.advanceTimeBy(1_000)
        val stopped = steps
        rule.mainClock.advanceTimeBy(1_000)
        assertEquals(stopped, steps)
    }

    @Test fun `it counts faster after a while`() {
        val steps = mutableListOf<Long>()
        var time by mutableStateOf(LocalTime.of(0, 0))
        rule.setContent { AppTheme(spec) { TimeSteps(time, { time = it; steps += rule.mainClock.currentTime }, use24Hour = true, holds = true) } }
        rule.mainClock.autoAdvance = false
        later.performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(5_000)
        later.performTouchInput { cancel() }
        rule.mainClock.advanceTimeBy(100)
        val count = steps.size
        rule.mainClock.advanceTimeBy(1_000)
        assertEquals("a finger that was taken away stops it", count, steps.size)
        val gaps = steps.zipWithNext { a, b -> b - a }
        assertTrue("$gaps", gaps.first() > gaps.last() && gaps.last() >= 60)
        later.performTouchInput { down(center); up() }
        rule.mainClock.advanceTimeBy(100)
        assertEquals("the next tap counts", count + 1, steps.size)
    }

    @Test fun `elsewhere a held arrow is one step`() {
        var time by mutableStateOf(LocalTime.of(9, 0))
        rule.setContent { AppTheme(spec) { TimeSteps(time, { time = it }, use24Hour = true) } }
        rule.mainClock.autoAdvance = false
        later.performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(3_000)
        later.performTouchInput { up() }
        rule.mainClock.advanceTimeBy(100)
        assertEquals(LocalTime.of(10, 0), time)
    }

    @Test fun `what stands over the calendar moves its day`() {
        var day: LocalDate? = null
        val today = LocalDate.of(2026, 12, 31)
        rule.setContent { AppTheme(spec) { if (open) DateSheet("Date", today, today, { day = it }, { open = false }) { shown, onShow -> TextAction("Next", { onShow(shown.plusDays(1)) }) } } }
        rule.onNodeWithText("Next").performClick()
        rule.onNodeWithText("January 2027").assertExists()
        done()
        assertEquals(LocalDate.of(2027, 1, 1), day)
    }

    private companion object { const val LATER = "Hour up" }
}
