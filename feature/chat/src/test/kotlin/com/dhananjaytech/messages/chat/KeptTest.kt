package com.dhananjaytech.messages.chat

import com.dhananjaytech.messages.chat.fresh.NewMessageModel
import com.dhananjaytech.messages.fake.FakeAppGraph
import com.dhananjaytech.messages.model.ConversationId
import com.dhananjaytech.messages.model.Draft
import com.dhananjaytech.messages.model.SimId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** What the user chose for a message stays. Every name and number is invented. */
class KeptTest : Stage() {
    private val asha = "+91 90000 00042"
    private fun FakeAppGraph.stored(chat: ConversationId): Draft? = now(composer.draft(chat))

    // ---------- the SIM of a draft ----------

    private fun withDraft(sim: Int?): Pair<FakeAppGraph, ConversationId> {
        val graph = graph()
        val chat = runBlocking { graph.conversations.findOrCreate(listOf(asha)).also { graph.composer.saveDraft(it, Draft("Meet at six", simId = sim?.let(::SimId))) } }
        return graph to chat
    }

    @Test fun wordsThatJoinADraftLeaveItsSim() {
        val (graph, chat) = withDraft(sim = 2)
        NewMessageModel(graph, listOf(asha), "Bring the keys", emptyList()).leave { }
        assertEquals(Draft("Meet at six\nBring the keys", simId = SimId(2)), graph.stored(chat))
    }

    @Test fun aSimThatIsChosenForTheNewWordsCounts() {
        val (graph, chat) = withDraft(sim = 2)
        NewMessageModel(graph, listOf(asha), "Bring the keys", emptyList()).apply { composer.pickedSim = SimId(1) }.leave { }
        assertEquals(Draft("Meet at six\nBring the keys", simId = SimId(1)), graph.stored(chat))
    }
}
