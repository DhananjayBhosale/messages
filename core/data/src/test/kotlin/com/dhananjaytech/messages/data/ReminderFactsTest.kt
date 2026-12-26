package com.dhananjaytech.messages.data

import com.dhananjaytech.messages.intel.Detail
import com.dhananjaytech.messages.intel.Detail.Parcel.Stage
import com.dhananjaytech.messages.intel.MessageKind
import com.dhananjaytech.messages.intel.Money
import com.dhananjaytech.messages.model.Correction
import com.dhananjaytech.messages.model.Message
import com.dhananjaytech.messages.model.Reminder
import com.dhananjaytech.messages.model.ReminderAlert
import com.dhananjaytech.messages.model.ReminderFilter
import com.dhananjaytech.messages.model.ReminderId
import com.dhananjaytech.messages.model.ReminderKind
import com.dhananjaytech.messages.model.Repeat
import kotlinx.coroutines.flow.first
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What several messages say about one thing, and how it ends: review 3, 5.1 to 5.3, 5.6, 5.14 and the waiting list. */
class ReminderFactsTest : DataTest() {
    private fun at(day: Int, hour: Int = 0, minute: Int = 0, month: Int = 12, year: Int = 2026) =
        LocalDate.of(year, month, day).atTime(hour, minute).atZone(ZoneId.of("Asia/Kolkata")).toInstant().toEpochMilli()
    private suspend fun upcoming() = data.reminders.reminders(ReminderFilter.UPCOMING).first()
    private suspend fun done() = data.reminders.reminders(ReminderFilter.DONE).first()
    private suspend fun undo() { data.undo.undo(assertNotNull(data.undo.pending.value).id) }

    /** Facts by the text of the message. */
    private val facts = HashMap<String, Pair<MessageKind, Detail>>()
    private fun says(text: String, detail: Detail, kind: MessageKind = when (detail) { is Detail.Trip -> MessageKind.TRAVEL; is Detail.Parcel -> MessageKind.ORDER; is Detail.Bill -> MessageKind.BILL; else -> MessageKind.APPOINTMENT }) {
        facts[text] = kind to detail
        intel.facts = facts::get
    }
    private suspend fun arrive(sender: String, text: String, time: Long): Message { clock.time = maxOf(clock.time, time); return data.arrival(Ref(0, phone.sms(sender, text, time)))!!.message }
    private fun train(status: String? = null, departs: Long? = null, dayOnly: Boolean = false, seats: List<String> = emptyList(), from: String? = null, to: String? = null, number: String? = null, name: String? = null, arrives: Long? = null) =
        Detail.Trip(Detail.Trip.Mode.TRAIN, number, name, from, to, departs, arrives, seats, "4512345678", status, dayOnly)
    private fun parcel(stage: Stage, item: String? = null, tracking: String? = null, code: String? = null, expected: Long? = null, courier: String? = null) =
        Detail.Parcel(item, courier, tracking, stage, expected, code, dayOnly = true)

    @Test fun aBookingWithSeatsIsAFilmAndNoDoctor() = test {
        says("film", Detail.Event("Nova Cinema", null, at(28, 19), listOf("D1", "D2"), null))
        says("doctor", Detail.Event("Dr Rao", "Clinic", at(29, 9), emptyList(), null))
        arrive("VM-NOVACN-S", "film", NOW)
        arrive("VM-CLINIC-S", "doctor", NOW + MIN)
        assertEquals(listOf(ReminderKind.FILM, ReminderKind.DOCTOR), upcoming().sortedBy { it.at }.map { it.kind })
    }

    /** A technician is no doctor. A later message that does not say what it is leaves that as it was. */
    @Test fun whatABookingIsStaysKnown() = test {
        fun visit(type: Detail.Event.Type) = Detail.Event("Fan repair", null, at(28, 11), emptyList(), "B77", type = type)
        says("technician", visit(Detail.Event.Type.SERVICE))
        says("see you", visit(Detail.Event.Type.OTHER))
        arrive("VM-URBANC-S", "technician", NOW)
        arrive("VM-URBANC-S", "see you", NOW + MIN)
        restart()
        val reminder = upcoming().single()
        assertEquals(ReminderKind.EVENT to Detail.Event.Type.SERVICE, reminder.kind to (reminder.detail as Detail.Event).type)
    }

    // ---- 5.1

