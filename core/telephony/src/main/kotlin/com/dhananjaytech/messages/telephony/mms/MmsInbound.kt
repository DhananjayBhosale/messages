package com.dhananjaytech.messages.telephony.mms

import android.app.Activity
import com.dhananjaytech.messages.model.MmsWaiting
import com.dhananjaytech.messages.telephony.Arrival
import com.dhananjaytech.messages.telephony.Store
import com.dhananjaytech.messages.telephony.StoredRef
import com.dhananjaytech.messages.telephony.receive.ArrivalNotifier
import com.dhananjaytech.messages.telephony.receive.Entry
import com.dhananjaytech.messages.telephony.receive.Inbound
import com.dhananjaytech.messages.telephony.receive.IncomingKind
import com.dhananjaytech.messages.telephony.receive.IncomingSms
import com.dhananjaytech.messages.telephony.receive.Journal
import com.dhananjaytech.messages.telephony.receive.ReceivedTime
import com.dhananjaytech.messages.telephony.receive.Recovery
import com.dhananjaytech.messages.telephony.receive.SmsIntentReader
import com.dhananjaytech.messages.telephony.receive.Step
import com.dhananjaytech.messages.telephony.send.Radio
import com.dhananjaytech.messages.telephony.store.MmsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * The way of a picture message: announcement, a waiting row in Android's store, download, full message, answer to the
 * message centre. The user is told at the announcement, so a slow or failed download never hides a message.
 */
