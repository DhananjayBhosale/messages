package com.dhananjaytech.messages.telephony.notify

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationChannelGroup
import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import com.dhananjaytech.messages.model.Category
import com.dhananjaytech.messages.model.CategoryId
import com.dhananjaytech.messages.model.SimId
import com.dhananjaytech.messages.model.settings.AppSettings
import com.dhananjaytech.messages.model.settings.NotifyMode
import com.dhananjaytech.messages.model.settings.Vibration
import com.dhananjaytech.messages.telephony.R

/**
 * One channel for each category, and one for a person when the user chose it. A SIM with its own sound has its own channel
 * of a category, made with the first message. Android lets nobody but the user change a channel after it is made, so
 * another mode, sound or vibration means another id. What the user limits in Android's settings always wins: a new channel
 * is never louder than the one that it replaces, see [ensure].
 *
 * A SIM whose own sound was taken away goes back to the channel of all SIMs. But when the user allowed its own channel less than
 * that one (off, muted, no pop-up, no vibration, less on the lock screen), its messages keep a channel of their own with
 * these limits and the sound of all: they are not louder than the user chose, and the other SIM is not quieter.
 */
class Channels(private val context: Context, /** "Airtel". Null = not known. */ private val simName: (SimId) -> String? = { null }) {
    private val manager get() = context.getSystemService(NotificationManager::class.java)

    fun id(key: ChannelKey, vibrate: Boolean = true): String = id(key, key.shakes(vibrate))

    /** Null = it does not vibrate. */
    private fun ChannelKey.shakes(vibrate: Boolean) = vibration.takeIf { vibrate && it != Vibration.OFF }

    private fun id(key: ChannelKey, shakes: Vibration?, sim: SimId? = key.tone?.sim): String {
        val shake = when (shakes) { null -> STILL; Vibration.DEFAULT -> ""; else -> ":v-" + shakes.name.lowercase() }
        val tone = (sim?.let { ":sim${it.value}" } ?: "") + (key.tone?.let { ":tone-" + it.uri.hash() } ?: "")
        return when (key) {
            is ChannelKey.OfCategory -> CATEGORY + key.id.value + mode(key.mode) + tone + shake
            is ChannelKey.OfChat -> CHAT + key.id.value.hash() + mode(key.mode) + (key.sound?.let { ":" + it.hash() } ?: "") + tone + shake
            is ChannelKey.New -> NEW + tone + shake
            ChannelKey.Sticky -> STICKY
            ChannelKey.Scam -> "scam"
            ChannelKey.Reminders -> "reminders"
            ChannelKey.Failed -> "failed"
        }
    }

    /** An id in its parts. [family] = the category and its mode, or the person. [sim] = the channel is only for this SIM. [variant] = sound and vibration. */
    private class Parts(val family: String, val sim: Int?, val variant: String)
    private fun parts(id: String) = PARTS.matchEntire(id)?.destructured?.let { (family, sim, variant) -> Parts(family, sim.toIntOrNull(), variant) }

    /** The channels of the family of [id] that are only for [sim], and those that all SIMs share. */
    private fun family(id: String, sim: SimId?): Pair<List<NotificationChannel>, List<NotificationChannel>> {
        val family = parts(id)?.family ?: return emptyList<NotificationChannel>() to emptyList()
        val all = manager.notificationChannels.groupBy { channel -> parts(channel.id)?.let { if (it.family == family) it.sim ?: SHARED else null } }
        return sim?.let { all[it.value] }.orEmpty() to all[SHARED].orEmpty()
    }

    /** The SIM of [key] when it has no sound of its own, but had one, and Android's settings allow its channel less than the one of all SIMs. */
    private fun limitedSim(key: ChannelKey, shakes: Vibration?): SimId? {
        val sim = key.sim?.takeIf { key.rings() } ?: return null
        val id = id(key, shakes, sim = null)
        val (own, shared) = family(id, sim)
        val all = shared.firstOrNull { it.id == id } ?: shared.minByOrNull { it.importance }
        return sim.takeIf {
            own.any { it.isMuted() || it.importance < (all?.importance ?: NotificationManager.IMPORTANCE_HIGH) || shakes != null && it.isStilled(key.vibration) && all?.shouldVibrate() != false }
        }
    }

