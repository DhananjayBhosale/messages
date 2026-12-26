package com.dhananjaytech.messages.chat

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performTextReplacement
import com.dhananjaytech.messages.intel.Detail
import com.dhananjaytech.messages.model.CategoryId
import com.dhananjaytech.messages.model.ConversationId
import com.dhananjaytech.messages.model.MessageId
import com.dhananjaytech.messages.model.settings.OtpAutoDelete
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DetailTest : Stage() {
    @Test fun aBillIsPaidAndUndoTakesItBack() {
        val graph = detail("m4", spec = Moving)
        await("Mark as paid")
        tap("Mark as paid")
        rule.waitUntil(10_000) { now(graph.reminders.forMessage(MessageId("m4")))!!.done }
        await("Not paid yet")
        runBlocking { graph.undo.undo(graph.undo.pending.value!!.id) }
        await("Mark as paid")
    }

    @Test fun aNewCategoryIsSaved() {
        val graph = detail("m3")
        await("Groceries")
        tap("Groceries", part = true)
        await("Shopping")
        tap("Shopping")
        rule.waitUntil(10_000) { now(graph.money.entry(MessageId("m3")))!!.spendCategory == "shopping" }
        await("Shopping")
        assertTrue(now(graph.money.corrections).isEmpty())
    }

    @Test fun theOtherSendersAreOneShortLine() {
        val ids = listOf("JD-SAMPLE-S", "AD-SAMPLE-T", "VM-SAMPLE-T", "CP-SAMPLE-S", "BZ-SAMPLE-T", "AX-SAMPLE-S")
        val chat = company("i1", "Sample Bank", ids.first(), CategoryId.MONEY).copy(senderIds = ids)
        detail("i-1", OneChat(graph(), chat, listOf(companyMessage("i-1", chat, "The branch is closed on 1 Jan.", null))))
        await("and 5 more senders")
        awaitGone("AD-SAMPLE-T")
        shoot("senders_closed")
        tap("and 5 more senders")
        ids.drop(1).forEach { await(it) }
        shoot("senders_open")
        tap("and 5 more senders")
        awaitGone("AD-SAMPLE-T")
    }

    @Test fun theCategoryOfABillStays() {
        val graph = detail("m4")
        await("Electricity")
        tap("Electricity", part = true)
        await("Food")
        tap("Food")
        rule.waitUntil(10_000) { (now(graph.reminders.forMessage(MessageId("m4")))!!.detail as Detail.Bill).spendCategory == "food" }
    }

    @Test fun aCorrectedAmountIsShown() {
        val graph = detail("m3")
        await("Correct the details")
        tap("Correct the details")
        await("Save")
        rule.onNode(hasText("1856") and hasSetTextAction()).performTextReplacement("1,900.50")
        tap("Save")
        rule.waitUntil(10_000) { now(graph.money.entry(MessageId("m3")))!!.amount.minor == 190_050L }
        await("₹1,900.50")
    }

    @Test fun notAPaymentLeavesNoEntry() {
        val graph = detail("m3")
        await("Correct the details")
        tap("Correct the details")
        await("This is not a payment")
        tap("This is not a payment")
        rule.waitUntil(10_000) { now(graph.money.entry(MessageId("m3"))) == null }
        awaitGone("Balance after this")
    }

    @Test fun aBlockedScamGoesBack() {
        val graph = detail("m10")
        await("Likely a scam")
        tap("Block")
        rule.waitUntil(10_000) { now(graph.conversations.conversation(ConversationId("t10")))!!.blocked }
        assertEquals(listOf("back"), opened)
    }

    @Test fun notAScamTakesTheWarningAway() {
        val graph = detail("m10")
        await("Not a scam")
        tap("Not a scam")
        awaitGone("Likely a scam")
        rule.waitUntil(10_000) { now(graph.conversations.conversation(ConversationId("t10")))!!.category != CategoryId.SPAM }
    }

    @Test fun theLinkOfAScamStaysClosed() {
        detail("m10")
        await("Link blocked")
        awaitGone("kyc-update.example")
        tap("Link blocked", part = true)
        await("This link may not be safe")
    }

    @Test fun aReportIsSentOnlyByTheUser() {
        val graph = detail("m10")
        await("Report")
        tap("Report")
        await("Report to 1909")
        awaitGone("Report sent")
        tap("Send SMS with", part = true)
        rule.waitUntil(10_000) { runCatching { graph.last("new-1909").body.endsWith("+91 90000 00091, 24/12/26") }.getOrDefault(false) }
    }

    /** The message came on 25 December at 8:02 AM and names only a day, which is read as midnight. */
    private fun paymentOn(day: Int) {
        val chat = company("i1", "Sample Bank", "VM-SAMPLE-T", CategoryId.MONEY)
        val paid = Detail.Transaction(rupees(450), false, "Corner Cafe", null, null, null, at(day, 0, 0), "food", null, Detail.Transaction.Status.PENDING)
        detail("i-1", OneChat(graph(), chat, listOf(companyMessage("i-1", chat, "Rs 450 to Corner Cafe on $day-12-26 is pending.", paid))))
        await("Corner Cafe")
        rule.onAllNodes(named("12:00 AM", true)).assertCountEquals(0)
    }

    @Test fun aPaymentOfTheSameDayShowsWhenTheMessageCame() {
        paymentOn(25)
        await("8:02 AM")
    }

    @Test fun aPaymentOfAnotherDayShowsTheWeekday() {
        paymentOn(23)
        await("23 Dec")
        await("Wed")
    }

    @Test fun aParcelIsMarkedAsDelivered() {
        val graph = detail("m6", spec = Moving)
        await("Copy", part = true)
        tap("Mark as delivered")
        rule.waitUntil(10_000) { now(graph.reminders.forMessage(MessageId("m6")))!!.done }
        awaitGone("6071", part = false)
        await("Not delivered yet")
    }

    @Test fun aParcelWithACodeHasACategoryToo() {
        val graph = detail("m6")
        await("Category")
        tap("Category", part = true)
        await("Groceries")
        tap("Groceries")
        rule.waitUntil(10_000) { now(graph.money.spendCategory(MessageId("m6"))) == "groceries" }
    }

    @Test fun codesCanDeleteThemselves() {
        val graph = detail("m1")
        await("Delete codes automatically")
        tap("Delete codes automatically", part = true)
        await("After 24 hours")
        tap("After 24 hours")
        rule.waitUntil(10_000) { graph.settings.settings.value.otp.autoDelete == OtpAutoDelete.ONE_DAY }
    }

    @Test fun thePnrIsCopiedWithoutSpaces() {
        detail("m7")
        await("Copy PNR")
        tap("Copy PNR")
        assertEquals("0000000123", clip())
    }

    @Test fun openingMarksTheMessageAsRead() {
        val graph = detail("m3")
        await("DMart")
        rule.waitUntil(10_000) { now(graph.messages.message(MessageId("m3")))!!.read }
    }

    @Test fun deleteGoesBackAndNeverSaysGone() {
        val graph = detail("m3")
        await("DMart")
        tap("Delete")
        rule.waitUntil(10_000) { now(graph.messages.message(MessageId("m3")))?.binnedAt != null }
        assertEquals(listOf("back"), opened)
        assertFalse(rule.onAllNodes(named("no longer here", true)).fetchSemanticsNodes().isNotEmpty())
    }

    @Test fun aMoveCanBeForGood() {
        val graph = detail("m3")
        await("DMart")
        tap("Move")
        await("Always for HDFC Bank")
        tap("Always for HDFC Bank", part = true)
        tap("Personal", part = true)
        rule.waitUntil(10_000) { now(graph.conversations.conversation(ConversationId("t3")))!!.category == CategoryId.PERSONAL }
        assertTrue(now(graph.categories.rules).any { it.target == CategoryId.PERSONAL })
    }

    @Test fun rowsLeadToTheOtherScreens() {
        detail("m3")
        await("Savings")
        tap("Savings", part = true)
        tap("Similar messages")
        assertEquals(listOf("money", "chat t3 m3"), opened)
    }

    @Test fun aParcelKeepsItsCategory() {
        val chat = company("i1", "Flipkart", "VM-SAMPLE-S", CategoryId.ORDERS)
        val parcel = Detail.Parcel("Headphones", "Flipkart", "TRK000000", Detail.Parcel.Stage.SHIPPED, at(27, 9, 0), null)
        val graph = detail("i-1", OneChat(graph(), chat, listOf(companyMessage("i-1", chat, "Your headphones are on the way.", parcel))))
        await("Headphones")
        tap("Shopping", part = true)
        await("Groceries")
        tap("Groceries")
        rule.waitUntil(10_000) { now(graph.money.spendCategory(MessageId("i-1"))) == "groceries" }
        await("Groceries")
        awaitGone("Food")
    }

    /** Only an alert that the app chose itself may be moved to a better time later. */
    @Test fun theAlertOfTheAppIsMarkedAsItsOwn() {
        val chat = company("i1", "Sample Shop", "VM-SAMPLE-S", CategoryId.ORDERS)
        val parcel = Detail.Parcel("Kettle", "Sample Shop", null, Detail.Parcel.Stage.SHIPPED, at(27, 9, 0), null)
        val base = graph()
        detail("i-1", OneChat(base, chat, listOf(companyMessage("i-1", chat, "Your kettle is on the way.", parcel))))
        await("Mark as delivered")
        tap("Mark as delivered")
        rule.waitUntil(10_000) { now(base.reminders.forMessage(MessageId("i-1"))) != null }
        assertTrue(now(base.reminders.forMessage(MessageId("i-1")))!!.alerts.single().automatic)
    }
}
