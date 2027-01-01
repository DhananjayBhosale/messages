package com.dhananjaytech.messages.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import com.dhananjaytech.messages.chat.common.PeopleSheet
import com.dhananjaytech.messages.chat.common.answerable
import com.dhananjaytech.messages.chat.common.people
import com.dhananjaytech.messages.chat.common.sameNumber
import com.dhananjaytech.messages.chat.fresh.NewMessageModel
import com.dhananjaytech.messages.design.theme.DesignSpec
import com.dhananjaytech.messages.model.AppGraph
import com.dhananjaytech.messages.model.ContactRepository
import com.dhananjaytech.messages.model.Conversation
import com.dhananjaytech.messages.model.ConversationFilter
import com.dhananjaytech.messages.model.ConversationId
import com.dhananjaytech.messages.model.ConversationKind
import com.dhananjaytech.messages.model.ConversationRepository
import com.dhananjaytech.messages.model.Participant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config

/** Whom the user can choose: the frequent ones first, then everybody. */
class PeopleListTest : Stage() {
    private val names = listOf("Aarav", "Bina", "Chirag", "Divya", "Esha", "Farah", "Gauri", "Harsh", "Isha", "Jatin", "Kavya", "Lata", "Mina", "Nikhil", "Ojas", "Priya", "Rohan", "Sana", "Tara", "Uma", "Varun", "Yash", "Zoya")
    private val everybody = names.flatMapIndexed { n, first -> List(200) { Participant("+91 90000 %05d".format(n * 200 + it), "$first ${it + 1}", isSavedContact = true) } }

    /** 4,600 contacts, and three of them are frequent. */
    private fun phone(frequent: List<Participant> = listOf(everybody[3200], everybody[400], everybody[2400])): AppGraph {
        val fake = graph()
        return object : AppGraph by fake {
            override val contacts = object : ContactRepository by fake.contacts {
                override fun frequent(limit: Int): Flow<List<Participant>> = flowOf(frequent.take(limit))
                override fun all(): Flow<List<Participant>> = flowOf(everybody)
                override suspend fun search(text: String, limit: Int) = everybody.filter { it.name!!.contains(text, ignoreCase = true) }.take(limit)
            }
        }
    }

    private fun rows() = rule.onAllNodes(hasScrollToNodeAction()).onLast()
    private fun count(text: String) = rule.onAllNodes(named(text)).fetchSemanticsNodes().size

    @Test fun everybodyIsInTheList() {
        show { NewMessageScreen(phone(), freshNav) }
        await("Frequent")
        await("All contacts")
        await("Aarav 1")
        rows().performScrollToIndex(4_600)
        await("Zoya 1")
        rule.onAllNodes(hasSetTextAction()).onFirst().performTextReplacement("zoya 200")
        await("Zoya 200")
        assertEquals(0, count("All contacts"))
        tap("Zoya 200")
        await("Remove Zoya 200")
        await("All contacts")
    }

    @Test fun whoIsChosenIsInNeitherList() {
        show { NewMessageScreen(phone(), freshNav) }
        await("Rohan 1", part = false)
        tap("Rohan 1")
        await("Remove Rohan 1", part = false)
        rows().performScrollToNode(hasText("Rohan 2"))
        assertEquals("only the chip", 1, count("Rohan 1"))
    }

    @Test fun aSearchHasNoEndAtTwenty() {
        val found = now(phone().people(flowOf("mina")))
        assertEquals(200, found.people.size)
        assertEquals(emptyList<Participant>(), found.all)
    }

    @Test fun withoutFrequentPeopleThereIsOneListWithoutATitle() {
        show { NewMessageScreen(object : AppGraph by phone(emptyList()) { override val conversations = NoGroups(graph()) }, freshNav) }
        await("Aarav 1")
        assertEquals(0, count("All contacts") + count("Frequent"))
    }

