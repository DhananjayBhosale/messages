package com.dhananjaytech.messages.data

import com.dhananjaytech.messages.data.repo.UserData.LinkedReminder
import com.dhananjaytech.messages.intel.Detail
import com.dhananjaytech.messages.intel.Detail.Parcel.Stage
import com.dhananjaytech.messages.intel.MessageKind
import com.dhananjaytech.messages.model.Reminder
import com.dhananjaytech.messages.model.ReminderFilter
import kotlinx.coroutines.flow.first
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A code at a pickup point stays until the parcel is collected. */
class ParcelPinTest : DataTest() {
    private fun parcel(stage: Stage, tracking: String, code: String? = null) = Detail.Parcel(null, "Delhivery", tracking, stage, null, code, dayOnly = true)
    private suspend fun arrive(text: String, at: Long, of: Detail) { intel.facts = { if (it == text) MessageKind.ORDER to of else null }; clock.time = at; data.arrival(Ref(0, phone.sms("VM-DELHVR-S", text, at))) }
    private suspend fun all() = data.reminders.reminders(ReminderFilter.ALL).first()
    private suspend fun one(code: String): Reminder = all().first { (it.detail as Detail.Parcel).deliveryCode == code }
    private suspend fun upcoming() = data.reminders.reminders(ReminderFilter.UPCOMING).first().map { (it.detail as Detail.Parcel).deliveryCode }

    @Test fun aPinnedParcelStaysUntilItIsDelivered() = test {
        arrive("first", NOW, parcel(Stage.OUT_FOR_DELIVERY, "DL000001", "4021"))
        arrive("second", NOW + MIN, parcel(Stage.OUT_FOR_DELIVERY, "DL000002", "5177"))
        data.reminders.pin(one("5177").id, true)
        assertTrue(one("5177").pinned && !one("4021").pinned)
        clock.time = NOW + 20 * DAY
        assertEquals(listOf<String?>("5177"), upcoming(), "the other one is over")
        // The same rules after the app starts again.
        restart()
        assertEquals(listOf<String?>("5177"), upcoming())
        arrive("second is here", NOW + 21 * DAY, parcel(Stage.DELIVERED, "DL000002"))
        all().first { (it.detail as Detail.Parcel).trackingId == "DL000002" }.let { assertTrue(it.settled); assertFalse(it.pinned) }
    }

    /** Only the number of the courier tells it after so long; another number is another parcel. */
    @Test fun aDeliveryAfterAMonthEndsThePin() = test {
        arrive("first", NOW, parcel(Stage.OUT_FOR_DELIVERY, "DL000001", "4021"))
        data.reminders.pin(one("4021").id, true)
        arrive("another is here", NOW + 31 * DAY, parcel(Stage.DELIVERED, "DL000009"))
        assertTrue(one("4021").pinned)
        arrive("first is here", NOW + 32 * DAY, parcel(Stage.DELIVERED, "DL000001"))
        assertTrue(one("4021").settled && !one("4021").pinned)
        // The next message of the courier makes all its parcels again.
        arrive("second", NOW + 33 * DAY, parcel(Stage.OUT_FOR_DELIVERY, "DL000002", "5177"))
        assertTrue(one("4021").settled && !one("4021").pinned)
    }

    @Test fun aNewDeliveryAfterNotDeliveredCounts() = test {
        for ((i, tracking) in listOf("DL000001", null).withIndex()) {
            val time = NOW + i * 40 * DAY
            val code = "402$i"
            fun of(stage: Stage, code: String? = null) = Detail.Parcel(null, "Delhivery", tracking, stage, null, code, dayOnly = true)
            arrive("first $i", time, of(Stage.OUT_FOR_DELIVERY, code))
            arrive("wrong $i", time + 60 * MIN, of(Stage.DELIVERED))
            assertTrue(one(code).settled)
            data.reminders.setDone(one(code).id, false)
            data.syncer.sync()
            assertTrue(one(code).pinned, "the old message does not end it")
            arrive("again $i", time + DAY, of(Stage.OUT_FOR_DELIVERY))
            assertTrue(one(code).pinned)
            arrive("here $i", time + 2 * DAY, of(Stage.DELIVERED))
            assertTrue(one(code).settled && !one(code).pinned, "$tracking")
        }
    }

