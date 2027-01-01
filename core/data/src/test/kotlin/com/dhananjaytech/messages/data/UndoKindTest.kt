package com.dhananjaytech.messages.data

import com.dhananjaytech.messages.model.ConversationAction
import com.dhananjaytech.messages.model.ConversationId
import com.dhananjaytech.messages.model.MessageAction
import com.dhananjaytech.messages.model.Reminder
import com.dhananjaytech.messages.model.ReminderId
import com.dhananjaytech.messages.model.ReminderKind
import com.dhananjaytech.messages.model.Repeat
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** The offer to undo says which of two opposite things was done, and taking it back gives what was there before. */
class UndoKindTest : DataTest() {
    private val pending get() = assertNotNull(data.undo.pending.value, "there is a way back")

    /**
     * All but two notes of the app that Undo leaves as they are: the date in the log of new spam, and "kept" (with "waiting" and
     * "refused" the last columns), which only holds the clean-up off a message that is not in the bin.
     */
    private fun state() = (everything() - "spam_log").mapValues { (table, rows) -> if (table == "message") rows.map { it.split("|").dropLast(3) } else rows }

    private suspend fun chat(): ConversationId {
        phone.sms("9000001234", "Dinner?", NOW - 60_000)
        data.syncer.sync()
        return inbox().single().id
    }

    /** [first] brings the chat into the state that [action] ends. */
    private fun both(first: ConversationAction, kind: String, action: ConversationAction, opposite: String) = test {
        val id = chat()
        if (first == ConversationAction.MARK_READ) assertEquals(1, inbox().single().unreadCount)
        data.conversations.apply(setOf(id), first)
        assertEquals(kind, pending.kind.name)
        later(1_000)
        val before = state()
        data.conversations.apply(setOf(id), action)
        assertNotEquals(before, state())
        assertEquals(opposite, pending.kind.name)
        assertEquals(1, pending.count)
        data.undo.undo(pending.id)
        assertEquals(before, state())
    }

    @Test fun unarchive() = both(ConversationAction.ARCHIVE, "ARCHIVE", ConversationAction.UNARCHIVE, "UNARCHIVE")
    @Test fun restore() = both(ConversationAction.DELETE, "DELETE", ConversationAction.RESTORE, "RESTORE")
    @Test fun notSpam() = both(ConversationAction.SPAM, "SPAM", ConversationAction.NOT_SPAM, "NOT_SPAM")
    @Test fun unblock() = both(ConversationAction.BLOCK, "BLOCK", ConversationAction.UNBLOCK, "UNBLOCK")
    @Test fun markUnread() = both(ConversationAction.MARK_READ, "MARK_READ", ConversationAction.MARK_UNREAD, "MARK_UNREAD")

    @Test fun restoreOneMessage() = test {
        chat()
        val id = assertNotNull(inbox().single().last).id
        data.messages.apply(setOf(id), MessageAction.DELETE)
        assertEquals("DELETE", pending.kind.name)
        later(1_000)
        val before = state()
        data.messages.apply(setOf(id), MessageAction.RESTORE)
        assertEquals("RESTORE", pending.kind.name)
        data.undo.undo(pending.id)
        assertEquals(before, state())
    }

    /** A star that is given asks nothing: it is taken away with the same tap. */
    @Test fun removeAStar() = test {
        chat()
        val id = assertNotNull(inbox().single().last).id
        data.messages.apply(setOf(id), MessageAction.UNSTAR)
        data.messages.apply(setOf(id), MessageAction.STAR)
        assertNull(data.undo.pending.value)
        val before = state()
        data.messages.apply(setOf(id), MessageAction.UNSTAR)
        assertNotEquals(before, state())
        assertEquals("UNSTAR", pending.kind.name)
        assertEquals(1, pending.count)
        data.undo.undo(pending.id)
        assertEquals(before, state())
    }

    /** Only the star comes back: what happened to the message after it stays. */
    @Test fun aStarComesBackAlone() = test {
        chat()
        val id = assertNotNull(inbox().single().last).id
        data.messages.apply(setOf(id), MessageAction.STAR)
        data.messages.apply(setOf(id), MessageAction.UNSTAR)
        phone.sms("9000001234", "Are you coming?", NOW - 30_000)
        data.syncer.sync()
        data.undo.undo(pending.id)
        assertEquals(listOf("Dinner?"), data.messages.starred().all().map { it.body })
    }

    /** "Not done", "Not paid" and Undo in the list of done ones. With a repeat, because then its next round goes and comes too. */
    @Test fun reopenAReminder() = test {
        val id = data.reminders.save(Reminder(ReminderId(""), ReminderKind.OWN, "Water the plants", NOW + DAY, repeat = Repeat.WEEKLY))
        data.reminders.setDone(id, true)
        assertEquals("REMINDER_DONE", pending.kind.name)
        later(1_000)
        val before = state()
        data.reminders.setDone(id, false)
        assertNotEquals(before, state())
        assertEquals("REMINDER_OPEN", pending.kind.name)
        data.undo.undo(pending.id)
        assertEquals(before, state())
    }
}
