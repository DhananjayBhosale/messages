package com.dhananjaytech.messages.chat

import android.os.Looper
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onLast
import com.dhananjaytech.messages.design.theme.DesignSpec
import com.dhananjaytech.messages.fake.FakeAppGraph
import com.dhananjaytech.messages.model.AppGraph
import com.dhananjaytech.messages.model.ComposerRepository
import com.dhananjaytech.messages.model.ConversationId
import com.dhananjaytech.messages.model.Draft
import com.dhananjaytech.messages.model.MessageId
import com.dhananjaytech.messages.model.SendRequest
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.robolectric.Shadows.shadowOf

/** The phone is so full that nothing can be written. */
class FullPhoneTest : Stage() {
    private val chat = ConversationId("t2")
    private fun box(): String = rule.onAllNodes(hasSetTextAction()).onLast().fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    /** [full]: a message cannot be kept, as telephony tells it. */
    private class Phone(fake: FakeAppGraph, var full: Boolean = true) : AppGraph by fake {
        /** The draft store cannot be written at "send", so the draft stays there. */
        val stored = MutableSharedFlow<Draft?>(replay = 1).apply { tryEmit(null) }
        val draft get() = stored.replayCache.last()
        var sent = 0
        override val composer = object : ComposerRepository by fake.composer {
            override fun draft(conversationId: ConversationId): Flow<Draft?> = stored
            override suspend fun saveDraft(conversationId: ConversationId, draft: Draft?) { if (draft != null) stored.emit(draft) }
            override suspend fun send(request: SendRequest): MessageId {
                if (full) throw IOException("the phone is full")
                sent++
                return fake.composer.send(request)
            }
        }
    }

    private fun refused(spec: DesignSpec, picture: String) {
        val phone = Phone(graph())
        chat("t2", phone, spec)
        await("Reach by 1")
        type("On my way")
        tap("Send", part = true)
        await("Not sent: the phone is full")
        assertEquals("On my way", box())
        // It is no short toast: it stays until something changes.
        rule.mainClock.advanceTimeBy(20_000)
        await("Not sent: the phone is full")
        shoot(picture)
        type("On my way now")
        awaitGone("Not sent: the phone is full")
        phone.full = false
        tap("Send", part = true)
        rule.waitUntil(10_000) { phone.sent == 1 }
        awaitGone("Not sent: the phone is full")
        assertEquals("", box())
    }

    @Test fun theTextStaysAndOneSentenceSaysWhy() = refused(Moving, "phone_full")
    @Test fun withLargeText() = refused(Big, "phone_full_big")

    @Test fun aNewMessageStaysToo() {
        val phone = Phone(graph())
        show { NewMessageScreen(phone, freshNav, to = listOf("+91 90000 00077"), body = "Dinner on Sunday?") }
        rule.waitForIdle()
        tap("Send", part = true)
        await("Send with")
        tap("Jio", part = true)
        await("Not sent: the phone is full")
        assertEquals("Dinner on Sunday?", box())
        assertEquals(emptyList<String>(), opened)
    }

    @Test fun aSentTextNeverComesBackAsADraft() {
        val phone = Phone(graph(), full = false)
        chat("t2", phone)
        await("Reach by 1")
        type("On my way")
        // Writing stops for a moment, and the draft is stored.
        shadowOf(Looper.getMainLooper()).idleFor(600, TimeUnit.MILLISECONDS)
        rule.waitUntil(10_000) { phone.draft?.body == "On my way" }
        tap("Send", part = true)
        rule.waitUntil(10_000) { phone.sent == 1 }
        // The store still has it and says so again after a change elsewhere.
        phone.stored.tryEmit(phone.draft)
        rule.waitForIdle()
        assertEquals("", box())
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
        assertEquals("", box())
        assertFalse(everything().contains("Not sent"))
    }
}
