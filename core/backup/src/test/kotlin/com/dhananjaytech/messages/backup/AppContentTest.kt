package com.dhananjaytech.messages.backup

import com.dhananjaytech.messages.backup.appdata.AppContent
import com.dhananjaytech.messages.backup.appdata.LinkedReminder
import com.dhananjaytech.messages.backup.appdata.ReminderData
import com.dhananjaytech.messages.backup.appdata.SimData
import com.dhananjaytech.messages.backup.format.BackupInfo
import com.dhananjaytech.messages.backup.format.BackupWriter
import com.dhananjaytech.messages.backup.format.FORMAT
import com.dhananjaytech.messages.backup.format.FORMAT_VERSION
import com.dhananjaytech.messages.backup.format.MessageFeed
import com.dhananjaytech.messages.backup.format.BackupReader
import com.dhananjaytech.messages.backup.format.CollectingVisitor
import com.dhananjaytech.messages.backup.format.backupJson
import com.dhananjaytech.messages.backup.restore.Restorer
import com.dhananjaytech.messages.backup.store.MessageRef
import com.dhananjaytech.messages.intel.Money
import com.dhananjaytech.messages.model.BlockKind
import com.dhananjaytech.messages.model.BlockRule
import com.dhananjaytech.messages.model.Category
import com.dhananjaytech.messages.model.CategoryId
import com.dhananjaytech.messages.model.Reminder
import com.dhananjaytech.messages.model.ReminderAlert
import com.dhananjaytech.messages.model.ReminderId
import com.dhananjaytech.messages.model.ReminderKind
import com.dhananjaytech.messages.model.Repeat
import com.dhananjaytech.messages.model.SimLook
import com.dhananjaytech.messages.model.settings.FontChoice
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import org.junit.Test
import java.io.ByteArrayOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** What is in a file beside the messages, also between an older and a newer app. */
class AppContentTest {
    private fun reminder(repeat: Repeat, vararg alerts: ReminderAlert) = Reminder(ReminderId(repeat.name), ReminderKind.OWN, "Recharge", at = 5, repeat = repeat, alerts = alerts.toList())

    /** A backup of [this] phone with [change]d parts, restored on [to]. */
    private suspend fun FakePhone.moveTo(to: FakePhone, change: (Map<String, String>) -> Map<String, String> = { it }) {
        val bytes = ByteArrayOutputStream().also {
            BackupWriter(it, BackupInfo(FORMAT, FORMAT_VERSION, 1, "Test phone"), content::marks).write(change(content.read(store)), store)
        }.toByteArray()
        val parts = mutableMapOf<String, String>()
        val feed = MessageFeed { BackupReader(bytes.inputStream()).read(CollectingVisitor(AppContent.NAMES, parts, it)) }
        val (_, known) = Restorer(to.store, to.content::mergeMarks).restore(feed) {}
        to.content.check(parts)
        to.content.merge(parts, known, withSettings = true)
    }

    @Test fun `every repeat and an alert in minutes come back`() = runBlocking {
        val old = FakePhone()
        old.data.reminders = Repeat.entries.map { LinkedReminder(reminder(it, ReminderAlert(1, 540), ReminderAlert(0, 600, minutesBefore = 30))) }
        val new = FakePhone()
        old.moveTo(new)
        assertEquals(old.data.reminders, new.data.reminders)
    }

    @Test fun `a file from before minutesBefore opens`() = runBlocking {
        val new = FakePhone()
        FakePhone().moveTo(new) { it + (AppContent.REMINDERS to """[{"id":"r","kind":"OWN","title":"Rent","repeat":"MONTHLY","alerts":[{"daysBefore":2,"minuteOfDay":540}]}]""") }
        assertEquals(listOf(ReminderAlert(2, 540)), new.data.reminders.single().reminder.alerts)
        assertEquals(Repeat.MONTHLY, new.data.reminders.single().reminder.repeat)
    }

    @Test fun `who chose an alert comes back, also from an older file`() = runBlocking {
        val old = FakePhone()
        val trip = Reminder(ReminderId("t"), ReminderKind.TRAIN, "Train", at = 5, allDay = false, alerts = listOf(ReminderAlert(0, 420, automatic = true), ReminderAlert(1, 540)), edited = true)
        old.data.reminders = listOf(LinkedReminder(trip))
        val new = FakePhone()
        old.moveTo(new)
        assertEquals(trip.alerts, new.data.reminders.single().reminder.alerts)

        fun before(kind: String, edited: Boolean) = """{"id":"$kind$edited","kind":"$kind","title":"x","edited":$edited,"alerts":[{"daysBefore":0,"minuteOfDay":420}]}"""
        val later = FakePhone()
        FakePhone().moveTo(later) { it + (AppContent.REMINDERS to listOf(before("TRAIN", false), before("TRAIN", true), before("OWN", false)).toString()) }
        // Nobody changed the first one, so its alerts are the app's. In doubt an alert is the user's: that one never moves or goes.
        assertEquals(listOf(true, false, false), later.data.reminders.map { it.reminder.alerts.single().automatic })
    }

