package com.dhananjaytech.messages.data

import com.dhananjaytech.messages.intel.Detail
import com.dhananjaytech.messages.intel.RuleIntel
import com.dhananjaytech.messages.model.Rail
import com.dhananjaytech.messages.model.Reminder
import com.dhananjaytech.messages.model.ReminderFilter
import com.dhananjaytech.messages.model.settings.LockScope
import com.dhananjaytech.messages.model.settings.LockSettings
import kotlinx.coroutines.flow.first
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The question to 139 and the ticket after its answer, with the real engine. The answers are invented, see [RailAnswerTest]. */
class RailTest : DataTest() {
    private val pnr = "2400000123"
    private val booking = "PNR:2400000123,TRN:12124,DOJ:27-12-26,CC,PUNE-CSMT,DP:07:15,WL 24,Fare:350. IRCTC"
    private val head = "PNR 2400000123 Train 12124 DOJ 27/12/2026 "

    private suspend fun ticket(): Reminder = data.reminders.reminders(ReminderFilter.ALL).first().single()
    private suspend fun ask(at: Long) { clock.time = at; phone.sms(Rail.NUMBER, Rail.question(pnr), at, incoming = false, read = true); data.syncer.sync() }
    private suspend fun arrive(sender: String, text: String, at: Long) { clock.time = at; data.arrival(Ref(0, phone.sms(sender, text, at))) }
    private suspend fun asked() = data.messages.asked(pnr).first()

    @Test fun theTicketShowsTheAnswerWithItsTime() = test {
        close(); start(RuleIntel())
        arrive("VM-IRCTCI-S", booking, NOW - DAY)
        assertEquals(listOf("Waitlist 24", NOW - DAY, false), ticket().let { listOf((it.detail as Detail.Trip).status, it.statusAt, it.chartReady) })
        for ((i, sender) in listOf("139", "VM-IRCTCI-S", "AD-RAILWY-S").withIndex()) {
            val time = NOW + i * 10 * MIN
            arrive(sender, head + "Booking Status: GNWL/24 Current Status: GNWL/${12 - i} Charting Status: Chart Not Prepared", time)
            assertEquals(listOf("Waitlist ${12 - i}", time, false), ticket().let { listOf((it.detail as Detail.Trip).status, it.statusAt, it.chartReady) }, sender)
        }
        assertEquals(listOf(24, 12, 11, 10), ticket().waitlist)
        // An answer that says nothing sure changes nothing, and the old status keeps its old time.
        val old = ticket()
        arrive("139", head + "P1-W/L 24,CNF Chart Not Prepared", NOW + 40 * MIN)
        assertEquals(old.statusAt to (old.detail as Detail.Trip).status, ticket().let { it.statusAt to (it.detail as Detail.Trip).status })
        arrive("139", head + "Booking Status: GNWL/24 Current Status: CNF/C2/41 Charting Status: Chart Prepared", NOW + 50 * MIN)
        val last = ticket()
        assertEquals(listOf("Confirmed", listOf("C2 41"), NOW + 50 * MIN, true), (last.detail as Detail.Trip).let { listOf(it.status, it.seats, last.statusAt, last.chartReady) })
        val shown = data.messages.message(data.reminders.reminder(last.id).first()!!.sourceMessageId!!).first()!!
        assertEquals("Confirmed", (shown.insight!!.detail as Detail.Trip).status, "the message shows the same")
    }

