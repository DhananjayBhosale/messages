package com.dhananjaytech.messages.data.repo

import androidx.paging.Pager
import androidx.paging.PagingData
import androidx.paging.map
import com.dhananjaytech.messages.data.db.BlockRow
import com.dhananjaytech.messages.data.db.ChatState
import com.dhananjaytech.messages.data.db.FlagRow
import com.dhananjaytech.messages.data.db.Source
import com.dhananjaytech.messages.data.db.SpamLogRow
import com.dhananjaytech.messages.data.index.Indexer
import com.dhananjaytech.messages.data.index.Senders
import com.dhananjaytech.messages.data.index.Sorter
import com.dhananjaytech.messages.data.index.Syncer
import com.dhananjaytech.messages.data.index.Unfinished
import com.dhananjaytech.messages.data.stringsOf
import com.dhananjaytech.messages.data.stringsText
import com.dhananjaytech.messages.intel.MessageKind
import com.dhananjaytech.messages.model.AppClock
import com.dhananjaytech.messages.model.BlockKind
import com.dhananjaytech.messages.model.CategoryId
import com.dhananjaytech.messages.model.ChatMark
import com.dhananjaytech.messages.model.Conversation
import com.dhananjaytech.messages.model.ConversationAction
import com.dhananjaytech.messages.model.ConversationFilter
import com.dhananjaytech.messages.model.ConversationId
import com.dhananjaytech.messages.model.ConversationRepository
import com.dhananjaytech.messages.model.RuleCondition
import com.dhananjaytech.messages.model.RuleSource
import com.dhananjaytech.messages.model.SettingsRepository
import com.dhananjaytech.messages.model.SortRule
import com.dhananjaytech.messages.model.UndoKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

