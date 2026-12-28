package com.dhananjaytech.messages.chat.fresh

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dhananjaytech.messages.chat.R
import com.dhananjaytech.messages.chat.common.Loaded
import com.dhananjaytech.messages.chat.common.PeopleFound
import com.dhananjaytech.messages.chat.common.addToDraft
import com.dhananjaytech.messages.chat.common.people
import com.dhananjaytech.messages.chat.common.quietly
import com.dhananjaytech.messages.chat.common.looksLikeNumber
import com.dhananjaytech.messages.chat.common.sameNumber
import com.dhananjaytech.messages.chat.common.typedNumber
import com.dhananjaytech.messages.chat.common.words
import com.dhananjaytech.messages.chat.write.Composer
import com.dhananjaytech.messages.design.phone.isPhoneFull
import com.dhananjaytech.messages.model.AppGraph
import com.dhananjaytech.messages.model.Attachment
import com.dhananjaytech.messages.model.Conversation
import com.dhananjaytech.messages.model.ConversationFilter
import com.dhananjaytech.messages.model.ConversationId
import com.dhananjaytech.messages.model.ConversationKind
import com.dhananjaytech.messages.model.Folder
import com.dhananjaytech.messages.model.Participant
import com.dhananjaytech.messages.model.SendCost
import com.dhananjaytech.messages.model.SendRequest
import com.dhananjaytech.messages.model.Sim
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A message to people who are still being chosen. */
internal class NewMessageModel(private val graph: AppGraph, to: List<String>, body: String, attachments: List<Attachment>) : ViewModel() {
    val query = TextFieldState()
    val chosen = mutableStateListOf<Participant>()
    val composer = Composer(body).apply { files += attachments }
    var problem by mutableStateOf<Int?>(null)

    /** True while the message goes out, or the page is left with it: only one of them happens, once, and nothing changes meanwhile. */
    var busy by mutableStateOf(false)
        private set

    val found: StateFlow<PeopleFound?> = graph.people(snapshotFlow { query.text.toString() }).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val sim: StateFlow<Loaded<Sim?>?> = graph.sims.newMessageSim().map { Loaded(it) }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** The group that these people already have. It is only looked up: a new chat is made at "send". */
    private var group by mutableStateOf<ConversationId?>(null)

    /** Grows when the repository has learned how a group talks. It says nothing itself, so [cost] must ask again. */
    private var learned by mutableIntStateOf(0)

    init {
        to.forEach { add(Participant(it)) }
        viewModelScope.launch { snapshotFlow { numbers }.collectLatest(::findGroup) }
        if (to.isNotEmpty()) viewModelScope.launch {
            // A link such as sms:+91… brings only the number; show the name when it is a contact.
            // The number stays the one of the link: it gets the message.
            to.forEach { number ->
                val person = runCatching { graph.contacts.named(number) }.getOrNull() ?: return@forEach
                val at = chosen.indexOfFirst { it.address == number }
                if (at >= 0) chosen[at] = person
            }
        }
    }

    fun add(person: Participant) {
        if (!busy) put(person)
    }

    private fun put(person: Participant) {
        if (!isChosen(person.address)) chosen += person
        query.clearText()
    }

    fun isChosen(number: String): Boolean = chosen.any { graph.sameNumber(it.address, number) }

    fun remove(person: Participant) {
        if (!busy) chosen -= person
    }

    /** Enter in the "To" field: a full number is that number, never somebody whose number only contains it or ends the same. A contact lends it a name. Otherwise the only person that fits. */
    fun enter() {
        val text = query.text.toString()
        val people = found.value?.takeIf { it.query == text }?.people.orEmpty()
        val number = typedNumber(text)
        val one = if (number != null) people.firstOrNull { graph.sameNumber(it.address, number) }?.copy(address = number) ?: Participant(number) else people.singleOrNull()?.takeUnless { looksLikeNumber(text) }
        if (one != null) add(one) else if (text.isNotBlank()) problem = R.string.chat_no_contact
    }

    /** Something in the "To" field that is nobody yet. Sending would leave that person out without a word. */
    private val unknown: Boolean get() = query.text.isNotBlank() && typedNumber(query.text.toString()) == null