    @Test fun anUnpaidBillIsNeverCalledPaid() = test {
        arrive("VM-AIRTEL-S", "Your bill of Rs.799 is due on 2026-12-28", NOW)
        arrive("VM-DLVRY-S", "Your parcel A1234 comes on 2026-12-27", NOW)
        clock.time = at(12, month = 1, year = 2027)
        restart()
        val list = done()
        assertEquals(setOf(ReminderKind.BILL, ReminderKind.PARCEL), list.map { it.kind }.toSet())
        assertTrue(list.all { it.over && it.done })
        val bill = list.first { it.kind == ReminderKind.BILL }
        // A backup and a form must not turn "its day passed" into "paid".
        assertFalse(data.reminders.ofUser().any { it.first.done })
        data.reminders.save(bill.copy(title = "Phone"))
        assertTrue(done().single { it.title == "Phone" }.over)
        assertEquals(listOf(false), data.reminders.ofUser().map { it.first.done })
        data.reminders.setDone(bill.id, true)
        assertFalse(done().single { it.title == "Phone" }.over)
        undo()
        assertTrue(done().single { it.title == "Phone" }.over)
    }

    @Test fun whatWasPaidOrTravelledIsNotOver() = test {
        arrive("VM-AIRTEL-S", "Your bill of Rs.799 is due on 2026-12-28", NOW - 2 * DAY)
        arrive("VM-HDFCBK-S", "Rs.799 debited XX1234 to Airtel", NOW - DAY)
        arrive("VM-IRCTCI-S", "PNR 4512345678 confirmed on 2026-12-26", NOW)
        clock.time = at(12, month = 1, year = 2027)
        restart()
        assertEquals(listOf(false, false), done().map { it.over })
    }

    // ---- 5.2

    @Test fun aCancelledTrainStaysUntilItsDayEndsAndDoesNotRing() = test {
        says("booked", train("Confirmed", at(27, 7, 15), from = "Pune", to = "Mumbai"))
        says("off", train("Cancelled"))
        arrive("VM-IRCTCI-S", "booked", NOW)
        assertTrue(data.reminders.alertsBetween(NOW, NOW + 5 * DAY).isNotEmpty())
        arrive("VM-IRCTCI-S", "off", NOW + MIN)
        val trip = upcoming().single()
        assertEquals("Cancelled", (trip.detail as Detail.Trip).status)
        assertEquals("Pune → Mumbai", trip.title)
        assertTrue(data.reminders.alertsBetween(NOW, NOW + 5 * DAY).isEmpty())
        clock.time = at(28, 0, 5)
        restart()
        assertTrue(upcoming().isEmpty())
        assertEquals("Cancelled", (done().single().detail as Detail.Trip).status)
    }

    @Test fun aCancelledTrainWithoutADateStaysUntilTheNextDay() = test {
        says("off", train("Cancelled"))
        arrive("VM-IRCTCI-S", "off", NOW)
        assertEquals(1, upcoming().size)
        clock.time = NOW + DAY
        restart()
        assertEquals(1, upcoming().size)
        clock.time = NOW + 2 * DAY
        restart()
        assertEquals(1, done().size)
    }

    @Test fun aReturnedParcelKeepsItsStage() = test {
        says("sent", parcel(Stage.SHIPPED, item = "Shoes", tracking = "A1"))
        says("back", parcel(Stage.RETURNED, tracking = "A1"))
        arrive("VM-DLVRY-S", "sent", NOW)
        arrive("VM-DLVRY-S", "back", NOW + MIN)
        assertEquals(Stage.RETURNED, (done().single().detail as Detail.Parcel).stage)
        assertFalse(done().single().over)
    }

    // ---- 5.3

