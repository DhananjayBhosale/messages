package com.dhananjaytech.messages.telephony

import android.content.Context
import android.database.ContentObserver
import android.database.SQLException
import android.net.Uri
import android.provider.ContactsContract.PhoneLookup
import android.provider.Settings
import com.dhananjaytech.messages.model.Conversation
import com.dhananjaytech.messages.model.ConversationId
import com.dhananjaytech.messages.model.Message
import com.dhananjaytech.messages.model.MessageId
import com.dhananjaytech.messages.model.MmsWaiting
import com.dhananjaytech.messages.model.Sim
import com.dhananjaytech.messages.model.SimChoice
import com.dhananjaytech.messages.model.SimId
import com.dhananjaytech.messages.model.SimRule
import com.dhananjaytech.messages.model.settings.AppSettings
import com.dhananjaytech.messages.model.settings.LockScope
import com.dhananjaytech.messages.model.settings.LockScreenText
import com.dhananjaytech.messages.model.settings.LockSettings
import com.dhananjaytech.messages.model.signed
import com.dhananjaytech.messages.telephony.alarm.ReminderAlarms
import com.dhananjaytech.messages.telephony.alarm.SystemAlarms
import com.dhananjaytech.messages.telephony.db.TelephonyDb
import com.dhananjaytech.messages.telephony.health.Health
import com.dhananjaytech.messages.telephony.mms.ImageFitter
import com.dhananjaytech.messages.telephony.mms.MmsFiles
import com.dhananjaytech.messages.telephony.mms.MmsInbound
import com.dhananjaytech.messages.telephony.notify.ButtonPress
import com.dhananjaytech.messages.telephony.notify.Buttons
import com.dhananjaytech.messages.telephony.notify.Channels
import com.dhananjaytech.messages.telephony.notify.Notifier
import com.dhananjaytech.messages.telephony.notify.Pictures
import com.dhananjaytech.messages.telephony.receive.BeforeUnlock
import com.dhananjaytech.messages.telephony.receive.Inbound
import com.dhananjaytech.messages.telephony.receive.Journal
import com.dhananjaytech.messages.telephony.receive.Model
import com.dhananjaytech.messages.telephony.receive.Recovery
import com.dhananjaytech.messages.telephony.role.DefaultApp
import com.dhananjaytech.messages.telephony.send.Composer
import com.dhananjaytech.messages.telephony.send.Drafts
import com.dhananjaytech.messages.telephony.send.GroupChats
import com.dhananjaytech.messages.telephony.send.Outbox
import com.dhananjaytech.messages.telephony.send.OutboxTable
import com.dhananjaytech.messages.telephony.send.Outgoing
import com.dhananjaytech.messages.telephony.send.PhoneState
import com.dhananjaytech.messages.telephony.send.Radio
import com.dhananjaytech.messages.telephony.send.SystemRadio
import com.dhananjaytech.messages.telephony.sim.SimReader
import com.dhananjaytech.messages.telephony.sim.Sims
import com.dhananjaytech.messages.telephony.sim.Sims.Companion.dressed
import com.dhananjaytech.messages.telephony.store.MmsStore
import com.dhananjaytech.messages.telephony.store.SmsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicBoolean

/** When nobody knows the user's settings: everything counts as locked, nothing on the locked phone, and no download that may cost money. */
internal val CAREFUL: AppSettings = AppSettings().let {
    it.copy(lock = LockSettings(LockScope.WHOLE_APP, also = setOf(LockScope.MONEY, LockScope.CHOSEN_CHATS)), notifications = it.notifications.copy(preview = false, lockScreen = LockScreenText.HIDE_ALL), sending = it.sending.copy(autoDownloadMms = false))
}

/** The Application implements this. [telephony] is made at the first use, and may be asked for on any thread. */
interface TelephonyHost {
    val telephony: Telephony

    companion object {
        private var alone: Pair<Context, Telephony>? = null

        /**
         * For the receivers. When the rest of the app cannot start (a broken database, a full disk), messages are still
         * stored, shown and sent, only without sorting.
         */
        fun of(context: Context): Telephony {
            val app = context.applicationContext
            val whole = try {
                (app as? TelephonyHost)?.telephony
            } catch (_: Throwable) {
                null
            }
            return (whole ?: alone(app)).also { it.start() }
        }

        @Synchronized
        private fun alone(app: Context): Telephony = alone?.takeIf { it.first === app }?.second ?: Telephony(app, null).also { alone = app to it }
    }
}

