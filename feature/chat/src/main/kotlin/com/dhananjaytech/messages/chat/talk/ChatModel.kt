package com.dhananjaytech.messages.chat.talk

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.LoadState
import androidx.paging.PagingData
import androidx.paging.PagingDataEvent
import androidx.paging.PagingDataPresenter
import androidx.paging.cachedIn
import com.dhananjaytech.messages.chat.R
import com.dhananjaytech.messages.chat.common.Loaded
import com.dhananjaytech.messages.chat.common.addToDraft
import com.dhananjaytech.messages.chat.common.forwarded
import com.dhananjaytech.messages.chat.common.isPayment
import com.dhananjaytech.messages.chat.common.moneyClosed
import com.dhananjaytech.messages.chat.common.quietly
import com.dhananjaytech.messages.chat.common.words
import com.dhananjaytech.messages.chat.write.Composer
import com.dhananjaytech.messages.design.phone.isPhoneFull
import com.dhananjaytech.messages.design.text.Times
import com.dhananjaytech.messages.model.AppGraph
import com.dhananjaytech.messages.model.Conversation
import com.dhananjaytech.messages.model.ConversationAction
import com.dhananjaytech.messages.model.ConversationId
import com.dhananjaytech.messages.model.ConversationKind
import com.dhananjaytech.messages.model.Draft
import com.dhananjaytech.messages.model.Message
import com.dhananjaytech.messages.model.MessageAction
import com.dhananjaytech.messages.model.MessageId
import com.dhananjaytech.messages.model.Participant
import com.dhananjaytech.messages.model.Reminder
import com.dhananjaytech.messages.model.ReminderAlert
import com.dhananjaytech.messages.model.ReminderId
import com.dhananjaytech.messages.model.ReminderKind
import com.dhananjaytech.messages.model.SendCost
import com.dhananjaytech.messages.model.SendRequest
import com.dhananjaytech.messages.model.Sim
import com.dhananjaytech.messages.model.SimId
import com.dhananjaytech.messages.model.TimePassedException
import com.dhananjaytech.messages.model.reminderTitle
import com.dhananjaytech.messages.model.settings.ChatLook
import com.dhananjaytech.messages.model.settings.ChatOverrides
import com.dhananjaytech.messages.model.updateChat
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One open chat. It lives as long as the screen is on the back stack, so typing and scrolling survive a rotation. */
internal class ChatModel(private val graph: AppGraph, val id: ConversationId) : ViewModel(CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)) {
    /** Without the draft: the box has it, and each stored letter would draw the page again. */
    val conversation: StateFlow<Loaded<Conversation?>?> = graph.conversations.conversation(id).map { it?.copy(draft = null) }.distinctUntilChanged().map { Loaded(it) }.state(null)
    val categories = graph.categories.categories.flowOn(Dispatchers.Default).state(emptyList())
    val siblings: StateFlow<List<Conversation>> = graph.conversations.siblings(id).state(emptyList())
    val messages: Flow<PagingData<Message>> = graph.messages.paged(id).cachedIn(viewModelScope)
    val replySim: StateFlow<Loaded<Sim?>?> = graph.sims.replySim(id).map { Loaded(it) }.state(null)

    /** What the store said last about the messages around the screen, so that a page that comes again starts with it. */
    var around = Around.None

    /** The photo behind the chat, held for a page that comes. */
    private var photos: Any? = null

    val composer = Composer()

    /** The taps on Send of this chat, oldest first. Only for what the page draws. */
    val taps = mutableStateListOf<Sent>()

    /** Words for the user about something that did not work. */
    var problem by mutableStateOf<Int?>(null)

    /** The chat's text size while two fingers pinch; null follows the settings. */
    var pinch by mutableStateOf<Float?>(null)
        private set
    private var pinchStart by mutableFloatStateOf(1f)

    /** Drafts this screen saved itself; they come back through the flow and must not be added again. */
    private val own = HashSet<Draft>()
    private var draftSaved: Draft? = null

    /** The stored draft of a text that was sent. On a full phone it cannot be removed, but it never comes back to the box. */
    private var draftSent: Draft? = null

    /** The stored drafts of texts that are on their way to the outbox. */
    private val leaving = ArrayList<Draft>()
    private var draftReady by mutableStateOf(false)
    private var saving: Job? = null
    private var sending: Job? = null
    /** How often a text came back because it could not be sent. */
    private var fails = 0

