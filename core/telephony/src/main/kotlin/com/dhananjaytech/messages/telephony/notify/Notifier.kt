package com.dhananjaytech.messages.telephony.notify

import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.service.notification.StatusBarNotification
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import androidx.core.content.LocusIdCompat
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import com.dhananjaytech.messages.intel.Detail
import com.dhananjaytech.messages.model.Category
import com.dhananjaytech.messages.model.CategoryId
import com.dhananjaytech.messages.model.Conversation
import com.dhananjaytech.messages.model.ConversationId
import com.dhananjaytech.messages.model.ConversationKind
import com.dhananjaytech.messages.model.DeepLink
import com.dhananjaytech.messages.model.Message
import com.dhananjaytech.messages.model.MessageId
import com.dhananjaytech.messages.model.Reminder
import com.dhananjaytech.messages.model.ReminderId
import com.dhananjaytech.messages.model.ReminderKind
import com.dhananjaytech.messages.model.SendError
import com.dhananjaytech.messages.model.Sim
import com.dhananjaytech.messages.model.settings.AppSettings
import com.dhananjaytech.messages.model.settings.LockScope
import com.dhananjaytech.messages.model.settings.LockScreenText
import com.dhananjaytech.messages.model.settings.NotifyMode
import com.dhananjaytech.messages.model.settings.QuietNight
import com.dhananjaytech.messages.telephony.Arrival
import com.dhananjaytech.messages.telephony.CAREFUL
import com.dhananjaytech.messages.telephony.R
import com.dhananjaytech.messages.telephony.Store
import com.dhananjaytech.messages.telephony.StoredRef
import com.dhananjaytech.messages.telephony.backgroundScope
import com.dhananjaytech.messages.telephony.receive.ArrivalNotifier
import com.dhananjaytech.messages.telephony.receive.Entry
import com.dhananjaytech.messages.telephony.receive.Inbound
import com.dhananjaytech.messages.telephony.receive.IncomingKind
import com.dhananjaytech.messages.telephony.send.OutboxItem
import com.dhananjaytech.messages.telephony.send.Phase
import com.dhananjaytech.messages.telephony.send.Target
import com.dhananjaytech.messages.telephony.send.TargetState
import com.dhananjaytech.messages.telephony.sim.Sims
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Shows, improves and removes notifications. What is on screen now is always asked from Android, so a restart changes nothing. */
class Notifier(
    private val context: Context,
    private val channels: Channels,
    private val pictures: Pictures,
    private val settings: suspend () -> AppSettings,
    private val sims: suspend () -> List<Sim>,
    /** For a message that is not sorted yet. Null = not saved, or the contacts do not answer. */
    private val contactName: suspend (String) -> String?,
    /** The chat that this sender already has. Null = a new sender. An error or no answer = nobody knows. */
    private val known: suspend (String) -> Conversation?,
    /** The chat of the message that a reminder comes from. Null = nobody knows. */
    private val chatOf: suspend (MessageId) -> Conversation?,
    private val conversationOnScreen: () -> ConversationId?,
    /** What the index says about a message that is on the screen already. */
    private val arrivalOf: suspend (StoredRef) -> Arrival?,
    /** Read, or gone. Null = Android's store did not answer. */
    private val isRead: (StoredRef) -> Boolean?,
    private val now: () -> Long,
    private val zone: () -> ZoneId,
) : ArrivalNotifier {
    private val manager get() = context.getSystemService(NotificationManager::class.java)
    private val sound = SoundRules(now)

    // ---- New messages ----

    /** What is certain about a message before it is sorted. */
    private class Unsorted(
        val chat: Conversation?, val silent: Boolean, val hideText: Boolean, /** Quiet only because it is night. */ val night: Boolean,
        /** Quiet only because nobody could say who it is; see [overdue]. */ val unsure: Boolean = false,
    )

    /** Null = the user wants no notification from this sender, or is looking at the chat. */
    private suspend fun unsorted(entry: Entry, all: AppSettings, wait: Long = KNOWN_WAIT): Unsorted? {
        val answer = withTimeoutOrNull(wait) { runCatching { known(entry.sms.address) } }
        val chat = answer?.getOrNull()
        // Nobody knows yet whether it is a payment, and a payment shows none of its words while Money is locked.
        val hideMoney = all.lock.locks(LockScope.MONEY) && mayBePayment(entry.sms.address, entry.sms.body)
        if (chat == null) {
            // The sender may be blocked or silent. And also where the index says "new": a hidden chat that was emptied is not
            // in it any more, so no such message shows its text while something is hidden.
            val unknown = answer == null || answer.isFailure
            return Unsorted(null, silent = unknown, hideText = hideMoney || Plan.hidesText(all, null) || Plan.hidesSome(all), night = isNight(all) && !isPhoneNumber(entry.sms.address), unsure = unknown)
        }
        val own = all.chats[chat.id]
        if (chat.blocked || own?.notify == NotifyMode.NONE || conversationOnScreen() == chat.id) return null
        val rings = Plan.mode(all, chat) == NotifyMode.SOUND || entry.sms.flash && own?.notify == null
        return Unsorted(chat, silent = chat.muted || !rings, hideText = hideMoney || Plan.hidesText(all, chat.id) || chat.isOneOfSeveral() && Plan.hidesSome(all), night = isNight(all) && chat.category != CategoryId.PERSONAL)
    }

    /** A company has one chat for each category, and nobody knows yet into which one this message goes. */
    private fun Conversation.isOneOfSeveral() = kind == ConversationKind.COMPANY

    /** By the clock on the wall at this moment, so a journey or a clock that is set needs nothing. */
    private fun isNight(all: AppSettings) = all.notifications.quietAtNight && QuietNight.covers(Instant.ofEpochMilli(now()).atZone(zone()).hour)

    /** The own channel of this chat when it has one: its sound is the one that is heard. */
    private fun firstChannel(chat: Conversation?, all: AppSettings, words: Words): String =
        chat?.let { Plan.ofChat(all, it) }?.let { channel(it, chat, all, words) { shortcut(chat) } } ?: channels.ensure(ChannelKey.New, null, all.notifications.vibrate, words.context)

    override suspend fun plain(entry: Entry): Boolean = lock.withLock {
        val all = settingsNow()
        placeholder(entry, all, unsorted(entry, all) ?: return false)
    }

    /** Nobody could say who sent it, so it was quiet. Now it is known, or it rings all the same. */
    override suspend fun overdue(entry: Entry): Unit = lock.withLock {
        val shown = placeholderOf(entry, active())?.takeIf { it.notification.extras.getBoolean(UNSURE) } ?: return
        val all = settingsNow()
        val place = unsorted(entry, all) ?: return cancel(shown.tag)
        placeholder(entry, all, if (place.unsure) Unsorted(null, silent = false, place.hideText, place.night) else place)
    }

    private fun refsOf(shown: Notification) = ButtonPress.refs(shown.extras.getStringArray(REFS))

    /** The unsorted version of this message. A picture that was fetched later may have it under another time. */
    private fun placeholderOf(entry: Entry, now: List<StatusBarNotification>): StatusBarNotification? {
        val ref = refOf(entry)
        return now.firstOrNull { it.isUnsorted() && ref != null && ref in refsOf(it.notification) } ?: now.firstOrNull { it.tag == plainTag(entry) }
    }

    override suspend fun find(entry: Entry): Boolean? {
        val now = active()
        // First the unsorted one: killed between the two, both are there, and sorting it again takes that one away.
        placeholderOf(entry, now)?.let { return !it.isUnsorted() }
        val ref = refOf(entry) ?: return null
        return true.takeIf { now.any { ref in refsOf(it.notification) } }
    }

    /** False = the user has switched these notifications off. */
    private suspend fun placeholder(entry: Entry, all: AppSettings, place: Unsorted): Boolean {
        val words = words(all)
        val tag = plainTag(entry)
        val sender = place.chat?.title ?: sender(entry, words)
        val lockScreen = all.notifications.lockScreen
        // A code or an offer from a company: nobody knows yet. If it may ring at night, it rings when it is sorted.
        val quieted = !place.silent && !place.night && sound.quiet(entry.sms.address, urgent = entry.sms.flash)
        val channel = firstChannel(place.chat, all, words)
        fun version(title: String, showText: Boolean): NotificationCompat.Builder {
            val text = entry.sms.body.takeIf { showText && it.isNotBlank() }
                ?: words.context.getString(if (showText && entry.kind == IncomingKind.MMS) R.string.tel_picture_message else R.string.tel_new_message)
            return base(channel, words)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setWhen(entry.receivedAt)
                .setContentIntent(OpenIntent.pending(context, OpenIntent.list(context)))
                .setPublicVersion(redacted(channels.ensure(ChannelKey.New, null, all.notifications.vibrate, words.context), all, words, null))
                .addExtras(extras(place.chat?.id, listOfNotNull(refOf(entry)), Face.CHAT))
                .addExtras(Bundle().apply { putBoolean(RANG, !place.silent); putBoolean(QUIETED, quieted); putBoolean(NIGHT, place.night); putBoolean(UNSURE, place.unsure) })
                .apply { if (showText) addExtras(cover(place.chat?.takeIf { !it.isOneOfSeveral() }?.id?.value ?: UNKNOWN, money = mayBePayment(entry.sms.address, entry.sms.body))) }
        }
        val full = version(sender, showText = !place.hideText)
        // Not sorted yet, so every number that can be a code counts as one.
        val hideOnLock = lockScreen == LockScreenText.HIDE_ALL || lockScreen == LockScreenText.HIDE_CODES && CODE.containsMatchIn(entry.sms.body)
        val builder = if (hideOnLock && isLocked()) {
            afterUnlock(tag, full.setSilent(true))
            version(if (lockScreen == LockScreenText.HIDE_ALL) words.context.getString(R.string.tel_new_message) else sender, showText = false)
        } else {
            if (hideOnLock) full.setVisibility(NotificationCompat.VISIBILITY_SECRET)
            full
        }
        if (place.silent || place.night || quieted) builder.setSilent(true)
        return postSurely(tag, builder) ?: error(NOT_SHOWN)
    }

    override suspend fun waiting(entry: Entry) {
        val storeId = entry.storeId ?: return
        val all = settingsNow()
        // It stays like this until the user taps it, so who it is may take longer. Not in the lock: others need not wait.
        val place = unsorted(entry, all, KNOWN_WAIT_LAST) ?: return
        lock.withLock { waiting(entry, storeId, all, place) }
    }

    private suspend fun waiting(entry: Entry, storeId: Long, all: AppSettings, place: Unsorted) {
        val tag = plainTag(entry)
        val before = active(tag)
        if (entry.shown && before == null) return
        // Nobody knows who it is, and nothing follows that could still make the sound.
        val quiet = place.silent && !place.unsure
        val rang = before?.notification?.extras?.getBoolean(UNSURE) == false
        val words = words(all)
        val press = ButtonPress(Button.DOWNLOAD, tag, refs = listOf(StoredRef(Store.MMS, storeId)))
        val channel = firstChannel(place.chat, all, words)
        fun version(title: String, text: Int) = base(channel, words)
            .setContentTitle(title)
            .setContentText(words.context.getString(text))
            .setWhen(entry.receivedAt)
            .setContentIntent(OpenIntent.pending(context, OpenIntent.list(context)))
            .addExtras(extras(place.chat?.id, press.refs, Face.CHAT))
            .addExtras(Bundle().apply { putBoolean(RANG, !quiet) })
        val full = version(place.chat?.title ?: sender(entry, words), R.string.tel_picture_waiting).addAction(afterUnlock(R.string.tel_action_download, press, words))
        val hidden = version(words.context.getString(R.string.tel_new_message), R.string.tel_picture_message)
        postHidden(tag, full, hidden, all.notifications.lockScreen == LockScreenText.HIDE_ALL, silent = rang || quiet || place.night) ?: error(NOT_SHOWN)
    }

    override suspend fun sorted(entry: Entry, arrival: Arrival, improves: Boolean): Boolean = lock.withLock {
        val all = settingsNow()
        val ref = refOf(entry)
        val now = active()
        val first = placeholderOf(entry, now)
        val plain = first?.tag ?: plainTag(entry)
        val stillThere = first != null
        // Without the mark it is the sorted version already, from before a kill.
        val marks = first?.notification?.extras
        val rang = marks?.getBoolean(RANG, true) == true
        val plan = Plan.of(arrival, all, entry.sms.flash)
        // The user swiped the first version away, or the chat is open in front of them.
        if (plan == null || improves && !stillThere || conversationOnScreen() == arrival.conversation.id) {
            cancel(plain)
            return false
        }
        val older = if (plan.face == Face.CHAT) now.firstOrNull { it.tag != plain && !it.isUnsorted() && it.conversation() == arrival.conversation.id && it.face() == Face.CHAT } else null
        val tag = when {
            older != null -> older.tag
            improves -> plain
            plan.face == Face.CHAT -> "chat:" + arrival.conversation.id.value
            else -> "message:${entry.kind}:${entry.storeId ?: entry.receivedAt}"
        }
        val urgent = plan.face == Face.CODE || entry.sms.flash
        // A code that came in a burst, or at night, was quiet as long as nobody knew that it is one.
        val stillOwed = marks != null && (urgent && marks.getBoolean(QUIETED) || marks.getBoolean(NIGHT))
        val silent = plan.silent || !plan.wakes && isNight(all) || improves && rang && !stillOwed || sound.quiet(arrival.conversation.id.value, urgent)
        val before = older?.let(::full)
        val newest = before?.takeIf { it.`when` > arrival.message.at }?.let { newestOf(tag, it) }?.takeIf { it.message.at > arrival.message.at }
        val isOn = if (newest == null || before == null) show(tag, arrival, plan, all, listOfNotNull(ref), before, silent) else {
            // The newer message was ready first. It keeps the time, the link and the SIM of the reply; this one only adds its line.
            val count = maxOf(newest.conversation.unreadCount, arrival.conversation.unreadCount, (refsOf(before) + listOfNotNull(ref)).distinct().size)
            show(tag, newest.copy(conversation = newest.conversation.copy(unreadCount = count)), Plan.of(newest, all)?.copy(face = Face.CHAT) ?: plan, all, emptyList(), withLine(before, ref, arrival, plan, words(all)), silent)
        }
        // The message is out. What is only tidying may not make it look as if it were not.
        if (tag != plain && stillThere) runCatching { cancel(plain) }
        isOn
    }

    /** A chat that is hidden on the locked phone still has its texts in the version for the unlock. */
    private fun full(shown: StatusBarNotification): Notification = waitingForUnlock[shown.tag]?.build() ?: shown.notification

    /** The newest message of each chat on the screen. Only for the case above: nothing is lost with the process, the index knows it too. */
    private val latest = ConcurrentHashMap<String, Arrival>()

    private suspend fun newestOf(tag: String, shown: Notification): Arrival? =
        latest[tag]?.takeIf { it.message.at == shown.`when` } ?: refsOf(shown).lastOrNull()?.let { ref -> withTimeoutOrNull(KNOWN_WAIT) { runCatching { arrivalOf(ref) }.getOrNull() } }

    /** The same notification with one more message in its place by time. The newest one stays the last. */
    private fun withLine(shown: Notification, ref: StoredRef?, arrival: Arrival, plan: Plan, words: Words): Notification {
        val money = !plan.hideText && !plan.hideMoney && hasMoney(arrival.message) || shown.extras.getBoolean(MONEY)
        val builder = NotificationCompat.Builder(context, shown).addExtras(Bundle().apply { putStringArray(REFS, texts((listOfNotNull(ref) + refsOf(shown)).distinct())); putBoolean(MONEY, money) })
        if (!plan.hideText) NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(shown)?.let { style ->
            style.messages.removeAll { it.timestamp == arrival.message.at }
            style.addMessage(line(arrival, plan, words))
            style.messages.sortBy { it.timestamp }
            builder.setStyle(style)
        }
        return builder.build()
    }

    override suspend fun corrected(entry: Entry, before: Arrival, after: Arrival, again: suspend (StoredRef) -> Arrival?) {
        val all = settingsNow()
        val was = Plan.of(before, all, entry.sms.flash)
        val plan = Plan.of(after, all, entry.sms.flash)
        if (was?.face == plan?.face && before.conversation.category == after.conversation.category) return
        // The user wanted nothing of what the rules said. This is its first notification, not a correction.
        if (was == null) { sorted(entry, after, improves = false); return }
        lock.withLock { replace(refOf(entry) ?: return, after, plan, all, again) }
    }

    /** Takes one message out of the notification that it is in, and shows it as [arrival] says. Nothing here makes a sound. */
    private suspend fun replace(ref: StoredRef, arrival: Arrival, plan: Plan?, all: AppSettings, again: suspend (StoredRef) -> Arrival?) {
        val now = active()
        // Opened or removed by the user: it stays as it is.
        val shown = now.firstOrNull { ref in refsOf(it.notification) } ?: return
        val refs = refsOf(shown.notification)
        val chat = arrival.conversation.id
        if (plan?.face == Face.CHAT && shown.conversation() == chat && shown.face() == Face.CHAT) {
            // Its line is right and only the category is another one. A newer message may stand below it.
            val last = if (refs.last() == ref) arrival else again(refs.last()) ?: return
            show(shown.tag, last, Plan.of(last, all)?.copy(face = Face.CHAT) ?: return cancel(shown.tag), all, emptyList(), full(shown), silent = true)
            return tidy("")
        }
        val older = if (plan?.face == Face.CHAT) now.firstOrNull { !it.isUnsorted() && it.conversation() == chat && it.face() == Face.CHAT } else null
        val tag = older?.tag ?: if (plan?.face == Face.CHAT) "chat:" + chat.value else "message:${ref.store}:${ref.id}"
        if (plan != null) show(tag, arrival, plan, all, listOf(ref), older?.let(::full), silent = true)
        val rest = refs - ref
        if (rest.isEmpty()) return if (tag != shown.tag || plan == null) cancel(shown.tag) else tidy("")
        // The other messages of the chat keep their notification, without this line and without this message behind the buttons.
        val last = again(rest.last()) ?: return
        val left = NotificationCompat.Builder(context, full(shown)).addExtras(Bundle().apply { putStringArray(REFS, texts(rest)) })
        NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(full(shown))?.let { style -> style.messages.removeAll { it.timestamp == arrival.message.at }; left.setStyle(style) }
        show(shown.tag, last, Plan.of(last, all)?.copy(face = Face.CHAT) ?: return cancel(shown.tag), all, emptyList(), left.build(), silent = true)
    }

    /** False = the user has switched these notifications off. */
    private suspend fun show(tag: String, arrival: Arrival, plan: Plan, all: AppSettings, refs: List<StoredRef>, older: Notification?, silent: Boolean): Boolean {
        val words = words(all)
        val sims = sims()
        val chat = arrival.conversation
        val shortcut by lazy(LazyThreadSafetyMode.NONE) { shortcut(chat) }
        val channel = channel(plan.channel, chat, all, words) { shortcut }
        val builder = base(channel, words)
            .setWhen(arrival.message.at)
            .setContentIntent(OpenIntent.pending(context, OpenIntent.of(context, DeepLink.Chat(chat.id, arrival.message.id))))
            .setGroup(groupOf(plan))
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            .setNumber(chat.unreadCount.coerceAtLeast(1))
            .setAllowSystemGeneratedContextualActions(plan.face != Face.SCAM && !plan.hideText && chat.participants.any { it.isSavedContact })
        simName(sims, arrival.message.simId?.value)?.let(builder::setSubText)

        val shownRefs = (ButtonPress.refs(older?.extras?.getStringArray(REFS)) + refs).distinct()
        val sub = Sims.answer(sims, all.chats[chat.id]?.simId, all.sims.replyWith, arrival.message.simId)?.value ?: NO_SIM
        val press = ButtonPress(
            Button.READ, tag, chat.id, shownRefs, chat.participants.map { it.address }, sub, plan.code, nonce = UUID.randomUUID().toString(),
        )
        when {
            plan.hideText -> builder.setContentTitle(chat.title).setContentText(words.context.getString(R.string.tel_new_message))
            plan.face == Face.CODE -> code(builder, arrival, plan, words)
            plan.face == Face.PARCEL -> parcel(builder, arrival, plan, words)
            plan.face == Face.BILL -> bill(builder, arrival, plan, words)
            plan.face == Face.SCAM -> scam(builder, arrival, words)
            else -> chat(builder, arrival, plan, words, older)
        }
        // Without a known SIM the answer is written in the app, which asks for one.
        plan.buttons.filter { it != Button.REPLY || sub != NO_SIM }.forEach { builder.addAction(action(it, press, arrival, words, plan, simName(sims, sub))) }
        builder.addExtras(extras(chat.id, shownRefs, plan.face))
        // The lines of before may hold an amount too.
        if (!plan.hideText) builder.addExtras(cover(chat.id.value, money = !plan.hideMoney && hasMoney(arrival.message) || older?.extras?.getBoolean(MONEY) == true))
        if (chat.kind != ConversationKind.COMPANY && !plan.hideText && !plan.hideOnLock) shortcut?.let { builder.setShortcutId(it).setLocusId(LocusIdCompat(it)) }

        val hidden = redacted(channel, all, words, chat, plan)
        builder.setPublicVersion(hidden)
        if (plan.face == Face.CHAT) latest[tag] = arrival
        val answer = if (plan.hideOnLock && isLocked()) {
            // Android's own setting may show everything on the lock screen, so the text stays out until the unlock.
            val locked = NotificationCompat.Builder(context, hidden).setSilent(silent).setPublicVersion(hidden)
            // Before Android 12 a button cannot ask for the unlock: everybody could copy the code.
            Button.COPY.takeIf { it in plan.buttons && Build.VERSION.SDK_INT >= 31 }?.let { locked.addAction(action(it, press, arrival, words, plan, null)) }
            afterUnlock(tag, builder.setSilent(true))
            postSurely(tag, locked.setGroup(groupOf(plan)).addExtras(extras(chat.id, shownRefs, plan.face)))
        } else {
            waitingForUnlock.remove(tag)
            // "Secret" keeps it off the lock screen when the phone is locked later.
            if (plan.hideOnLock) builder.setVisibility(NotificationCompat.VISIBILITY_SECRET)
            postSurely(tag, builder.setSilent(silent))
        }
        val isOn = answer ?: error(NOT_SHOWN)
        runCatching { summary(plan, all, words) }
        return isOn
    }

    private fun chat(builder: NotificationCompat.Builder, arrival: Arrival, plan: Plan, words: Words, older: Notification?) {
        val chat = arrival.conversation
        val style = style(older, words)
        if (chat.kind == ConversationKind.GROUP) style.setConversationTitle(chat.title).setGroupConversation(true)
        val line = line(arrival, plan, words)
        // The time of a received message is unique. The same one again replaces its earlier version.
        style.messages.removeAll { it.timestamp == arrival.message.at }
        style.addMessage(line)
        builder.setStyle(style).setContentTitle(chat.title).setContentText(line.text)
    }

    private fun line(arrival: Arrival, plan: Plan, words: Words): NotificationCompat.MessagingStyle.Message {
        val chat = arrival.conversation
        val message = arrival.message
        val writer = if (chat.kind == ConversationKind.GROUP) message.senderName ?: message.address else chat.title
        val person = Person.Builder().setName(writer).setKey(message.address).setIcon(pictures.contact(chat, message.address)).build()
        val covered = plan.hideMoney && message.insight?.isPayment == true
        val text = if (covered) words.payment(message.insight) else words.text(message).let { if (plan.hideMoney) words.quiet(it) else it }
        val line = NotificationCompat.MessagingStyle.Message(text, message.at, person)
        if (!covered) message.parts.firstOrNull { it.mime.startsWith("image/") }?.let { part -> pictures.shareable(part)?.let { line.setData(it.first, it.second) } }
        return line
    }

    private fun style(older: Notification?, words: Words): NotificationCompat.MessagingStyle =
        older?.let { NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(it) }
            ?: NotificationCompat.MessagingStyle(Person.Builder().setName(words.context.getString(R.string.tel_you)).build())

    private fun code(builder: NotificationCompat.Builder, arrival: Arrival, plan: Plan, words: Words) {
        val otp = arrival.message.insight?.detail as Detail.Otp
        val code = words.spaced(plan.code!!)
        val from = arrival.conversation.title
        val purpose = words.purpose(otp, plan.hideMoney)
        builder.setSmallIcon(R.drawable.tel_ic_code)
        builder.setContentTitle(code).setContentText(listOfNotNull(purpose, from).joinToString(" · "))
        large(builder, above = purpose ?: from, value = code, spoken = words.spoken(plan.code), below = from.takeIf { purpose != null })
    }

    private fun parcel(builder: NotificationCompat.Builder, arrival: Arrival, plan: Plan, words: Words) {
        val parcel = arrival.message.insight?.detail as Detail.Parcel
        val code = words.spaced(plan.code!!)
        val what = listOfNotNull(parcel.item, parcel.courier ?: arrival.conversation.title).joinToString(" · ").let { if (plan.hideMoney) words.quiet(it) else it }
        builder.setContentTitle(code).setContentText(what)
        large(builder, above = what, value = code, spoken = words.spoken(plan.code), below = words.context.getString(R.string.tel_delivery_code))
    }

    private fun bill(builder: NotificationCompat.Builder, arrival: Arrival, plan: Plan, words: Words) {
        val bill = arrival.message.insight?.detail as Detail.Bill
        val who = bill.biller ?: arrival.conversation.title
        val amount = bill.amount?.takeIf { !plan.hideMoney }?.let(words::money)
        val due = words.due(bill.dueAt)
        builder.setContentTitle(listOfNotNull(who, amount).joinToString(" · ")).setContentText(due ?: if (plan.hideMoney) words.payment(arrival.message.insight) else words.text(arrival.message))
        if (amount != null) large(builder, above = who, value = amount, spoken = amount, below = due)
    }

    private fun scam(builder: NotificationCompat.Builder, arrival: Arrival, words: Words) {
        val title = words.context.getString(R.string.tel_scam_title)
        val reasons = arrival.message.insight?.scamReasons.orEmpty().map(words::scam)
        val reason = words.sentences(reasons.getOrNull(0), reasons.getOrNull(1))
        // Only our words and the sender: nothing in it can be tapped or mistaken for a real message.
        val from = words.withoutLinks(arrival.conversation.title)
        val text = if (from.isBlank() || reason.isBlank()) from + reason else words.context.getString(R.string.tel_scam_from, from, reason)
        val red = ContextCompat.getColor(words.context, R.color.tel_warning)
        val view = RemoteViews(context.packageName, R.layout.tel_notify_warning).apply {
            setTextViewText(R.id.tel_value, title)
            setTextViewText(R.id.tel_above, text)
        }
        builder.setSmallIcon(R.drawable.tel_ic_warning).setColor(red).setContentTitle(title).setContentText(text)
            .setStyle(NotificationCompat.DecoratedCustomViewStyle()).setCustomContentView(view).setCustomBigContentView(view)
    }

    private fun large(builder: NotificationCompat.Builder, above: String, value: String, spoken: String, below: String?) {
        fun fill(layout: Int) = RemoteViews(context.packageName, layout).apply {
            setTextViewText(R.id.tel_value, value)
            setContentDescription(R.id.tel_value, spoken)
            setTextViewText(R.id.tel_above, above)
        }
        val big = fill(R.layout.tel_notify_big).apply {
            setTextViewText(R.id.tel_below, below)
            setViewVisibility(R.id.tel_below, if (below == null) android.view.View.GONE else android.view.View.VISIBLE)
        }
        val small = fill(R.layout.tel_notify_small)
        builder.setStyle(NotificationCompat.DecoratedCustomViewStyle()).setCustomContentView(small).setCustomHeadsUpContentView(small).setCustomBigContentView(big)
    }

    private fun action(button: Button, press: ButtonPress, arrival: Arrival, words: Words, plan: Plan, sim: String?): NotificationCompat.Action {
        val own = press.copy(button = button)
        fun text(id: Int) = words.context.getString(id)
        return when (button) {
            Button.REPLY -> {
                val label = if (sim != null) words.context.getString(R.string.tel_reply_with, sim) else text(R.string.tel_action_reply)
                NotificationCompat.Action.Builder(0, text(R.string.tel_action_reply), own.pending(context, ButtonReceiver::class.java, mutable = true))
                    .addRemoteInput(RemoteInput.Builder(ButtonPress.REPLY_TEXT).setLabel(label).build())
                    .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY).setAllowGeneratedReplies(!plan.hideText).setShowsUserInterface(false).build()
            }
            Button.COPY -> NotificationCompat.Action.Builder(0, text(R.string.tel_action_copy), own.pending(context, if (Copy.needsWindow()) CopyActivity::class.java else ButtonReceiver::class.java))
                .setShowsUserInterface(false).setAuthenticationRequired(plan.hideOnLock).build()
            Button.CALL -> NotificationCompat.Action.Builder(0, text(R.string.tel_action_call), OpenIntent.pending(context, Intent(Intent.ACTION_DIAL, android.net.Uri.fromParts("tel", arrival.message.address, null))))
                .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_CALL).build()
            Button.WHY -> NotificationCompat.Action.Builder(0, text(R.string.tel_action_why), OpenIntent.pending(context, OpenIntent.of(context, DeepLink.MessageDetail(arrival.message.id)))).build()
            else -> NotificationCompat.Action.Builder(0, text(LABELS.getValue(button)), own.pending(context, ButtonReceiver::class.java))
                .setSemanticAction(if (button == Button.READ) NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ else if (button == Button.DELETE) NotificationCompat.Action.SEMANTIC_ACTION_DELETE else NotificationCompat.Action.SEMANTIC_ACTION_NONE)
                .setAuthenticationRequired(button in Buttons.AFTER_UNLOCK).setShowsUserInterface(false).build()
        }
    }

    /** What a locked phone or a shared screen shows. */
    private fun redacted(channel: String, all: AppSettings, words: Words, chat: Conversation?, plan: Plan? = null): Notification {
        val title = chat?.title?.takeIf { all.notifications.lockScreen != LockScreenText.HIDE_ALL }
        val isCode = plan?.face == Face.CODE
        return base(channel, words)
            .setContentTitle(if (isCode && title != null) words.context.getString(R.string.tel_code_from, title) else title ?: words.context.getString(R.string.tel_new_message))
            .setContentText(words.context.getString(if (isCode) R.string.tel_code_hidden else R.string.tel_new_message))
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .apply { if (chat != null) setContentIntent(OpenIntent.pending(context, OpenIntent.of(context, DeepLink.Chat(chat.id)))) }
            .build()
    }

    // ---- After a button ----

    /** Android waits for an update after a reply. It shows the words that were sent. */
    suspend fun replied(press: ButtonPress, text: String?): Unit = lock.withLock {
        val shown = active(press.tag)?.notification ?: return
        val all = settingsNow()
        val words = words(all)
        val builder = answered(shown, press).clearActions()
        // The user's own words are words of the chat too: where those are hidden, only Android's waiting sign stops.
        if (text != null && !Plan.hidesText(all, press.conversation)) {
            val style = style(shown, words)
            val line = if (all.lock.locks(LockScope.MONEY)) words.quiet(text) else text
            // Android may deliver one tap two times.
            if (style.messages.lastOrNull()?.let { it.person == null && it.text == line } != true) style.addMessage(NotificationCompat.MessagingStyle.Message(line, now(), null as Person?))
            builder.setStyle(style)
            if (AMOUNT.containsMatchIn(line)) builder.addExtras(Bundle().apply { putBoolean(MONEY, true) })
        }
        // The next answer is a new message, also when it has the same words. The same tap again still sends once.
        val next = press.copy(nonce = UUID.randomUUID().toString()).pending(context, ButtonReceiver::class.java, mutable = true)
        for (i in 0 until NotificationCompat.getActionCount(shown)) {
            val action = NotificationCompat.getAction(shown, i) ?: continue
            val field = action.remoteInputs?.firstOrNull()
            // A message that came in the meantime brought its own button, with its own SIM.
            builder.addAction(
                if (field == null || others(shown, press).isNotEmpty()) action
                else NotificationCompat.Action.Builder(0, action.title, next).addRemoteInput(field).setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
                    .setAllowGeneratedReplies(action.allowGeneratedReplies).setShowsUserInterface(false).build(),
            )
        }
        postSurely(press.tag, builder)
    }

    /** The first button says "Copied" and still copies. The code goes away soon. */
    suspend fun copied(press: ButtonPress): Unit = lock.withLock {
        val shown = active(press.tag)?.notification ?: return
        val copied = words(settingsNow()).context.getString(R.string.tel_copied)
        val builder = answered(shown, press).clearActions()
        for (i in 0 until NotificationCompat.getActionCount(shown)) {
            val action = NotificationCompat.getAction(shown, i) ?: continue
            builder.addAction(if (i == 0) NotificationCompat.Action.Builder(0, copied, action.actionIntent).build() else action)
        }
        postSurely(press.tag, builder)
    }

    /** The result of a button in place of the buttons: "Paid", "Reminder set, 26 Dec", "Downloading". */
    suspend fun done(press: ButtonPress, text: (Words) -> String): Unit = lock.withLock {
        val shown = active(press.tag)?.notification ?: return
        // Another message came into it in the meantime, and the user has not seen that one.
        if (others(shown, press).isNotEmpty()) return
        val words = words(settingsNow())
        val builder = answered(shown, press).clearActions().setStyle(null).setCustomContentView(null).setCustomBigContentView(null).setCustomHeadsUpContentView(null)
        // A picture that is loading keeps its place until the picture is there.
        if (press.button == Button.DOWNLOAD) builder.setTimeoutAfter(0).addExtras(Bundle().apply { putStringArray(REFS, texts(press.refs)) })
        postSurely(press.tag, builder.setContentText(text(words)))
    }

    /** What the notification holds now and did not hold when the user saw the button. */
    private fun others(shown: Notification, press: ButtonPress) = refsOf(shown) - press.refs.toSet()

    /** Stays for a moment although its message is read now, so that the user sees the result. With another message in it, it stays. */
    private fun answered(shown: Notification, press: ButtonPress): NotificationCompat.Builder {
        val others = others(shown, press)
        return NotificationCompat.Builder(context, shown).setSilent(true).setTimeoutAfter(if (others.isEmpty()) RESULT_STAYS else 0)
            .addExtras(Bundle().apply { putStringArray(REFS, texts(others)) })
    }

    /** "Remind me" asks when, in place. */
    suspend fun askWhen(press: ButtonPress): Unit = lock.withLock {
        val shown = active(press.tag)?.notification ?: return
        val words = words(settingsNow())
        val builder = NotificationCompat.Builder(context, shown).setSilent(true).clearActions()
        for (button in listOf(Button.TONIGHT, Button.TOMORROW)) {
            if (button == Button.TONIGHT && Instant.ofEpochMilli(now()).atZone(zone()).hour >= EVENING) continue
            val label = if (button == Button.TOMORROW) words.context.getString(R.string.tel_action_tomorrow, words.hour(MORNING)) else words.context.getString(R.string.tel_action_tonight)
            builder.addAction(0, label, press.copy(button = button).pending(context, ButtonReceiver::class.java))
        }
        postSurely(press.tag, builder)
    }

    // ---- Failed messages and reminders ----

    /** An answer that the full phone could not even keep. Its words stand in a notification, because no page shows them. */
    suspend fun notKept(people: List<String>, text: String, chat: ConversationId?, press: ButtonPress? = null) {
        // Only ends Android's waiting sign.
        if (press != null) replied(press, null)
        val failed = Target(0, people.first(), TargetState.FAILED, now(), 0, 0, 0, 0, handed = false, "", "", SendError.OTHER)
        sendResult(OutboxItem(NOT_KEPT, chat, Phase.CLOSED, Store.SMS, people, text, NO_SIM, scheduled = false, null, now(), report = false, null, null, null, listOf(failed)))
    }

    suspend fun sendResult(item: OutboxItem): Unit = lock.withLock {
        val tag = "failed:${item.id}"
        if (item.error == null) return cancel(tag)
        val chat = item.conversationId
        if (chat != null && conversationOnScreen() == chat) return
        val all = settingsNow()
        val words = words(all)
        val hidden = Plan.hidesText(all, chat) || chat == null && Plan.hidesSome(all)
        val body = if (all.lock.locks(LockScope.MONEY)) words.quiet(item.body) else item.body
        val text = words.sentences(words.error(item.error), body.takeIf { !hidden })
        val press = ButtonPress(Button.RETRY, tag, chat, listOf(StoredRef(Store.OUTBOX, item.id)), nonce = "${item.targets.sumOf { it.attempt }}")
        val intent = OpenIntent.pending(context, chat?.let { OpenIntent.of(context, DeepLink.Chat(it)) } ?: OpenIntent.list(context))
        fun version() = base(channels.ensure(ChannelKey.Failed, null, true, words.context), words)
            .setSmallIcon(R.drawable.tel_ic_warning)
            .setCategory(NotificationCompat.CATEGORY_ERROR)
            .setContentIntent(intent)
        val full = version()
            .setContentTitle(words.context.getString(R.string.tel_not_sent_to, item.recipients.joinToString(", ")))
            .setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
        if (!hidden) full.addExtras(cover(chat?.value ?: UNKNOWN, money = AMOUNT.containsMatchIn(body)))
        if (item.error != SendError.TOO_LARGE && item.id != NOT_KEPT) full.addAction(afterUnlock(R.string.tel_action_retry, press, words))
        val lockScreen = all.notifications.lockScreen
        val hide = lockScreen == LockScreenText.HIDE_ALL || lockScreen == LockScreenText.HIDE_CODES && CODE.containsMatchIn(item.body)
        postHidden(tag, full, version().setContentTitle(words.context.getString(R.string.tel_channel_failed)), hide)
    }

    suspend fun reminder(reminder: Reminder): Unit = lock.withLock {
        val all = settingsNow()
        val words = words(all)
        val tag = REMINDER + reminder.id.value
        val hideMoney = all.lock.locks(LockScope.MONEY)
        val fromMessage = reminder.sourceMessageId != null || reminder.detail != null
        val chat = reminder.sourceMessageId?.let { chatOf(it) }
        val appLocked = all.lock.locks(LockScope.WHOLE_APP)
        val chatHidden = if (chat != null) Plan.hidesChat(all, chat.id) else fromMessage && Plan.hidesSome(all)
        val isBill = !chatHidden && (reminder.kind == ReminderKind.BILL || reminder.kind == ReminderKind.CARD)
        val time = reminder.at?.let { if (isBill) words.due(it) else if (reminder.allDay) words.day(it) else words.dayTime(it) }
        val amount = reminder.amount?.takeIf { !hideMoney }?.let(words::money)
        val note = reminder.note?.let { if (hideMoney) words.quiet(it) else it }
        val name = reminder.title.let { if (hideMoney) words.quiet(it) else it }
        val nameless = words.context.getString(R.string.tel_reminder)
        val press = ButtonPress(Button.PAID, tag, reminder = reminder.id)
        fun version() = base(channels.ensure(ChannelKey.Reminders, null, true, words.context), words)
            .setSmallIcon(R.drawable.tel_ic_bell)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(OpenIntent.pending(context, OpenIntent.of(context, DeepLink.ReminderEdit(reminder.id))))
        val full = version()
        when {
            appLocked -> full.setContentTitle(nameless)
            // Of a locked or hidden chat only its name.
            chatHidden -> full.setContentTitle(chat?.title?.ifBlank { null } ?: nameless).setContentText(time)
            else -> full.setContentTitle(listOfNotNull(name.ifBlank { nameless }, amount).joinToString(" · ")).setContentText(listOfNotNull(time, note).joinToString(" · "))
                .addExtras(cover(chat?.id?.value ?: if (fromMessage) UNKNOWN else NOBODY, money = amount != null || AMOUNT.containsMatchIn("$name $note")))
        }
        if (!appLocked) full
            .addAction(0, words.context.getString(if (isBill) R.string.tel_action_paid else R.string.tel_action_done), press.pending(context, ButtonReceiver::class.java))
            .addAction(0, words.context.getString(R.string.tel_action_remind), press.copy(button = Button.REMIND).pending(context, ButtonReceiver::class.java))
        postHidden(tag, full, version().setContentTitle(words.context.getString(R.string.tel_reminder)), all.notifications.lockScreen == LockScreenText.HIDE_ALL)
    }

    /**
     * [hide] = the locked phone shows only [hidden], whatever Android's own setting is; [full] follows after the unlock.
     * A watch and a car also get only what is posted.
     */
    private suspend fun postHidden(tag: String, full: NotificationCompat.Builder, hidden: NotificationCompat.Builder, hide: Boolean, silent: Boolean = false): Boolean? {
        hidden.setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        full.setPublicVersion(hidden.build())
        if (hide && isLocked()) {
            afterUnlock(tag, full.setSilent(true))
            return postSurely(tag, hidden.setSilent(silent))
        }
        waitingForUnlock.remove(tag)
        // "Secret" keeps it off the lock screen when the phone is locked later.
        if (hide) full.setVisibility(NotificationCompat.VISIBILITY_SECRET)
        return postSurely(tag, full.setSilent(silent))
    }

    /** A button that costs money or sends something: not for everybody who holds the locked phone. */
    private fun afterUnlock(label: Int, press: ButtonPress, words: Words) =
        NotificationCompat.Action.Builder(0, words.context.getString(label), press.pending(context, ButtonReceiver::class.java)).setAuthenticationRequired(true).setShowsUserInterface(false).build()

    /** The self-test. The caller looks with [isShown] whether Android really shows it. */
    suspend fun test(): String {
        val words = words(settingsNow())
        val channel = channels.ensure(ChannelKey.New, null, settingsNow().notifications.vibrate, words.context)
        post(TEST, base(channel, words).setContentTitle(words.context.getString(R.string.tel_test_title)).setContentText(words.context.getString(R.string.tel_test_text)).setTimeoutAfter(TEST_STAYS))
        return channel
    }

    fun isShown(tag: String) = active(tag) != null

    // ---- Taking away ----

    fun cancel(tag: String) {
        if (tag.isEmpty()) return
        waitingForUnlock.remove(tag)
        latest.remove(tag)
        manager.cancel(tag, ID)
        tidy(tag)
    }

    fun cancelConversation(id: ConversationId) = active().filter { it.conversation() == id }.forEach { cancel(it.tag) }

    /** A reminder that was finished or deleted in the app. */
    fun keepReminders(open: Set<ReminderId>) =
        active().filter { it.tag.startsWith(REMINDER) && ReminderId(it.tag.removePrefix(REMINDER)) !in open }.forEach { cancel(it.tag) }

    /** Another app shows the messages now. Reminders and "Not sent" are still ours. */
    fun cancelMessages() = active().filter { shown -> MESSAGES.any(shown.tag::startsWith) }.forEach { cancel(it.tag) }

    /** Removes what was read or deleted elsewhere: in the app, on a watch, or by another app. */
    suspend fun refresh() {
        // Android's store may be slow, so it is asked outside of the lock.
        val read = active().associate { it.tag to refsOf(it.notification) }
            .filterValues { refs -> refs.isNotEmpty() && refs.all { it.store == Store.OUTBOX || isRead(it) == true } }
        for ((tag, refs) in read) lock.withLock { if (active(tag)?.let { refsOf(it.notification).isNotEmpty() } == true) cancelRead(tag, refs) }
    }

    /** The user is done with these messages. Another one that came into the notification in the meantime keeps it. */
    suspend fun cancel(press: ButtonPress): Unit = lock.withLock { cancelRead(press.tag, press.refs) }

    private fun cancelRead(tag: String, refs: List<StoredRef>) {
        if (active(tag)?.let { refs.containsAll(refsOf(it.notification)) } == true) cancel(tag)
    }

    /** A group whose last message went away must not stay as an empty line. */
    private fun tidy(gone: String) {
        val left = active().filter { it.tag != gone }
        left.filter { it.tag.startsWith(GROUP) }.forEach { group ->
            if (left.none { it.notification.group == group.notification.group && !it.tag.startsWith(GROUP) }) manager.cancel(group.tag, ID)
        }
    }

    /**
     * After a change of the settings, the categories or the language. In the lock, so that no notification comes onto a
     * channel that is just being removed. [nameOf] = the app's own name for a category.
     */
    suspend fun syncChannels(all: AppSettings, categories: List<Category>, nameOf: (Category, Context) -> String?): Unit = lock.withLock {
        try {
            coverShown(all)
        } finally {
            channels.sync(all, categories, context.speaking(all.language), nameOf)
        }
    }

    // ---- A lock, or "hide the text", that is switched on later

    /** Goes with every notification that shows words or an amount. [owner] = the chat, [UNKNOWN] or [NOBODY]. */
    private fun cover(owner: String, money: Boolean) = Bundle().apply { putString(OWNER, owner); putBoolean(MONEY, money) }

    private fun hasMoney(message: Message): Boolean =
        message.insight?.let { it.isPayment || (it.detail as? Detail.Otp)?.amount != null } == true || AMOUNT.containsMatchIn(message.body + " " + message.subject.orEmpty())

    private fun mustCover(shown: Bundle, all: AppSettings): Boolean {
        val hidden = when (val owner = shown.getString(OWNER) ?: return false) {
            UNKNOWN -> Plan.hidesSome(all)
            NOBODY -> Plan.locked(all, null)
            else -> Plan.hidesChat(all, ConversationId(owner))
        }
        return hidden || shown.getBoolean(MONEY) && all.lock.locks(LockScope.MONEY)
    }

    /** What is on the screen from before a lock keeps only its version for a locked phone. It is silent and still goes when it is read. */
    private suspend fun coverShown(all: AppSettings) {
        waitingForUnlock.entries.removeAll { mustCover(it.value.extras, all) }
        for (shown in active()) {
            val old = shown.notification
            if (!mustCover(old.extras, all)) continue
            val hidden = old.publicVersion
            if (hidden == null) { cancel(shown.tag); continue }
            val marks = Bundle(old.extras).apply { keySet().toList().filterNot { it in KEPT }.forEach(::remove) }
            if (old.extras.containsKey(FACE)) marks.putString(FACE, Face.CHAT.name)
            postSurely(shown.tag, NotificationCompat.Builder(context, hidden).setSilent(true).setGroup(old.group).setWhen(old.`when`).setNumber(old.number).setContentIntent(old.contentIntent).addExtras(marks))
        }
    }

    // ---- Parts ----

    /** Android draws the group itself; it only needs one entry that stands for it. */
    private fun summary(plan: Plan, all: AppSettings, words: Words) {
        val group = groupOf(plan)
        if (active(GROUP + group) != null) return
        val channel = if (plan.channel is ChannelKey.OfChat) channels.ensure(ChannelKey.New, null, all.notifications.vibrate, words.context) else channels.id(plan.channel, all.notifications.vibrate)
        post(GROUP + group, base(channel, words).setContentTitle(words.context.getString(R.string.tel_channel_new)).setGroup(group).setGroupSummary(true).setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN).setSilent(true).setNumber(0))
    }

    private fun groupOf(plan: Plan): String = when (val key = plan.channel) {
        is ChannelKey.OfCategory -> key.id.value
        is ChannelKey.OfChat, ChannelKey.New -> "chats"
        ChannelKey.Scam -> "scam"
        else -> "other"
    }

    private fun channel(key: ChannelKey, chat: Conversation, all: AppSettings, words: Words, shortcut: () -> String?): String =
        channels.ensure(key, chat.title.takeIf { key is ChannelKey.OfChat }, all.notifications.vibrate, words.context) { if (chat.kind != ConversationKind.COMPANY) shortcut() else null }

    private fun base(channel: String, words: Words) = NotificationCompat.Builder(context, channel)
        .setSmallIcon(R.drawable.tel_ic_message)
        .setColor(ContextCompat.getColor(words.context, R.color.tel_accent))
        .setCategory(NotificationCompat.CATEGORY_MESSAGE)
        .setPriority(NotificationCompat.PRIORITY_HIGH)
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        .setShowWhen(true)
        .setAutoCancel(true)
        .setOnlyAlertOnce(false)

    private fun extras(chat: ConversationId?, refs: List<StoredRef>, face: Face) = Bundle().apply {
        putString(CONVERSATION, chat?.value)
        putStringArray(REFS, texts(refs))
        putString(FACE, face.name)
    }

    private fun texts(refs: List<StoredRef>) = refs.map { "${it.store}:${it.id}" }.toTypedArray()

    private suspend fun sender(entry: Entry, words: Words) = contactName(entry.sms.address) ?: words.sender(entry.sms.address)

    /** Android's "conversation" look and its priority settings need a shortcut for the person. */
    private fun shortcut(chat: Conversation): String? = runCatching {
        val id = chat.id.value
        val person = Person.Builder().setName(chat.title).setKey(id).setIcon(pictures.contact(chat, chat.participants.firstOrNull()?.address)).build()
        val shortcut = ShortcutInfoCompat.Builder(context, id).setShortLabel(chat.title.ifBlank { id }).setLongLived(true).setPerson(person)
            .setIntent(OpenIntent.of(context, DeepLink.Chat(chat.id))).setLocusId(LocusIdCompat(id)).apply { person.icon?.let(::setIcon) }.build()
        ShortcutManagerCompat.pushDynamicShortcut(context, shortcut)
        id
    }.getOrNull()

    private fun simName(all: List<Sim>, sub: Int?): String? {
        if (all.size < 2 || sub == null) return null
        return all.firstOrNull { it.id.value == sub }?.let { it.label ?: it.carrier }
    }

    /** A message does not wait for the settings. When they do not come, nobody knows whether its text may be seen. */
    private suspend fun settingsNow(): AppSettings = withTimeoutOrNull(1_500) { runCatching { settings() }.getOrNull() }
        ?: CAREFUL

    private fun words(all: AppSettings) = Words(context.speaking(all.language), now(), zone(), all.language.use24Hour)

    private fun refOf(entry: Entry): StoredRef? = entry.storeId?.let { StoredRef(if (entry.kind == IncomingKind.SMS) Store.SMS else Store.MMS, it) }

    private fun plainTag(entry: Entry) = NEW + entry.receivedAt

    @SuppressLint("MissingPermission")
    private fun post(tag: String, builder: NotificationCompat.Builder) = NotificationManagerCompat.from(context).notify(tag, ID, builder.build())

    /**
     * Android silently drops an update when an app posts more than about five in a second, and a new notification
     * when the app already has 25. Neither may cost a message. False = the user has switched it off. Null = Android does not
     * have it, although the user allows it.
     */
    private suspend fun postSurely(tag: String, builder: NotificationCompat.Builder): Boolean? {
        makeRoom(tag)
        val stamp = UUID.randomUUID().toString()
        builder.addExtras(Bundle().apply { putString(STAMP, stamp) })
        repeat(POST_TRIES) { round ->
            if (round > 0) delay(POST_PAUSE)
            post(tag, builder)
            if (!NotificationManagerCompat.from(context).areNotificationsEnabled() || channels.isOff(builder.build().channelId)) return false
            // Android takes it over in its own time. Asking too early and posting again would ring twice.
            repeat(ARRIVAL_LOOKS) { look ->
                if (look > 0) delay(ARRIVAL_PAUSE)
                if (active(tag)?.notification?.extras?.getString(STAMP) == stamp) return true
            }
        }
        return null
    }

    /** Offers and other quiet ones go first, codes last. The messages stay unread in the app. */
    private fun makeRoom(tag: String) {
        val (groups, single) = active().partition { it.tag.startsWith(GROUP) }
        val shown = single.filter { it.tag != tag }
        // This one may bring a new group with it.
        val surplus = shown.size + 1 - minOf(MAX_SHOWN, ANDROID_LIMIT - groups.size - 1)
        if (surplus <= 0 || active(tag) != null) return
        fun rank(it: StatusBarNotification) = when {
            it.face() == Face.CODE -> 2
            (manager.getNotificationChannel(it.notification.channelId)?.importance ?: 0) <= NotificationManager.IMPORTANCE_LOW -> 0
            else -> 1
        }
        shown.sortedWith(compareBy({ rank(it) }, { it.notification.`when` })).take(surplus).forEach { cancel(it.tag) }
    }

    private fun active(): List<StatusBarNotification> = runCatching { manager.activeNotifications.filter { it.tag != null } }.getOrDefault(emptyList())
    private fun active(tag: String) = active().firstOrNull { it.tag == tag }
    private fun StatusBarNotification.conversation() = notification.extras.getString(CONVERSATION)?.let(::ConversationId)
    private fun StatusBarNotification.isUnsorted() = notification.extras.containsKey(RANG)
    private fun StatusBarNotification.face() = notification.extras.getString(FACE)?.let { name -> Face.entries.firstOrNull { it.name == name } }

    private fun isLocked() = context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true

    private val waitingForUnlock = ConcurrentHashMap<String, NotificationCompat.Builder>()
    private var unlockReceiver: BroadcastReceiver? = null

    private fun afterUnlock(tag: String, full: NotificationCompat.Builder) {
        waitingForUnlock[tag] = full
        synchronized(this) {
            if (unlockReceiver != null) return
            unlockReceiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) { backgroundScope.launch { unlocked() } }
            }.also { ContextCompat.registerReceiver(context, it, IntentFilter(Intent.ACTION_USER_PRESENT), ContextCompat.RECEIVER_NOT_EXPORTED) }
        }
    }

    /** The phone is open: the codes that were hidden show themselves. */
    private suspend fun unlocked() = lock.withLock {
        for (tag in waitingForUnlock.keys.toList()) {
            val full = waitingForUnlock.remove(tag) ?: continue
            if (active(tag) != null) postSurely(tag, full.setVisibility(NotificationCompat.VISIBILITY_SECRET))
        }
    }

    companion object {
        /**
         * Two messages of one chat in the same moment: the second one must see the first. One for the process: the small
         * telephony without the index may still be at work when the whole one starts.
         */
        private val lock = Mutex()
        const val ID = 1
        const val CONVERSATION = "messages.conversation"
        const val REFS = "messages.refs"
        const val FACE = "messages.face"
        const val STAMP = "messages.stamp"
        /** The first, unsorted version was allowed to ring, so the sorted one must not ring again. */
        const val RANG = "messages.rang"
        /** The first version made no sound only because another message had just made one. */
        const val QUIETED = "messages.quieted"
        /** The first version made no sound only because it is night. */
        const val NIGHT = "messages.night"
        /** The first version made no sound only because nobody could say who the sender is. */
        const val UNSURE = "messages.unsure"
        /** See [cover]. */
        private const val OWNER = "messages.owner"
        private const val MONEY = "messages.money"
        private const val UNKNOWN = "?"
        private const val NOBODY = "-"
        private val KEPT = setOf(CONVERSATION, REFS, RANG, QUIETED, NIGHT, UNSURE)
        const val NEW = "new:"
        const val GROUP = "group:"
        const val REMINDER = "reminder:"
        const val TEST = "test"
        const val LOCKED = "locked"
        private const val DAMAGED = "damaged"
        private const val LOST = "lost"
        private const val NO_SIM = -1
        /** Stands for the id of a message that is not in the outbox. */
        private const val NOT_KEPT = 0L
        private const val RESULT_STAYS = 30_000L
        /** More than this helps nobody. */
        const val MAX_SHOWN = 18
        /** Android drops new notifications of an app from the 25th on; the group entries count too. */
        private const val ANDROID_LIMIT = 24
        private val MESSAGES = listOf(NEW, "chat:", "message:", LOCKED)
        /** The index answers this from memory or one look at the disk. */
        private const val KNOWN_WAIT = 500L
        /** Shorter than [Inbound.OVERDUE]: else the first version rings, and this one, silent, ends its sound at once. */
        private const val KNOWN_WAIT_LAST = 2_000L
        private const val POST_TRIES = 3
        private const val POST_PAUSE = 600L
        private const val ARRIVAL_LOOKS = 10
        private const val ARRIVAL_PAUSE = 60L
        private const val NOT_SHOWN = "Android did not show the notification"
        private val CODE = Regex("(?<![0-9])[0-9]{3,4}[ -]?[0-9]{1,4}(?![0-9])")
        private const val TEST_STAYS = 60_000L
        const val EVENING = 20
        const val MORNING = 9
        private val LABELS = mapOf(
            Button.READ to R.string.tel_action_read, Button.DELETE to R.string.tel_action_delete, Button.ARCHIVE to R.string.tel_action_archive,
            Button.PAID to R.string.tel_action_paid, Button.REMIND to R.string.tel_action_remind, Button.BLOCK to R.string.tel_action_block,
        )

        /** Our small database was damaged and is empty now. */
        fun lostScheduled(context: Context) {
            runCatching {
                val shown = NotificationCompat.Builder(context, Channels(context).ensure(ChannelKey.Failed, null, true)).setSmallIcon(R.drawable.tel_ic_warning)
                    .setContentTitle(context.getString(R.string.tel_scheduled_lost)).setCategory(NotificationCompat.CATEGORY_ERROR).setAutoCancel(true)
                    .setContentIntent(OpenIntent.pending(context, OpenIntent.list(context)))
                context.getSystemService(NotificationManager::class.java).notify(DAMAGED, ID, shown.build())
            }
        }

        /** Before the first unlock no text and no setting can be read. */
        fun beforeUnlock(context: Context) = post(context, LOCKED, R.string.tel_new_message)

        /** A message from before the first unlock that no storage took. This one stays after the unlock. */
        fun lostMessage(context: Context) = post(context, LOST, R.string.tel_unreadable)

        private fun post(context: Context, tag: String, title: Int) {
            val channel = Channels(context).ensure(ChannelKey.New, null, true)
            val shown = NotificationCompat.Builder(context, channel).setSmallIcon(R.drawable.tel_ic_message)
                .setContentTitle(context.getString(title)).setCategory(NotificationCompat.CATEGORY_MESSAGE).setAutoCancel(true)
                .setContentIntent(OpenIntent.pending(context, OpenIntent.list(context)))
            runCatching { context.getSystemService(NotificationManager::class.java).notify(tag, ID, shown.build()) }
        }
    }
}