    /** The booking has all, the chart only coach and seat. In both orders, and also in the first read, which begins with the newest. */
    @Test fun aShortSecondMessageLeavesTheTicketWhole() = test {
        says("booking", train("Waitlist 12", at(27, 7, 15), seats = listOf("WL 12"), from = "Pune", to = "Mumbai", number = "12124", name = "Deccan Queen", arrives = at(27, 10, 25)))
        says("chart", train("Confirmed", at(27), dayOnly = true, seats = listOf("C2 41")))
        val expected = train("Confirmed", at(27, 7, 15), seats = listOf("C2 41"), from = "Pune", to = "Mumbai", number = "12124", name = "Deccan Queen", arrives = at(27, 10, 25))
        fun check(one: Reminder) {
            assertEquals(expected, one.detail)
            assertEquals(listOf("Pune → Mumbai", at(27, 7, 15), false, "12124, C2 41"), listOf(one.title, one.at, one.allDay, one.note))
        }
        val first = arrive("VM-IRCTCI-S", "booking", NOW - DAY)
        val second = arrive("VM-IRCTCI-S", "chart", NOW)
        check(upcoming().single())
        assertEquals(second.id, upcoming().single().sourceMessageId)
        // Both messages lead to the ticket.
        assertEquals(upcoming().single().id, data.reminders.forMessage(first.id).first()?.id)
        assertEquals(upcoming().single().id, data.reminders.forMessage(second.id).first()?.id)
        data.db.reminders().remove(upcoming().single().id.value)
        data.rebuildIndex()
        check(upcoming().single())
        data.db.reminders().remove(upcoming().single().id.value)
        clock.time = NOW
        arrive("VM-IRCTCI-S", "chart", NOW - 2 * MIN)
        arrive("VM-IRCTCI-S", "booking", NOW - 2 * DAY)
        check(upcoming().single())
    }

    @Test fun aNewTimeWinsAndTheOldArrivalGoes() = test {
        says("booking", train("Confirmed", at(27, 7, 15), arrives = at(27, 10, 25), from = "Pune", to = "Mumbai"))
        says("late", train("Rescheduled", at(27, 11, 0)))
        arrive("VM-IRCTCI-S", "booking", NOW - DAY)
        arrive("VM-IRCTCI-S", "late", NOW)
        val trip = upcoming().single()
        assertEquals(at(27, 11) to null, trip.at to (trip.detail as Detail.Trip).arrivesAt)
    }

    @Test fun aTrainWithAnotherNumberIsNotMixed() = test {
        says("one", train("Confirmed", at(27, 7, 15), number = "12124", name = "Deccan Queen", from = "Pune", to = "Mumbai", seats = listOf("C2 41")))
        says("two", train("Confirmed", at(27, 9, 0), number = "22106", from = "Pune", to = "Dadar"))
        arrive("VM-IRCTCI-S", "one", NOW - DAY)
        arrive("VM-IRCTCI-S", "two", NOW)
        assertEquals(facts["two"]!!.second, upcoming().single().detail)
    }

    @Test fun theDeliveryCodeSurvivesALaterMessage() = test {
        says("out", parcel(Stage.OUT_FOR_DELIVERY, item = "Shoes", tracking = "A1", code = "4821", expected = at(25, 23, 59), courier = "Delhivery"))
        says("near", parcel(Stage.OUT_FOR_DELIVERY, tracking = "A1"))
        says("nameless", parcel(Stage.OUT_FOR_DELIVERY))
        arrive("VM-DLVRY-S", "out", NOW)
        arrive("VM-DLVRY-S", "near", NOW + MIN)
        arrive("VM-DLVRY-S", "nameless", NOW + 2 * MIN)
        val one = upcoming().single()
        assertEquals(parcel(Stage.OUT_FOR_DELIVERY, "Shoes", "A1", "4821", at(25, 23, 59), "Delhivery"), one.detail)
        assertEquals("Shoes", one.title)
    }

    @Test fun aDeliveredParcelIsNotOnTheWayAgain() = test {
        says("sent", parcel(Stage.SHIPPED, item = "Shoes", tracking = "A1"))
        says("here", parcel(Stage.DELIVERED, tracking = "A1"))
        says("rate", parcel(Stage.SHIPPED, tracking = "A1"))
        arrive("VM-DLVRY-S", "sent", NOW - DAY)
        arrive("VM-DLVRY-S", "here", NOW)
        arrive("VM-DLVRY-S", "rate", NOW + MIN)
        assertEquals(Stage.DELIVERED, (done().single().detail as Detail.Parcel).stage)
        // The first read begins with the newest: older words of the same parcel, without its number, make no second one.
        data.db.reminders().remove(done().single().id.value)
        says("sent", parcel(Stage.SHIPPED))
        data.rebuildIndex()
        assertEquals(0 to 1, upcoming().size to done().size)
    }

