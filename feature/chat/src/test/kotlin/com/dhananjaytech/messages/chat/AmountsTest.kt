package com.dhananjaytech.messages.chat

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.hasText
import com.dhananjaytech.messages.design.theme.DesignSpec
import com.dhananjaytech.messages.intel.Detail
import com.dhananjaytech.messages.intel.MessageKind
import com.dhananjaytech.messages.intel.Money
import com.dhananjaytech.messages.model.CategoryId
import com.dhananjaytech.messages.model.Message
import com.dhananjaytech.messages.model.MoneyEntry
import com.dhananjaytech.messages.model.settings.MoneySettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config

private const val SMALL = "en-rIN-w320dp-h640dp-xhdpi"
private const val USUAL = "en-rIN-w360dp-h800dp-xhdpi"

/** A large amount is never cut, and "Hide amounts" also covers an amount without its currency. Every name and number is invented. */
class AmountsTest : Stage() {
    private val bank = company("i1", "Sample Bank", "JD-SAMPLE-S", CategoryId.MONEY)
    private val sum = Money(127_314_450)
    private val payment = companyMessage("p1", bank, "INR 12,73,144.50 paid to Corner Shop from A/c XX2468.", Detail.Transaction(sum, false, "Corner Shop", "2468", null, null, at(25, 9, 0), "groceries", null), MessageKind.TRANSACTION)
    private val bill = companyMessage("p2", bank, "Card bill of INR 12,73,144.50 is due on 28 Dec.", Detail.Bill("Sample Card", sum, null, at(28, 0, 0), "1470", "credit_card_bill"), MessageKind.BILL)

    private fun whole(name: String, message: Message, spec: DesignSpec) {
        val entry = MoneyEntry(message.id, bank.id, null, sum, false, "Corner Shop", message.at, "groceries").takeIf { message === payment }
        detail(message.id.value, OneChat(graph(), bank, listOf(message), entry), spec)
        await("₹12,73,144.50", part = false)
        shoot(name)
        val nodes = rule.onAllNodes(hasText("₹12,73,144.50"), useUnmergedTree = true).fetchSemanticsNodes()
        assertEquals(1, nodes.size)
        val out = mutableListOf<TextLayoutResult>()
        nodes.single().config[SemanticsActions.GetTextLayoutResult].action!!(out)
        val text = out.single()
        assertFalse("$name is cut", text.lineCount > 1 || text.isLineEllipsized(0) || text.getLineRight(0) - text.getLineLeft(0) > text.size.width + 0.5f)
        val places = nodes.single().boundsInRoot
        assertTrue("$name leaves the page", places.right <= rule.onAllNodes(androidx.compose.ui.test.isRoot()).fetchSemanticsNodes().first().size.width)
    }
    @Test @Config(qualifiers = SMALL) fun payment320() = whole("payment_long_320", payment, Light)
    @Test @Config(qualifiers = SMALL) fun payment320Big() = whole("payment_long_320_big", payment, Big)
    @Test @Config(qualifiers = USUAL) fun payment360() = whole("payment_long_360", payment, Light)
    @Test @Config(qualifiers = USUAL) fun payment360Big() = whole("payment_long_360_big", payment, Big)
    @Test @Config(qualifiers = SMALL) fun bill320() = whole("bill_long_320", bill, Light)
    @Test @Config(qualifiers = USUAL) fun bill360Big() = whole("bill_long_360_big", bill, Big)
    @Test @Config(qualifiers = SMALL) fun paidBill320() = whole("bill_paid_long_320", bill.copy(insight = bill.insight!!.copy(detail = (bill.insight!!.detail as Detail.Bill).copy(paid = true))), Light)

    private val hidden = Proto.copy(money = MoneySettings(hideAmounts = true))
    private val bare = companyMessage("b1", bank, "Avl bal in A/c XX2468 is 48,210.00 on 24-12-2026 at 16:12", Detail.Balance(rupees(48210), "2468", at(24, 16, 12)))
    private fun covered() = everything().let { all -> assertFalse("48,210" in all); assertTrue("XX2468" in all && "24-12-2026" in all && "16:12" in all) }

    @Test fun anAmountWithoutItsCurrencyIsHiddenInTheChat() {
        chat("i1", OneChat(graph(hidden), bank, listOf(bare)))
        await("XX2468")
        covered()
    }
    @Test fun andOnThePage() {
        detail("b1", OneChat(graph(hidden), bank, listOf(bare)))
        await("Original SMS")
        covered()
        tap("Balance, Amount hidden", part = true)
        await("is 48,210.00 on")
    }
}