    /** Nobody can be answered in a group of which only the technical address is known. */
    private class OnlyGroups(fake: AppGraph, private val answers: () -> Boolean, private val id: ConversationId) : ConversationRepository by fake.conversations {
        private val real = fake.conversations
        private fun Conversation.now() = if (id == this@OnlyGroups.id) copy(canReply = answers()) else this
        override fun top(filter: ConversationFilter, limit: Int) = real.top(filter, limit).map { all -> all.map { it.now() } }
        override fun conversation(id: ConversationId) = real.conversation(id).map { it?.now() }
    }

    @Test fun aGroupThatCannotBeAnsweredIsNotOffered() {
        val fake = graph()
        val group = now(fake.conversations.top(ConversationFilter(), 200)).first { it.kind == ConversationKind.GROUP }
        var answers = true
        val graph = object : AppGraph by fake { override val conversations = OnlyGroups(fake, { answers }, group.id) }
        for (text in listOf("", group.title)) {
            answers = true
            val offered = now(graph.people(flowOf(text))).groups.map { it.id }
            assertTrue(group.id in offered)
            answers = false
            assertEquals(offered - group.id, now(graph.people(flowOf(text))).groups.map { it.id })
        }
        // It was still in the list when the user chose it.
        val page = NewMessageModel(graph, emptyList(), "hello", emptyList())
        page.openGroup(group) { error("it is not opened") }
        assertEquals(R.string.chat_did_not_work, page.problem)
        assertEquals("hello", page.composer.text)
        assertTrue(kotlin.runCatching { kotlinx.coroutines.runBlocking { graph.answerable(group.id) } }.isFailure)
        answers = true
        page.openGroup(group) { answers = false }
        assertFalse("it was opened", answers)
    }

    private class NoGroups(fake: AppGraph) : ConversationRepository by fake.conversations {
        override fun top(filter: ConversationFilter, limit: Int) = flowOf(emptyList<Conversation>())
    }

    @Test fun forwardAndSendAContactShowEverybodyToo() {
        var chosen: Participant? = null
        show { PeopleSheet(phone(), "Forward to", {}, onPerson = { chosen = it }, onGroup = {}, onNumber = {}) }
        await("All contacts")
        rows().performScrollToNode(hasText("Zoya 200"))
        tap("Zoya 200")
        assertEquals("Zoya 200", chosen?.name)
    }

    @Test fun oneNumberInTwoWritings() {
        val graph = graph()
        assertTrue(graph.sameNumber("+91 90000 00001", "090000-00001"))
        assertFalse(graph.sameNumber("+91 90000 00001", "+91 90000 00002"))
        assertFalse(graph.sameNumber("+91 90000 00001", "+98 90000 00001"))
        assertFalse(graph.sameNumber("1909", "909"))
        assertFalse(graph.sameNumber("asha@example.com", "+91 90000 00001"))
    }

    @Test fun list() = shootList("people", Light)
    @Test fun listDark() = shootList("people_dark", Dark)
    @Test fun listBig() = shootList("people_big", Big)
    @Test @Config(qualifiers = "ta-rIN-w320dp-h640dp-xhdpi") fun listTamil() = shootList("people_tamil", Larger)

    private fun shootList(name: String, spec: DesignSpec) {
        show(spec) { NewMessageScreen(phone(), freshNav) }
        await("Aarav 1")
        shoot(name)
    }

    @Test fun sheet() = shootSheet("people_sheet", Light)
    @Test fun sheetDark() = shootSheet("people_sheet_dark", Dark)
    @Test fun sheetBig() = shootSheet("people_sheet_big", Big)

    private fun shootSheet(name: String, spec: DesignSpec) {
        val phone = phone()
        show(spec) { Box(Modifier.fillMaxSize()) { PeopleSheet(phone, "Forward to", {}, onPerson = {}, onGroup = {}, onNumber = {}) } }
        await("Rohan 1")
        shoot(name)
    }
}