/** Everything around SMS and MMS: receiving, sending, SIMs, notifications, alarms. One for the process. [ports] null = no index. */
class Telephony(
    context: Context,
    private val ports: TelephonyPorts?,
    private val scope: CoroutineScope = backgroundScope,
    private val now: () -> Long = System::currentTimeMillis,
    radio: Radio = SystemRadio(context.applicationContext),
) {
    private val app = context.applicationContext
    private val zone: () -> ZoneId = ZoneId::systemDefault
    private val boot = { bootCount(app) }
    private val db = TelephonyDb.of(app)
    private val alarms = SystemAlarms(app, now)
    private val journal = Journal(db, now, boot)
    private val recovery = Recovery(journal, alarms.recovery) { BeforeUnlock.isWaiting(app) }
    private val smsStore = SmsStore(app)
    private val mmsStore = MmsStore(app)
    private val files = MmsFiles(app)
    private val simReader = SimReader(app)
    private val settings = ports?.settings ?: flowOf(CAREFUL)
    private val started = AtomicBoolean()

    val defaultApp = DefaultApp(app)
    val sims = Sims(simReader, settings, { id -> ports?.conversations?.conversation(id) ?: flowOf(null) }, scope)
    private val channels = Channels(app)

    /** The chat that the user is looking at, or null. Its messages need no notification. Set it to null when the app is left. */
    @Volatile
    var conversationOnScreen: ConversationId? = null
        set(value) {
            field = value
            if (value != null) scope.launch { notifier.cancelConversation(value) }
        }

    private val notifier: Notifier = Notifier(
        context = app, channels = channels, pictures = Pictures(app),
        settings = { settings.first() },
        sims = ::simsNow,
        contactName = ::contactName,
        known = ::known,
        chatOf = ::chatOf,
        conversationOnScreen = { conversationOnScreen },
        arrivalOf = { ref -> ports?.index(ref) },
        isRead = { ref -> runCatching { if (ref.store == Store.MMS) mmsStore.isRead(ref.id) ?: true else smsStore.isRead(ref.id) ?: true }.getOrNull() },
        now = now, zone = zone,
    )

    val outbox: Outbox = Outbox(
        table = OutboxTable(db, now, boot), sms = smsStore, mms = mmsStore, files = files, fitter = ImageFitter(app), radio = radio,
        phone = object : PhoneState {
            override fun isDefaultApp() = defaultApp.isDefault()
            override fun isSimPresent(sub: Int) = simReader.isPresent(sub)
            override fun bootCount() = boot()
        },
        alarm = alarms.outbox, scope = scope, now = now,
        changed = { ref, was -> ports?.changed(ref, was) },
        finished = { notifier.sendResult(it) },
    )

    private val groups = GroupChats(mmsStore, scope)

    /** Null only when the app runs without its index. */
    val composer: Composer? = ports?.let { Composer(it, outbox, Drafts(it, db, scope, ::sentLately), settings.stateIn(scope, SharingStarted.Eagerly, AppSettings()), groups, scope, now) }

    internal val mmsInbound: MmsInbound = MmsInbound(
        journal = journal, store = mmsStore, files = files, radio = radio, notifier = notifier,
        index = { ref -> ports?.index(ref)?.also { if (it.conversation.participants.size > 1) groups.saw(it.conversation.id) } }, changed = { ref -> ports?.changed(ref) },
        delivered = { storeId, ok -> outbox.onMmsDelivered(storeId, ok) },
        // When the settings do not come: the cheap choice.
        mayDownload = { sub -> settingsNow().sending.let { it.autoDownloadMms && (it.autoDownloadWhenRoaming || !simReader.isRoaming(sub)) } }, ownNumber = ::ownNumber, sameNumber = ::sameNumber,
        recovery = recovery, scope = scope, now = now, bootCount = boot, isRoaming = simReader::isRoaming,
    )

    /** What was found out before the message had its row gets the id of the row. */
    private fun placed(found: Arrival): (StoredRef) -> Arrival = { ref -> found.copy(message = found.message.copy(id = ports!!.messageId(ref))) }

    /** The first message after a cold start waits longer for its sorting. */
    @Volatile private var hasSorted = false

    internal val inbound: Inbound = Inbound(
        journal, smsStore, notifier, { ref -> ports?.index(ref).also { hasSorted = true } }, recovery, scope, mmsInbound::resume,
        preview = { entry -> ports?.preview(entry.sms, entry.receivedAt)?.let(::placed).also { hasSorted = true } },
        model = ports?.model?.let { reader ->
            Model({ sms -> reader.read(sms.address, sms.body) }, { entry, reading -> ports.preview(entry.sms, entry.receivedAt, reading)?.let(::placed) }, { ref, reading -> ports.index(ref, reading) })
        },
        plainAfter = { if (hasSorted || ports == null) Inbound.PLAIN_AFTER else Inbound.PLAIN_AFTER_START },
    )

    internal val reminders = ReminderAlarms(ports?.reminders, alarms.reminders, db, notifier::reminder, notifier::keepReminders, now, zone)

    internal val buttons = Buttons(ports, notifier, ::markRead, ::reply, outbox::retry, mmsInbound::download, now, zone)

    val health = Health(app, defaultApp, channels, alarms, notifier, sims, smsStore, db) { settingsNow() }

    /** Call when the app starts, after the first unlock. Again is harmless. */
    fun start() {
        if (!started.compareAndSet(false, true)) return
        scope.launch { resume() }
        scope.launch { composer?.finishDrafts() }
        scope.launch { outbox.tick() }
        scope.launch { mmsInbound.noteWaiting() }
        val ports = ports ?: return
        scope.launch { ports.reminders.reminders().collect { runCatching { reminders.tick() } } }
        scope.launch { combine(settings, ports.categories, ::Pair).collect { (all, categories) -> runCatching { notifier.syncChannels(all, categories, ports::categoryName) } } }
        watchStore()
    }

    /** The app came to the front, or Android said that the SMS role changed. */
    fun refresh() {
        simReader.refresh()
        val had = defaultApp.held.value
        val has = defaultApp.refresh()
        if (had && !has) lost() else if (!had && has) scope.launch { resume(); outbox.tick() }
        // Perhaps there is room on the disk again.
        scope.launch { composer?.finishDrafts() }
    }

    private suspend fun sentLately(chat: ConversationId): List<String> =
        ports?.conversations?.conversation(chat)?.first()?.participants?.firstOrNull()?.let { smsStore.sentTo(it.address, now() - DAY) }.orEmpty()

    /** Messages that the user has not sent yet, for the index alone: with their words, also those of a locked chat. [ids] null = all. */
    fun unsent(ids: List<Long>? = null): List<Message> {
        val composer = composer ?: return emptyList()
        val items = if (ids == null) outbox.waitingOrRefused() else ids.mapNotNull(outbox::item)
        return items.filter { it.storeId == null }.mapNotNull(composer::message)
    }

    /** Picture messages that are not on the phone yet: `Message.waiting`. Sends a new map at every step of a download. */
    val waitingMms: StateFlow<Map<StoredRef, MmsWaiting>> get() = mmsInbound.waiting

    /** `MessageRepository.download`. False = there is nothing to download at [ref]. */
    suspend fun download(ref: StoredRef): Boolean = ref.store == Store.MMS && mmsInbound.download(ref.id)

    internal suspend fun resume(failuresBefore: Int = 0) {
        // "New message" goes only when the message itself can take its place.
        runCatching { BeforeUnlock.adopt(app, journal, now) }.onSuccess { runCatching { notifier.cancel(Notifier.LOCKED) } }
        // Another app has the role: it stores the messages now, and Android would refuse ours.
        if (defaultApp.isDefault()) inbound.resume(failuresBefore) else alarms.recovery.disarm()
    }

    internal suspend fun onSystemEvent() {
        refresh()
        resume()
        outbox.tick()
        reminders.tick()
    }

    /** An answer to a call that the user did not take. */
    internal suspend fun respond(people: List<String>, text: String, sub: Int?) {
        val chat = withTimeoutOrNull(FIND_LIMIT) { runCatching { ports?.conversations?.findOrCreate(people) }.getOrNull() }
        val all = settingsNow()
        val sending = all.sending
        // Not from [sims]: its list is still empty when the app has just started.
        // "Always reply with this SIM" also counts for a call on the other one.
        // No SIM is known: the message then stays as "not sent" instead of going out on a guessed one.
        val fixed = chat?.let { all.chats[it]?.simId?.value }?.takeIf(simReader::isPresent)
        val sim = fixed ?: sub ?: ruled(chat, all)?.value ?: NO_SIM
        val asMms = groups.asMms(0, people, chat, sending.groupAsMms)
        try {
            outbox.submit(Outgoing(people, text.signed(sending.signature), sim, chat, asMms = asMms, report = sending.deliveryReports))
        } catch (_: SQLException) {
            notifier.notKept(people, text, chat)
        }
    }

    private suspend fun ruled(chat: ConversationId?, all: AppSettings): SimId? {
        val fixed = chat?.let { all.chats[it]?.simId }
        val last = chat?.takeIf { fixed == null }?.let { id -> withTimeoutOrNull(FIND_LIMIT) { runCatching { ports?.conversations?.conversation(id)?.first() }.getOrNull() } }?.last?.simId
        return Sims.pick(simsNow(), if (fixed != null) SimChoice(SimRule.FIXED, fixed) else all.sims.replyWith, last)?.id
    }

    private suspend fun simsNow(): List<Sim> = settingsNow().sims.let { look -> simReader.now().map { it.dressed(look) } }

    /** The number that the user typed counts before the one that the SIM claims. */
    private suspend fun ownNumber(sub: Int): String? =
        settingsNow().sims.looks[sub]?.number?.takeIf { number -> number.count { it.isDigit() } >= 7 } ?: simReader.ownNumber(sub)

    /** The settings, or Android-like defaults when the file does not answer. */
    private suspend fun settingsNow(): AppSettings = withTimeoutOrNull(SETTINGS_WAIT) { runCatching { settings.first() }.getOrNull() } ?: AppSettings()

    /** In its own job, because a busy database does not stop when it is asked to. Null without an index: every sender is new. */
    private suspend fun known(address: String): Conversation? {
        val ports = ports ?: return null
        return scope.async { runCatching { ports.known(address) } }.await().getOrThrow()
    }

    private suspend fun chatOf(id: MessageId): Conversation? = withTimeoutOrNull(FIND_LIMIT) {
        runCatching { ports?.messages?.message(id)?.first()?.let { ports.conversations.conversation(it.conversationId).first() } }.getOrNull()
    }

    private suspend fun reply(press: ButtonPress, text: String, operation: String) {
        val all = settingsNow()
        val sending = all.sending
        // The user may have chosen another SIM for this chat since the notification came.
        val sub = press.conversation?.let { all.chats[it]?.simId?.value } ?: press.sub
        outbox.submit(
            Outgoing(
                press.recipients, text.signed(sending.signature), sub, press.conversation,
                asMms = groups.asMms(0, press.recipients, press.conversation, sending.groupAsMms), report = sending.deliveryReports, operation = operation,
            ),
        )
    }

    private suspend fun markRead(refs: List<StoredRef>) = refs.forEach { ref ->
        runCatching { if (ref.store == Store.MMS) mmsStore.markRead(ref.id) else if (ref.store == Store.SMS) smsStore.markRead(ref.id) }
        withTimeoutOrNull(FIND_LIMIT) { runCatching { ports?.changed(ref) } }
    }

    private fun lost() {
        notifier.cancelMessages()
        alarms.recovery.disarm()
    }

    /** Read or deleted in the app, on a watch or by another app: Android's store changes, and the notification goes. */
    private fun watchStore() {
        val changes = Channel<Unit>(Channel.CONFLATED)
        val observer = object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean) { changes.trySend(Unit) }
        }
        runCatching { app.contentResolver.registerContentObserver(Uri.parse("content://mms-sms/"), true, observer) }
        scope.launch {
            for (change in changes) {
                delay(OBSERVER_PAUSE)
                runCatching { notifier.refresh() }
            }
        }
    }

    /** In its own job: the contacts app may be slow to start, and a message does not wait for it. */
    private suspend fun contactName(address: String): String? {
        if (address.count { it.isDigit() } < 7) return null
        val answer = scope.async {
            runCatching {
                app.contentResolver.query(Uri.withAppendedPath(PhoneLookup.CONTENT_FILTER_URI, Uri.encode(address)), arrayOf(PhoneLookup.DISPLAY_NAME), null, null, null)
                    ?.use { if (it.moveToFirst()) it.getString(0) else null }
            }.getOrNull()
        }
        return withTimeoutOrNull(CONTACT_WAIT) { answer.await() }
    }

    private companion object {
        const val NO_SIM = -1
        const val SETTINGS_WAIT = 1_500L
        const val CONTACT_WAIT = 400L
        const val FIND_LIMIT = 3_000L
        const val OBSERVER_PAUSE = 400L
        const val DAY = 86_400_000L
    }
}

/** Counts the restarts of the phone. After one, Android's answer to an earlier message never comes. */
internal fun bootCount(context: Context): Int = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0)

/** "+91 98765 43210" and "098765 43210" are the same person. */
internal fun sameNumber(a: String, b: String): Boolean {
    val first = a.filter { it.isDigit() }
    val second = b.filter { it.isDigit() }
    return if (first.length >= 10 && second.length >= 10) first.takeLast(10) == second.takeLast(10) else first == second && first.isNotEmpty()
}