    /**
     * The channels that had these messages before the user picked another sound or vibration. For a [sim] with its own sound
     * that are its own ones, and only when it has none those that it shared until then; these stay for the other SIM.
     */
    private fun before(key: ChannelKey, id: String, other: String?, sim: SimId?, isMade: Boolean): List<NotificationChannel> {
        val (own, shared) = family(id, sim).let { (own, shared) -> own.filter { it.id != id && it.id != other } to shared.filter { it.id != id && it.id != other } }
        return if (key.tone?.sim == null) own + shared else own.ifEmpty { if (isMade) emptyList() else shared }
    }

    private fun ChannelKey.rings() = this is ChannelKey.New || this is ChannelKey.OfCategory && mode == NotifyMode.SOUND || this is ChannelKey.OfChat && mode == NotifyMode.SOUND

    /**
     * Makes the channel if it is missing and returns its id. [name] = the person or the category in the user's words.
     * [shortcut] is asked only for a new channel of a person, and [plain] is then the channel that Android files it under.
     *
     * The user may have switched the channel of before off, muted it or taken it off the lock screen. Then the messages stay
     * there, also after another sound or vibration. When the user gave it another sound, its pop-up or its vibration off, the new one
     * takes that over. Only a sound just for this chat or just for codes is stronger than the one from Android's settings.
     */
    fun ensure(key: ChannelKey, name: String?, vibrate: Boolean, words: Context = context, plain: ChannelKey = ChannelKey.New(), shortcut: () -> String? = { null }): String {
        val shakes = key.shakes(vibrate)
        val sim = key.tone?.sim ?: limitedSim(key, shakes)
        val id = id(key, shakes, sim)
        // Android keeps the user's changes on the old id. An app setting must never bypass a block or a mute.
        val current = manager.getNotificationChannel(id)
        if (current?.importance == NotificationManager.IMPORTANCE_NONE) return id
        val other = id(key, if (shakes != null) null else key.vibration.takeIf { it != Vibration.OFF } ?: Vibration.DEFAULT, sim)
        if (other != id) {
            val prior = manager.getNotificationChannel(other)
            if (prior != null && (prior.importance == NotificationManager.IMPORTANCE_NONE || prior.onLock() < current.onLock() || prior.onLock() == current.onLock() && prior.restricted() && current?.restricted() != true)) return other
        }
        val before = if (key.rings()) before(key, id, other, sim, isMade = current != null) else emptyList()
        // What the user changed on the present one is newer. But a SIM whose own sound is gone keeps its limits.
        before.filter { it.isMuted() && (current?.restricted() != true || parts(it.id)?.sim != null) }
            .minWithOrNull(compareBy({ it.importance != NotificationManager.IMPORTANCE_NONE }, { it.onLock() }, { it.importance }))?.let { return it.id }
        if (current != null) return id
        val quiet = when (key) {
            is ChannelKey.OfCategory -> key.mode != NotifyMode.SOUND
            is ChannelKey.OfChat -> key.mode != NotifyMode.SOUND
            ChannelKey.Scam -> true
            else -> false
        }
        val called = name ?: sim?.let { shared(id)?.name?.toString() } ?: label(key, words)
        val importance = if (quiet) NotificationManager.IMPORTANCE_LOW else before.minOfOrNull { it.importance }?.coerceAtMost(NotificationManager.IMPORTANCE_HIGH) ?: NotificationManager.IMPORTANCE_HIGH
        val channel = NotificationChannel(id, sim?.let(simName)?.let { "$called · $it" } ?: called, importance)
        val stilled = before.any { it.isStilled(key.vibration) }
        channel.enableVibration(shakes != null && !quiet && key != ChannelKey.Sticky && !stilled)
        if (channel.shouldVibrate() && shakes != Vibration.DEFAULT) channel.vibrationPattern = shakes?.pattern
        // Picked just for these messages: a sound from Android's settings counts only when it was set after that, on the channel with this pick.
        val pick = if (key.tone?.codes == true || key is ChannelKey.OfChat && key.sound != null) id(key, Vibration.DEFAULT, sim) else null
        val chosen = before.firstOrNull { Build.VERSION.SDK_INT >= 30 && it.hasUserSetSound() && (pick == null || it.id == pick || it.id.startsWith("$pick:")) }
        channel.setShowBadge(!(key is ChannelKey.OfCategory && (key.id == CategoryId.OFFERS || key.id == CategoryId.SPAM)) && key != ChannelKey.Scam)
        if (key is ChannelKey.OfChat) {
            group(CHATS, words.getString(R.string.tel_channel_group_chats))
            channel.group = CHATS
            (key.sound ?: key.tone?.uri)?.takeIf { !quiet }?.let { channel.setSound(Uri.parse(it), SOUND) }
            if (Build.VERSION.SDK_INT >= 30) shortcut()?.let { channel.setConversationId(ensure(plain, null, vibrate, words), it) }
        } else {
            group(MESSAGES, words.getString(R.string.tel_channel_group_messages))
            channel.group = MESSAGES
            if (key == ChannelKey.Sticky) channel.setSound(null, null)
            else if (!quiet) channel.setSound(key.tone?.uri?.let(Uri::parse) ?: usual, SOUND)
            // Their payments came through this channel before, and the user may have changed it in Android's settings.
            if (key is ChannelKey.OfCategory && (key.id == CategoryId.HEALTH || key.id == CategoryId.FOOD) && before.isEmpty()) manager.getNotificationChannel(id(key.copy(id = CategoryId.MONEY), vibrate))?.let {
                channel.importance = it.importance
                channel.setSound(it.sound, it.audioAttributes)
                channel.enableVibration(it.shouldVibrate())
            }
        }
        if (chosen != null) channel.setSound(chosen.sound, chosen.audioAttributes)
        try {
            manager.createNotificationChannel(channel)
        } catch (refused: SecurityException) {
            // Newer versions of Android look whether the app may open the sound. A message must not wait for that.
            channel.setSound(usual, SOUND)
            manager.createNotificationChannel(channel)
        }
        // A channel that was there some time ago comes back with its old settings. When these are louder, the messages stay where the user limited them.
        val limit = before.filter { it.importance < NotificationManager.IMPORTANCE_HIGH || it.isStilled(key.vibration) }.minWithOrNull(compareBy({ it.importance }, { it.shouldVibrate() })) ?: return id
        val made = manager.getNotificationChannel(id)
        if (made == null || made.importance <= importance && !(stilled && made.shouldVibrate())) return id
        manager.deleteNotificationChannel(id)
        return limit.id
    }

