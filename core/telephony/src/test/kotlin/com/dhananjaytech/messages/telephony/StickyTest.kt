package com.dhananjaytech.messages.telephony

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.app.job.JobScheduler
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import com.dhananjaytech.messages.model.CategoryId
import com.dhananjaytech.messages.model.settings.AppSettings
import com.dhananjaytech.messages.model.settings.LockScreenText
import com.dhananjaytech.messages.model.settings.NotifyMode
import com.dhananjaytech.messages.telephony.notify.Notifier
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Copy takes the notification of a code away, and "Sticky OTPs" keeps it until then. */
@RunWith(RobolectricTestRunner::class)
class StickyTest {
    private val phone = Phone()
    private val app get() = phone.app
    private val manager = app.getSystemService(NotificationManager::class.java)
    private val clipboard = app.getSystemService(ClipboardManager::class.java)
    private val shop = "JD-SWIGGY-T"
    private val only get() = checkNotNull(phone.shown.singleOrNull()) { "not one notification: " + phone.shown.map { it.tag } }.notification

    @After fun stop() = phone.stop()

    private fun settings(change: (AppSettings) -> AppSettings) { phone.ports.settingsState.value = change(phone.ports.settingsState.value) }
    private fun sticky(on: Boolean = true) = settings { it.copy(otp = it.otp.copy(sticky = on)) }
    private fun receive(body: String, from: String = shop) { phone.time += 60_000; runBlocking { phone.deliver(phone.sms(body, from)) } }
    private fun tap(button: String) = tap(only, button)
    private fun tap(shown: Notification, button: String) {
        app.sendOrderedBroadcast(Intent(shadowOf(shown.actions.first { it.title.toString() == button }.actionIntent).savedIntent), null)
        shadowOf(Looper.getMainLooper()).idle()
    }
    private fun lock(locked: Boolean) = shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(locked)
    private fun hold() = runBlocking { phone.telephony.holdBanner() }
    private fun ongoing() = only.flags and Notification.FLAG_ONGOING_EVENT != 0
    private fun storeChanged() { app.contentResolver.notifyChange(android.net.Uri.parse("content://mms-sms/"), null); Thread.sleep(900) }
    private fun view(shown: Notification = only) = shown.bigContentView.apply(app, FrameLayout(app))
    private fun View.words(id: Int) = findViewById<TextView>(id).takeIf { it.visibility == View.VISIBLE }?.text?.toString()

    // ---- Copy

    @Test fun `copy takes only its own code away, and the group line with the last one`() {
        receive("Your code is 482916"); receive("Your code is 733104")
        tap(phone.shown.first { it.notification.title() == "482 916" }.notification, "Copy")
        eventually("one left") { phone.shown.singleOrNull()?.notification?.title() == "733 104" }
        assertTrue(manager.activeNotifications.any { it.tag.startsWith(Notifier.GROUP) })
        tap("Copy")
        eventually("nothing, also no group line") { manager.activeNotifications.isEmpty() }
    }

    @Test fun `a code copied in the app - its notification goes, the others stay`() {
        phone.telephony.start()
        receive("Your code is 482916"); receive("Your code is 733104"); receive("Dinner at 8?", from = Phone.ASHA)
        clipboard.setPrimaryClip(ClipData.newPlainText("", "482916"))
        eventually("gone") { phone.shown.none { it.notification.title() == "482 916" } }
        assertEquals(2, phone.shown.size)
        clipboard.setPrimaryClip(ClipData.newPlainText("", "Dinner at 8?"))
        Thread.sleep(300)
        assertEquals(2, phone.shown.size)
    }

    // ---- Sticky

    @Test fun `off, as it is at first - as before`() {
        assertFalse(AppSettings().otp.sticky)
        receive("Your code is 482916")
        assertFalse(ongoing())
        assertTrue(only.flags and Notification.FLAG_AUTO_CANCEL != 0)
        assertTrue(app.getSystemService(JobScheduler::class.java).allPendingJobs.isEmpty())
        assertFalse(hold())
        assertEquals("category:otp:sound", only.channelId)
    }

