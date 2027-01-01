package com.dhananjaytech.messages.chat

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import com.dhananjaytech.messages.chat.talk.ReportSheet
import com.dhananjaytech.messages.chat.text.LocalTimeText
import com.dhananjaytech.messages.chat.text.rememberTimeText
import com.dhananjaytech.messages.design.theme.AppTheme
import com.dhananjaytech.messages.design.theme.DesignSpec
import com.dhananjaytech.messages.fake.FakeAppGraph
import com.dhananjaytech.messages.intel.Detail
import com.dhananjaytech.messages.intel.MessageKind
import com.dhananjaytech.messages.model.AppGraph
import com.dhananjaytech.messages.model.Asked
import com.dhananjaytech.messages.model.CategoryId
import com.dhananjaytech.messages.model.ConversationId
import com.dhananjaytech.messages.model.ConversationRepository
import com.dhananjaytech.messages.model.DeliveryState
import com.dhananjaytech.messages.model.Message
import com.dhananjaytech.messages.model.MessageId
import com.dhananjaytech.messages.model.MessageRepository
import com.dhananjaytech.messages.model.Reminder
import com.dhananjaytech.messages.model.ReminderId
import com.dhananjaytech.messages.model.ReminderKind
import com.dhananjaytech.messages.model.ReminderRepository
import com.dhananjaytech.messages.model.SimId
import com.dhananjaytech.messages.testing.intoView
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A ticket says when its status was known, and asks the railway only when the user sends the SMS. */
class LiveStatusTest : Stage() {
    private val pnr = "2400000123"
    private val ride = Detail.Trip(Detail.Trip.Mode.TRAIN, "12124", "Deccan Queen", "Pune", "Mumbai CSMT", at(28, 7, 15), at(28, 10, 25), emptyList(), pnr, "Waitlist 12")
    private val seated = ride.copy(status = "Confirmed", seats = listOf("C2 41", "C2 42"))

    /** The page of one ticket, with what the other messages about it have said. */
    private class Ride(val fake: FakeAppGraph, chat: OneChat, first: Reminder, question: Asked?) : AppGraph by chat {
        val reminder = MutableStateFlow<Reminder?>(first)
        val asked = MutableStateFlow(question)
        val phone = WithSims(fake, 2)
        override val sims = phone.sims
        /** The chat that the phone has for 139 is in truth another one. */
        var wrongChat: ConversationId? = null
        override val conversations = object : ConversationRepository by chat.conversations {
            override suspend fun findOrCreate(recipients: List<String>) = wrongChat ?: fake.conversations.findOrCreate(recipients)
        }
        override val messages = object : MessageRepository by chat.messages { override fun asked(pnr: String): Flow<Asked?> = asked }
        override val reminders = object : ReminderRepository by fake.reminders {
            override fun forMessage(id: MessageId): Flow<Reminder?> = reminder
            override suspend fun pin(id: ReminderId, on: Boolean) { reminder.value = reminder.value?.copy(doneByHand = on) }
        }
    }

    private fun message(body: String, at: Long, outgoing: Boolean = false, state: DeliveryState = DeliveryState.NONE) =
        Message(MessageId("x$at"), ConversationId("rail"), "139", body, at, outgoing = outgoing, state = state, simId = SimId(1))
    private fun question(at: Long, state: DeliveryState = DeliveryState.SENT) = message("PNR $pnr", at, outgoing = true, state)

    private fun ticket(trip: Detail.Trip = ride, statusAt: Long? = at(24, 16, 12), waited: List<Int> = emptyList(), chart: Boolean = false, asked: Asked? = null, now: Long? = null, spec: DesignSpec = Light): Ride {
        val chat = company("i1", "IRCTC", "VM-IRCTCI-S", CategoryId.TRAVEL)
        val fake = graph(now = now)
        val reminder = Reminder(ReminderId("t"), ReminderKind.TRAIN, "Pune → Mumbai CSMT", trip.departsAt, allDay = false, sourceMessageId = MessageId("i-1"), detail = trip, waitlist = waited, statusAt = statusAt, chartReady = chart)
        return Ride(fake, OneChat(fake, chat, listOf(companyMessage("i-1", chat, "PNR $pnr, 12124, WL 24.", trip, MessageKind.TRAVEL))), reminder, asked).also { detail("i-1", it, spec) }
    }