class MmsInbound(
    private val journal: Journal,
    private val store: MmsStore,
    private val files: MmsFiles,
    private val radio: Radio,
    private val notifier: ArrivalNotifier,
    private val index: suspend (StoredRef) -> Arrival?,
    private val changed: suspend (StoredRef) -> Unit,
    private val delivered: suspend (storeId: Long, ok: Boolean) -> Unit,
    /** False = the picture waits for a tap: while roaming, or because the user wants it so. */
    private val mayDownload: suspend (sub: Int) -> Boolean,
    private val ownNumber: suspend (sub: Int) -> String?,
    private val sameNumber: (String, String) -> Boolean,
    private val recovery: Recovery,
    private val scope: CoroutineScope,
    private val now: () -> Long,
    private val bootCount: () -> Int,
    private val isRoaming: (sub: Int) -> Boolean = { false },
) {
    private val lock = Mutex()
    private val showing = ConcurrentHashMap.newKeySet<Long>()
    private val waitingState = MutableStateFlow<Map<StoredRef, MmsWaiting>>(emptyMap())

    /** Picture messages whose content is not on the phone yet, for the chat. */
    val waiting: StateFlow<Map<StoredRef, MmsWaiting>> = waitingState.asStateFlow()

    /** A delivery report for a picture message that we sent. */
    suspend fun report(push: ByteArray) {
        val report = PduReader.read(push) as? DeliveryInd ?: return
        store.findSent(report.messageId)?.let { delivered(it, report.delivered) }
    }

    suspend fun receive(added: Journal.Added) = detached { advance(added.entry.id, fresh = !added.duplicate) }

    suspend fun resume(entry: Entry) = detached { advance(entry.id, fresh = false) }

    /** Our disk is full. The announcement goes into Android's store, and "Download" can start from there. */
    suspend fun receiveWithoutJournal(sms: IncomingSms, push: ByteArray, now: Long): Unit = detached {
        val note = PduReader.read(push) as? NotificationInd ?: return@detached
        val entry = Entry(Inbound.NO_ID, IncomingKind.MMS, Step.RECEIVED, sms, ReceivedTime.alone(now, sms.sentAt), push, null, false, false, 0, 0, now)
        repeat(STORE_TRIES) { round ->
            if (round > 0) delay(STORE_PAUSE)
            val storeId = runCatching { store.findWaiting(note) ?: store.insertWaiting(note, sms.address, entry.receivedAt, sms.sub) }.getOrNull()
            if (storeId != null) {
                tell(storeId)
                runCatching { notifier.waiting(entry.storedAs(storeId)) }
                return@detached
            }
            if (round == 0) runCatching { notifier.plain(entry) }
        }
    }

    /** The user tapped "Download". */
    suspend fun download(storeId: Long): Boolean = detached {
        var id = Inbound.NO_ID
        val found = lock.withLock {
            val entry = journal.byStoreId(IncomingKind.MMS, storeId) ?: runCatching { adopt(storeId) }.getOrNull() ?: return@withLock false
            id = entry.id
            if (entry.step == Step.STORED || entry.step == Step.DONE) return@withLock false
            // A second tap must not take the file away from the download that is running.
            if (entry.step == Step.DOWNLOADING && !isLost(entry)) return@withLock true
            val note = note(entry) ?: return@withLock false
            // Perhaps only Android's store refused it, and the picture is here already.
            finish(entry, note, closed = false) || start(entry, note)
        }
        if (found) show(id)
        found
    }

    /** A waiting message that is only in Android's store: our disk was full, or another app received it. */
    private fun adopt(storeId: Long): Entry? {
        val (note, sms) = store.waiting(storeId) ?: return null
        val id = journal.add(sms, IncomingKind.MMS, PduWriter.announcement(note), sms.sentAt).entry.id
        journal.setStoreId(id, storeId)
        return journal.entry(id)
    }

    suspend fun onDownloaded(entryId: Long, attempt: Int, code: Int) = detached {
        lock.withLock {
            val entry = journal.entry(entryId)?.takeIf { it.step == Step.DOWNLOADING || it.step == Step.ON_DEMAND } ?: return@withLock
            val note = note(entry) ?: return@withLock
            if (code == Activity.RESULT_OK && finish(entry, note, closed = attempt == entry.attempts)) return@withLock
            if (attempt == entry.attempts) stumbled(entry)
        }
        show(entryId)
    }

    private suspend fun advance(id: Long, fresh: Boolean) {
        lock.withLock { step(id, fresh) }
        show(id)
    }

    private suspend fun step(id: Long, fresh: Boolean) {
        val entry = journal.entry(id) ?: return
        if (entry.step == Step.DONE) return
        val note = note(entry) ?: return journal.done(id).let { }
        when (entry.step) {
            Step.RECEIVED -> {
                if (entry.storeId == null && isKnown(entry, note)) return journal.done(id).let { }
                val before = entry.storeId ?: if (fresh) null else runCatching { store.findWaiting(note) }.getOrNull()
                val storeId = before ?: runCatching { store.insertWaiting(note, entry.sms.address, entry.receivedAt, entry.sms.sub) }.getOrNull()
                storeId?.let { journal.setStoreId(id, it) }
                if (!entry.shown && runCatching { notifier.plain(storeId?.let(entry::storedAs) ?: entry) }.getOrDefault(false)) {
                    journal.shown(id)
                    // The download may take long, and a sound that waits for the name of the sender may not.
                    scope.launch { delay(Inbound.OVERDUE); runCatching { notifier.overdue(entry) } }
                }
                if (storeId == null) { journal.attempt(id); return }
                tell(storeId)
                val stored = journal.entry(id) ?: return
                if (withTimeoutOrNull(SETTINGS_TIME) { runCatching { mayDownload(entry.sms.sub) }.getOrNull() } == true) start(stored, note) else wait(stored, note)
            }
            // The file may be complete although the result never reached us.
            Step.DOWNLOADING -> if (!finish(entry, note, closed = false) && isLost(entry)) start(entry, note)
            // Killed before the message centre had its answer.
            Step.STORED -> files.file(name(entry)).takeIf { it.exists() }?.let { conclude(entry, note, read(entry)) }
            Step.ON_DEMAND, Step.DONE -> Unit
        }
    }

    /** The message centre announces a picture again, sometimes under another number, until it is fetched. */
    private fun isKnown(entry: Entry, note: NotificationInd) = runCatching {
        journal.open().any { it.id != entry.id && it.kind == IncomingKind.MMS && it.storeId != null && it.sms.sub == entry.sms.sub && note(it)?.contentLocation == note.contentLocation }
    }.getOrDefault(false)

    /** Android answers a download within minutes. After a restart of the phone the answer never comes. */
    private fun isLost(entry: Entry) = entry.boot != bootCount() || now() - entry.touchedAt !in 0..PATIENCE

    private suspend fun start(entry: Entry, note: NotificationInd): Boolean {
        val file = files.file(name(entry))
        file.delete()
        file.createNewFile()
        journal.downloading(entry.id)
        // Before Android gets the job: if the app is killed now, the alarm looks after it.
        recovery.settle()
        noteWaiting()
        val attempt = journal.entry(entry.id)?.attempts ?: return false
        val started = runCatching { radio.download(entry.sms.sub, note.contentLocation, files.uri(file), entry.id, attempt) }.isSuccess
        if (!started) journal.entry(entry.id)?.let { stumbled(it) }
        return started
    }

    /** Tries again after a pause; after some tries the message waits for the user's tap. */
    private suspend fun stumbled(entry: Entry) {
        files.file(name(entry)).delete()
        if (entry.attempts < DOWNLOAD_ATTEMPTS) journal.setStep(entry.id, Step.RECEIVED) else wait(entry, note(entry))
    }

    private suspend fun wait(entry: Entry, note: NotificationInd?) {
        val told = runCatching { notifier.waiting(entry) }.isSuccess || entry.shown
        // Nobody knows about this message yet, so it must not go to rest: the alarm comes back to it.
        if (!told) { journal.setStep(entry.id, Step.RECEIVED); journal.attempt(entry.id); return }
        journal.setStep(entry.id, Step.ON_DEMAND)
        entry.storeId?.let { runCatching { store.setStatus(it, STATUS_DEFERRED) } }
        // Else the message centre announces it again and again. Not while roaming: the answer costs data too.
        if (note != null && !isRoaming(entry.sms.sub)) runCatching { answer(entry, PduWriter.received(note.transactionId, deferred = true)) }
    }

    /**
     * False when there is no complete message in the file. [closed] = Android says that this download is finished.
     * Without that word the file may still grow, so every announced part must be in it.
     */
    private suspend fun finish(entry: Entry, note: NotificationInd, closed: Boolean): Boolean {
        val message = read(entry) ?: return false
        if (message.status != null && message.status != OK && message.parts.isEmpty() || !closed && !message.whole && !isAlone(entry, message)) return false
        val storeId = entry.storeId ?: return false
        val twin = message.messageId?.let { runCatching { store.findRetrieved(it, storeId) }.getOrNull() }
        if (twin != null) {
            store.delete(storeId)
            journal.done(entry.id)
        } else {
            val from = message.from ?: entry.sms.address
            val others = others(message, entry.sms.sub)
            // An error here leaves the file as it is. The next start tries again; after some tries it waits for a tap.
            runCatching { store.complete(storeId, message, from, others, store.threadId(setOf(from) + others)) }
                .onFailure { if (entry.attempts < STORE_ATTEMPTS) journal.attempt(entry.id) else wait(entry, note); return true }
            journal.stored(entry.id, storeId)
        }
        conclude(entry, note, message)
        return true
    }

    private fun read(entry: Entry): RetrieveConf? =
        files.file(name(entry)).takeIf { it.length() in 1..MAX_FILE }?.let { runCatching { it.readBytes() }.getOrNull() }?.let(PduReader::read) as? RetrieveConf

    /** One picture without an envelope does not say how long it is. When nothing was added for a while, it is complete. */
    private fun isAlone(entry: Entry, message: RetrieveConf) =
        !message.contentType.contains("multipart", ignoreCase = true) && System.currentTimeMillis() - files.file(name(entry)).lastModified() > QUIET

    /** Android's store has the message: the message centre may forget it, and so may we. */
    private fun conclude(entry: Entry, note: NotificationInd, message: RetrieveConf?) {
        runCatching { answer(entry, if (entry.attempts <= 1) PduWriter.received(note.transactionId) else PduWriter.acknowledged(message?.transactionId ?: note.transactionId)) }
        files.file(name(entry)).delete()
        journal.sortFresh(entry.id)
    }

    /** Sorts and shows a stored message. Without the lock: sorting may take long, and other messages go on. */
    private suspend fun show(id: Long) {
        if (!showing.add(id)) return
        try {
            val entry = journal.entry(id)?.takeIf { it.step == Step.STORED } ?: return
            val storeId = entry.storeId ?: return
            val arrival = withTimeoutOrNull(SORT_LIMIT) { runCatching { index(StoredRef(Store.MMS, storeId)) }.getOrNull() }
            val read = runCatching { store.isRead(storeId) != false }.getOrDefault(false)
            val sorted = !read && arrival != null && runCatching { notifier.sorted(entry, arrival, improves = entry.shown) }.isSuccess
            var told = read || sorted || entry.shown
            if (!told) runCatching { notifier.plain(entry) }.onSuccess { told = true; if (it) journal.shown(id) }
            if (!read && !sorted) runCatching { notifier.overdue(entry) }
            // Not shown: again and again. Shown but not sorted: some more tries; the index also finds it by itself later.
            if (read || sorted || told && entry.attempts >= SORT_ATTEMPTS) journal.done(id) else journal.attempt(id)
        } finally {
            showing.remove(id)
        }
    }

    /**
     * Everybody in the group except the sender and us. Many SIMs do not know their own number. With one recipient it
     * is ours anyway; with more, our own number then stays in the list, because leaving out a real person is worse.
     */
    private suspend fun others(message: RetrieveConf, sub: Int): List<String> {
        val all = (message.to + message.cc).distinct()
        if (all.size <= 1) return emptyList()
        val own = ownNumber(sub)
        return all.filter { (own == null || !sameNumber(it, own)) && (message.from == null || !sameNumber(it, message.from)) }
    }

    private fun answer(entry: Entry, pdu: ByteArray) = radio.sendMmsAnswer(entry.sms.sub, files.uri(files.write("answer-${entry.id}-${now()}.pdu", pdu)))

    private suspend fun tell(storeId: Long) { withTimeoutOrNull(3_000) { runCatching { changed(StoredRef(Store.MMS, storeId)) } } }

    private fun note(entry: Entry) = entry.push?.let(PduReader::read) as? NotificationInd

    private fun name(entry: Entry) = "in-${entry.id}.pdu"

    private suspend fun <T> detached(block: suspend () -> T): T = scope.async { block().also { recovery.settle(); noteWaiting() } }.await()

    /** Brings [waiting] up to date with the disk. */
    fun noteWaiting() {
        val open = runCatching { journal.open() }.getOrNull() ?: return
        waitingState.value = open.filter { it.kind == IncomingKind.MMS && it.storeId != null && it.step != Step.STORED }.associate { entry ->
            val note = note(entry)
            StoredRef(Store.MMS, entry.storeId!!) to MmsWaiting(
                sizeBytes = note?.sizeBytes?.takeIf { it > 0 },
                expiresAt = note?.expiry?.let { if (note.expiryIsRelative) entry.receivedAt + it * 1_000 else it * 1_000 },
                // Between two tries it goes on by itself, so it is still "downloading" for the user.
                downloading = entry.step != Step.ON_DEMAND,
                failed = entry.step == Step.ON_DEMAND && entry.attempts > 0,
            )
        }
    }

    companion object {
        /** The announcement of a picture message. Null = the push is something else. [unknown] = the sender when it names none. */
        fun announcement(push: ByteArray, sub: Int, now: Long, unknown: String): IncomingSms? {
            val note = PduReader.read(push) as? NotificationInd ?: return null
            return IncomingSms(
                identity = identity(note, sub), address = note.from ?: unknown,
                body = note.subject.orEmpty(), sentAt = now, sub = sub, subject = note.subject,
            )
        }

        /** An announcement that cannot be read. Null = the push is something else, such as a delivery report. */
        fun unreadable(push: ByteArray, sub: Int, now: Long, text: String, unknown: String): IncomingSms? {
            val type = PduReader.type(push)
            if (type != null && type != MessageType.NOTIFICATION_IND) return null
            return IncomingSms(SmsIntentReader.identity(listOf(push), sub), unknown, text, sentAt = now, sub = sub)
        }

        private const val OK = 128
        private const val MAX_FILE = 16L * 1024 * 1024
        private const val QUIET = 30_000L
        private const val STORE_ATTEMPTS = 8
        private const val STORE_TRIES = 3
        private const val STORE_PAUSE = 2_000L
        private const val STATUS_DEFERRED = 131
        private const val DOWNLOAD_ATTEMPTS = 4
        private const val SORT_ATTEMPTS = 8
        private const val PATIENCE = 15 * 60_000L
        private const val SORT_LIMIT = 60_000L
        private const val SETTINGS_TIME = 2_000L
    }
}

/** Names one announcement on one SIM. */
internal fun identity(note: NotificationInd, sub: Int) = "mms:${note.contentLocation}:${note.transactionId}:$sub"