    @Test fun `it stays when it is read and when its chat is opened, and goes with Copy`() {
        sticky(); phone.telephony.start()
        receive("Your code is 482916")
        assertTrue(ongoing())
        assertEquals(0, only.flags and Notification.FLAG_AUTO_CANCEL)
        assertEquals(0, only.timeoutAfter)
        phone.telephony.conversationOnScreen = phone.ports.person(shop).id
        phone.store.rows("sms").single().let { SmsStoreRow(it["_id"]!!.toLong()).read() }
        storeChanged()
        assertEquals("482 916", only.title())
        tap("Copy")
        eventually("gone") { manager.activeNotifications.isEmpty() }
    }

    private inner class SmsStoreRow(val id: Long) {
        private val uri = android.net.Uri.parse("content://sms/$id")
        fun read() { app.contentResolver.update(uri, android.content.ContentValues().apply { put("read", 1) }, null, null) }
        fun delete() { app.contentResolver.delete(uri, null, null) }
    }

    @Test fun `covering a sticky code keeps it separate and sticky without its digits`() {
        sticky()
        phone.telephony.start()
        receive("Your code is 482916")
        settings { it.copy(notifications = it.notifications.copy(preview = false)) }
        eventually("covered") { "482" !in only.readable() }
        assertTrue(ongoing())
        assertEquals(0, only.flags and Notification.FLAG_AUTO_CANCEL)
        assertTrue(only.buttons().isEmpty())
        receive("Another message")
        assertEquals(2, phone.shown.size)
        phone.telephony.conversationOnScreen = phone.ports.person(shop).id
        eventually("only the code stays") { phone.shown.size == 1 && ongoing() }
        assertFalse("482" in only.readable())
    }

    @Test fun `it goes when the message is deleted or in the bin`() {
        sticky(); phone.telephony.start()
        receive("Your code is 482916")
        SmsStoreRow(1).delete(); storeChanged()
        eventually("deleted") { phone.shown.isEmpty() }

        receive("Your code is 733104")
        val row = phone.store.rows("sms").single()["_id"]!!.toLong()
        val id = phone.ports.messageId(StoredRef(Store.SMS, row))
        phone.ports.indexed[id] = phone.ports.indexed.getValue(id).copy(binnedAt = phone.time)
        SmsStoreRow(row).read(); storeChanged()
        eventually("in the bin") { phone.shown.isEmpty() }
    }

    @Test fun `only codes are sticky`() {
        sticky()
        for ((body, from) in listOf("Dinner at 8?" to Phone.ASHA, "bill of 699" to "JD-AIRTEL-T", "delivery at noon" to "JD-EKARTL-S")) {
            receive(body, from)
            assertFalse(ongoing(), body); assertFalse(hold(), body)
            manager.cancelAll()
        }
    }

    @Config(sdk = [33])
    @Test fun `Android 13 - not ongoing, or nobody could swipe it away`() { sticky(); receive("Your code is 482916"); assertFalse(ongoing()); assertTrue(hold()) }

    @Test fun `the banner is held for a minute without a sound, and never after a swipe`() {
        sticky(); shadowOf(app.getSystemService(android.os.PowerManager::class.java)).setIsInteractive(true)
        receive("Your code is 482916")
        assertEquals(1, app.getSystemService(JobScheduler::class.java).allPendingJobs.size)
        assertEquals("category:otp:sound", only.channelId, "the first one rings")
        assertTrue(hold())
        val quiet = manager.getNotificationChannel(only.channelId)
        assertEquals("sticky", quiet.id)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, quiet.importance, "else there is no banner")
        assertNull(quiet.sound); assertFalse(quiet.shouldVibrate())
        assertFalse(only.isSilent(), "Android shows no banner for a silent one")
        assertEquals("482 916", only.title()); assertEquals("Copy", only.buttons().first()); assertNotNull(only.bigContentView); assertTrue(ongoing())
        phone.time += Notifier.BANNER_STAYS
        assertFalse(hold(), "a minute is over"); assertEquals(1, phone.shown.size, "it is still in the shade")