    private fun shows(vararg words: String) = everything().let { all -> words.forEach { assertTrue("$it is missing", it in all) } }

    // ---- The status and its time

    @Test fun waitingListWithItsWay() { ticket(waited = listOf(24, 18, 12)); await("Waiting list 12"); shows("As of yesterday, 4:12 PM", "24 → 18 → 12", "240 0000 123"); shoot("live_waiting_list") }
    @Test fun rac() { ticket(ride.copy(status = "RAC 5"), statusAt = at(25, 8, 0)); await("RAC 5"); shows("As of today, 8:00 AM"); shoot("live_rac") }
    @Test fun confirmed() { ticket(seated); await("Confirmed"); shoot("live_confirmed") }
    @Test fun chartPrepared() { ticket(seated, chart = true, waited = listOf(24, 12), spec = Dark); await("Confirmed"); shows("Chart prepared · As of yesterday, 4:12 PM", "C2, 41 · C2, 42"); shoot("live_chart_dark") }
    @Test fun big() { ticket(waited = listOf(24, 12), spec = Big); await("Waiting list 12"); shoot("live_big"); rule.onAllNodes(named("Check live status"))[0].intoView(); shoot("live_big_button") }
    @Test fun anUnknownStatusStaysAsItIs() { ticket(ride.copy(status = "NOSB")); await("NOSB"); shoot("live_unknown") }

    @Test fun cancelledOffersNothing() {
        ticket(ride.copy(status = "Cancelled"), waited = listOf(24, 12))
        await("Cancelled")
        assertNull(listOf("Check live status", "Running status", "24 → 12").firstOrNull { it in everything() })
        shoot("live_cancelled")
    }

    @Test fun aTripThatIsOverOffersNothing() {
        ticket(seated, now = at(28, 10, 26))
        await("Copy PNR")
        assertNull(listOf("Check live status", "Running status").firstOrNull { it in everything() })
    }

    // ---- The question

    @Test fun theUserSeesWhatIsSentAndSendsIt() {
        val page = ticket()
        await("Check live status")
        tap("Check live status")
        await("Send SMS")
        shows("SMS to 139", "PNR $pnr", "Your operator may charge for this SMS")
        assertNull("nothing goes by itself", now(page.fake.messages.asked(pnr)))
        shoot("live_sheet")
        tap("Send SMS", part = true)
        rule.waitUntil(6_000) { now(page.fake.messages.asked(pnr)) != null }
        now(page.fake.messages.asked(pnr))!!.question.let { assertEquals(listOf("PNR $pnr", "139", SimId(1)), listOf(it.body, it.address, it.simId)) }
    }

    @Test fun aQuestionThatWouldGoToSomebodyElseDoesNotGo() {
        val page = ticket()
        page.wrongChat = ConversationId("t2")
        await("Check live status")
        tap("Check live status")
        await("Send SMS")
        val before = page.fake.last("t2")
        tap("Send SMS", part = true)
        await("The message was not sent")
        assertEquals(before, page.fake.last("t2"))
        assertNull(now(page.fake.messages.asked(pnr)))
    }

    /** The SIM that the user chose is taken out while the sheet is open: nothing goes with the other one until they choose it. */
    @Test fun aChosenSimThatGoesAwayIsNotReplaced() {
        val page = ticket()
        val sims = page.phone.sims.sims as MutableStateFlow<List<com.dhananjaytech.messages.model.Sim>>
        val both = sims.value
        await("Check live status")
        tap("Check live status")
        await("Send SMS with Airtel")
        rule.onNode(named("Sending with Airtel", true)).performClick()
        await("Send SMS with Jio")
        sims.value = both.take(1)
        rule.waitForIdle()
        rule.onNode(named("Send SMS")).assertIsNotEnabled()
        shoot("live_sheet_sim_gone")
        // It comes back, and the choice is still there.
        sims.value = both
        await("Send SMS with Jio")
        sims.value = both.take(1)
        rule.waitForIdle()
        rule.onNode(named("SIM") and tappable).performClick()
        rule.onNode(named("Send SMS")).assertIsEnabled()
        tap("Send SMS")
        rule.waitUntil(6_000) { now(page.fake.messages.asked(pnr)) != null }
        assertEquals(SimId(1), now(page.fake.messages.asked(pnr))!!.question.simId)
    }

