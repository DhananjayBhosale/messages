package com.dhananjaytech.messages.data

import com.dhananjaytech.messages.intel.Detail
import com.dhananjaytech.messages.intel.Money
import com.dhananjaytech.messages.model.Correction
import com.dhananjaytech.messages.model.Message
import com.dhananjaytech.messages.model.MessageAction
import com.dhananjaytech.messages.model.Reminder
import com.dhananjaytech.messages.model.ReminderAlert
import com.dhananjaytech.messages.model.ReminderFilter
import com.dhananjaytech.messages.model.ReminderId
import com.dhananjaytech.messages.model.ReminderKind
import com.dhananjaytech.messages.model.Repeat
import kotlinx.coroutines.flow.first
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReminderMoneyTest : DataTest() {
    private suspend fun upcoming() = data.reminders.reminders(ReminderFilter.UPCOMING).first()
    private suspend fun done() = data.reminders.reminders(ReminderFilter.DONE).first()
    private suspend fun undo() { data.undo.undo(assertNotNull(data.undo.pending.value).id) }
    private suspend fun arrive(sender: String, body: String, at: Long = clock.time): Message { clock.time = maxOf(clock.time, at); return data.arrival(Ref(0, phone.sms(sender, body, at)))!!.message }

    @Test fun threeMessagesAboutOneBillAreOneReminder() = test {
        phone.sms("VM-AIRTEL-S", "Your bill of Rs.799 is due on 2026-12-28", NOW - 5 * DAY)
        phone.sms("AD-AIRTEL-S", "Your bill of Rs.799 is due on 2026-12-28", NOW - 3 * DAY)
        val last = phone.sms("AD-AIRTEL-S", "Your bill of Rs.849 is due on 2026-12-28", NOW - DAY)
        data.syncer.sync()
        val bill = upcoming().single()
        assertEquals(ReminderKind.BILL, bill.kind)
        assertEquals("Airtel", bill.title)
        assertEquals(Money(84_900), bill.amount)
        assertEquals(data.messageId(Ref(0, last)), bill.sourceMessageId)
        assertEquals(bill.id, data.reminders.forMessage(bill.sourceMessageId!!).first()!!.id)
    }

    @Test fun aPaymentClosesTheBillInBothOrders() = test {
        arrive("VM-AIRTEL-S", "Your bill of Rs.799 is due on 2026-12-28", NOW - 2 * DAY)
        val payment = arrive("VM-HDFCBK-S", "Rs.799 debited XX1234 to Airtel", NOW - DAY)
        assertTrue(upcoming().isEmpty())
        assertEquals(payment.id, done().single().paidByMessageId)
        // The same store read newest first by a new index: the payment comes before the bill.
        data.rebuildIndex()
        assertEquals(payment.id, done().single().paidByMessageId)
    }

    @Test fun anotherAmountOrAStrangersRoundSumPaysNothing() = test {
        arrive("VM-AIRTEL-S", "Your bill of Rs.500 is due on 2026-12-28", NOW - 2 * DAY)
        arrive("VM-HDFCBK-S", "Rs.500 debited XX1234 to Ravi", NOW - DAY)
        arrive("VM-HDFCBK-S", "Rs.499 debited XX1234 to Airtel", NOW - DAY + MIN)
        assertEquals(1, upcoming().size)
        arrive("VM-AIRTEL-S", "Rs.500 received for your bill", NOW)
        assertEquals(0, upcoming().size)
    }

    @Test fun handMadeChangesSurviveNewMessagesAndARebuild() = test {
        arrive("VM-AIRTEL-S", "Your bill of Rs.799 is due on 2026-12-28", NOW - 2 * DAY)
        val bill = upcoming().single()
        data.reminders.save(bill.copy(title = "Phone", amount = Money(100_00), alerts = listOf(ReminderAlert(1, 600))))
        arrive("VM-AIRTEL-S", "Your bill of Rs.899 is due on 2026-12-28", NOW)
        data.rebuildIndex()
        val now = upcoming().single()
        assertEquals(listOf("Phone", Money(100_00), listOf(ReminderAlert(1, 600))), listOf(now.title, now.amount, now.alerts))
        assertTrue(now.edited)
        data.reminders.delete(now.id)
        assertTrue(upcoming().isEmpty())
        data.rebuildIndex()
        assertTrue(upcoming().isEmpty(), "a removed reminder must not come back")
        undo()
        assertEquals("Phone", upcoming().single().title)
    }

    @Test fun ownReminderRepeatsSnoozesAndCanBeUndone() = test {
        val at = NOW + 2 * DAY
        val id = data.reminders.save(Reminder(ReminderId(""), ReminderKind.OWN, "Rent", at, allDay = false, repeat = Repeat.MONTHLY, alerts = listOf(ReminderAlert(1, 540), ReminderAlert(0, 540))))
        val first = NOW - NOW.mod(MIN) + DAY - 41 * MIN
        assertEquals(first, data.reminders.nextAlertAfter(NOW))
        assertEquals(2, data.reminders.alertsBetween(NOW, NOW + 3 * DAY).size)
        data.reminders.snooze(id, NOW + 60 * MIN)
        assertEquals(NOW + 60 * MIN, data.reminders.nextAlertAfter(NOW))
        data.reminders.setDone(id, true)
        assertEquals(1, done().size)
        val next = upcoming().single()
        assertEquals(at + 31 * DAY, next.at)
        assertNull(next.snoozedUntil)
        undo()
        assertEquals(id, upcoming().single().id)
        assertEquals(NOW + 60 * MIN, upcoming().single().snoozedUntil)
        assertTrue(done().isEmpty())
    }

    /** The engine did not understand the payment, and the user did. */
    @Test fun aPaymentThatTheUserFilledInPaysItsBill() = test {
        arrive("VM-AIRTEL-S", "Your bill of Rs.799 is due on 2026-12-28", NOW - 2 * DAY)
        val strange = arrive("VM-HDFCBK-S", "Your account was debited, details in the app", NOW - DAY)
        data.money.correct(strange.id, Correction(amount = Money(799_00), incoming = false, counterparty = "Airtel"), remember = false)
        assertEquals(strange.id, done().single().paidByMessageId)
        data.money.correct(strange.id, Correction(notMoney = true), remember = false)
        assertEquals(1, upcoming().size)
    }

    @Test fun aPaymentInTheBinPaysNothingNew() = test {
        val payment = arrive("VM-HDFCBK-S", "Rs.799 debited XX1234 to Airtel", NOW - DAY)
        val other = arrive("VM-HDFCBK-S", "Rs.640 debited XX1234", NOW - DAY + 1)
        data.messages.apply(setOf(payment.id, other.id), MessageAction.DELETE)
        arrive("VM-AIRTEL-S", "Your bill of Rs.799 is due on 2026-12-28", NOW - 2 * DAY)
        arrive("VM-GASCO-S", "Your bill of Rs.640 is due on 2026-12-28", NOW - 2 * DAY)
        assertEquals(listOf(null, null), upcoming().map { it.maybePaidByMessageId })
        data.messages.apply(setOf(payment.id), MessageAction.RESTORE)
        arrive("VM-HDFCBK-S", "Rs.1 debited XX1234 to Ravi", NOW)
        assertEquals("Airtel", done().single().title)
    }

    /** To tidy up is not to say "I did not pay". */
    @Test fun whatWasPaidStaysPaidWhenThePaymentGoesToTheBin() = test {
        arrive("VM-AIRTEL-S", "Your bill of Rs.799 is due on 2026-12-28", NOW - 3 * DAY)
        val payment = arrive("VM-HDFCBK-S", "Rs.799 debited XX1234 to Airtel", NOW - 2 * DAY)
        data.messages.apply(setOf(payment.id), MessageAction.DELETE)
        arrive("VM-HDFCBK-S", "Rs.1 debited XX1234 to Ravi", NOW)
        data.rebuildIndex()
        assertEquals(payment.id, done().single().paidByMessageId)
        assertTrue(upcoming().isEmpty())
    }

    /** The bill of the month before was paid. Without that knowledge the two would be one bill, and the new one would count as paid. */
    @Test fun messagesInTheBinStillTellWhichBillIsWhich() = test {
        val november = arrive("VM-AIRTEL-S", "Your bill of Rs.799", NOW - 25 * DAY)
        val payment = arrive("VM-HDFCBK-S", "Rs.799 debited XX1234 to Airtel", NOW - 20 * DAY)
        data.messages.apply(setOf(november.id, payment.id), MessageAction.DELETE)
        arrive("VM-AIRTEL-S", "Your bill of Rs.799 is due on 2026-12-28", NOW - 10 * DAY)
        assertEquals(1, upcoming().size)
        assertEquals(payment.id, done().single().paidByMessageId)
    }

    @Test fun markedNotPaidByHandStaysOpen() = test {
        arrive("VM-AIRTEL-S", "Your bill of Rs.799 is due on 2026-12-28", NOW - 2 * DAY)
        arrive("VM-HDFCBK-S", "Rs.799 debited XX1234 to Airtel", NOW - DAY)
        data.reminders.setDone(done().single().id, false)
        assertEquals(1, upcoming().size)
        data.rebuildIndex()
        assertEquals(1, upcoming().size)
    }

    @Test fun autoPaidCanBeSwitchedOff() = test {
        data.settings.update { it.copy(money = it.money.copy(autoMarkPaid = false)) }
        arrive("VM-AIRTEL-S", "Your bill of Rs.799 is due on 2026-12-28", NOW - 2 * DAY)
        arrive("VM-HDFCBK-S", "Rs.799 debited XX1234 to Airtel", NOW - DAY)
        assertEquals(1, upcoming().size)
    }

    @Test fun tripsAndParcelsEndByThemselves() = test {
        arrive("VM-IRCTCI-S", "PNR 4512345678 confirmed on 2026-12-26", NOW - DAY)
        arrive("VM-DLVRY-S", "Your parcel A1234 comes on 2026-12-27", NOW - DAY)
        assertEquals(listOf("Pune → Mumbai", "Delivery"), upcoming().map { it.title })
        arrive("VM-DLVRY-S", "Your parcel is delivered", NOW)
        assertEquals(ReminderKind.TRAIN, upcoming().single().kind)
        clock.time = NOW + 2 * DAY
        restart()
        assertTrue(upcoming().isEmpty())
        assertEquals(2, done().size)
    }

    @Test fun oldBillsMakeNoReminder() = test {
        phone.sms("VM-AIRTEL-S", "Your bill of Rs.799 is due on 2025-12-28", NOW - 370 * DAY)
        data.syncer.sync()
        assertTrue(data.reminders.reminders(ReminderFilter.ALL).first().isEmpty())
    }

    @Test fun accountsKeepTheNewestBalance() = test {
        phone.sms("VM-HDFCBK-S", "Rs.500 debited XX1234 to Ravi. Balance Rs.9,000", NOW - DAY)
        phone.sms("AD-HDFCBK-S", "Rs.2,000 credited XX1234. Balance Rs.9,500", NOW - 2 * DAY)
        phone.sms("+919876500001", "Rs.500 debited XX9999 to Ravi", NOW)
        data.syncer.sync()
        val account = data.money.accounts.first().single()
        assertEquals(Money(9_000_00), account.balance)
        assertEquals(NOW - DAY, account.asOf)
        assertEquals("1234", account.ending)
        assertEquals(2, data.money.entries(account.id).all().size)
        val sum = data.money.summary(NOW - 7 * DAY, NOW + DAY).first()
        assertEquals(Money(2_000_00), sum.income)
        data.money.rename(account.id, "Salary bank")
        data.money.setHidden(account.id, true)
        data.rebuildIndex()
        val again = data.money.accounts.first().single()
        assertEquals("Salary bank", again.name)
        assertTrue(again.hidden)
        assertEquals(Money(9_000_00), again.balance)
    }

    @Test fun correctionsAreRememberedAndCanBeForgotten() = test {
        arrive("VM-HDFCBK-S", "Rs.100 debited XX1234 to Ravi", NOW - 3 * DAY)
        val second = arrive("VM-HDFCBK-S", "Rs.200 debited XX1234 to Ravi", NOW - 2 * DAY)
        arrive("VM-HDFCBK-S", "Rs.300 debited XX1234 to Asha", NOW - DAY)
        data.money.correct(second.id, Correction(spendCategory = "rent", amount = Money(250_00)), remember = true)
        suspend fun spends() = data.money.recent(10).first().map { it.amount.minor / 100 to it.spendCategory }
        val expected = listOf(300L to "other", 250L to "rent", 100L to "rent")
        assertEquals(expected, spends())
        data.rebuildIndex()
        assertEquals(expected, spends())
        val third = arrive("VM-HDFCBK-S", "Rs.400 debited XX1234 to Ravi", NOW)
        assertEquals("rent", data.money.entry(third.id).first()!!.spendCategory)
        data.money.forget(data.money.corrections.first().single().id)
        assertEquals("other", data.money.entry(third.id).first()!!.spendCategory)
        assertEquals("rent", data.money.entry(second.id).first()!!.spendCategory)
    }

    @Test fun notMoneyAndNotRecognised() = test {
        val strange = arrive("VM-HDFCBK-S", "Your account was debited, details in the app", NOW - DAY)
        assertEquals(strange.id, data.money.notRecognised.first().single().message.id)
        data.money.correct(strange.id, Correction(amount = Money(75_00), incoming = false), remember = false)
        assertTrue(data.money.notRecognised.first().isEmpty())
        assertEquals(Money(75_00), data.money.entry(strange.id).first()!!.amount)
        data.money.correct(strange.id, Correction(notMoney = true), remember = false)
        assertNull(data.money.entry(strange.id).first())
        undo()
        assertEquals(Money(75_00), data.money.entry(strange.id).first()!!.amount)
        assertFalse(data.money.corrections.first().isNotEmpty())
    }

    @Test fun aPaymentWithOnlyADayHasTheTimeItsTextCame() = test {
        val today = java.time.LocalDate.of(2026, 12, 25).atStartOfDay(java.time.ZoneId.of(clock.zone)).toInstant().toEpochMilli()
        suspend fun paidAt(written: Long?, body: String): Long {
            intel.names = { it.copy(at = written, dayOnly = written != null && "eight" !in body && "midnight" !in body) }
            return data.money.entry(arrive("VM-HDFCBK-S", "Rs.100 debited XX1234 $body", NOW).id).first()!!.at
        }
        assertEquals(NOW, paidAt(today, "on this day"))
        assertEquals(NOW, paidAt(null, "no day"))
        assertEquals(today - DAY, paidAt(today - DAY, "on the day before"))
        assertEquals(today + 8 * 60 * MIN, paidAt(today + 8 * 60 * MIN, "this day at eight"))
        assertEquals(today, paidAt(today, "this day at midnight"))
    }

    @Test fun aPaymentWithoutADirectionIsInNoSumAndPaysNoBill() = test {
        arrive("VM-AIRTEL-S", "Your bill of Rs.100 on 2026-12-28", NOW - DAY)
        intel.names = { it.copy(directionSure = false) }
        val payment = arrive("VM-HDFCBK-S", "Rs.100 debited XX1234 to Airtel", NOW)
        assertEquals(Detail.Transaction.Status.DONE, data.money.recent(5).first().single().status)
        assertFalse((data.messages.message(payment.id).first()!!.insight!!.detail as Detail.Transaction).directionSure)
        assertEquals(0, data.money.summary(0, Long.MAX_VALUE).first().entryCount)
        assertFalse(upcoming().single().done)
        data.money.correct(payment.id, Correction(incoming = false), remember = false)
        assertEquals(Money(100_00), data.money.summary(0, Long.MAX_VALUE).first().spent)
    }

    @Test fun onlyAWalletCompanyHasAWallet() = test {
        intel.names = { it.copy(instrument = "Wallet") }
        arrive("VM-PAYTMB-S", "Rs.50 debited to Ravi", NOW - MIN)
        arrive("VM-HDFCBK-S", "Rs.60 debited to Ravi", NOW)
        assertEquals("Paytm", data.money.accounts.first().single().name)
        // As an older version of the app left it.
        val old = com.dhananjaytech.messages.data.db.AccountRow("hdr:HDFCBK:wallet", "HDFC Bank", "WALLET", null)
        data.db.money().put(old)
        data.db.money().put(old.copy(id = "hdr:AIRTEL:wallet", brand = "Airtel", userName = "Mine"))
        assertEquals(3, data.money.accounts.first().size)
        intel.version++
        restart()
        data.syncer.sync()
        // The one with a name waits, unseen, until a message speaks of it again.
        assertEquals(listOf("Paytm"), data.money.accounts.first().map { it.name })
        assertEquals("Mine", data.db.money().account("hdr:AIRTEL:wallet")?.userName)
    }

    @Test fun aSenderWithoutABrandHasACleanName() = test {
        arrive("AK-SCHOOL-S", "Your bill of Rs.100 on 2026-12-28", NOW - MIN)
        assertEquals("School", upcoming().single().title)
        assertEquals("School", inbox().single().title)
        val sender = inbox().single().last!!.insight!!.sender
        assertEquals("School" to null, sender.name to sender.brand)
    }

    @Test fun onlyADayAndMidnightAreNotTheSame() = test {
        arrive("VM-IRCTCI-S", "PNR 11 on 2026-12-28", NOW - 2 * MIN)
        arrive("VM-IRCTCI-S", "PNR 22 on 2026-12-29 at midnight", NOW - MIN)
        arrive("VM-DLVRY-S", "parcel A1 on 2026-12-27", NOW)
        assertEquals(listOf(true, true, false), upcoming().map { it.allDay })
        assertEquals(listOf(true, false), upcoming().mapNotNull { (it.detail as? Detail.Trip)?.dayOnly })
        // The flags are still there when the message is read from the index.
        assertTrue((inbox().first { it.title == "Delivery" }.last!!.insight!!.detail as Detail.Parcel).dayOnly)
    }
}