    private val usual: Uri? get() = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
    private fun shared(id: String) = parts(id)?.family?.let { family -> manager.notificationChannels.firstOrNull { channel -> parts(channel.id)?.let { it.family == family && it.sim == null } == true } }

    /**
     * After a change of the settings, the categories or the language: makes what is missing, names everything in the
     * language of [words] and removes what is no longer used. Android takes the notifications of a removed channel off the
     * screen. So a channel that still has one stays until a later call; nothing new goes to it. [coming] = the channels of those
     * that Android is still taking over.
     */
    fun sync(settings: AppSettings, categories: List<Category>, words: Context, coming: Set<String> = emptySet(), nameOf: (Category, Context) -> String?) {
        val vibrate = settings.notifications.vibrate
        val wanted = HashSet<String>()
        /** By family: a SIM has its name behind it. */
        val names = HashMap<String?, String>()
        group(MESSAGES, words.getString(R.string.tel_channel_group_messages))
        if (manager.notificationChannelGroups.any { it.id == CHATS }) group(CHATS, words.getString(R.string.tel_channel_group_chats))
        val new = Plan.unsorted(settings)
        names[NEW] = label(new, words)
        for (key in listOf(new, ChannelKey.Scam, ChannelKey.Reminders, ChannelKey.Failed)) wanted += ensure(key, null, vibrate, words).also { rename(it, label(key, words)) }
        if (settings.otp.sticky) wanted += ensure(ChannelKey.Sticky, null, vibrate, words).also { rename(it, label(ChannelKey.Sticky, words)) }
        for (category in categories.filter { it.id != CategoryId.ALL }) {
            val mode = settings.notifications.modeOf(category.id)
            if (mode == NotifyMode.NONE) continue
            val name = category.name ?: builtIn(category.id)?.let(words::getString) ?: runCatching { nameOf(category, words) }.getOrNull() ?: category.iconKey
            val key = Plan.ofCategory(settings, category.id, mode, sim = null)
            names[parts(id(key))?.family] = name
            wanted += ensure(key, name, vibrate, words).also { rename(it, name) }
        }
        val made = manager.notificationChannels.mapNotNull { parts(it.id) }
        for (sim in (settings.notifications.simSounds.keys + made.mapNotNull { it.sim }).map(::SimId)) {
            val keys = categories.filter { settings.notifications.modeOf(it.id) == NotifyMode.SOUND }.map { Plan.ofCategory(settings, it.id, NotifyMode.SOUND, sim) } + Plan.unsorted(settings, sim)
            for (key in keys) {
                val id = id(key, vibrate)
                // With the first message. But one that takes the place of another one now, as long as that one still says what the user limited.
                if (made.any { it.family == parts(id)?.family && it.sim == sim.value }) wanted += ensure(key, null, vibrate, words)
                if (key.tone?.sim != null) wanted += id
            }
        }
        for (channel in manager.notificationChannels) {
            val of = parts(channel.id) ?: continue
            val sim = simName(SimId(of.sim ?: continue)) ?: continue
            names[of.family]?.let { rename(channel.id, "$it · $sim") }
        }
        // A person's channel is made with the first message, when the name is known.
        for ((chat, own) in settings.chats) if (own.notify != null || own.sound != null) {
            // Its category is not known here, so each vibration that is in use can be its own. Without a sound of its own also each sound.
            val tones = if (own.sound != null) listOf(null) else settings.notifications.let { listOf(null, it.codeSound, it.sound) + it.simSounds.values }.distinct()
            for (vibration in settings.notifications.vibrations.values + Vibration.DEFAULT) for (tone in tones) wanted += id(ChannelKey.OfChat(chat, own.notify ?: NotifyMode.SOUND, own.sound, vibration, tone?.let(::Tone)), vibrate)
            wanted += id(ChannelKey.OfChat(chat, NotifyMode.SILENT, own.sound), vibrate)
        }
        // No answer: nobody knows what is on the screen, so everything stays.
        val inUse = runCatching { manager.activeNotifications.map { it.notification.channelId }.toSet() + coming }.getOrNull() ?: return
        // A person's next channel is made with the next message. Until then the one of before says what the user limited.
        val used = manager.notificationChannels.filter { it.id in wanted }.mapNotNull { parts(it.id) }.filter { it.sim == null }
        /** Another sound or vibration took its place, and with it what the user had changed. Only a mute still needs the old one. */
        fun isReplaced(of: Parts) = used.filter { it.family == of.family }.let { now -> now.isNotEmpty() && now.none { it.variant == of.variant } }
        /** The one of a SIM, when nothing took its limits: its category does not ring now, or nothing vibrates now. */
        fun NotificationChannel.isKept(of: Parts) = (of.family !in names || !vibrate) && isStilled() || of.family !in names && importance < NotificationManager.IMPORTANCE_HIGH
        for (channel in manager.notificationChannels) {
            val ours = channel.id.startsWith(CATEGORY) || channel.id.startsWith(CHAT) || channel.id.startsWith(NEW) || channel.id == STICKY
            val of = parts(channel.id)
            val stays = when {
                of?.sim != null -> channel.isMuted() || channel.isKept(of)
                of != null && isReplaced(of) -> channel.isMuted()
                else -> channel.restricted() || of?.family?.startsWith(CHAT) == true && channel.isStilled()
            }
            if (ours && channel.id !in wanted && channel.id !in inUse && !stays) manager.deleteNotificationChannel(channel.id)
        }
    }