    /** The report to 1909 is the same sheet. What was chosen is there after the page is made again. */
    @Test fun theReportKeepsTheChosenSim() {
        val phone = WithSims(graph(), 2)
        val sims = phone.sims.sims as MutableStateFlow<List<com.dhananjaytech.messages.model.Sim>>
        val restore = StateRestorationTester(rule)
        val sent = mutableListOf<SimId>()
        val message = message("You won a prize", at(25, 8, 2))
        restore.setContent { AppTheme(Light) { CompositionLocalProvider(LocalTimeText provides rememberTimeText(phone)) { ReportSheet(phone, message, { _, sim -> sent += sim }, {}) } } }
        await("Send SMS with Airtel")
        rule.onNode(named("Sending with Airtel", true)).performClick()
        await("Send SMS with Jio")
        restore.emulateSavedInstanceStateRestore()
        await("Send SMS with Jio")
        sims.value = sims.value.take(1)
        rule.waitForIdle()
        rule.onNode(named("Send SMS")).assertIsNotEnabled()
        assertTrue(sent.isEmpty())
    }

    @Test fun theSheetIsReadableEverywhere() { ticket(spec = Big); await("Waiting list 12"); rule.onAllNodes(named("Check live status"))[0].intoView(); tap("Check live status"); await("Send SMS"); shoot("live_sheet_big") }
    @Test fun theSheetInTheDark() { ticket(spec = Dark); await("Check live status"); tap("Check live status"); await("Send SMS"); shoot("live_sheet_dark") }

    @Test fun theOtherWayIsTheRailwaysPage() {
        ticket()
        await("Check live status")
        tap("Check live status")
        await("www.indianrail.gov.in")
        tap("www.indianrail.gov.in")
        await("PnrEnquiry.html")
        assertEquals(pnr, clip())
        assertTrue("the address names no ticket", "PnrEnquiry.html?locale=en" in everything() && "$pnr&" !in everything())
        shoot("live_page")
    }

    // ---- What became of it

    @Test fun waiting() {
        val page = ticket(asked = Asked(question(at(25, 9, 12)), null))
        await("Asked"); await("Today, 9:12 AM")
        shoot("live_asked")
        // The answer changes the ticket itself.
        page.reminder.value = page.reminder.value!!.copy(detail = seated, statusAt = at(25, 9, 13))
        page.asked.value = Asked(question(at(25, 9, 12)), message("PNR $pnr Current Status: CNF", at(25, 9, 13)))
        await("As of today, 9:13 AM")
        assertTrue("Asked" !in everything() && "Answer came" !in everything())
        shoot("live_answered")
    }

    @Test fun waitingBig() {
        ticket(asked = Asked(question(at(25, 9, 12)), null), spec = Big)
        await("Asked")
        rule.onNode(hasScrollAction()).performTouchInput { swipeUp() }
        shoot("live_asked_big")
    }

    @Test fun anAnswerThatSaysNothingSureOpensAsAMessage() {
        val answer = message("PNR $pnr P1-W/L 24,CNF", at(25, 9, 13))
        ticket(asked = Asked(question(at(25, 9, 12)), answer))
        await("Answer came"); await("Today, 9:13 AM")
        shows("Waiting list 12", "As of yesterday, 4:12 PM")
        shoot("live_answer_unread")
        tap("Answer came", part = true)
        assertEquals(listOf("chat rail ${answer.id.value}"), opened)
    }

    @Test fun aQuestionThatDidNotGoSaysSo() {
        ticket(asked = Asked(question(at(25, 9, 12), DeliveryState.FAILED), null))
        await("The message was not sent")
        shoot("live_failed")
    }
}