    /** The fields of a class that are its data, as Java sees them. */
    private fun fieldsOf(one: Any) = one.javaClass.declaredFields.filter { !it.isSynthetic && !java.lang.reflect.Modifier.isStatic(it.modifiers) }.associate { it.isAccessible = true; it.name to it.get(one) }

    /**
     * A new field of [Reminder] or [ReminderAlert] fails here until it is stored (`AppDataFiles.kt`) and has its own value
     * in the example, or is named here with the reason why it is not stored.
     */
    @Test fun `every field of a reminder is stored, or left out for a reason`() = runBlocking {
        val leftOut = mapOf(
            "sourceMessageId" to "LinkedReminder.source: ids of messages differ between phones",
            "paidByMessageId" to "LinkedReminder.paidBy: the same",
            "maybePaidByMessageId" to "a question that is asked again when the messages are read",
            "detail" to "read again from the message",
            "waitlist" to "read again from the messages",
            "over" to "worked out from the date each time",
        )
        val old = FakePhone()
        val bill = MessageRef(MessageRef.Kind.SMS, old.store.add(sms(1)))
        val payment = MessageRef(MessageRef.Kind.SMS, old.store.add(sms(2)))
        val alert = ReminderAlert(3, 555, minutesBefore = 45, automatic = true)
        val full = Reminder(
            ReminderId("r"), ReminderKind.CARD, "Card", at = 5, allDay = false, amount = Money(50_000), minimumDue = Money(2_500), note = "ending 1234", repeat = Repeat.MONTHLY,
            alerts = listOf(alert), snoozedUntil = 6, done = true, doneAt = 7, edited = true, doneByHand = true, roundOf = "1234@hdr:AIRTEL",
        )
        val empty = Reminder(ReminderId(""), ReminderKind.OWN, "", at = null)
        fun same(a: Any, b: Any) = fieldsOf(a).let { left -> val right = fieldsOf(b); left.keys.filterTo(mutableSetOf()) { left[it] == right[it] } }
        assertEquals(leftOut.keys, same(full, empty), "Give every new field a value in the example, or a reason in the list")
        assertEquals(emptySet(), same(alert, ReminderAlert(0, 0)), "Give every new field a value in the example")

        old.data.reminders = listOf(LinkedReminder(full, bill, payment))
        val new = FakePhone().apply { repeat(5) { store.add(sms(500 + it)) } } // so that the ids differ
        old.moveTo(new)
        val back = new.data.reminders.single()
        assertEquals(full, back.reminder)
        assertEquals(listOf("Test message 1", "Test message 2"), listOf(back.source, back.paidBy).map { new.store.sms(it!!.id)!!.body })
    }

    @Test fun `each reminder finds its own copy of a message that came twice`() = runBlocking {
        val old = FakePhone()
        val copies = List(3) { MessageRef(MessageRef.Kind.SMS, old.store.add(sms(1))) }
        old.data.reminders = listOf(copies[2], copies[0]).mapIndexed { i, ref -> LinkedReminder(reminder(Repeat.NONE).copy(id = ReminderId("r$i")), ref, copies[1]) }
        val new = FakePhone().apply { store.add(sms(9)); store.add(sms(1)) }
        old.moveTo(new)
        val there = new.store.sms.filterValues { it.body == "Test message 1" }.keys.map { MessageRef(MessageRef.Kind.SMS, it) }
        assertEquals(3, there.size)
        assertEquals(listOf(there[2] to there[1], there[0] to there[1]), new.data.reminders.map { it.source to it.paidBy })
    }

    @Test fun `standard tabs that come back are no change by the user`() = runBlocking {
        val tabs = listOf("a", "b", "c").map { Category(CategoryId(it), colour = 1, iconKey = it) }
        val old = FakePhone().apply { categories.categories.value = tabs }
        val same = FakePhone().apply { categories.categories.value = tabs }
        old.moveTo(same)
        assertEquals(0, same.categories.writes)
        val changed = tabs[1].copy(name = "Mine")
        old.categories.categories.value = listOf(tabs[2], tabs[0], changed)
        old.moveTo(same)
        assertEquals(old.categories.categories.value, same.categories.categories.value)
        assertEquals(2, same.categories.writes) // the changed tab, and the order
    }