    /** Of a channel that rings when the app makes it: off, without its sound, or not all of it on the lock screen. */
    private fun NotificationChannel.isMuted() = importance < NotificationManager.IMPORTANCE_DEFAULT || sound == null || hidesOnLock()

    /** The user switched its vibration off in Android's settings. That counts until another vibration than [now] is picked in the app. */
    private fun NotificationChannel.isStilled(now: Vibration = Vibration.DEFAULT) =
        !shouldVibrate() && !id.endsWith(STILL) && (now == Vibration.DEFAULT || id.endsWith(":v-" + now.name.lowercase()))

    private fun NotificationChannel.restricted() = isQuieted() || hidesOnLock()

    private fun NotificationChannel.isQuieted() = importance == NotificationManager.IMPORTANCE_NONE ||
        (":sound" in id || id.startsWith(NEW)) && (importance < NotificationManager.IMPORTANCE_HIGH || sound == null) ||
        Build.VERSION.SDK_INT >= 30 && hasUserSetSound() || Build.VERSION.SDK_INT >= 29 && hasUserSetImportance()

    /** Only for an unclassified message. Its final channel may be one the user silenced. */
    fun hasQuietOverride() = manager.notificationChannels.any {
        (it.id.startsWith(CATEGORY) || it.id.startsWith(CHAT)) && it.isQuieted()
    } || Build.VERSION.SDK_INT >= 28 && manager.notificationChannelGroups.any { (it.id == MESSAGES || it.id == CHATS) && it.isBlocked }