    /** Two parcels of one shop must not exchange their codes. */
    @Test fun anotherParcelKeepsItsOwnFacts() = test {
        says("a", parcel(Stage.OUT_FOR_DELIVERY, item = "Shoes", tracking = "A1", code = "1111"))
        says("b", parcel(Stage.SHIPPED, item = "Lamp", tracking = "B2"))
        says("old", parcel(Stage.OUT_FOR_DELIVERY, code = "9999"))
        arrive("VM-DLVRY-S", "a", NOW - 6 * DAY)
        arrive("VM-DLVRY-S", "b", NOW)
        assertEquals(mapOf("Shoes" to "1111", "Lamp" to null), upcoming().associate { it.title to (it.detail as Detail.Parcel).deliveryCode })
        data.db.reminders().remove(upcoming().first { it.title == "Shoes" }.id.value)
        // An older message without a number, found later.
        arrive("VM-DLVRY-S", "old", NOW - 4 * DAY)
        assertNull((upcoming().single { it.title == "Lamp" }.detail as Detail.Parcel).deliveryCode)
    }

    @Test fun onlyWhatTheUserChangedStays() = test {
        says("booking", train("Waitlist 12", at(27, 7, 15), from = "Pune", to = "Mumbai", number = "12124"))
        says("chart", train("Confirmed", at(27, 8, 0), seats = listOf("C2 41")))
        arrive("VM-IRCTCI-S", "booking", NOW - DAY)
        data.reminders.save(upcoming().single().copy(title = "Home"))
        arrive("VM-IRCTCI-S", "chart", NOW)
        val trip = upcoming().single()
        assertEquals(listOf("Home", at(27, 8, 0), "12124, C2 41"), listOf(trip.title, trip.at, trip.note))
        assertTrue(trip.edited)
        data.reminders.save(trip.copy(at = at(27, 6, 0)))
        arrive("VM-IRCTCI-S", "chart", NOW + MIN)
        assertEquals(at(27, 6, 0), upcoming().single().at)
    }

    // ---- Waiting list

    @Test fun theWaitingListKeepsItsNumbers() = test {
        val days = listOf(24, 12, 12, 3).mapIndexed { i, n -> says("wl $i", train("Waitlist $n", at(27, 7, 15), from = "Pune", to = "Mumbai")); i }
        says("chart", train("Confirmed", seats = listOf("C2 41")))
        for (i in days) arrive("VM-IRCTCI-S", "wl $i", NOW - (5 - i) * DAY)
        assertEquals(listOf(24, 12, 3), upcoming().single().waitlist)
        arrive("VM-IRCTCI-S", "chart", NOW)
        assertEquals(listOf(24, 12, 3), upcoming().single().waitlist)
        data.reminders.save(upcoming().single().copy(title = "Home"))
        assertEquals(listOf(24, 12, 3), upcoming().single().waitlist)
        data.db.reminders().remove(upcoming().single().id.value)
        data.rebuildIndex()
        assertEquals(listOf(24, 12, 3), upcoming().single().waitlist, "the first read begins with the newest")
    }

    // ---- 5.6

    @Test fun theNextRoundOfABillHasNoAmountAndTheRealBillTakesItsPlace() = test {
        arrive("VM-AIRTEL-S", "Your bill of Rs.799 is due on 2026-12-28", NOW)
        data.reminders.save(upcoming().single().copy(title = "Phone", repeat = Repeat.MONTHLY, alerts = listOf(ReminderAlert(1, 600))))
        data.reminders.setDone(upcoming().single().id, true)
        val round = upcoming().single()
        assertEquals(listOf("Phone", at(28, month = 1, year = 2027), null, null), listOf(round.title, round.at, round.amount, round.sourceMessageId))
        assertNull((round.detail as Detail.Bill).amount)
        // A payment to somebody else, or the thanks for the old bill, is not for this one.
        clock.time = at(5, month = 1, year = 2027)
        arrive("VM-AIRTEL-S", "Rs.799 received for your bill", clock.time)
        assertNull(upcoming().single().maybePaidByMessageId)
        val real = arrive("VM-AIRTEL-S", "Your bill of Rs.899 is due on 2027-01-30", at(12, month = 1, year = 2027))
        val bill = upcoming().single()
        assertEquals(listOf("Phone", at(30, month = 1, year = 2027), Money(899_00), Repeat.MONTHLY, listOf(ReminderAlert(1, 600)), real.id), listOf(bill.title, bill.at, bill.amount, bill.repeat, bill.alerts, bill.sourceMessageId))
        data.reminders.setDone(bill.id, true)
        assertEquals(at(28, month = 2, year = 2027), upcoming().single().at)
    }

