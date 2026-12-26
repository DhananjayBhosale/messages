package com.dhananjaytech.messages.data.repo

import androidx.paging.Pager
import androidx.paging.PagingData
import androidx.paging.map
import com.dhananjaytech.messages.data.MessageIds
import com.dhananjaytech.messages.data.correctionOf
import com.dhananjaytech.messages.data.correctionText
import com.dhananjaytech.messages.data.db.AccountRow
import com.dhananjaytech.messages.data.db.CorrectionRow
import com.dhananjaytech.messages.data.db.MessageRow
import com.dhananjaytech.messages.data.db.MoneyWithMessage
import com.dhananjaytech.messages.data.db.SavedCorrectionRow
import com.dhananjaytech.messages.data.db.SimKey
import com.dhananjaytech.messages.data.db.SumRow
import com.dhananjaytech.messages.data.index.AccountFacts
import com.dhananjaytech.messages.data.index.Indexer
import com.dhananjaytech.messages.data.index.MoneyBook
import com.dhananjaytech.messages.data.index.Senders
import com.dhananjaytech.messages.data.index.sortInput
import com.dhananjaytech.messages.data.insightOf
import com.dhananjaytech.messages.intel.Detail
import com.dhananjaytech.messages.intel.Money
import com.dhananjaytech.messages.model.AccountId
import com.dhananjaytech.messages.model.AccountKind
import com.dhananjaytech.messages.model.AppClock
import com.dhananjaytech.messages.model.ConversationId
import com.dhananjaytech.messages.model.Correction
import com.dhananjaytech.messages.model.MessageId
import com.dhananjaytech.messages.model.MoneyAccount
import com.dhananjaytech.messages.model.MoneyEntry
import com.dhananjaytech.messages.model.MoneyFacts
import com.dhananjaytech.messages.model.SimFilter
import com.dhananjaytech.messages.model.MoneyRepository
import com.dhananjaytech.messages.model.MoneySummary
import com.dhananjaytech.messages.model.NotRecognised
import com.dhananjaytech.messages.model.SavedCorrection
import com.dhananjaytech.messages.model.SimId
import com.dhananjaytech.messages.model.UndoKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