    /** True when the user switched this channel, or the whole group it is in, off in Android's settings. */
    fun isOff(id: String): Boolean {
        val channel = manager.getNotificationChannel(id) ?: return false
        if (channel.importance == NotificationManager.IMPORTANCE_NONE) return true
        return Build.VERSION.SDK_INT >= 28 && channel.group?.let(manager::getNotificationChannelGroup)?.isBlocked == true
    }

    /** What Android shows of this channel on the lock screen: everything, unless the user chose less there. */
    private fun NotificationChannel?.onLock() = this?.lockscreenVisibility?.takeIf { it in Notification.VISIBILITY_SECRET..Notification.VISIBILITY_PRIVATE } ?: Notification.VISIBILITY_PUBLIC
    private fun NotificationChannel.hidesOnLock() = onLock() != Notification.VISIBILITY_PUBLIC

    fun exists(id: String) = manager.getNotificationChannel(id) != null

    /** The user keeps codes off the lock screen, or off altogether, in Android's settings. "Silent" and "Sound" are two channels: what is hidden on one stays hidden after a change. */
    fun hidesCodes() = offTheLock(NotifyMode.SOUND) != null || offTheLock(NotifyMode.SILENT) != null
    private fun offTheLock(mode: NotifyMode) = ofCodes(mode).firstOrNull { isOff(it.id) || it.hidesOnLock() }?.id
    /** With each sound, each vibration and each SIM. */
    private fun ofCodes(mode: NotifyMode) = id(ChannelKey.OfCategory(CategoryId.OTP, mode)).let { family -> manager.notificationChannels.filter { parts(it.id)?.family == family } }

    /** True when Android shows all of this channel on the lock screen. */
    fun showsOnLock(id: String) = !isOff(id) && manager.getNotificationChannel(id)?.hidesOnLock() == false

