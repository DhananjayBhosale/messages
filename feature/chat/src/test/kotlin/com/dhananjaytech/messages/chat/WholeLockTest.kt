package com.dhananjaytech.messages.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.paging.PagingData
import com.dhananjaytech.messages.chat.common.LocalSpeaker
import com.dhananjaytech.messages.chat.common.Speaker
import com.dhananjaytech.messages.design.theme.AppTheme
import com.dhananjaytech.messages.fake.FakeAppGraph
import com.dhananjaytech.messages.model.AppGraph
import com.dhananjaytech.messages.model.ConversationId
import com.dhananjaytech.messages.model.Message
import com.dhananjaytech.messages.model.MessageId
import com.dhananjaytech.messages.model.MessageRepository
import com.dhananjaytech.messages.model.SearchQuery
import com.dhananjaytech.messages.model.SearchRepository
import com.dhananjaytech.messages.model.settings.LockScope
import com.dhananjaytech.messages.model.settings.LockSettings
import java.util.Locale
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.take
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** "All" of HDFC Bank, opened from its payments (t3). The chat with its codes (t1) has a lock of its own, and that closes. */
class WholeLockTest : Stage() {
    private val secrets = listOf("482 916", "482916", "2,499", "MYNTRA", "Myntra")
    private val code = MessageId("m1")
    private val graph by lazy { graph(Proto.copy(lock = LockSettings(chats = setOf(ConversationId("t1"))).with(LockScope.CHOSEN_CHATS, true))) }

    /** A store that is slow to answer after the lock has closed: the pages and the count that are there stay as they are. */
    private class Slow(fake: FakeAppGraph) : AppGraph by fake {
        override val messages = object : MessageRepository by fake.messages {
            override fun ofSender(conversationId: ConversationId): Flow<PagingData<Message>> = fake.messages.ofSender(conversationId).take(1)
        }
        override val search = object : SearchRepository by fake.search {
            override fun count(query: SearchQuery): Flow<Int> = fake.search.count(query).take(1)
        }
    }

    private fun page(on: AppGraph = graph): @Composable () -> Unit = { AppTheme(Light) { Box(Modifier.fillMaxSize()) { ChatScreen(on, ConversationId("t3"), nav) } } }
    private fun all() { await("DMart"); await("All", part = false); tap("All"); await("482 916") }
    private fun open(on: AppGraph = graph) { rule.setContent(page(on)); all() }

    private fun hold(text: String) {
        rule.onAllNodes(named(text, true) and tappable).onFirst().performTouchInput { longClick() }
        await("Copy a part")
    }
    private fun select() { hold("482 916"); tap("Select"); await("1 selected") }

    private fun count(text: String) = rule.onAllNodes(named(text, true)).fetchSemanticsNodes().size
    private fun quiet(at: String) = everything().let { all -> secrets.forEach { assertFalse("$at: \"$it\" is there", all.contains(it)) } }
    private fun frame() {
        rule.mainClock.advanceTimeByFrame()
        rule.waitForIdle()
    }
    /** From the first frame after the lock on, nothing of the code is there. */
    private fun close() {
        rule.mainClock.autoAdvance = false
        graph.lock.lockNow()
        frame()
        repeat(5) { quiet("frame $it"); frame() }
        assertEquals("a window is still open", 1, rule.onAllNodes(isRoot()).fetchSemanticsNodes().size)
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        quiet("at rest")
    }
    private fun unlock() { graph.lock.unlock(LockScope.CHOSEN_CHATS); await("482 916") }

    /** What a tap on [text] does, for a tap that comes when the lock has closed and nothing is drawn since. */
    private fun late(text: String): () -> Unit {
        val action = rule.onAllNodes(named(text) and tappable).onLast().fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        return { rule.runOnUiThread { action() } }
    }
    private fun closeUnder(tap: () -> Unit) {
        rule.mainClock.autoAdvance = false
        graph.lock.lockNow()
        tap()
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        assertNull("copied", clip())
        val message = now(graph.messages.message(code))
        assertNotNull("deleted", message)
        assertNull("in the bin", message!!.binnedAt)
        assertFalse("starred", message.starred)
        assertTrue(opened.toString(), opened.isEmpty())
        quiet("after the tap")
    }

    // ---------- the list ----------

    @Test fun theListLosesTheLockedMessagesAndKeepsTheOthers() {
        open()
        close()
        await("DMart")
        unlock()
    }

    @Test fun pagesThatAreLoadedAlreadyShowNothingOfThem() {
        open(Slow(graph))
        close()
        // Back in its own tab the chat is there.
        tap("Transactions")
        await("DMart")
        quiet("the own tab")
    }

    // ---------- the selection ----------

    @Test fun theSelectionLosesTheLockedMessage() {
        open()
        select()
        tap("to DMART", part = true)
        await("2 selected")
        close()
        await("1 selected")
        tap("Copy text")
        assertTrue(clip().orEmpty(), clip().orEmpty().contains("DMART") && secrets.none { it in clip().orEmpty() })
        unlock()
        assertEquals(0, count("selected"))
    }