@OptIn(ExperimentalCoroutinesApi::class)
class RealConversations(
    private val indexer: Indexer, private val mapper: Mapper, private val marks: Marks, private val categories: CategoryStore,
    private val settings: SettingsRepository, private val clock: AppClock, private val cover: Cover,
    /** Starts the timer that empties the bin when the bin is switched off. */
    private val purgeSoon: () -> Unit,
) : ConversationRepository {
    private val dao = indexer.db.conversations()
    /** Lists are read again when a lock opens or closes; [Mapper] covers the words. */
    private fun <T> covered(read: () -> Flow<T>): Flow<T> = cover.chats.flatMapLatest { read() }
    private val messages = indexer.db.messages()
    private val user = indexer.db.user()

    override fun paged(filter: ConversationFilter): Flow<PagingData<Conversation>> =
        covered { Pager(Queries.LIST) { dao.paged(Queries.conversations(filter)) }.flow }.map { page -> page.map { mapper.conversation(it) } }.flowOn(Dispatchers.Default)

    override fun top(filter: ConversationFilter, limit: Int): Flow<List<Conversation>> =
        covered { dao.list(Queries.conversations(filter, limit = limit)) }.map { list -> list.map { mapper.conversation(it) } }.distinctUntilChanged().flowOn(Dispatchers.Default)

    override fun count(filter: ConversationFilter): Flow<Int> = dao.count(Queries.conversations(filter, "COUNT(*)")).distinctUntilChanged()

    override fun conversation(id: ConversationId): Flow<Conversation?> =
        covered { combine(dao.list(ONE.with(id.value)), user.watchState(id.value)) { rows, _ -> rows } }.map { rows -> rows.firstOrNull()?.let { mapper.conversation(it) } ?: mapper.emptyConversation(id) }
            .distinctUntilChanged().flowOn(Dispatchers.Default)

    /** What [conversation] says now, without watching it. */
    suspend fun now(id: ConversationId): Conversation? = withContext(Dispatchers.Default) { dao.listNow(ONE.with(id.value)).firstOrNull()?.let { mapper.conversation(it) } ?: mapper.emptyConversation(id) }

    /** The chat this sender already has. Null = a new sender. An error = not known yet, because old messages are still being read. */
    suspend fun known(address: String): Conversation? = withContext(Dispatchers.Default) {
        val rows = dao.listNow(OF_CHAT.with(indexer.senders.chat(address)))
        // A company has one chat for each category. The newest one says how its messages are treated.
        (rows.firstOrNull { !it.row.archived } ?: rows.firstOrNull())?.let { return@withContext mapper.conversation(it) }
        check(user.meta(Syncer.IMPORTED) != null) { "The index is not complete yet" }
        null
    }

    override fun siblings(id: ConversationId): Flow<List<Conversation>> {
        val chat = Senders.chatOf(id.value)
        return covered { dao.list(SIBLINGS.with(chat, id.value)) }.map { list -> list.map { mapper.conversation(it) } }.distinctUntilChanged().flowOn(Dispatchers.Default)
    }

    override suspend fun apply(ids: Set<ConversationId>, action: ConversationAction) = withContext(Dispatchers.Default) {
        val list = ids.map { it.value }
        if (list.isEmpty()) return@withContext
        if (action == ConversationAction.DELETE || action == ConversationAction.MARK_READ) whole(list, delete = action == ConversationAction.DELETE)
        if (action == ConversationAction.RESTORE) indexer.change { indexer.unfinished.drop { it.delete && it.id in list } }
        when (action) {
            ConversationAction.MARK_READ -> read(list)
            ConversationAction.MARK_UNREAD -> unread(list)
            ConversationAction.PIN, ConversationAction.UNPIN -> state(list, UndoKind.PIN) { it.copy(pinned = action == ConversationAction.PIN) }
            ConversationAction.MUTE, ConversationAction.UNMUTE -> state(list, UndoKind.MUTE) { it.copy(muted = action == ConversationAction.MUTE) }
            ConversationAction.ARCHIVE -> state(list, UndoKind.ARCHIVE) { it.copy(archivedAt = clock.now()) }
            ConversationAction.UNARCHIVE -> state(list, UndoKind.ARCHIVE) { it.copy(archivedAt = null) }
            ConversationAction.DELETE -> delete(flags(list, binned = false), list.size, UndoKind.DELETE)
            ConversationAction.RESTORE -> restore(flags(list, binned = true), list.size)
            ConversationAction.DELETE_FOREVER -> marks.eraseNow(flags(list, binned = true))
            ConversationAction.SPAM -> spam(list)
            ConversationAction.NOT_SPAM -> notSpam(list)
            ConversationAction.BLOCK -> block(list)
            ConversationAction.UNBLOCK -> unblock(list)
        }
    }

    /** During the first read only the newest messages of a chat may be here. When the rest cannot be read now, [finish] does the same with it later. */
    private suspend fun whole(ids: List<String>, delete: Boolean) {
        if (indexer.wholeChats(ids)) return
        indexer.change { val after = messages.newestRow(); indexer.unfinished.add(ids.map { Unfinished.Chat(it, delete, clock.now(), after) }) }
    }

    /** All messages are here: what was done with a whole chat before is done with the rest of it. */
    suspend fun finish() {
        val chats = indexer.unfinished.all()
        for (chat in chats) {
            val rows = (if (chat.delete) flags(listOf(chat.id), binned = false) else messages.unreadOf(listOf(chat.id))).filter { it.row > chat.after && it.at <= chat.until }
            if (chat.delete) toBin(rows) else marks.setRead(rows, true)
        }
        indexer.change { indexer.unfinished.drop { it in chats } }
    }

    /** With the hidden copies of texts that went to a group as single SMS. */
    private suspend fun flags(ids: List<String>, binned: Boolean) = (ids + ids.filter(Senders::isGroup).map { Indexer.COPY + it }).chunked(500).flatMap { messages.flagsOf(it, binned) }
    private fun chats(ids: List<String>) = ids.mapTo(HashSet()) { Senders.chatOf(it) }

    private suspend fun read(ids: List<String>) {
        val rows = ids.chunked(500).flatMap { messages.unreadOf(it) }
        if (rows.isEmpty()) return
        val before = marks.before(emptySet(), rows, Mark.READ)
        if (marks.setRead(rows, true)) marks.offer(UndoKind.MARK_READ, ids.size, before)
    }

    override suspend fun markRead(id: ConversationId) { withContext(Dispatchers.Default) { whole(listOf(id.value), delete = false); marks.setRead(messages.unreadOf(listOf(id.value)), true) } }

    private suspend fun unread(ids: List<String>) {
        val rows = ids.mapNotNull { messages.newestIncoming(it)?.row }.chunked(500).flatMap { messages.flags(it) }
        val before = marks.before(emptySet(), rows, Mark.READ)
        if (marks.setRead(rows, false)) marks.offer(UndoKind.MARK_READ, ids.size, before)
    }

    private suspend fun state(ids: List<String>, kind: UndoKind, change: (ChatState) -> ChatState) {
        val before = marks.before(chats(ids), emptyList(), Mark.NONE)
        indexer.change { for (id in ids) user.put(change(stateOf(id))); indexer.choose(ids) }
        marks.offer(kind, ids.size, before)
    }

    private suspend fun stateOf(id: String) = user.state(id) ?: ChatState(id, Senders.chatOf(id))

    /**
     * Into the bin. The message stays in Android's store until the bin is emptied: a crash, a lost index or an
     * uninstall can then never lose it. A message that waits to be sent is left alone; it has "cancel" instead.
     */
    suspend fun delete(rows: List<FlagRow>, count: Int, kind: UndoKind): Int {
        val own = toBin(rows)
        offerBack(own, count, kind)
        return own.size
    }

    suspend fun offerBack(own: List<FlagRow>, count: Int, kind: UndoKind) { if (own.isNotEmpty()) marks.offer(kind, count, Snapshot(emptySet(), own, Mark.BIN, NOTHING)) }

    /**
     * Deleted by the app itself, also after "clean up now". [pick] says what may go, inside the change: what the user starred,
     * restored or moved until then stays, and unread. Returns the rows as they were.
     */
    suspend fun deleteByRule(pick: suspend () -> List<FlagRow>): List<FlagRow> {
        val own = indexer.change { bin(pick()) }
        if (own.isEmpty()) return own
        marks.setRead(own, true)
        if (!settings.settings.value.bin.on) purgeSoon()
        return own
    }

    /** Returns the rows as they were. */
    private suspend fun toBin(rows: List<FlagRow>): List<FlagRow> {
        if (rows.none { it.source != Source.OUTBOX && !it.binned }) return emptyList()
        marks.setRead(rows.filter { it.source != Source.OUTBOX && !it.binned }, true)
        return indexer.change { bin(rows) }.also { if (!settings.settings.value.bin.on) purgeSoon() }
    }

    /** Call inside [Indexer.change]. */
    private suspend fun bin(rows: List<FlagRow>): List<FlagRow> {
        val own = rows.filter { it.source != Source.OUTBOX && !it.binned }
        if (own.isEmpty()) return own
        indexer.clockGuard.check()
        val bin = settings.settings.value.bin
        val now = clock.now()
        indexer.seal(own.filter { it.source == Source.MMS }.map { it.row })
        own.map { it.row }.chunked(500).forEach { messages.bin(it, now, if (bin.on) now + bin.keepDays * DAY else now + UndoCenter.WINDOW + 3_000) }
        marks.refresh(emptySet(), own, moved = false)
        return own
    }

    suspend fun restore(rows: List<FlagRow>, count: Int) {
        if (rows.isEmpty()) return
        val before = marks.before(emptySet(), rows, Mark.BIN)
        indexer.change {
            indexer.unbin(rows)
            marks.refresh(emptySet(), rows, moved = false)
        }
        marks.offer(UndoKind.DELETE, count, before)
    }

    /** One place for every change that can move whole senders: rules, block list, moved marks. */
    private suspend fun resort(ids: List<String>, kind: UndoKind, change: suspend () -> Unit) {
        val chats = chats(ids)
        val rows = chats.chunked(500).flatMap { part -> messages.flagsOfChats(part) }
        val before = marks.before(chats, rows, Mark.MOVED)
        indexer.change {
            change()
            indexer.forgetRules()
            indexer.sortChats(chats)
            marks.refresh(chats)
        }
        marks.offer(kind, ids.size, before)
    }

    private suspend fun clearMoved(id: String) {
        user.state(id)?.takeIf { it.movedTo != null }?.let { user.put(it.copy(movedTo = null)) }
        messages.clearMoved(id)
    }

    override suspend fun move(ids: Set<ConversationId>, to: CategoryId, always: Boolean) = withContext(Dispatchers.Default) {
        if (ids.isEmpty() || to == CategoryId.ALL || !categories.exists(to.value)) return@withContext
        val list = ids.map { it.value }
        resort(list, UndoKind.MOVE) {
            for (id in list) {
                val chat = Senders.chatOf(id)
                if (always && to == CategoryId.SPAM) { markSpam(id); continue }
                clearMoved(id)
                when {
                    always -> { dropCorrections(chat); categories.putRule(SortRule("fix:$chat", to, listOf(RuleCondition.SenderIs(chat)), source = RuleSource.CORRECTION)) }
                    Senders.isOneChat(id) -> user.put(stateOf(id).copy(movedTo = to.value))
                    else -> messages.setMovedOf(id, to.value)
                }
            }
        }
    }

    private suspend fun dropCorrections(chat: String) = categories.rules()
        .filter { it.source == RuleSource.CORRECTION && it.conditions.any { c -> c is RuleCondition.SenderIs && c.key == chat } }.forEach { user.removeRule(it.id) }

    private suspend fun spam(ids: List<String>) = resort(ids, UndoKind.SPAM) { ids.forEach { markSpam(it) } }

    /**
     * Later messages must go to Spam too. For a known company only the same kind of message goes there. Codes and payments
     * of any company stay visible (see Sorter); the ones in this chat go now, because the user pointed at them.
     */
    private suspend fun markSpam(id: String) {
        val chat = Senders.chatOf(id)
        clearMoved(id)
        user.removeBlock("allow:$chat")
        val kinds = if (Senders.isOneChat(chat)) emptyList() else messages.kindsOf(id)
        if (kinds.any { it in Sorter.NEVER_HIDDEN }) messages.setMovedOf(id, CategoryId.SPAM.value)
        val ruled = if (kinds.isEmpty() || messages.brandOf(id) == null) listOf(null) else kinds.filter { it !in Sorter.NEVER_HIDDEN }
        for (kind in ruled) {
            val conditions = listOfNotNull(RuleCondition.SenderIs(chat), kind?.let { RuleCondition.KindIs(enumOr(it, MessageKind.OFFER)) })
            categories.putRule(SortRule("spam:$chat" + kind?.let { ":$it" }.orEmpty(), CategoryId.SPAM, conditions, source = RuleSource.CORRECTION))
        }
        user.put(SpamLogRow(id, clock.now()))
    }

    /** Kept on the allow list, so the sender keeps its normal categories: a rule could only name one. */
    private suspend fun notSpam(ids: List<String>) = resort(ids, UndoKind.SPAM) {
        for (id in ids) {
            val chat = Senders.chatOf(id)
            clearMoved(id)
            categories.rules().filter { it.target == CategoryId.SPAM && it.source == RuleSource.CORRECTION && it.conditions.any { c -> c is RuleCondition.SenderIs && c.key == chat } }.forEach { user.removeRule(it.id) }
            dropBlocks(chat)
            user.put(BlockRow("allow:$chat", kindOf(chat).name, shownSender(id), allow = true, at = clock.now()))
            user.removeSpamLog(id)
        }
    }

    private suspend fun block(ids: List<String>) = resort(ids, UndoKind.BLOCK) {
        for (id in ids) {
            val chat = Senders.chatOf(id)
            clearMoved(id)
            user.removeBlock("allow:$chat")
            user.put(BlockRow("block:$chat", kindOf(chat).name, shownSender(id), allow = false, at = clock.now()))
            user.put(SpamLogRow(id, clock.now()))
        }
    }

    private suspend fun unblock(ids: List<String>) = resort(ids, UndoKind.BLOCK) { ids.forEach { dropBlocks(Senders.chatOf(it)); user.removeSpamLog(it) } }

    private suspend fun dropBlocks(chat: String) = user.blocks().filter { !it.allow && (it.kind == BlockKind.NUMBER.name || it.kind == BlockKind.SENDER_ID.name) && (it.value == chat || indexer.senders.chat(it.value) == chat) }
        .forEach { user.removeBlock(it.id) }

    /** The number or sender ID as the user knows it; the list of blocked senders shows it. */
    private suspend fun shownSender(id: String): String = stringsOf(dao.summary(id)?.participants).singleOrNull() ?: Senders.chatOf(id)

    private fun kindOf(chat: String) = if (Senders.isPerson(chat)) BlockKind.NUMBER else BlockKind.SENDER_ID

    override fun ids(filter: ConversationFilter): Flow<Set<ConversationId>> =
        dao.watchIds(Queries.conversations(filter, "id")).map { list -> list.mapTo(HashSet(), ::ConversationId) as Set<ConversationId> }.distinctUntilChanged().flowOn(Dispatchers.Default)

    override fun marks(filter: ConversationFilter): Flow<List<ChatMark>> = covered { dao.marks(Queries.conversations(filter, Queries.MARK_COLUMNS)) }.map { list ->
        list.map { ChatMark(ConversationId(it.id), it.at, it.unread, CategoryId(it.category), it.pinned, it.muted, it.code && !cover.hides(it.id)) }
    }.distinctUntilChanged().flowOn(Dispatchers.Default)

    override suspend fun markAllRead(filter: ConversationFilter) =
        apply(dao.ids(Queries.conversations(filter.copy(unreadOnly = true), "id")).mapTo(HashSet(), ::ConversationId), ConversationAction.MARK_READ)

    override suspend fun findOrCreate(recipients: List<String>): ConversationId = withContext(Dispatchers.Default) {
        val people = recipients.map { it.trim() }.filter { it.isNotEmpty() }
        require(people.isNotEmpty()) { "No recipient" }
        val chat = indexer.senders.chat(people.first(), people)
        val id = Senders.conversation(chat, CategoryId.PERSONAL.value)
        indexer.change {
            val old = user.state(id)
            if (dao.summary(id) == null && old?.recipients == null) user.put((old ?: ChatState(id, chat)).copy(recipients = stringsText(people)))
        }
        ConversationId(id)
    }

    private class Sql(private val text: String) { fun with(vararg args: Any) = androidx.sqlite.db.SimpleSQLiteQuery(text, args) }

    private companion object {
        const val DAY = 86_400_000L
        val NOTHING = Choices(emptyMap(), emptyMap(), emptyMap())
        val ONE = Sql("SELECT * FROM conversation WHERE id = ? AND sim = -2 ORDER BY binned LIMIT 1")
        val OF_CHAT = Sql("SELECT * FROM conversation WHERE chat = ? AND +sim = -2 AND +binned = 0 ORDER BY lastAt DESC")
        val SIBLINGS = Sql("SELECT * FROM conversation WHERE chat = ? AND id != ? AND +sim = -2 AND +binned = 0 ORDER BY lastAt DESC")
    }
}