    @Test fun aBillThatIsAlreadyThereGetsNoTwin() = test {
        arrive("VM-AIRTEL-S", "Your bill of Rs.799 is due on 2026-12-28", NOW)
        data.reminders.save(upcoming().single().copy(repeat = Repeat.MONTHLY))
        arrive("VM-AIRTEL-S", "Your bill of Rs.899 is due on 2027-01-27", NOW + MIN)
        val old = upcoming().first { it.amount == Money(799_00) }
        data.reminders.setDone(old.id, true)
        val next = upcoming().single()
        assertEquals(Money(899_00) to Repeat.MONTHLY, next.amount to next.repeat)
        undo()
        assertEquals(setOf(Money(799_00) to Repeat.MONTHLY, Money(899_00) to Repeat.NONE), upcoming().map { it.amount to it.repeat }.toSet())
    }

    @Test fun aBillPaidByAMessageHasItsNextRoundToo() = test {
        arrive("VM-AIRTEL-S", "Your bill of Rs.799 is due on 2026-12-28", NOW)
        data.reminders.save(upcoming().single().copy(repeat = Repeat.MONTHLY))
        arrive("VM-HDFCBK-S", "Rs.799 debited XX1234 to Airtel", NOW + MIN)
        assertEquals(listOf(at(28, month = 1, year = 2027) to null), upcoming().map { it.at to it.amount })
        data.rebuildIndex()
        assertEquals(1, upcoming().size)
    }

    @Test fun ownRemindersKeepTheirAmount() = test {
        val id = data.reminders.save(Reminder(ReminderId(""), ReminderKind.OWN, "Rent", NOW + DAY, amount = Money(15_000_00), repeat = Repeat.MONTHLY))
        data.reminders.setDone(id, true)
        assertEquals(Money(15_000_00), upcoming().single().amount)
    }

    // ---- 5.14 and the direction

    @Test fun aRememberedNameJoinsWhatWasRememberedBefore() = test {
        val first = arrive("VM-HDFCBK-S", "Rs.100 debited XX1234 to Ravi", NOW)
        data.money.correct(first.id, Correction(spendCategory = "rent"), remember = true)
        data.money.correct(first.id, Correction(counterparty = "Ravi, flat"), remember = true)
        val next = data.money.entry(arrive("VM-HDFCBK-S", "Rs.300 debited XX1234 to Ravi", NOW + MIN).id).first()!!
        assertEquals("Ravi, flat" to "rent", next.counterparty to next.spendCategory)
        undo()
        val undone = data.money.entry(next.messageId).first()!!
        assertEquals("Ravi" to "rent", undone.counterparty to undone.spendCategory)
    }

    @Test fun aNameIsNotRememberedForAllPaymentsWithoutAPayee() = test {
        val first = arrive("VM-HDFCBK-S", "Rs.100 debited XX1234", NOW)
        data.money.correct(first.id, Correction(counterparty = "Milk"), remember = true)
        assertEquals("Milk", data.money.entry(first.id).first()!!.counterparty)
        assertNull(data.money.entry(arrive("VM-HDFCBK-S", "Rs.300 debited XX1234", NOW + MIN).id).first()!!.counterparty)
        assertTrue(data.money.corrections.first().isEmpty())
    }

    @Test fun theListSaysWhenTheDirectionIsNotSure() = test {
        intel.names = { it.copy(directionSure = false, status = if (it.amount == Money(200_00)) Detail.Transaction.Status.FAILED else Detail.Transaction.Status.DONE) }
        val done = arrive("VM-HDFCBK-S", "Rs.100 debited XX1234 to Ravi", NOW)
        arrive("VM-HDFCBK-S", "Rs.200 debited XX1234 to Ravi", NOW + MIN)
        assertEquals(listOf(Detail.Transaction.Status.FAILED to false, Detail.Transaction.Status.DONE to false), data.money.recent(5).first().map { it.status to it.directionSure })
        data.money.correct(done.id, Correction(incoming = true), remember = false)
        assertEquals(true, data.money.entry(done.id).first()!!.directionSure)
    }
}