    @Test fun aSelectionOfOnlyLockedMessagesEndsAndDoesNotComeBack() {
        open()
        select()
        close()
        assertEquals(0, count("selected"))
        unlock()
        assertEquals(0, count("selected"))
    }

    @Test fun theSelectionDoesNotComeBackWithARotation() {
        val page = page(Slow(graph))
        var there by mutableStateOf(true)
        rule.setContent {
            val saved = rememberSaveableStateHolder()
            if (there) saved.SaveableStateProvider("page") { page() }
        }
        all()
        select()
        // The page goes, with its model kept, and is made again.
        there = false
        rule.waitForIdle()
        graph.lock.lockNow()
        rule.mainClock.autoAdvance = false
        there = true
        frame()
        repeat(5) { quiet("made again, frame $it"); frame() }
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        quiet("made again")
        assertEquals(0, count("selected"))
    }

    @Test fun theAppComesBackLocked() {
        val owner = object : LifecycleOwner { override val lifecycle = LifecycleRegistry.createUnsafe(this) }
        owner.lifecycle.currentState = Lifecycle.State.RESUMED
        val page = page(Slow(graph))
        rule.setContent { CompositionLocalProvider(LocalLifecycleOwner provides owner) { page() } }
        all()
        select()
        rule.runOnIdle { owner.lifecycle.currentState = Lifecycle.State.CREATED }
        graph.lock.lockNow()
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        rule.runOnIdle { owner.lifecycle.currentState = Lifecycle.State.RESUMED }
        repeat(5) { quiet("back, frame $it"); frame() }
        assertEquals(0, count("selected"))
    }

    // ---------- what lies over it ----------

    private fun closesOver(what: String, more: () -> Unit) {
        open()
        hold("482 916")
        more()
        await(what)
        close()
        assertEquals(0, count(what))
        unlock()
        assertEquals("it came back", 0, count(what))
    }

    @Test fun theMenuCloses() = closesOver("Copy a part") {}
    @Test fun copyAPartCloses() = closesOver("Copy a part") { tap("Copy a part"); rule.waitUntil(6_000) { rule.onAllNodes(isRoot()).fetchSemanticsNodes().size > 1 } }
    @Test fun forwardCloses() = closesOver("Forward to") { tap("Forward") }
    @Test fun remindMeCloses() = closesOver("Previous month") { tap("Remind me") }

    @Test fun readingAloudStops() {
        val voice = object : Speaker {
            override var speaks by mutableStateOf(false)
            override fun say(text: String, language: Locale, onNoVoice: () -> Unit) { speaks = true }
            override fun stop() { speaks = false }
        }
        val page = page()
        rule.setContent { CompositionLocalProvider(LocalSpeaker provides voice) { page() } }
        all()
        hold("482 916")
        tap("Read aloud")
        assertTrue(voice.speaks)
        close()
        assertFalse(voice.speaks)
    }

    // ---------- a tap in the moment that the lock closes ----------

    @Test fun aLateCopyOfTheSelection() { open(); select(); closeUnder(late("Copy text")) }
    @Test fun aLateDeleteOfTheSelection() { open(); select(); closeUnder(late("Delete")) }
    @Test fun aLateForwardOfTheSelection() { open(); select(); closeUnder(late("Forward")); assertEquals(0, count("Forward to")) }
    @Test fun aLateCopyInTheMenu() { open(); hold("482 916"); closeUnder(late("Copy code")) }
    @Test fun aLateDeleteInTheMenu() { open(); hold("482 916"); closeUnder(late("Delete")) }
    @Test fun aLateStarInTheMenu() { open(); hold("482 916"); closeUnder(late("Star")) }

    // ---------- the search ----------

    @Test fun theSearchForgetsWhatItFoundThere() {
        open(Slow(graph))
        tap("More")
        await("Search in this chat")
        tap("Search in this chat")
        type("valid for")
        await("1 of 1")
        rule.mainClock.autoAdvance = false
        graph.lock.lockNow()
        frame()
        repeat(5) { assertFalse("frame $it", everything().contains("1 of 1")); quiet("frame $it"); frame() }
        rule.mainClock.autoAdvance = true
        await("No match")
        graph.lock.unlock(LockScope.CHOSEN_CHATS)
        await("1 of 1")
        await("482 916")
    }

    @Test fun aChatThatOpenedAtAMessageHidesThemToo() {
        val page: @Composable () -> Unit = { AppTheme(Light) { Box(Modifier.fillMaxSize()) { ChatScreen(graph, ConversationId("t3"), nav, focusMessage = MessageId("m3")) } } }
        rule.setContent(page)
        all()
        select()
        close()
        await("DMart")
        assertEquals(0, count("selected"))
    }
}