        receive("Your code is 733104")
        manager.cancel(phone.shown.first { it.notification.title() == "733 104" }.tag, Notifier.ID)
        assertFalse(hold()); assertTrue(phone.shown.none { it.notification.title() == "733 104" })
    }

    @Test fun `a silent category gets no banner`() {
        sticky(); shadowOf(app.getSystemService(android.os.PowerManager::class.java)).setIsInteractive(true)
        settings { it.copy(notifications = it.notifications.copy(categories = mapOf(CategoryId.OTP to NotifyMode.SILENT))) }
        receive("Your code is 482916")
        assertFalse(hold()); assertEquals("category:otp:silent", only.channelId)
    }

    @Test fun `codes hidden on the lock screen stay hidden when they are sticky`() {
        sticky(); shadowOf(app.getSystemService(android.os.PowerManager::class.java)).setIsInteractive(true)
        settings { it.copy(notifications = it.notifications.copy(lockScreen = LockScreenText.HIDE_CODES)) }
        lock(true)
        receive("Your code is 482916")
        assertEquals("Code from $shop", only.title()); assertTrue(only.actions.single().isAuthenticationRequired)
        hold()
        assertEquals("Code from $shop", only.title())
        lock(false)
        app.sendBroadcast(Intent(Intent.ACTION_USER_PRESENT))
        eventually("shown after the unlock") { only.title() == "482 916" }
        assertTrue(hold())
        assertEquals("sticky", only.channelId)
        assertEquals(Notification.VISIBILITY_SECRET, only.visibility, "hidden when it is locked again")
    }

    @Test fun `what Android's settings hide on the lock screen stays hidden on the other channel`() {
        sticky(); shadowOf(app.getSystemService(android.os.PowerManager::class.java)).setIsInteractive(true)
        receive("Your code is 482916")
        manager.getNotificationChannel(only.channelId).lockscreenVisibility = Notification.VISIBILITY_SECRET
        assertTrue(hold())
        assertEquals(Notification.VISIBILITY_SECRET, only.visibility)
    }

    // ---- The look of a payment code

    @Test fun `a payment code - the amount in red, the shop in its own colour, and who sent it`() {
        receive("Your code is 482916 to pay 459")
        val view = view()
        assertEquals(listOf("482 916", "₹459", "Swiggy", null, shop), listOf(R.id.tel_value, R.id.tel_amount, R.id.tel_shop, R.id.tel_what, R.id.tel_below).map { view.words(it) })
        assertEquals("₹459 · Swiggy · $shop", only.text())
        val (red, own) = listOf(R.id.tel_amount, R.id.tel_shop).map { view.findViewById<TextView>(it).currentTextColor }
        assertEquals(app.getColor(R.color.tel_warning), red); assertEquals(app.getColor(R.color.tel_accent), own)
    }

    @Test fun `an amount without room ends in dots, or it is another amount`() {
        receive("Your code is 482916 to pay 459")
        for (view in listOf(only.contentView, only.headsUpContentView, only.bigContentView)) {
            val amount = view.apply(app, FrameLayout(app)).findViewById<TextView>(R.id.tel_amount)
            assertEquals("₹459", amount.text.toString()); assertEquals(android.text.TextUtils.TruncateAt.END, amount.ellipsize)
        }
    }

    @Test fun `hidden amounts - no amount, also not in the layout`() {
        settings { it.copy(money = it.money.copy(hideAmounts = true)) }
        receive("Your code is 482916 to pay 459")
        assertNull(view().words(R.id.tel_amount)); assertEquals("Swiggy", view().words(R.id.tel_shop))
        assertFalse("459" in only.text().orEmpty())
    }

    @Test fun `a code to log in - no amount, and its purpose has no colour`() {
        receive("Your code is 482916")
        assertNull(view().words(R.id.tel_amount)); assertNull(view().words(R.id.tel_shop)); assertEquals("Swiggy", view().words(R.id.tel_what))
    }
}