    /** A number that is typed but not turned into a chip yet still counts. */
    private fun recipients(): List<String> {
        typedNumber(query.text.toString())?.let { put(Participant(it)) }
        return chosen.map { it.address }
    }

    val hasRecipient: Boolean get() = chosen.isNotEmpty() || typedNumber(query.text.toString()) != null

    /** Everybody who gets it, with a number that is only typed so far. */
    private val numbers: List<String> get() {
        val typed = typedNumber(query.text.toString())?.takeUnless(::isChosen)
        return chosen.map { it.address } + listOfNotNull(typed)
    }
    val people: Int get() = numbers.size

    private suspend fun findGroup(people: List<String>) {
        group = null
        if (people.size < 2) return
        quietly {
            val same = listOf(Folder.INBOX, Folder.ARCHIVE).firstNotNullOfOrNull { folder ->
                graph.conversations.top(ConversationFilter(folder), 500).first().firstOrNull { chat ->
                    chat.kind == ConversationKind.GROUP && chat.participants.size == people.size && people.all { number -> chat.participants.any { graph.sameNumber(it.address, number) } }
                }
            } ?: return@quietly
            // With its draft the repository learns how the group talks; [cost] needs that.
            graph.composer.draft(same.id).first()
            group = same.id
        }
    }

    /** Nothing is missing: it can be sent. */
    val complete: Boolean get() = hasRecipient && composer.hasContent

    fun swapGroupMms() = if (busy) Unit else composer.swapGroupMms()

    fun cost(text: String): SendCost {
        learned
        val to = people.coerceAtLeast(1)
        return composer.chosen(graph.composer.cost(text, composer.files.size, to, group), to)
    }

    fun send(with: Sim, open: (ConversationId) -> Unit) {
        if (!busy && unknown) {
            problem = R.string.chat_no_contact
            return
        }
        if (composer.timePassed(graph.clock.now())) {
            problem = R.string.chat_time_passed
            return
        }
        val people = recipients()
        if (busy || people.isEmpty() || !composer.hasContent) return
        // What stands there at the tap goes out, whatever happens while the chat is looked up.
        val text = composer.text.trimEnd()
        val files = composer.files.toList()
        val at = composer.sendAt
        val asGroup = if (people.size > 1 && files.isEmpty()) composer.saysMms ?: cost(text).asMms else null
        alone(R.string.chat_not_sent) {
            val id = graph.conversations.findOrCreate(people)
            if (asGroup == false) {
                // They have a group that talks by group MMS, and nobody knew it at the tap. Now the screen says so, and the user decides.
                graph.composer.draft(id).first()
                if (graph.composer.cost(text, files.size, people.size, id).fixedMms) {
                    group = id
                    learned++
                    return@alone
                }
            }
            graph.composer.send(SendRequest(id, text, with.id, files, at, fromDraft = false, asGroup = asGroup))
            // The page is still there for a moment: a second tap must not send it again.
            composer.clear()
            open(id)
        }
    }

    /** Opens a group that already exists and takes the text along. */
    fun openGroup(chat: Conversation, open: (ConversationId) -> Unit) = alone(R.string.chat_did_not_work) {
        composer.draft()?.let { graph.addToDraft(chat.id, it) }
        open(chat.id)
    }

    /** Leaving with people and text keeps the text as a draft in their chat. */
    fun leave(after: () -> Unit) = alone(R.string.chat_did_not_work) {
        val draft = composer.draft()
        if (draft != null && hasRecipient) graph.addToDraft(graph.conversations.findOrCreate(recipients()), draft)
        after()
    }

    private fun alone(words: Int, block: suspend () -> Unit) {
        if (busy) return
        busy = true
        run(words, { busy = false }, block)
    }

    private fun run(words: Int, after: () -> Unit = {}, block: suspend () -> Unit) {
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) {
                try {
                    block()
                } catch (stopped: CancellationException) {
                    throw stopped
                } catch (failed: Exception) {
                    if (words == R.string.chat_not_sent && isPhoneFull(failed)) composer.didNotFit() else problem = failed.words(words)
                } finally {
                    after()
                }
            }
        }
    }
}