    /** What a backup file gives back: the facts of the messages are not in it. */
    private fun LinkedReminder.fromFile(source: Ref) = copy(reminder = reminder.copy(detail = null), source = source)

    /** The parcel came after the backup, and the phone knows it. */
    @Test fun anOlderBackupDoesNotOpenAParcelThatCame() = test {
        arrive("first", NOW, parcel(Stage.OUT_FOR_DELIVERY, "DL000001", "4021"))
        data.reminders.pin(one("4021").id, true)
        val pinned = data.userData.reminders()
        arrive("here", NOW + DAY, parcel(Stage.DELIVERED, "DL000001"))
        val before = rows("SELECT * FROM reminder")
        assertTrue(one("4021").settled)
        val first = Ref(0, rows("SELECT providerId FROM message WHERE body = 'first'").single().toLong())
        data.userData.keepReminders(pinned.map { it.fromFile(first) })
        assertTrue(one("4021").settled && !one("4021").pinned)
        assertEquals(before.size, rows("SELECT * FROM reminder").size)
        restart(); data.syncer.sync()
        assertTrue(one("4021").settled)
    }

    /** "Not delivered" was said about the message that the backup knows, so it stays. A later one still ends it. */
    @Test fun aBackupKeepsNotDelivered() = test {
        arrive("first", NOW, parcel(Stage.OUT_FOR_DELIVERY, "DL000001", "4021"))
        arrive("wrong", NOW + 60 * MIN, parcel(Stage.DELIVERED, "DL000001"))
        data.reminders.setDone(one("4021").id, false)
        val saved = data.userData.reminders()
        // A phone without the answer of the user.
        data.db.openHelper.writableDatabase.execSQL("UPDATE reminder SET done = 1, doneByUser = 0")
        val wrong = Ref(0, rows("SELECT providerId FROM message WHERE body = 'wrong'").single().toLong())
        data.userData.keepReminders(saved.map { it.fromFile(wrong) })
        assertTrue(one("4021").pinned)
        arrive("here", NOW + 2 * DAY, parcel(Stage.DELIVERED, "DL000001"))
        assertTrue(one("4021").settled)
    }

    @Test fun markDeliveredEndsItAndUnpinGivesItsDateBack() = test {
        arrive("first", NOW, parcel(Stage.OUT_FOR_DELIVERY, "DL000001", "4021"))
        data.reminders.pin(one("4021").id, true)
        data.reminders.pin(one("4021").id, false)
        assertFalse(one("4021").pinned || one("4021").done)
        clock.time = NOW + 60 * DAY
        assertTrue(one("4021").over)
        data.reminders.pin(one("4021").id, true)
        assertEquals(listOf<String?>("4021"), upcoming())
        data.reminders.setDone(one("4021").id, true)
        assertTrue(one("4021").settled && !one("4021").pinned)
    }

    @Test fun aBackupCarriesThePin() = test {
        arrive("first", NOW, parcel(Stage.OUT_FOR_DELIVERY, "DL000001", "4021"))
        data.reminders.pin(one("4021").id, true)
        val saved = data.userData.reminders()
        phone.db.execSQL("DELETE FROM sms")
        close(); context.deleteDatabase(dbName); start()
        val again = Ref(0, phone.sms("VM-DELHVR-S", "first", NOW))
        data.userData.keepReminders(saved.map { it.fromFile(again) })
        data.syncer.sync()
        clock.time = NOW + 60 * DAY
        assertEquals(listOf<String?>("4021"), upcoming())
    }
}
