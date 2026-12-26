package com.dhananjaytech.messages.chat.fresh

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dhananjaytech.messages.chat.R
import com.dhananjaytech.messages.chat.common.Loaded
import com.dhananjaytech.messages.chat.common.PeopleFound
import com.dhananjaytech.messages.chat.common.people
import com.dhananjaytech.messages.chat.common.quietly
import com.dhananjaytech.messages.chat.common.sameNumber
import com.dhananjaytech.messages.chat.common.typedNumber
import com.dhananjaytech.messages.chat.common.words
import com.dhananjaytech.messages.chat.write.Composer
import com.dhananjaytech.messages.chat.write.swapGroupMms
import com.dhananjaytech.messages.design.phone.isPhoneFull
import com.dhananjaytech.messages.model.AppGraph
import com.dhananjaytech.messages.model.Attachment
import com.dhananjaytech.messages.model.Conversation
import com.dhananjaytech.messages.model.ConversationFilter
import com.dhananjaytech.messages.model.ConversationId
import com.dhananjaytech.messages.model.ConversationKind
import com.dhananjaytech.messages.model.Draft
import com.dhananjaytech.messages.model.Folder
import com.dhananjaytech.messages.model.Participant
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

    /** True from the tap on Send until the chat opens, so a second tap cannot send twice. */
    var busy by mutableStateOf(false)
        private set

    val found: StateFlow<PeopleFound?> = graph.people(snapshotFlow { query.text.toString() }).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val sim: StateFlow<Loaded<Sim?>?> = graph.sims.newMessageSim().map { Loaded(it) }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** The group that these people already have. It is only looked up: a new chat is made at "send". */
    private var group by mutableStateOf<ConversationId?>(null)

    init {
        to.forEach { add(Participant(it)) }
        viewModelScope.launch { snapshotFlow { numbers }.collectLatest(::findGroup) }
        if (to.isNotEmpty()) viewModelScope.launch {
            // A link such as sms:+91… brings only the number; show the name when it is a contact.
            to.forEach { number ->
                val person = runCatching { graph.contacts.search(number, 5) }.getOrDefault(emptyList()).firstOrNull { sameNumber(it.address, number) } ?: return@forEach
                val at = chosen.indexOfFirst { it.address == number }
                if (at >= 0) chosen[at] = person
            }
        }
    }

    fun add(person: Participant) {
        if (chosen.none { sameNumber(it.address, person.address) }) chosen += person
        query.clearText()
    }

    fun remove(person: Participant) {
        chosen -= person
    }

    /** Enter in the "To" field: a full number, or the only person that fits. */
    fun enter() {
        val text = query.text.toString()
        val one = found.value?.takeIf { it.query == text }?.people?.singleOrNull()
        val number = typedNumber(text)
        if (one != null) add(one) else if (number != null) add(Participant(number)) else if (text.isNotBlank()) problem = R.string.chat_no_contact
    }

    /** A number that is typed but not turned into a chip yet still counts. */
    private fun recipients(): List<String> {
        typedNumber(query.text.toString())?.let { add(Participant(it)) }
        return chosen.map { it.address }
    }

    val hasRecipient: Boolean get() = chosen.isNotEmpty() || typedNumber(query.text.toString()) != null

    /** Everybody who gets it, with a number that is only typed so far. */
    private val numbers: List<String> get() {
        val typed = typedNumber(query.text.toString())?.takeIf { number -> chosen.none { sameNumber(it.address, number) } }
        return chosen.map { it.address } + listOfNotNull(typed)
    }
    val people: Int get() = numbers.size

    private suspend fun findGroup(people: List<String>) {
        group = null
        if (people.size < 2) return
        quietly {
            val same = listOf(Folder.INBOX, Folder.ARCHIVE).firstNotNullOfOrNull { folder ->
                graph.conversations.top(ConversationFilter(folder), 500).first().firstOrNull { chat ->
                    chat.kind == ConversationKind.GROUP && chat.participants.size == people.size && people.all { number -> chat.participants.any { sameNumber(it.address, number) } }
                }
            } ?: return@quietly
            // With its draft the repository learns how the group talks; [cost] needs that.
            graph.composer.draft(same.id).first()
            group = same.id
        }
    }

    /** Nothing is missing: it can be sent. */
    val complete: Boolean get() = hasRecipient && composer.hasContent

    fun swapGroupMms() = run(R.string.chat_did_not_work) { graph.swapGroupMms() }

    fun cost(text: String) = graph.composer.cost(text, composer.files.size, people.coerceAtLeast(1), group)

    fun send(with: Sim, open: (ConversationId) -> Unit) {
        val people = recipients()
        if (busy || people.isEmpty() || !composer.hasContent) return
        busy = true
        run(R.string.chat_not_sent) {
            val id = graph.conversations.findOrCreate(people)
            graph.composer.send(SendRequest(id, composer.text.trimEnd(), with.id, composer.files.toList(), composer.sendAt, fromDraft = false))
            open(id)
        }
    }

    /** Opens a group that already exists and takes the text along. */
    fun openGroup(chat: Conversation, open: (ConversationId) -> Unit) = run(R.string.chat_did_not_work) {
        keep(chat.id)
        open(chat.id)
    }

    /** Leaving with people and text keeps the text as a draft in their chat. */
    fun leave(after: () -> Unit) = run(R.string.chat_did_not_work) {
        if (composer.hasContent && hasRecipient) keep(graph.conversations.findOrCreate(recipients()))
        after()
    }

    private suspend fun keep(id: ConversationId) {
        if (!composer.hasContent) return
        val old = graph.composer.draft(id).first()
        val body = listOfNotNull(old?.body?.takeIf { it.isNotBlank() && it != composer.text }, composer.text).joinToString("\n")
        graph.composer.saveDraft(id, Draft(body, old?.attachments.orEmpty() + composer.files, composer.pickedSim))
    }

    private fun run(words: Int, block: suspend () -> Unit) {
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) {
                try {
                    block()
                } catch (stopped: CancellationException) {
                    throw stopped
                } catch (failed: Exception) {
                    if (words == R.string.chat_not_sent && isPhoneFull(failed)) composer.didNotFit() else problem = failed.words(words)
                } finally {
                    busy = false
                }
            }
        }
    }
}