    /** How the first version of the app read an alert and a reminder. */
    @Serializable private data class OldAlert(val daysBefore: Int, val minuteOfDay: Int)
    @Serializable private data class OldReminder(val id: String, val kind: String, val title: String, val repeat: String = "NONE", val alerts: List<OldAlert> = emptyList())

    @Test fun `an older app reads the new alerts and repeats`() = runBlocking {
        val new = FakePhone()
        new.data.reminders = listOf(LinkedReminder(reminder(Repeat.EVERY_28_DAYS, ReminderAlert(0, 600, minutesBefore = 30))))
        val json = new.content.read(new.store).getValue(AppContent.REMINDERS)
        assertEquals(OldReminder("EVERY_28_DAYS", "OWN", "Recharge", "EVERY_28_DAYS", listOf(OldAlert(0, 600))), backupJson.decodeFromString(ListSerializer(OldReminder.serializer()), json).single())
        // It takes a repeat that it does not know as "does not repeat", like this version does.
        val later = backupJson.decodeFromString(ReminderData.serializer(), """{"id":"r","kind":"NEW_KIND","title":"x","repeat":"EVERY_FULL_MOON"}""").toModel()
        assertEquals(Repeat.NONE to ReminderKind.OWN, later.repeat to later.kind)
    }

    @Test fun `content of a newer app does not stop the messages and the rest`() = runBlocking {
        val old = FakePhone().apply { store.add(sms(1)); spam.save(BlockRule("b", BlockKind.WORD, "lottery")) }
        old.settings.update { it.copy(look = it.look.copy(font = FontChoice.MONO)) }
        val new = FakePhone()
        old.moveTo(new) { parts ->
            parts + (AppContent.SETTINGS to parts.getValue(AppContent.SETTINGS).replace("\"version\":1", "\"version\":99")) +
                (AppContent.BLOCKS to parts.getValue(AppContent.BLOCKS).dropLast(1) + """,{"id":"c","kind":"SMELL","value":"x"}]""") +
                (AppContent.RULES to """[{"id":"a","target":"offers","conditions":[{"type":"bodyContains","text":"sale"}]},{"id":"n","target":"offers","conditions":[{"type":"moonIs","phase":"full"}]}]""")
        }
        assertEquals(1, new.store.sms.size)
        assertEquals(listOf("lottery"), new.spam.blockRules.value.map { it.value })
        assertEquals(listOf("a"), new.categories.rules.value.map { it.id })
        assertEquals(FontChoice.entries.first { it == new.settings.settings.value.look.font }, FakePhone().settings.settings.value.look.font)
        assertEquals(BackupProblem.BAD_FILE, problemOf { old.moveTo(FakePhone()) { it + (AppContent.BLOCKS to """[{"nothing":1}]""") } })
        assertEquals(BackupProblem.BAD_FILE, problemOf { old.moveTo(FakePhone()) { it + (AppContent.BLOCKS to "{") } })
    }

    @Test fun `names and colours of SIMs come back with the same number only`() = runBlocking {
        val home = SimLook(label = "Home", colour = 1, shortName = "H")
        val work = SimLook(label = "Work", colour = 2, number = "090000 22222")
        val old = FakePhone().apply { sims = listOf(SimData(1, "+91 90000 11111"), SimData(2), SimData(3)) }
        old.settings.update { it.copy(sims = it.sims.copy(looks = mapOf(1 to home, 2 to work, 3 to SimLook(label = "No number")))) }

        val new = FakePhone().apply { sims = listOf(SimData(1, "+919000022222"), SimData(7, "9000011111"), SimData(8)) }
        new.settings.update { it.copy(sims = it.sims.copy(looks = mapOf(7 to SimLook(label = "Mine")))) }
        old.moveTo(new)
        val looks = new.settings.settings.value.sims.looks
        assertEquals(work, looks[1])
        assertEquals(SimLook(label = "Mine", colour = 1, shortName = "H"), looks[7]) // what was chosen here stays
        assertNull(looks[8])

        val other = FakePhone().apply { sims = listOf(SimData(1, "+919000033333"), SimData(3)) }
        old.moveTo(other)
        assertEquals(emptyMap(), other.settings.settings.value.sims.looks)
    }
}
