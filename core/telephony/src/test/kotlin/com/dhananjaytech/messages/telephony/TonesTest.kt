package com.dhananjaytech.messages.telephony

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.ProviderInfo
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.dhananjaytech.messages.fake.FakeData
import com.dhananjaytech.messages.model.CategoryId
import com.dhananjaytech.messages.model.settings.AppSettings
import com.dhananjaytech.messages.model.settings.ChatOverrides
import com.dhananjaytech.messages.model.settings.NotificationSettings
import com.dhananjaytech.messages.model.settings.NotifyMode
import com.dhananjaytech.messages.model.settings.Vibration
import com.dhananjaytech.messages.telephony.Phone.Companion.ASHA
import com.dhananjaytech.messages.telephony.notify.Channels
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileNotFoundException
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The phone has the sounds `content://tones/...`. */
internal fun installTones() { Robolectric.buildContentProvider(TonesTest.Tones::class.java).create(ProviderInfo().apply { authority = "tones" }) }

/** The sounds and vibrations of Developer Settings, and what Android's own settings say about their channels. */
@RunWith(RobolectricTestRunner::class)
class TonesTest {
    private val phone = Phone()
    private val ports get() = phone.ports
    private val manager = phone.app.getSystemService(NotificationManager::class.java)
    private val channels = Channels(phone.app)
    private val bell = "content://tones/bell"
    private val chime = "content://tones/chime"
    private val drum = "content://tones/drum"
    private val flute = "content://tones/flute"
    private val shop = "JD-SWIGGY-T"
    private val only get() = checkNotNull(phone.shown.singleOrNull()) { "not one notification: " + phone.shown.map { it.tag } }.notification
    private val ids get() = manager.notificationChannels.map { it.id }.toSet()
    private val usual = android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_NOTIFICATION).toString()

    /** The sounds of the phone. */
    class Tones : ContentProvider() {
        override fun onCreate() = true
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            if (uri.lastPathSegment in gone) throw FileNotFoundException(uri.toString())
            return ParcelFileDescriptor.open(File.createTempFile("tone", null), ParcelFileDescriptor.MODE_READ_ONLY)
        }
        override fun getType(uri: Uri) = "audio/ogg"
        override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?) = null
        override fun insert(uri: Uri, values: ContentValues?) = null
        override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
    }

    @Before fun start() { gone.clear(); installTones(); phone.telephony.start() }
    @After fun stop() = phone.stop()

    private fun settings(change: (AppSettings) -> AppSettings) { ports.settingsState.value = change(ports.settingsState.value) }
    private fun notifications(change: (NotificationSettings) -> NotificationSettings) = settings { it.copy(notifications = change(it.notifications)) }
    private fun receive(body: String, from: String = shop, sub: Int = 1) { phone.time += 60_000; manager.cancelAll(); runBlocking { phone.deliver(phone.sms(body, from, sub = sub)) } }
    private fun money(sub: Int = 1): NotificationChannel { receive("Rs 459 debited", sub = sub); return only.channel }
    private val Notification.channel get() = manager.getNotificationChannel(channelId)
    private val NotificationChannel.tone get() = sound?.toString()
    /** The channels follow the settings a moment later. */
    private fun synced(what: String, check: () -> Boolean) = eventually(what, check = check)
    /** The first look at the settings is over: each tab has its channel. */
    private fun made() = synced("made") { FakeData.categories.filter { it.id != CategoryId.ALL && NotificationSettings().modeOf(it.id) != NotifyMode.NONE }.all { tab -> ids.any { it.startsWith("category:${tab.id.value}:") } } }
    private fun NotificationChannel.byUser(change: NotificationChannel.() -> Unit) = change()

    // ---- No choice

    @Test fun `without a choice every channel is the one of before`() {
        made()
        receive("Rs 459 debited"); receive("Your code is 482916", sub = 2); receive("Hello", ASHA)
        assertEquals(setOf("new", "scam", "reminders", "failed"), ids.filterNot { it.startsWith("category:") }.toSet())
        assertTrue(ids.filter { it.startsWith("category:") }.all { Regex("category:[a-z0-9-]+:(sound|silent)").matches(it) }, "$ids")
        notifications { it.copy(vibrate = false) }
        synced("still") { "category:money:sound:still" in ids && "category:money:sound" !in ids }
        assertEquals(usual, money().tone)
    }

    // ---- Which sound counts

    @Test fun `chat, then code, then SIM, then all, then the phone`() {
        fun tones() = listOf(1, 2).flatMap { sub -> listOf("Your code is 482916", "Rs 459 debited").map { receive(it, sub = sub); only.channel.tone } }
        assertEquals(listOf(usual, usual, usual, usual), tones())
        notifications { it.copy(sound = bell) }
        assertEquals(listOf(bell, bell, bell, bell), tones())
        notifications { it.copy(simSounds = mapOf(2 to chime)) }
        assertEquals(listOf(bell, bell, chime, chime), tones())
        notifications { it.copy(codeSound = drum) }
        assertEquals(listOf(drum, bell, drum, chime), tones())
        settings { it.copy(chats = mapOf(ports.person(shop).id to ChatOverrides(sound = flute))) }
        assertEquals(listOf(flute, flute, flute, flute), tones())
        settings { AppSettings() }
        assertEquals(listOf(usual, usual, usual, usual), tones())
    }

    @Test fun `a silent category stays silent`() {
        notifications { it.copy(sound = bell, codeSound = drum, simSounds = mapOf(1 to chime), categories = mapOf(CategoryId.MONEY to NotifyMode.SILENT, CategoryId.OTP to NotifyMode.SILENT), vibrations = mapOf(CategoryId.OTP to Vibration.LONG)) }
        assertEquals("category:money:silent", money().id)
        receive("Your code is 482916")
        assertEquals("category:otp:silent", only.channelId)
        assertFalse(only.channel.shouldVibrate())
    }

    @Test fun `a message without a SIM has the sound of all`() {
        notifications { it.copy(sound = bell, simSounds = mapOf(1 to chime)) }
        assertEquals(bell, money(sub = -1).tone)
        assertEquals(bell, money(sub = 7).tone)
    }

    @Test fun `a code that is shown before it is sorted rings one time`() {
        notifications { it.copy(codeSound = drum, simSounds = mapOf(1 to chime)) }
        val gate = CompletableDeferred<Unit>()
        ports.sorting = { gate.await() }
        val added = phone.journal.add(phone.sms("Your code is 482916", shop))
        phone.launch { phone.telephony.inbound.receive(added) }
        eventually("shown") { phone.shown.isNotEmpty() }
        assertFalse(only.isSilent())
        assertEquals(chime, only.channel.tone)
        gate.complete(Unit)
        eventually("finished") { phone.journal.open().isEmpty() }
        assertTrue(only.isSilent(), "not a second time")
    }

    // ---- A sound that is gone

    @Test fun `a sound whose file is gone - the next one counts, never silence`() {
        notifications { it.copy(sound = bell, codeSound = drum, simSounds = mapOf(1 to chime)) }
        gone += listOf("drum", "chime")
        receive("Your code is 482916")
        assertEquals(bell, only.channel.tone)
        gone += "bell"
        notifications { NotificationSettings(sound = bell) } // another choice, so it looks again
        assertEquals(usual, money().tone)
        assertEquals("category:money:sound", only.channelId)
        assertFalse(only.isSilent())
    }

    @Test fun `the sound of a chat whose file is gone - the next one counts, and it rings also in a silent tab`() {
        fun chat(vararg missing: String, change: (NotificationSettings) -> NotificationSettings) {
            gone.clear(); gone += missing.toList() + "flute"
            settings { AppSettings(notifications = change(NotificationSettings()), chats = mapOf(ports.person(shop).id to ChatOverrides(sound = flute))) }
        }
        fun tones() = listOf("Your code is 482916", "Rs 459 debited").map { receive(it); assertFalse(only.isSilent()); only.channel.tone }
        chat { it.copy(sound = bell, codeSound = drum, simSounds = mapOf(1 to chime)) }
        assertEquals(listOf(drum, chime), tones())
        chat("chime") { it.copy(sound = bell, simSounds = mapOf(1 to chime)) }
        assertEquals(listOf(bell, bell), tones())
        chat { it.copy(categories = mapOf(CategoryId.MONEY to NotifyMode.SILENT, CategoryId.OTP to NotifyMode.NONE)) }
        assertEquals(listOf(usual, usual), tones())
        assertEquals(NotificationManager.IMPORTANCE_HIGH, only.channel.importance)
    }

    // ---- Vibration

    @Test fun `Transactions, codes and the others vibrate in their own way`() {
        notifications { it.copy(vibrations = mapOf(CategoryId.MONEY to Vibration.LONG, CategoryId.OTP to Vibration.PULSE, CategoryId.ALL to Vibration.SHORT)) }
        fun pattern() = only.channel.takeIf { it.shouldVibrate() }?.vibrationPattern?.toList()
        money(); assertEquals(Vibration.LONG.pattern.toList(), pattern())
        assertEquals("category:money:sound:v-long", only.channelId)
        receive("Your code is 482916"); assertEquals(Vibration.PULSE.pattern.toList(), pattern())
        receive("Hello", ASHA); assertEquals(Vibration.SHORT.pattern.toList(), pattern())
        receive("bill of 699"); assertEquals(Vibration.SHORT.pattern.toList(), pattern())
        settings { it.copy(chats = mapOf(ports.person(shop).id to ChatOverrides(sound = flute))) }
        money(); assertEquals(Vibration.LONG.pattern.toList() to flute, pattern() to only.channel.tone)
    }

    @Test fun `Off and the switch for all - no pattern vibrates`() {
        notifications { it.copy(vibrations = mapOf(CategoryId.MONEY to Vibration.OFF, CategoryId.OTP to Vibration.LONG)) }
        assertFalse(money().shouldVibrate())
        assertEquals("category:money:sound:still", only.channelId)
        notifications { it.copy(vibrate = false) }
        receive("Your code is 482916")
        assertFalse(only.channel.shouldVibrate())
        synced("no channel vibrates") { manager.notificationChannels.none { it.id.startsWith("category:") && it.shouldVibrate() } }
    }

    // ---- What the user changed in Android's settings

    private fun choices() = listOf<Pair<String, (NotificationSettings) -> NotificationSettings>>(
        "sound" to { it.copy(sound = bell) }, "SIM" to { it.copy(simSounds = mapOf(1 to chime)) }, "vibration" to { it.copy(vibrations = mapOf(CategoryId.MONEY to Vibration.LONG)) },
        "all" to { it.copy(sound = bell, simSounds = mapOf(1 to chime), vibrations = mapOf(CategoryId.MONEY to Vibration.LONG)) }, "still" to { it.copy(vibrate = false, sound = bell) },
    )
    /** Like Android, the test phone gives a channel that comes back what the user had set. */
    private fun fresh() = manager.notificationChannels.forEach { it.importance = NotificationManager.IMPORTANCE_HIGH; manager.deleteNotificationChannel(it.id) }
    private fun each(limit: NotificationChannel.() -> Unit, check: (String, NotificationChannel) -> Unit) {
        for ((name, choice) in choices()) {
            notifications { NotificationSettings() }
            fresh()
            money().byUser(limit)
            notifications(choice)
            check(name, money())
            Thread.sleep(100) // the channels are looked through once more
            check("$name, again", money())
        }
    }

    @Test fun `a muted category stays muted`() = each({ importance = NotificationManager.IMPORTANCE_LOW }) { name, now -> assertEquals(NotificationManager.IMPORTANCE_LOW, now.importance, name) }
    @Test fun `a category without its sound stays without it`() = each({ setSound(null, null) }) { name, now -> assertNull(now.sound, name) }
    @Test fun `a category without pop-up stays without it`() = each({ importance = NotificationManager.IMPORTANCE_DEFAULT }) { name, now -> assertEquals(NotificationManager.IMPORTANCE_DEFAULT, now.importance, name) }
    @Test fun `what the lock screen hides stays hidden`() = each({ lockscreenVisibility = Notification.VISIBILITY_SECRET }) { name, now -> assertEquals(Notification.VISIBILITY_SECRET, now.lockscreenVisibility, name) }

    @Test fun `a category that is off stays off`() {
        for ((name, choice) in choices()) {
            notifications { NotificationSettings() }
            fresh()
            money().byUser { importance = NotificationManager.IMPORTANCE_NONE }
            notifications(choice)
            receive("Rs 459 debited")
            assertTrue(phone.shown.all { it.notification.channel.importance == NotificationManager.IMPORTANCE_NONE }, name)
        }
    }

    @Test fun `limits stay when the choices are taken back`() {
        notifications { it.copy(sound = bell, simSounds = mapOf(1 to chime)) }
        money(sub = 1).byUser { importance = NotificationManager.IMPORTANCE_LOW }
        notifications { NotificationSettings() }
        assertEquals(NotificationManager.IMPORTANCE_LOW, money(sub = 1).importance)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, money(sub = 2).importance, "the other SIM was never quiet")
    }

    @Test fun `a SIM that is muted stays muted with another sound, and the other SIM rings`() {
        notifications { it.copy(simSounds = mapOf(1 to chime, 2 to bell)) }
        money(sub = 1).byUser { importance = NotificationManager.IMPORTANCE_LOW }
        notifications { it.copy(simSounds = mapOf(1 to drum, 2 to bell)) }
        assertEquals(NotificationManager.IMPORTANCE_LOW, money(sub = 1).importance)
        assertEquals(NotificationManager.IMPORTANCE_HIGH to bell, money(sub = 2).let { it.importance to it.tone })
    }

    /** Nothing is on the screen, and the channels are looked through once more. */
    private fun again() { manager.cancelAll(); notifications { it.copy(buttons = if (it.buttons.isEmpty()) NotificationSettings().buttons else emptyList()) } }

    @Test fun `what the user limits for a chat stays with another sound`() {
        val limits = listOf<Pair<String, NotificationChannel.() -> Unit>>(
            "off" to { importance = NotificationManager.IMPORTANCE_NONE }, "muted" to { importance = NotificationManager.IMPORTANCE_LOW }, "no pop-up" to { importance = NotificationManager.IMPORTANCE_DEFAULT },
            "lock screen" to { lockscreenVisibility = Notification.VISIBILITY_SECRET }, "no vibration" to { enableVibration(false) },
        )
        fun NotificationChannel.state() = listOf(importance, lockscreenVisibility == Notification.VISIBILITY_SECRET, shouldVibrate())
        limits.forEachIndexed { at, (name, limit) ->
            val from = "JD-SHOP${'A' + at}-T"
            fun chat(sound: String) = settings { it.copy(chats = mapOf(ports.person(from).id to ChatOverrides(sound = sound))) }
            chat(flute)
            receive("Rs 459 debited", from)
            val first = only.channel.apply { byUser(limit) }
            for (sound in listOf(bell, drum)) {
                manager.cancelAll()
                chat(sound)
                repeat(2) {
                    Thread.sleep(100) // the channels are looked through once more
                    receive("Rs 459 debited", from)
                    val now = phone.shown.singleOrNull()?.notification?.channel ?: first
                    assertEquals(first.state(), now.state(), "$name, $sound")
                    if (name == "no pop-up" || name == "no vibration") assertEquals(sound, now.tone, name)
                    manager.cancelAll()
                }
            }
            if (name == "no pop-up" || name == "no vibration") { again(); synced("$name: the old ones are gone") { ids.count { it.startsWith("chat:") && manager.getNotificationChannel(it).importance != NotificationManager.IMPORTANCE_NONE && it.contains(Integer.toHexString(ports.person(from).id.value.hashCode())) } == 1 } }
        }
    }

    @Test fun `a sound of before comes back - not with more than the user allows now`() {
        fun chat(sound: String) = settings { it.copy(chats = mapOf(ports.person(shop).id to ChatOverrides(sound = sound))) }
        chat(bell); money(); manager.cancelAll()
        chat(flute); money().byUser { enableVibration(false) }
        again()
        synced("the first one is gone") { ids.count { it.startsWith("chat:") } == 1 }
        chat(bell)
        repeat(2) { assertFalse(money().shouldVibrate()); again(); Thread.sleep(100) }
    }

    /** The user limits the channel of SIM 1 and then takes its sound away. */
    private fun limitedSim(sound: String?, limit: NotificationChannel.() -> Unit) {
        money(sub = 2)
        notifications { it.copy(simSounds = mapOf(1 to chime)) }
        val own = money(sub = 1).apply { byUser(limit) }
        manager.cancelAll()
        notifications { NotificationSettings(sound = sound) }
        repeat(2) {
            val one = money(sub = 1)
            assertEquals((own.importance to own.shouldVibrate()) to (sound ?: usual), (one.importance to one.shouldVibrate()) to one.tone)
            assertEquals("Transactions · Airtel", one.name.toString())
            val two = money(sub = 2)
            assertEquals((NotificationManager.IMPORTANCE_HIGH to true) to (sound ?: usual), (two.importance to two.shouldVibrate()) to two.tone, "the other SIM")
            Thread.sleep(100) // the channels are looked through once more
        }
        again()
        synced("the one with the sound is gone") { own.id !in ids }
        // The user takes the limit back: one channel for both SIMs again.
        money(sub = 1).byUser { importance = NotificationManager.IMPORTANCE_HIGH; enableVibration(true) }
        assertEquals(money(sub = 2).id, money(sub = 1).id)
        again()
        synced("no channel of a SIM") { ids.none { ":sim" in it } }
    }

    @Test fun `a SIM without pop-up stays so without its sound, and the other SIM is not quieter`() = limitedSim(null) { importance = NotificationManager.IMPORTANCE_DEFAULT }
    @Test fun `a SIM without vibration stays so without its sound, and the other SIM is not quieter`() = limitedSim(null) { enableVibration(false) }
    @Test fun `a SIM without pop-up stays so with another sound for all`() = limitedSim(bell) { importance = NotificationManager.IMPORTANCE_DEFAULT }

    @Test fun `a SIM keeps its limit while its category is silent`() {
        made()
        notifications { it.copy(simSounds = mapOf(1 to chime)) }
        money(sub = 1).byUser { importance = NotificationManager.IMPORTANCE_DEFAULT }
        manager.cancelAll()
        notifications { NotificationSettings(categories = mapOf(CategoryId.MONEY to NotifyMode.SILENT)) }
        synced("silent") { "category:money:silent" in ids && "category:money:sound" !in ids }
        notifications { NotificationSettings() }
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, money(sub = 1).importance)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, money(sub = 2).importance)
    }

    @Test fun `a limit of both SIMs needs no channel for one SIM`() {
        money(sub = 2).byUser { importance = NotificationManager.IMPORTANCE_DEFAULT }
        notifications { it.copy(simSounds = mapOf(1 to chime)) }
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT to chime, money(sub = 1).let { it.importance to it.tone })
        manager.cancelAll()
        notifications { NotificationSettings() }
        assertEquals("category:money:sound", money(sub = 1).id)
        manager.cancelAll()
        synced("no channel of a SIM") { ids.none { ":sim" in it } }
    }

    @Test fun `codes that Android hides count as hidden with each sound`() {
        notifications { it.copy(codeSound = drum, vibrations = mapOf(CategoryId.OTP to Vibration.LONG)) }
        receive("Your code is 482916")
        assertFalse(channels.hidesCodes())
        assertNull(channels.hidingCodes())
        val own = only.channel
        own.byUser { lockscreenVisibility = Notification.VISIBILITY_SECRET }
        assertTrue(channels.hidesCodes())
        assertEquals(own.id, channels.hidingCodes())
        assertNull(channels.banner(own.id, phone.app))
        own.byUser { lockscreenVisibility = Notification.VISIBILITY_PUBLIC; importance = NotificationManager.IMPORTANCE_LOW }
        assertTrue(channels.hasQuietOverride())
        assertEquals(own.id, channels.hidingCodes())
    }

    @Test fun `the banner of a sticky code makes no sound of its own`() {
        settings { it.copy(otp = it.otp.copy(sticky = true), notifications = it.notifications.copy(sound = bell, codeSound = drum, vibrations = mapOf(CategoryId.OTP to Vibration.LONG))) }
        receive("Your code is 482916")
        assertEquals(drum, only.channel.tone)
        assertEquals("sticky", channels.banner(only.channelId, phone.app))
        assertNull(manager.getNotificationChannel("sticky").sound)
    }

    // ---- The list in Android's settings

    @Test fun `a SIM has channels only with a sound of its own, with its name, and they go with the choice`() {
        val before = made().let { ids }
        notifications { it.copy(simSounds = mapOf(2 to chime)) }
        val own = money(sub = 2)
        assertEquals("Transactions · Jio", own.name.toString())
        assertEquals("category:money:sound", money(sub = 1).id)
        phone.sims(1 to "Airtel", 2 to "Work")
        phone.telephony.refresh()
        synced("renamed") { manager.getNotificationChannel(own.id).name.toString() == "Transactions · Work" }
        manager.cancelAll()
        notifications { it.copy(simSounds = emptyMap()) }
        synced("removed") { ids == before }
    }

    @Test fun `another sound - the one of before goes`() {
        made()
        val count = ids.size
        for (sound in listOf(bell, chime, drum)) {
            notifications { it.copy(sound = sound) }
            synced("only $sound") { ids.size == count && manager.notificationChannels.single { it.id.startsWith("category:money:") }.tone == sound }
        }
    }

    @Test @Config(sdk = [30]) fun `a sound from Android's settings counts more than the one for all, but not more than the one for codes`() {
        val field = NotificationChannel::class.java.getDeclaredField("mUserLockedFields").apply { isAccessible = true }
        fun choose(channel: NotificationChannel) { channel.setSound(Uri.parse(flute), channel.audioAttributes); field.setInt(channel, field.getInt(channel) or 0x20) }
        choose(money())
        receive("Your code is 482916"); choose(only.channel)
        notifications { it.copy(sound = bell) }
        assertEquals(flute, money().tone)
        notifications { it.copy(codeSound = drum) }
        receive("Your code is 482916")
        assertEquals(drum, only.channel.tone)
    }

    private companion object { val gone: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet() }
}