    /** True when the lock screen shows less of [id] than of [other]. */
    fun showsLess(id: String, other: String) = manager.getNotificationChannel(id).onLock() < manager.getNotificationChannel(other).onLock()

    /** The channel that keeps the banner of a code from [own] on the screen. Null = the user wants no banner, keeps it off the lock screen, or gave that channel a sound: it would ring each time. */
    fun banner(own: String, words: Context): String? {
        val from = manager.getNotificationChannel(own) ?: return null
        if (isOff(own) || from.hidesOnLock() || from.importance < NotificationManager.IMPORTANCE_HIGH) return null
        val to = manager.getNotificationChannel(ensure(ChannelKey.Sticky, null, vibrate = false, words)) ?: return null
        return to.id.takeIf { to.importance >= NotificationManager.IMPORTANCE_HIGH && !to.isLoud() }
    }
    private fun NotificationChannel.isLoud() = sound != null || shouldVibrate()

    /** A channel of codes that the user changed in Android's settings: quiet, off, off the lock screen, or a sound where the banner is only kept. */
    fun hidingCodes(): String? = (ofCodes(NotifyMode.SOUND) + listOfNotNull(manager.getNotificationChannel(STICKY))).firstOrNull {
        isOff(it.id) || it.importance < NotificationManager.IMPORTANCE_HIGH || it.hidesOnLock() || it.id == STICKY && it.isLoud()
    }?.id ?: offTheLock(NotifyMode.SILENT)

    private fun rename(id: String, name: String) {
        val channel = manager.getNotificationChannel(id) ?: return
        if (channel.name?.toString() == name) return
        channel.name = name
        manager.createNotificationChannel(channel)
    }

    private fun group(id: String, name: String) = manager.createNotificationChannelGroup(NotificationChannelGroup(id, name))

    private fun label(key: ChannelKey, words: Context): String = when (key) {
        is ChannelKey.OfCategory -> words.getString(builtIn(key.id) ?: R.string.tel_category_other)
        is ChannelKey.OfChat -> words.getString(R.string.tel_channel_group_chats)
        is ChannelKey.New -> words.getString(R.string.tel_channel_new)
        ChannelKey.Sticky -> words.getString(R.string.tel_channel_sticky)
        ChannelKey.Scam -> words.getString(R.string.tel_channel_scam)
        ChannelKey.Reminders -> words.getString(R.string.tel_channel_reminders)
        ChannelKey.Failed -> words.getString(R.string.tel_channel_failed)
    }

    private fun builtIn(category: CategoryId): Int? = when (category) {
        CategoryId.PERSONAL -> R.string.tel_category_personal
        CategoryId.MONEY -> R.string.tel_category_money
        CategoryId.OTP -> R.string.tel_category_otp
        CategoryId.BILLS -> R.string.tel_category_bills
        CategoryId.TRAVEL -> R.string.tel_category_travel
        CategoryId.ORDERS -> R.string.tel_category_orders
        CategoryId.SERVICES -> R.string.tel_category_services
        CategoryId.OFFERS -> R.string.tel_category_offers
        CategoryId.SPAM -> R.string.tel_category_spam
        else -> null
    }

    private fun mode(mode: NotifyMode) = if (mode == NotifyMode.SOUND) ":sound" else ":silent"
    private fun String.hash() = Integer.toHexString(hashCode())

    private companion object {
        const val CATEGORY = "category:"
        const val CHAT = "chat:"
        const val MESSAGES = "messages"
        const val CHATS = "chats"
        const val NEW = "new"
        const val STICKY = "sticky"
        const val STILL = ":still"
        /** In place of a SIM. */
        const val SHARED = Int.MIN_VALUE
        val PARTS = Regex("(new|category:.+:(?:sound|silent)|chat:[0-9a-f]+:(?:sound|silent))(?::sim(-?[0-9]+))?((?::[0-9a-f]+)?(?::tone-[0-9a-f]+)?(?::v-[a-z]+)?)(?:$STILL)?")
        val SOUND: AudioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
    }
}