    init {
        viewModelScope.launch {
            // To its end, also when the chat closes before the stored draft is read: words may be in the box already.
            withContext(NonCancellable) { readDraft() }
            keepDraft()
        }
    }

    private fun <T> Flow<T>.state(first: T): StateFlow<T> = stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), first)

    // ---------- before the page is there ----------

    /** Reads what the page asks for first, also the photos with [read]. [until]: how long it is wanted. The whole job ends with it. */
    fun ahead(read: suspend (Conversation) -> Any?, until: suspend () -> Unit): Job = viewModelScope.launch {
        listOf(conversation, categories, replySim).forEach { it.launchIn(this) }
        val page = object : PagingDataPresenter<Message>() { override suspend fun presentPagingDataEvent(event: PagingDataEvent<Message>) = Unit }
        launch { messages.collectLatest(page::collectFrom) }
        launch {
            val chat = conversation.first { it != null }?.value ?: return@launch
            if (chat.kind == ConversationKind.COMPANY) siblings.launchIn(this)
            launch { photos = read(chat) }
            page.loadStateFlow.first { it?.refresh is LoadState.NotLoading }
            around = graph.around(asked(page.snapshot(), 0, chat.kind == ConversationKind.COMPANY, graph.moneyClosed())).first()
        }
        until()
        coroutineContext.cancelChildren()
    }

    /** For a chat that was read ahead and does not open. */
    fun close() = viewModelScope.cancel()

    // ---------- draft ----------

    private suspend fun readDraft() {
        val stored = graph.composer.draft(id).first()
        val typed = composer.hasContent
        stored?.let { draft ->
            own += draft
            draftSaved = draft
            composer.take(draft)
        }
        draftReady = true
        if (typed) saveDraft()
    }

    private suspend fun keepDraft() {
        viewModelScope.launch { watchTyping() }
        // Undo and Cancel put a message back as the draft: show it. Our own saves come back too and change nothing.
        graph.composer.draft(id).collectLatest { draft ->
            // Once it was gone, the same words are an Undo.
            if (draft != draftSent) forgetSent()
            if (draft != null) giveBack(draft)
        }
    }

    private fun forgetSent() {
        draftSent?.let(own::remove)
        draftSent = null
    }

    /** Shows a stored draft that this screen did not write. It can hold what was stored since under the words that come back. */
    private fun giveBack(draft: Draft) {
        if (!own.add(draft)) return
        val since = draftSaved?.body?.takeIf { it.isNotBlank() }
        val body = if (since == null) draft.body else draft.body.removeSuffix("\n" + since)
        composer.take(draft.copy(body = body))
    }

    @OptIn(FlowPreview::class)
    private suspend fun watchTyping() =
        snapshotFlow { composer.draft() }.drop(1).debounce(400).collectLatest { saveDraft() }

    /** Saves what is written now. Also called when the screen goes away. */
    fun saveDraft() {
        if (!draftReady) return
        val draft = composer.draft()
        val before = draftSaved
        if (draft == before) return
        draftSaved = draft
        draft?.let(own::add)
        val sending = sending
        val failsBefore = fails
        saving = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) {
                // Until the outbox has a text that was sent, its draft is the only copy.
                sending?.join()
                // The text came back while this waited. Its only copy is in the box, also when the page is closed by now.
                val kept = if (fails == failsBefore || draft in leaving) draft else composer.draft().also { draftSaved = it }
                // Again: a text that went out in the meantime took its words along.
                kept?.let(own::add)
                // A draft that did not fit is not "saved": the next change or leaving the chat tries again.
                if (!quietly { graph.composer.saveDraft(id, kept) } && draftSaved == kept) draftSaved = before
            }
        }
    }

    // ---------- sending ----------

    /** The repository learns with the draft how this group talks, so the answer can change when the draft is there. */
    fun cost(text: String, people: Int): SendCost {
        draftReady
        return composer.chosen(graph.composer.cost(text, composer.files.size, people, id), people)
    }

    /**
     * Sends what is in the box with [sim]. The box is empty at once; a failure puts everything back. The text is stored as
     * the draft before the outbox gets it, so it is not lost when Android ends the app in between.
     */
    fun send(sim: Sim, at: Long? = composer.sendAt, tap: Sent? = null, onFail: () -> Unit = {}) {
        if (!composer.hasContent) return
        if (at != null && at <= graph.clock.now()) {
            problem = R.string.chat_time_passed
            return
        }
        val text = composer.text.trimEnd()
        val files = composer.files.toList()
        val people = conversation.value?.value?.participants?.size ?: 1
        val asGroup = if (people > 1 && files.isEmpty()) composer.saysMms ?: cost(text, people).asMms else null
        saveDraft()
        // Null: an older draft is not in the box yet. It is no part of this text and stays.
        val sent = if (draftReady) composer.draft() else null
        val pending = saving
        val before = own.toSet()
        sent?.let(leaving::add)
        draftSaved = null
        composer.clear()
        composer.sends++
        tap?.let(taps::add)
        sending = act(onFail = {
            fails++
            taps.remove(tap)
            leaving.remove(sent)
            val covered = leaving.isNotEmpty()
            if (draftSaved == null && !covered) draftSaved = sent
            composer.take(Draft(text, files, sim.id))
            // The next text is on its way too, and its draft lies over this one in the store. The page may be closed by now.
            if (covered) saveDraft()
            composer.sendAt = at
            if (isPhoneFull(it)) composer.didNotFit() else problem = it.words(R.string.chat_not_sent)
            onFail()
        }) {
            pending?.join()
            val message = graph.composer.send(SendRequest(id, text, sim.id, files, at, fromDraft = sent != null, asGroup = asGroup))
            tap?.id = message
            leaving.remove(sent)
            // It is sent, so nothing here may fail. From now on the same words in the store are an Undo.
            quietly { draftSent = graph.composer.draft(id).first()?.takeIf { it == sent } }
            own -= before
            own += leaving + listOfNotNull(draftSent)
        }
    }

    fun cancel(message: MessageId) = act {
        graph.composer.cancel(message)
        // On a full phone the draft was never gone, so the store has nothing new to say.
        forgetSent()
        graph.composer.draft(id).first()?.let(::giveBack)
    }
    fun download(message: MessageId) = act { graph.messages.download(message) }
    fun retry(message: MessageId) = act { graph.composer.retry(message) }
    fun reschedule(message: MessageId, at: Long) = act {
        if (at <= graph.clock.now()) throw TimePassedException()
        graph.composer.reschedule(message, at)
    }

    // ---------- messages and chat ----------

    fun apply(message: MessageId, action: MessageAction) = act { graph.messages.apply(setOf(message), action) }

    /** [then] runs only when it worked, such as going back after "Archive". */
    fun apply(action: ConversationAction, then: () -> Unit = {}) = act {
        graph.conversations.apply(setOf(id), action)
        then()
    }

    fun paid(reminder: ReminderId) = act { graph.reminders.setDone(reminder, true) }
    fun report(text: String, sim: SimId, onSent: () -> Unit) = act({ problem = it.words(R.string.chat_not_sent) }) {
        graph.report(text, sim)
        onSent()
    }

    /** Changes this chat's own choices. */
    fun change(change: (ChatOverrides) -> ChatOverrides) = act { graph.settings.updateChat(id, change) }

    // ---------- choosing several messages ----------

    /** The chosen messages; null while nothing is being chosen. It survives a rotation. */
    var picked by mutableStateOf<Map<MessageId, Message>?>(null)

    fun pick(message: Message) {
        val now = picked ?: emptyMap()
        picked = (if (message.id in now) now - message.id else now + (message.id to message)).ifEmpty { null }
    }

    fun delete(messages: Collection<Message>) = act {
        graph.messages.apply(messages.mapTo(HashSet()) { it.id }, MessageAction.DELETE)
        picked = null
    }

    private val asked = HashSet<MessageId>()

    private var opened = false
    private var covered = emptySet<MessageId>()

    /**
     * Freeze the opening snapshot before waiting for RESUMED. An off-screen arrival can never extend it.
     * [atNewest] false = the chat opened at an older message, such as one that was searched for: then only what is seen is read.
     */
    fun readOpening(chat: Conversation, loaded: List<Message>, moneyClosed: Boolean, atNewest: Boolean) {
        if (opened) {
            if (!moneyClosed && covered.isNotEmpty()) {
                readVisible(loaded.filter { it.id in covered }, false)
                covered = emptySet()
            }
            return
        }
        opened = true
        if (!atNewest) return
        if (!moneyClosed && chat.readThrough != null && chat.unreadCount > 0) {
            // The first page may already have changed by the time the navigation finishes.
            val start = loaded.indexOfFirst { it.id == chat.last?.id }
            if (start >= 0) for (i in start..loaded.lastIndex) {
                val message = loaded[i]
                if (message.isNew) asked.add(message.id)
            }
            writeRead(asked.toSet(), chat)
        } else if (moneyClosed) {
            val start = loaded.indexOfFirst { it.id == chat.last?.id }
            if (start < 0) return
            val opening = loaded.subList(start, loaded.size)
            covered = opening.filter { !it.read && it.isPayment }.mapTo(HashSet()) { it.id }
            readVisible(opening, true)
        }
    }

    /** A picture message that waits for its download is not seen yet. */
    private val Message.isNew get() = !read && !outgoing && waiting == null

    fun readVisible(shown: List<Message>, moneyClosed: Boolean) {
        if (shown.isEmpty()) return
        val new = buildSet {
            for (message in shown) {
                if (message.isNew && !(moneyClosed && message.isPayment) && asked.add(message.id)) add(message.id)
            }
        }
        if (new.isNotEmpty()) writeRead(new, null)
    }

    private fun writeRead(new: Set<MessageId>, opening: Conversation?) {
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            var refused = new
            val stored = withContext(NonCancellable) {
                quietly {
                    if (opening != null) graph.conversations.markRead(id, opening)
                    else graph.messages.apply(new, MessageAction.MARK_READ)
                    // Android can refuse without an error. Then the messages are still unread, and the next look asks again.
                    refused = if (opening != null && graph.conversations.conversation(id).first()?.unreadCount == 0) emptySet()
                    else new.filterTo(HashSet()) { graph.messages.message(it).first()?.read == false }
                }
            }
            asked -= refused
            if (opening != null && (!stored || refused.isNotEmpty())) opened = false
        }
    }

    /** A reminder of the user's own, made from a message. */
    fun remind(message: Message, at: Long, time: Times, onSet: () -> Unit) = act {
        val clock = time.dateTime(at).toLocalTime()
        val old = graph.reminders.forMessage(message.id).first()
        val chat = graph.conversations.conversation(id).first()
        val title = message.reminderTitle(80, graph.settings.settings.value.money.hideAmounts && chat?.kind == ConversationKind.COMPANY) ?: chat?.title.orEmpty()
        val alert = listOf(ReminderAlert(0, clock.hour * 60 + clock.minute))
        graph.reminders.save(
            old?.copy(at = at, allDay = false, alerts = alert, done = false)
                ?: Reminder(ReminderId(""), ReminderKind.OWN, title, at, allDay = false, alerts = alert, sourceMessageId = message.id),
        )
        onSet()
    }

    /** Puts messages in the box of another chat and gives its id; nothing is sent. */
    fun forward(messages: List<Message>, to: List<String>, group: ConversationId?, open: (ConversationId) -> Unit) = act {
        val target = group ?: graph.conversations.findOrCreate(to)
        val words = messages.forwarded(graph.settings.settings.value.sending.signature)
        if (target == id) composer.take(words) else graph.addToDraft(target, words)
        picked = null
        if (target != id) open(target)
    }

    // ---------- text size ----------

    fun startPinch(now: Float) {
        pinchStart = now
        pinch = now
    }

    /** True when the size moved to the next step, for a light tick. */
    fun pinchBy(zoom: Float): Boolean {
        pinchStart = (pinchStart * zoom).coerceIn(MinScale, MaxScale)
        val step = (pinchStart * 20).roundToInt() / 20f
        if (abs(step - (pinch ?: 0f)) < 0.01f) return false
        pinch = step
        return true
    }

    fun endPinch() {
        val size = pinch ?: return
        setTextScale(size)
    }

    fun setTextScale(size: Float) = act(after = { pinch = null }) {
        val app = graph.settings.settings.value.look.textScale
        graph.settings.updateChat(id) { chat ->
            val look = (chat.look ?: ChatLook()).copy(textScale = size.coerceIn(MinScale, MaxScale).takeIf { abs(it - app) > 0.01f })
            chat.copy(look = look.takeIf { it != ChatLook() })
        }
    }

    /** Runs to its end even when the user leaves the screen. */
    private fun act(onFail: (Exception) -> Unit = { problem = it.words() }, after: () -> Unit = {}, block: suspend () -> Unit): Job =
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) {
                try {
                    block()
                } catch (stopped: CancellationException) {
                    throw stopped
                } catch (failed: Exception) {
                    onFail(failed)
                } finally {
                    after()
                }
            }
        }

    override fun onCleared() = saveDraft()

    companion object {
        const val MinScale = 0.85f
        const val MaxScale = 2f
    }
}

/** What the user calls a person: the first name in a sentence, the number when there is no name. */
internal val Participant.shown: String get() = name ?: address