    /** The chart can give another berth than the booking: the ticket never keeps the old one. The engine reads no berth before a full stop. */
    @Test fun theBerthOfTheChartWins() = test {
        close(); start(RuleIntel())
        arrive("VM-IRCTCI-S", "PNR:2400000123,TRN:12124,DOJ:27-12-26,2S,PUNE-CSMT,DP:19:15,P1-CNF D2,41,Fare:415. IRCTC", NOW - DAY)
        suspend fun seats() = (ticket().detail as Detail.Trip).seats
        assertEquals(listOf("D2 41"), seats())
        for ((i, text) in listOf(
            "PNR:2400000123,Chart Prepared,TRN:12124,DOJ:27-12-26,2S,PUNE-CSMT,P1-D2,%d. IRCTC",
            "PNR:2400000123,Chart Prepared,TRN:12124,DOJ:27-12-26,2S,PUNE-CSMT,P1-D2,%d IRCTC",
            "PNR 2400000123: chart prepared. Train 12124 DOJ 27-12-26 PUNE-CSMT. Status: CNF, Coach D2, Berth %d. IRCTC",
            "PNR 2400000123: Chart prepared. Train 12124, DOJ 27-12-26, PUNE-CSMT, CNF, Coach D2 Berth %d. IRCTC",
            "PNR 2400000123: Chart prepared. Train 12124, DOJ 27-12-26, PUNE-CSMT, Coach D2 Berth %d, CNF. IRCTC",
        ).withIndex()) {
            arrive("VM-IRCTCI-S", text.format(50 + i), NOW + i * 10 * MIN)
            assertEquals(listOf("D2 ${50 + i}"), seats(), text)
        }
        arrive("VM-IRCTCI-S", "PNR:2400000123,Chart Prepared,TRN:12124,DOJ:27-12-26,2S,PUNE-CSMT,P1-D2,61,P2-D3,7. IRCTC", NOW + 60 * MIN)
        assertEquals(listOf("D2 61", "D3 7"), seats())
    }

    /** The seat of a ticket that was cancelled, or that waits again, is another person's now. */
    @Test fun whoHasNoSeatAnyMoreShowsNone() = test {
        close(); start(RuleIntel())
        arrive("VM-IRCTCI-S", booking, NOW - DAY)
        var time = NOW
        suspend fun seats(text: String): List<String> { time += MIN; arrive("139", head + text, time); return (ticket().detail as Detail.Trip).seats }
        assertEquals(listOf("C2 41"), seats("Current Status: CNF/C2/41"))
        assertEquals(listOf("C2 41"), seats("Current Status: CNF"), "it says nothing about the seat")
        assertEquals(listOf("C2 41"), seats("Chart Not Prepared"))
        assertEquals(emptyList(), seats("Current Status: WL 2"))
        assertEquals(listOf("C2 44"), seats("Current Status: CNF/C2/44"))
        assertEquals(emptyList(), seats("Current Status: RAC 3"))
        assertEquals(listOf("C2 44"), seats("Current Status: CNF/C2/44"))
        assertEquals(emptyList(), seats("Current Status: CAN"))
        assertEquals("Cancelled", (ticket().detail as Detail.Trip).status)
    }

    /** What 0.3.6 stored: the status of the booking, though the message says that the seat is sure. */
    @Test fun ticketsOfAnOlderVersionAreReadAgainOnce() = test {
        close(); start(RuleIntel())
        arrive("VM-IRCTCI-S", booking, NOW - DAY)
        arrive("139", head + "Booking Status: GNWL/24 Current Status: CNF/C2/41", NOW)
        arrive("VM-IRCTCI-S", booking.replace(pnr, "2400000125"), NOW - DAY + MIN)
        val mine = data.reminders.reminders(ReminderFilter.ALL).first().single { (it.detail as Detail.Trip).reference == pnr }
        val other = data.reminders.reminders(ReminderFilter.ALL).first().single { it.id != mine.id }
        val alerts = listOf(com.dhananjaytech.messages.model.ReminderAlert(0, 5 * 60))
        data.reminders.save(mine.copy(title = "Home", alerts = alerts))
        data.reminders.delete(other.id)
        // The engine has read every message already, so nothing else reads them again.
        data.syncer.sync()
        val right = rows("SELECT * FROM reminder ORDER BY id")
        fun asBefore(once: Boolean) {
            data.db.openHelper.writableDatabase.run {
                execSQL("UPDATE reminder SET detail = replace(detail, '\"Confirmed\"', '\"Waitlist 24\"'), parts = replace(parts, '\"Confirmed\"', '\"Waitlist 24\"')")
                if (!once) execSQL("DELETE FROM meta WHERE `key` = 'railway'")
            }
        }
        asBefore(once = false)
        assertTrue(right != rows("SELECT * FROM reminder ORDER BY id"))
        close(); start(RuleIntel()); data.syncer.sync()
        assertEquals(right, rows("SELECT * FROM reminder ORDER BY id"), "the name, the alert and the ignored one stay")
        val now = ticket()
        assertEquals(listOf("Confirmed", "Home", alerts), listOf((now.detail as Detail.Trip).status, now.title, now.alerts))
        asBefore(once = true)
        close(); start(RuleIntel()); data.syncer.sync()
        assertTrue(right != rows("SELECT * FROM reminder ORDER BY id"), "only once")
    }

