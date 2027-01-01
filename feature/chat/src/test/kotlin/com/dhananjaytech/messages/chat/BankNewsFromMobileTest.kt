package com.dhananjaytech.messages.chat

import com.dhananjaytech.messages.chat.text.isBankNewsFromMobile
import com.dhananjaytech.messages.design.theme.DesignSpec
import com.dhananjaytech.messages.intel.Detail
import com.dhananjaytech.messages.intel.MessageKind
import com.dhananjaytech.messages.intel.ScamReason
import com.dhananjaytech.messages.intel.Why
import com.dhananjaytech.messages.intel.WhyCode
import com.dhananjaytech.messages.model.CategoryId
import com.dhananjaytech.messages.model.Conversation
import com.dhananjaytech.messages.model.Message
import com.dhananjaytech.messages.model.Participant
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Rs 15,000 credited to A/c XX1234" from the mobile number of a stranger gets a caution, and nothing else does. Every number is invented. */
class BankNewsFromMobileTest : Stage() {
    private val caution = "A personal number, not a company sender ID"
    private fun from(address: String, saved: Boolean = false) = person("p1", if (saved) "Asha" else address, Participant(address, if (saved) "Asha" else null, isSavedContact = saved))
    private val stranger = from("+919000001234")
    private fun credit(ending: String? = "1234") = Detail.Transaction(rupees(15_000), true, null, ending, null, null, null, "other", null, teller = Detail.Transaction.Teller.OTHER)
    private fun news(chat: Conversation, detail: Detail? = credit()) = companyMessage("m1", chat, "Rs 15,000 credited to A/c XX1234 on 24-12-2026.", detail, MessageKind.TRANSACTION)

    @Test fun onlyAStrangersMobileNumber() {
        for (address in listOf("+919000001234", "919000001234", "09000001234", "90000 01234")) from(address).let { assertTrue(address, news(it).isBankNewsFromMobile(it)) }
        // A landline, a short number, a number abroad.
        for (address in listOf("+912200001234", "57575", "+14155550123")) from(address).let { assertFalse(address, news(it).isBankNewsFromMobile(it)) }
        from("+919000001234", saved = true).let { assertFalse(news(it).isBankNewsFromMobile(it)) }
        company("c1", "Sample Bank", "JD-SAMPLE-T", CategoryId.MONEY).let { assertFalse(news(it).isBankNewsFromMobile(it)) }
    }

    @Test fun onlyNewsAboutAnAccount() {
        assertFalse(news(stranger, credit(ending = null)).isBankNewsFromMobile(stranger))
        assertFalse(news(stranger, null).isBankNewsFromMobile(stranger))
        assertFalse(news(stranger).copy(outgoing = true).isBankNewsFromMobile(stranger))
        // The red warning says it already.
        val scam = news(stranger).let { it.copy(insight = it.insight!!.copy(scamReasons = listOf(ScamReason.PERSONAL_NUMBER_AS_COMPANY))) }
        assertFalse(scam.isBankNewsFromMobile(stranger))
    }

    private fun shot(name: String, spec: DesignSpec, message: Message = news(stranger)) {
        chat("p1", OneChat(graph(), stranger, listOf(message)), spec)
        await(caution)
        shoot(name)
    }
    @Test fun light() = shot("bank_news_mobile", Light)
    @Test fun dark() = shot("bank_news_mobile_dark", Dark)
    @Test fun big() = shot("bank_news_mobile_big", Big)

    @Test fun thePageOfTheMessageSaysItToo() {
        detail("m1", OneChat(graph(), stranger, listOf(news(stranger))))
        await(caution)
        shoot("bank_news_mobile_page")
    }

    @Test fun aTrustedSenderHasNoCaution() {
        val trusted = stranger.copy(why = listOf(Why(WhyCode.ALLOWED)))
        chat("p1", OneChat(graph(), trusted, listOf(news(trusted))))
        await("Rs 15,000 credited")
        assertFalse(caution in everything())
    }
}
