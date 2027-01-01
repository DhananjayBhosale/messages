package com.dhananjaytech.messages.chat

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import com.dhananjaytech.messages.design.theme.DesignSpec
import com.dhananjaytech.messages.model.AppGraph
import com.dhananjaytech.messages.model.MessageId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config

/** One finger holds a message, slides on to the menu and chooses by lifting. */
class HoldSlideTest : Stage() {
    private val root get() = rule.onAllNodes(isRoot()).onFirst()
    private fun entry(text: String) = rule.onAllNodes(named(text) and tappable).onLast().fetchSemanticsNode().boundsInRoot.center
    private fun isOpen() = rule.onAllNodes(named("Copy a part")).fetchSemanticsNodes().isNotEmpty()

    /** The finger is still down when the menu is there. */
    private fun hold(text: String): Offset {
        await(text)
        val at = rule.onAllNodes(named(text, true) and tappable).onFirst().fetchSemanticsNode().boundsInRoot.center
        root.performTouchInput { down(at); advanceEventTime(900); move() }
        await("Copy a part")
        rule.waitForIdle()
        return at
    }
    private fun slide(to: Offset) { root.performTouchInput { moveTo(to) }; rule.waitForIdle() }
    private fun lift() { root.performTouchInput { up() }; rule.waitForIdle() }
    /** The star of "Best news". */
    private fun AppGraph.starred() = now(messages.message(MessageId("m2d")))!!.starred

    private fun choosesByLifting(spec: DesignSpec) {
        val graph = chat("t2", spec = spec)
        hold("Best news")
        slide(entry("Forward"))
        slide(entry("Star"))
        assertFalse(graph.starred())
        lift()
        awaitGone("Copy a part")
        assertTrue(graph.starred())
    }

    @Test fun liftingOnAnEntryDoesIt() = choosesByLifting(Light)
    @Test fun liftingOnAnEntryDoesItWithMotion() = choosesByLifting(Moving)
    @Test @Config(qualifiers = "en-rIN-w800dp-h390dp-land-xhdpi") fun theLowWindowHasTheSameWay() = choosesByLifting(Light)

    @Test fun aRestingFingerChoosesNothing() {
        chat("t2")
        hold("Best news")
        lift()
        assertTrue(isOpen())
        // A tap chooses as before.
        tap("Copy")
        awaitGone("Copy a part")
        assertTrue(clip().orEmpty().contains("Best news"))
    }

    /** On a low window the menu opens under the finger. A finger that only trembles chooses nothing there. */
    @Test @Config(qualifiers = "en-rIN-w390dp-h500dp-xhdpi") fun anEntryThatOpensUnderTheFingerIsNotChosen() {
        val graph = chat("t2")
        val at = hold("Best news")
        val rows = listOf("Copy", "Copy a part", "Star", "Forward", "Remind me", "Select").mapNotNull { name ->
            rule.onAllNodes(named(name) and tappable).fetchSemanticsNodes().lastOrNull()?.boundsInRoot
        }
        assertTrue("$at in $rows", rows.any { it.contains(at) })
        slide(at + Offset(20f, 20f))
        lift()
        assertTrue(isOpen())
        assertFalse(graph.starred())
        assertNull(clip())
    }

    @Test fun liftingAwayFromTheMenuLeavesItOpen() {
        chat("t2")
        val at = hold("Best news")
        slide(entry("Forward"))
        slide(Offset(at.x, 4f))
        lift()
        assertTrue(isOpen())
    }

    @Test fun aTouchThatTheSystemTakesAwayChoosesNothing() {
        chat("t2")
        hold("Best news")
        slide(entry("Forward"))
        root.performTouchInput { cancel() }
        rule.waitForIdle()
        assertTrue(isOpen())
    }

    @Test fun talkBackOpensTheMenuWithoutAFinger() {
        chat("t2")
        await("Best news")
        rule.onAllNodes(named("Best news", true) and tappable).onFirst().performSemanticsAction(SemanticsActions.OnLongClick)
        await("Copy a part")
        tap("Star")
        awaitGone("Copy a part")
    }

    /** A company's card is held in the same way. */
    @Test fun aCardHasTheSameWay() {
        chat("t4")
        await("Tata Power")
        val at = rule.onAllNodes(tappable and SemanticsMatcher.keyIsDefined(SemanticsActions.OnLongClick)).onLast().fetchSemanticsNode().boundsInRoot.center
        root.performTouchInput { down(at); advanceEventTime(900); move() }
        await("Copy a part")
        slide(entry("Details"))
        lift()
        assertEquals(1, opened.count { it.startsWith("message ") })
    }

    private fun shot(name: String, spec: DesignSpec) {
        chat("t2", spec = spec)
        hold("Best news")
        slide(entry("Star"))
        shoot("hold_slide$name")
        lift()
        rule.onAllNodes(named("Copy a part")).assertCountEquals(0)
    }

    @Test fun picture() = shot("", Light)
    @Test fun pictureDark() = shot("_dark", Dark)
    @Test fun pictureBig() = shot("_big", Big)
}
