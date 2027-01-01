package com.dhananjaytech.messages.chat

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.hasSetTextAction
import com.dhananjaytech.messages.design.theme.DesignSpec
import com.dhananjaytech.messages.model.AppGraph
import com.dhananjaytech.messages.model.CategoryId
import com.dhananjaytech.messages.model.ConversationId
import com.dhananjaytech.messages.model.MessageId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** "All" of a company: HDFC Bank has a code (t1) and a payment (t3). */
class WholeSenderTest : Stage() {
    private fun count(text: String) = rule.onAllNodes(named(text, true)).fetchSemanticsNodes().size
    private fun AppGraph.unread(id: String) = now(conversations.conversation(ConversationId(id)))!!.unreadCount
    private fun all() { tap("All"); await("DMart"); await("482 916") }

    @Test fun oneListOverTheTabsAndBack() {
        val graph = chat("t1")
        await("482 916")
        rule.waitUntil(10_000) { rule.waitForIdle(); graph.unread("t1") == 0 }
        // The page opens in the tab of the row, as before, and reads nothing of the other tab.
        assertEquals(0, count("DMart"))
        assertTrue(graph.unread("t3") > 0)
        all()
        // Seen is read.
        rule.waitUntil(10_000) { rule.waitForIdle(); graph.unread("t3") == 0 }
        shoot("whole")
        tap("OTP")
        awaitGone("DMart")
        await("482 916")
        all()
        tap("Transactions")
        assertEquals(listOf("chat t3"), opened)
    }

    @Test fun aMessageOfAnotherTabHasItsWholeMenuThere() {
        val graph = chat("t1")
        await("482 916")
        all()
        rule.onAllNodes(named("DMart", true) and tappable).onFirst().performTouchInput { longClick() }
        await("Copy a part")
        tap("Star")
        awaitGone("Copy a part")
        assertTrue(now(graph.messages.message(MessageId("m3")))!!.starred)
        tap("DMart", part = true)
        assertEquals(listOf("message m3"), opened)
    }

    @Test fun theSearchLooksInAllTabs() {
        chat("t1")
        await("482 916")
        all()
        tap("More")
        await("Search in this chat")
        // Nothing there is about the chat of one tab.
        listOf("Archive", "Delete chat", "Mark unread", "Pin", "Mute").forEach { assertEquals(it, 0, count(it)) }
        await("Block")
        tap("Search in this chat")
        rule.onAllNodes(hasSetTextAction()).onFirst().performTextInput("DMART")
        await("1 of 1")
    }

    @Test fun oneTabHasNoAllAndSpamIsNotInIt() {
        val graph = graph()
        runBlocking { graph.conversations.move(setOf(ConversationId("t3")), CategoryId.SPAM, always = false) }
        chat("t1", graph)
        await("482 916")
        await("Spam")
        rule.onAllNodes(named("All")).assertCountEquals(0)
    }

    private fun shot(name: String, spec: DesignSpec) { chat("t3", spec = spec); await("DMart"); all(); shoot("whole$name") }
    @Test fun dark() = shot("_dark", Dark)
    @Test fun big() = shot("_big", Big)
}
