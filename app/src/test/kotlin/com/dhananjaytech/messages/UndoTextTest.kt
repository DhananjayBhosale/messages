package com.dhananjaytech.messages

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import com.dhananjaytech.messages.fake.FakeAppGraph
import com.dhananjaytech.messages.model.ConversationAction
import com.dhananjaytech.messages.model.ConversationFilter
import com.dhananjaytech.messages.model.ConversationId
import com.dhananjaytech.messages.model.DeepLink
import com.dhananjaytech.messages.model.MessageAction
import com.dhananjaytech.messages.model.ReminderFilter
import com.dhananjaytech.messages.model.SendRequest
import com.dhananjaytech.messages.model.SimId
import com.dhananjaytech.messages.model.UndoKind
import com.dhananjaytech.messages.model.settings.AppSettings
import com.dhananjaytech.messages.testing.DrainedLooper
import com.dhananjaytech.messages.testing.PHONE
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The bar with Undo names what the user did, not the opposite of it. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = PHONE, application = Application::class)
class UndoTextTest {
    @get:Rule(order = 0) val drained = DrainedLooper()
    @get:Rule(order = 1) val rule = createComposeRule()

    private val graph = FakeAppGraph(CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate), settings = AppSettings(startDone = true))
    private fun chats(count: Int) = runBlocking { graph.conversations.top(ConversationFilter(), 50).first() }.take(count).mapTo(HashSet()) { it.id }

    private fun says(text: String) {
        rule.waitUntil(10_000) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText(text).assertIsDisplayed()
    }

    /** [first] and its [text], then the opposite and [then]: of one chat and of two. */
    private fun both(first: ConversationAction, text: String, texts: String, opposite: ConversationAction, then: String, thens: String) {
        rule.setContent { MessagesApp(graph, null) {} }
        for ((count, words) in listOf(1 to (text to then), 2 to (texts to thens))) {
            val ids = chats(count)
            runBlocking { graph.conversations.apply(ids, first) }
            says(words.first)
            runBlocking { graph.conversations.apply(ids, opposite) }
            says(words.second)
        }
    }

    @Test fun restore() = both(ConversationAction.DELETE, "Deleted", "2 deleted", ConversationAction.RESTORE, "Restored", "2 restored")
    @Test fun unarchive() = both(ConversationAction.ARCHIVE, "Archived", "2 archived", ConversationAction.UNARCHIVE, "Unarchived", "2 unarchived")
    @Test fun markUnread() = both(ConversationAction.MARK_READ, "Marked as read", "2 marked as read", ConversationAction.MARK_UNREAD, "Marked as unread", "2 marked as unread")
    @Test fun notSpam() = both(ConversationAction.SPAM, "Moved to Spam", "2 moved to Spam", ConversationAction.NOT_SPAM, "Not spam", "2 not spam")
    @Test fun unblock() = both(ConversationAction.BLOCK, "Blocked", "2 blocked", ConversationAction.UNBLOCK, "Unblocked", "2 unblocked")

    @Test fun oneMessage() {
        rule.setContent { MessagesApp(graph, null) {} }
        val id = runBlocking { graph.conversations.top(ConversationFilter(), 1).first() }.first().last!!.id
        runBlocking { graph.messages.apply(setOf(id), MessageAction.DELETE) }
        says("Deleted")
        runBlocking { graph.messages.apply(setOf(id), MessageAction.RESTORE) }
        says("Restored")
        runBlocking { graph.messages.apply(setOf(id), MessageAction.STAR) }
        runBlocking { graph.messages.apply(setOf(id), MessageAction.UNSTAR) }
        says("Star removed")
    }

    /** A chat has its Undo under the message. The bar comes when the chat is left in time. */
    @Test fun theBarStaysAwayWhileAScreenHasItsOwn() {
        rule.setContent { MessagesApp(graph, null) {} }
        held()
        says("Sending…")
        graph.undo.showsItself(ConversationId("t2"), true)
        rule.waitUntil(10_000) { rule.onAllNodesWithText("Sending…").fetchSemanticsNodes().isEmpty() }
        // The page of another chat comes and goes.
        graph.undo.showsItself(ConversationId("t3"), true)
        graph.undo.showsItself(ConversationId("t3"), false)
        assertEquals(true, graph.undo.pending.value?.shownByScreen)
        graph.undo.showsItself(ConversationId("t2"), false)
        says("Sending…")
    }

    /** Another chat does not show the message that waits, so there the bar stands. */
    @Test fun aSendCanBeUndoneFromAnotherChat() {
        rule.setContent { MessagesApp(graph, DeepLink.Chat(ConversationId("t3"))) {} }
        rule.waitForIdle()
        held()
        says("Sending…")
    }

    /** "Undo" under the message is the same as in the bar: nothing is left to undo. */
    @Test fun aCancelledSendLeavesNoBar() {
        rule.setContent { MessagesApp(graph, null) {} }
        val id = held()
        says("Sending…")
        runBlocking { graph.composer.cancel(id) }
        assertEquals(null, graph.undo.pending.value)
        rule.waitUntil(5_000) { rule.onAllNodesWithText("Sending…").fetchSemanticsNodes().isEmpty() }
    }

    private fun held() = runBlocking {
        graph.settings.update { it.copy(sending = it.sending.copy(delaySeconds = 10)) }
        graph.composer.send(SendRequest(ConversationId("t2"), "On my way", SimId(1)))
    }

    /** "Not done", "Not paid" and Undo in the list of done ones. */
    @Test fun aReminderThatIsNotDone() {
        rule.setContent { MessagesApp(graph, null) {} }
        val id = runBlocking { graph.reminders.reminders(ReminderFilter.UPCOMING).first() }.first().id
        runBlocking { graph.reminders.setDone(id, true) }
        says("Reminder done")
        runBlocking { graph.reminders.setDone(id, false) }
        says("Reminder not done")
    }
}