@OptIn(ExperimentalCoroutinesApi::class)
class RealMoney(
    private val indexer: Indexer, private val mapper: Mapper, private val messages: RealMessages, private val book: MoneyBook, private val undo: UndoCenter, private val clock: AppClock,
    /** Main currency of the summary: "INR". */
    private val currency: String = "INR",
    private val cover: Cover,
) : MoneyRepository {
    private val dao = indexer.db.money()
    private val texts = indexer.db.messages()

    /** While Money is locked, its lists are empty. A payment of a locked chat is not in them either, nor an account that comes from one. */
    private fun <T> open(empty: T, read: (Set<String>) -> Flow<T>): Flow<T> =
        combine(cover.money, cover.chats, ::Pair).flatMapLatest { (locked, chats) -> if (locked) flowOf(empty) else read(chats) }.flowOn(Dispatchers.Default)

    /** A payment can move into a locked chat or the bin without a change of its own row, so whoever shows one looks at the messages too. */
    private fun changes(vararg tables: String) = indexer.db.invalidationTracker.createFlow(*tables)

    override val accounts: Flow<List<MoneyAccount>> = open(emptyList()) { chats ->
        // Which accounts come from a locked chat changes with the messages too.
        (if (chats.isEmpty()) dao.accounts() else combine(dao.accounts(), changes("message", "money_entry")) { list, _ -> list }).map { list -> val hidden = chats.flatMapTo(HashSet()) { dao.accountsOf(it) }; AccountFacts.groups(list.filter { it.id !in hidden }).map { it.model() } }
    }.distinctUntilChanged().flowOn(Dispatchers.Default)

    override fun entries(accountId: AccountId?): Flow<PagingData<MoneyEntry>> = open(noPages()) { chats ->
        val ids = if (accountId == null) flowOf(emptyList()) else dao.accounts().map { list -> rowsOf(list, accountId).map { it.id }.ifEmpty { listOf(accountId.value) } }.distinctUntilChanged()
        ids.flatMapLatest { Pager(Queries.LIST) { dao.paged(accountId == null, it, Cover.text(chats)) }.flow.map { page -> page.map { it.model() } } }
    }

    /** All rows of the account that [id] is one of. */
    private fun rowsOf(all: List<AccountRow>, id: AccountId): List<AccountRow> = AccountFacts.groups(all).firstOrNull { g -> g.rows.any { it.id == id.value } }?.rows.orEmpty()

    override fun recent(limit: Int): Flow<List<MoneyEntry>> = open(emptyList<MoneyEntry>()) { chats -> dao.recent(limit, Cover.text(chats)).map { list -> list.map { it.model() } } }.distinctUntilChanged().flowOn(Dispatchers.Default)

    override fun recent(limit: Int, sim: SimFilter): Flow<List<MoneyEntry>> =
        open(emptyList<MoneyEntry>()) { chats -> dao.recent(limit, sim.key(), Cover.text(chats)).map { list -> list.map { it.model() } } }.distinctUntilChanged().flowOn(Dispatchers.Default)

    override fun forMessages(ids: Set<MessageId>): Flow<Map<MessageId, MoneyFacts>> = if (ids.isEmpty()) flowOf(emptyMap()) else
        combine(changes("money_entry", "correction", "message"), cover.chats, cover.money) { _, chats, locked ->
            val refs = if (locked) emptyList() else messages.refs(ids).filter { it.conversation !in chats }
            val entries = refs.map { it.row }.chunked(500).flatMap { dao.entries(it, Cover.text(chats)) }.associateBy { it.money.row }
            val fixes = refs.map { it.fingerprint }.chunked(500).flatMap { dao.corrections(it) }.associateBy { it.fingerprint }
            buildMap {
                for (ref in refs) {
                    val fix = correctionOf(fixes[ref.fingerprint]?.json)
                    MoneyFacts(entries[ref.row]?.model(), fix, fix?.spendCategory).takeIf { it != MoneyFacts() }?.let { put(MessageIds.of(ref), it) }
                }
            }
        }.distinctUntilChanged().flowOn(Dispatchers.Default)

    /** Facts of one message: they are open when Money and its chat are. */
    override fun entry(messageId: MessageId): Flow<MoneyEntry?> = combine(changes("money_entry", "message"), cover.chats, cover.money) { _, chats, locked -> messages.rowNow(messageId)?.takeIf { !locked }?.let { dao.entry(it.row, Cover.text(chats)) }?.model() }.distinctUntilChanged().flowOn(Dispatchers.Default)

    override fun summary(from: Long, until: Long): Flow<MoneySummary> = open(emptyList<SumRow>()) { chats -> dao.sums(from, until, currency, Cover.text(chats)) }.map { rows ->
        fun total(incoming: Boolean) = Money(rows.filter { it.incoming == incoming }.sumOf { it.total }, currency)
        MoneySummary(total(true), total(false), rows.sumOf { it.number })
    }.distinctUntilChanged()

    override val notRecognised: Flow<List<NotRecognised>> = open(emptyList<NotRecognised>()) { chats ->
        texts.notRecognised(Cover.text(chats)).map { list -> list.map { row -> mapper.message(row).let { NotRecognised(it, it.insight?.sender?.name ?: row.address) } } }
    }.distinctUntilChanged().flowOn(Dispatchers.Default)

    override suspend fun correct(messageId: MessageId, correction: Correction, remember: Boolean) = withContext(Dispatchers.Default) {
        // Everything is looked up inside the change: another correction may be on its way.
        val done = indexer.change {
            val row = messages.rowNow(messageId) ?: return@change null
            val before = correctionOf(dao.correction(row.fingerprint)?.json)
            val merged = correction.over(before)
            val seller = (insightOf(row.insight)?.detail as? Detail.Transaction)?.counterparty
            val savedId = "fix:${row.chat}:${seller.orEmpty().lowercase()}"
            val oldSaved = dao.saved().firstOrNull { it.id == savedId }
            // An amount or a date belongs to one message only, and a name without a payee would name every such payment.
            val habit = correction.over(correctionOf(oldSaved?.json)).copy(amount = null, at = null).let { if (seller == null) it.copy(counterparty = null) else it }
            val saved = if (remember && habit != Correction()) SavedCorrectionRow(savedId, row.chat, seller, correctionText(habit), clock.now()) else null
            dao.put(CorrectionRow(row.fingerprint, correctionText(merged), clock.now()))
            if (saved != null) dao.put(saved)
            apply(row, seller, all = saved != null)
            Done(row.fingerprint, seller, before, merged, oldSaved, saved)
        } ?: return@withContext
        undo.offer(UndoKind.OTHER, 1) {
            indexer.change {
                val row = messages.rowNow(messageId)?.takeIf { it.fingerprint == done.fingerprint } ?: return@change
                val now = dao.correction(row.fingerprint)
                val back = correctionOf(now?.json)?.without(done.written, done.before) ?: return@change
                if (back == Correction()) dao.removeCorrection(row.fingerprint) else dao.put(CorrectionRow(row.fingerprint, correctionText(back), now?.at ?: clock.now()))
                val forget = done.saved != null && dao.saved().firstOrNull { it.id == done.saved.id } == done.saved
                if (forget) { if (done.oldSaved == null) dao.removeSaved(done.saved!!.id) else dao.put(done.oldSaved) }
                apply(row, done.seller, all = forget)
            }
        }
    }

    /** What a correction did, for its undo. */
    private class Done(val fingerprint: Long, val seller: String?, val before: Correction?, val written: Correction, val oldSaved: SavedCorrectionRow?, val saved: SavedCorrectionRow?)

    /** Takes back what [written] says, field by field. What somebody chose after it stays. */
    private fun Correction.without(written: Correction, before: Correction?): Correction {
        val old = before ?: Correction()
        fun <T> back(now: T, wrote: T, was: T) = if (now == wrote) was else now
        return Correction(
            back(amount, written.amount, old.amount), back(incoming, written.incoming, old.incoming), back(at, written.at, old.at), back(accountId, written.accountId, old.accountId),
            back(counterparty, written.counterparty, old.counterparty), back(spendCategory, written.spendCategory, old.spendCategory), back(notMoney, written.notMoney, old.notMoney),
        )
    }

    /** This correction on top of an earlier one. */
    private fun Correction.over(before: Correction?) = if (before == null || notMoney) this else Correction(
        amount ?: before.amount, incoming ?: before.incoming, at ?: before.at, accountId ?: before.accountId, counterparty ?: before.counterparty, spendCategory ?: before.spendCategory,
    )

    override fun correction(messageId: MessageId): Flow<Correction?> = combine(changes("correction", "message"), cover.chats, cover.money) { _, chats, locked -> messages.rowNow(messageId)?.takeIf { !locked && it.conversation !in chats }?.let { correctionOf(dao.correction(it.fingerprint)?.json) } }
        .distinctUntilChanged().flowOn(Dispatchers.Default)

    override fun spendCategory(messageId: MessageId): Flow<String?> = correction(messageId).map { it?.spendCategory }.distinctUntilChanged()

    /** Kept as a correction, so a backup carries it and a rebuild keeps it. */
    override suspend fun setSpendCategory(messageId: MessageId, key: String?) = withContext(Dispatchers.Default) {
        indexer.change {
            val row = messages.rowNow(messageId) ?: return@change
            val next = (correctionOf(dao.correction(row.fingerprint)?.json) ?: Correction()).copy(spendCategory = key)
            if (next == Correction()) dao.removeCorrection(row.fingerprint) else dao.put(CorrectionRow(row.fingerprint, correctionText(next), clock.now()))
            apply(row, null, all = false)
        }
    }

    /** Works out the money of this message again, and with [all] of every message the saved correction fits. */
    private suspend fun apply(row: MessageRow, seller: String?, all: Boolean) {
        book.forget()
        val rows = if (all) texts.paymentsOf(row.chat).filter { it.row == row.row || (insightOf(it.insight)?.detail as? Detail.Transaction)?.counterparty.equals(seller, ignoreCase = true) } else listOf(row)
        val fresh = rows.map { one -> one.copy(spend = book.entryOf(one, insightOf(one.insight))?.spend) }
        // Many payments of one bank: their bills are matched and their chats are counted once, at the end.
        for ((spend, same) in fresh.groupBy({ it.spend }, { it.row })) same.chunked(500).forEach { texts.setSpend(it, spend) }
        indexer.facts(fresh)
        indexer.sortAgain(fresh.map { it.sortInput() })
    }

    override val corrections: Flow<List<SavedCorrection>> = open(emptyList<SavedCorrection>()) { chats ->
        val senders = chats.mapTo(HashSet(), Senders::chatOf)
        dao.watchSaved().map { list -> list.filter { it.senderKey !in senders }.mapNotNull { it.model() } }
    }.distinctUntilChanged()

    /** For a backup: also while Money is locked. */
    suspend fun allCorrections(): List<SavedCorrection> = dao.saved().mapNotNull { it.model() }

    private fun SavedCorrectionRow.model() = correctionOf(json)?.let { SavedCorrection(id, senderKey, counterparty, it, at) }

    override suspend fun forget(correctionId: String) = withContext(Dispatchers.Default) {
        val saved = dao.saved().firstOrNull { it.id == correctionId } ?: return@withContext
        // The book forgets it also when no payment of this sender is left.
        suspend fun again() { book.forget(); texts.newestPaymentOf(saved.senderKey)?.let { apply(it, saved.counterparty, all = true) } }
        indexer.change { dao.removeSaved(correctionId); again() }
        undo.offer(UndoKind.OTHER, 1) { indexer.change { dao.put(saved); again() } }
    }

    /** From a backup: a correction that this phone already has wins. */
    suspend fun keep(row: MessageRow, correction: Correction) = indexer.change {
        if (dao.correction(row.fingerprint) == null) { dao.put(CorrectionRow(row.fingerprint, correctionText(correction), clock.now())); apply(row, null, all = false) }
    }

    suspend fun keep(saved: SavedCorrection) = indexer.change {
        if (dao.saved().any { it.id == saved.id }) return@change
        dao.put(SavedCorrectionRow(saved.id, saved.senderKey, saved.counterparty, correctionText(saved.correction), saved.madeAt))
        texts.newestPaymentOf(saved.senderKey)?.let { apply(it, saved.counterparty, all = true) } ?: book.forget()
    }

    /** The first row is the account's own one; what the user said stands there, and only there. */
    private suspend fun change(id: AccountId, make: (AccountRow, first: Boolean) -> AccountRow) = indexer.change {
        val rows = rowsOf(dao.accountsNow(), id).ifEmpty { listOfNotNull(dao.account(id.value)) }
        rows.forEachIndexed { i, row -> dao.put(make(row, i == 0)) }
        book.forget()
    }

    override suspend fun rename(id: AccountId, name: String) = change(id) { row, first -> row.copy(userName = if (first) name.trim().ifEmpty { null } else null) }

    override suspend fun setHidden(id: AccountId, hidden: Boolean) = change(id) { row, _ -> row.copy(hidden = hidden) }

    override suspend fun setKind(id: AccountId, kind: AccountKind?) = change(id) { row, first -> row.copy(userKind = if (first) kind?.name else null) }

    private fun AccountFacts.Group.model(): MoneyAccount {
        val found = enumOr(rows.map { it.kind }.reduce(AccountFacts::surer), AccountKind.OTHER)
        val chosen = rows.firstNotNullOfOrNull { it.userKind }?.let { enumOr(it, AccountKind.OTHER) }
        val kind = chosen ?: found
        val closed = AccountFacts.isClosed(rows)
        val balance = rows.filter { it.balance != null }.maxByOrNull { it.balanceAt ?: 0 }?.takeIf { !closed }
        val due = rows.filter { it.due != null }.maxByOrNull { it.dueAt ?: 0 }?.takeIf { !closed }
        val left = rows.filter { it.available != null }.maxByOrNull { it.availableAt ?: 0 }?.takeIf { !closed }
        val owes = kind == AccountKind.CREDIT_CARD || kind == AccountKind.LOAN
        return MoneyAccount(
            id = AccountId(main.id), name = rows.firstNotNullOfOrNull { it.userName } ?: main.brand, kind = kind, ending = main.ending, balance = balance?.let { Money(it.balance!!, it.balanceCurrency ?: "INR") },
            due = due?.let { Money(it.due!!, it.dueCurrency ?: "INR") }, asOf = if (owes) due?.dueAt ?: balance?.balanceAt else balance?.balanceAt ?: due?.dueAt,
            simId = main.sim.takeIf { it != SimKey.UNKNOWN }?.let(::SimId), hidden = rows.any { it.hidden }, foundKind = found, kindByUser = chosen != null, closed = closed,
            available = left?.let { Money(it.available!!, it.availableCurrency ?: "INR") }, availableAt = left?.availableAt, paidAt = rows.mapNotNull { it.paidAt }.maxOrNull(), also = rows.drop(1).mapTo(HashSet()) { AccountId(it.id) },
        )
    }

    private fun MoneyWithMessage.model() = MoneyEntry(
        messageId = MessageIds.of(source, providerId, outbox), conversationId = ConversationId(conversation), accountId = money.account?.let(::AccountId), amount = Money(money.amount, money.currency),
        incoming = money.incoming, counterparty = money.counterparty, at = money.at, spendCategory = money.spend, status = enumOr(money.status.removePrefix(MoneyBook.UNSURE), Detail.Transaction.Status.DONE), corrected = money.corrected,
        directionSure = !money.status.startsWith(MoneyBook.UNSURE), sameAs = sameProviderId?.let { MessageIds.of(sameSource!!, it, sameOutbox) },
    )
}