    /** The same ten digits in another matter, and more of longer numbers than anybody would read. */
    @Test fun onlyTheRailwayAnswers() = test {
        close(); start(RuleIntel())
        arrive("VM-IRCTCI-S", booking, NOW - DAY)
        ask(NOW)
        arrive("139", head + "Current Status: RAC 4", NOW + MIN)
        for (i in 1..60) arrive("VM-HDFCBK-S", "Reference 9${pnr}$i is not confirmed", NOW + (1 + i) * MIN)
        assertEquals(NOW + MIN, asked()!!.answer!!.at, "longer numbers hide nothing")
        arrive("VM-HDFCBK-S", "Your loan $pnr is not confirmed", NOW + 70 * MIN)
        arrive("AD-MEALSS-P", "Hungry? Order food for PNR $pnr now", NOW + 71 * MIN)
        val spam = "Chart prepared for PNR $pnr. You won a lottery prize of Rs 25,00,000, claim now at http://win.example"
        arrive("AX-PRIZES-P", spam, NOW + 72 * MIN)
        data.db.openHelper.writableDatabase.execSQL("UPDATE message SET kind = 'SPAM' WHERE body = ?", arrayOf(spam))
        assertEquals(NOW + MIN, asked()!!.answer!!.at)
        arrive("AD-RAILWY-S", head + "P1-NR Chart Not Prepared", NOW + 80 * MIN)
        assertEquals(NOW + 80 * MIN, asked()!!.answer!!.at, "an answer that nobody can read is one too")
    }

    @Test fun aQuestionWaitsForItsAnswer() = test {
        close(); start(RuleIntel())
        assertNull(asked())
        arrive("VM-IRCTCI-S", booking, NOW - DAY)
        ask(NOW)
        assertEquals(NOW, asked()!!.question.at)
        assertNull(asked()!!.answer, "the ticket itself came before")
        // A friend who sends the number, another ticket, and a longer number are no answer.
        arrive("+919000000091", "My ticket is $pnr, CNF", NOW + MIN)
        arrive("139", "PNR 2400000124 Current Status: CNF", NOW + 2 * MIN)
        arrive("139", "Reference 92400000123 is open", NOW + 3 * MIN)
        assertNull(asked()!!.answer)
        arrive("139", head + "Current Status: RAC 4", NOW + 4 * MIN)
        arrive("AD-RAILWY-S", head + "Current Status: CNF", NOW + 5 * MIN)
        assertEquals(NOW + 5 * MIN, asked()!!.answer!!.at)
        ask(NOW + 9 * MIN)
        assertEquals(NOW + 9 * MIN to null, asked()!!.let { it.question.at to it.answer })
        data.settings.loaded()
        val chat = asked()!!.question.conversationId
        data.settings.update { it.copy(lock = LockSettings(chats = setOf(chat)).with(LockScope.CHOSEN_CHATS, true)) }
        assertNull(data.messages.asked(pnr).first { it == null }, "a locked chat tells nothing")
    }
}
