package com.dhananjaytech.messages.intel

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Business RCS that another app left in Android's store. The names, ids and texts are invented, except for names of known companies. */
class RcsAddressTest {
    private val intel = RuleIntel()
    private fun read(sender: String, body: String = "Hello") = intel.analyze(SmsInput(sender, body, 1_798_171_860_000L))
    private val shop = "shopdemo_a1b2c3d4_agent@rbm.goog"

    @Test fun the_name_is_readable() {
        val want = mapOf(
            shop to "Shopdemo", "growing-tree-bank_3fd31zjb_agent@rbm.goog" to "Growing Tree Bank", "green_grocer_qwertyui_agent@rbm.goog" to "Green Grocer",
            "SHOPDEMO_A1B2C3D4_AGENT@RBM.GOOG" to "Shopdemo", "plainname@rbm.goog" to "Plainname", "@rbm.goog" to null,
        )
        for ((address, name) in want) assertEquals(name, read(address).sender.name, address)
    }

    @Test fun a_known_company_is_found_by_its_whole_name_only() {
        assertEquals("Myntra", read("myntra_a1b2c3d4_agent@rbm.goog").sender.brand)
        assertEquals("Swiggy", read("swiggy_offers_a1b2c3d4_agent@rbm.goog").sender.brand)
        assertEquals(read("VM-MYNTRA-S").sender.groupKey, read("myntra_a1b2c3d4_agent@rbm.goog").sender.groupKey)
        for (name in listOf("myntra-lucky-draw", "myntraa", "mymyntra")) assertNull(read("${name}_a1b2c3d4_agent@rbm.goog").sender.brand, name)
    }

    /** Fraud likes to claim to be a bank, and here only the business itself says who it is. */
    @Test fun a_bank_is_never_taken_from_the_name() {
        for (name in listOf("hdfcbank", "hdfc-bank", "hdfc", "hdfcbk")) read("${name}_a1b2c3d4_agent@rbm.goog").sender.let {
            assertNull(it.brand, name)
            assertNotEquals(read("VM-HDFCBK-S").sender.groupKey, it.groupKey)
        }
    }

    @Test fun two_unknown_businesses_with_one_name_stay_apart() =
        assertNotEquals(read(shop).sender.groupKey, read("shopdemo_z9y8x7w6_agent@rbm.goog").sender.groupKey)

    @Test fun it_is_no_phone_number() = assertFalse(read(shop).sender.isPhoneNumber)

    @Test fun an_honest_offer_is_no_spam() {
        val body = "Weekend sale\nFlat 50% off on shoes. Use code SHOE50 till Sunday. Shop now\nhttps://shopdemo.example/x"
        assertEquals(MessageKind.OFFER, read(shop, body).kind)
    }

    /** From a sender that nobody checked, each of these is spam or fraud. */
    @Test fun a_checked_business_may_write_about_loans_and_accounts() {
        for (body in listOf(
            "Your personal loan offer is ready. Get up to Rs 2,00,000 at low interest. Apply now: https://shopdemo.example/loan",
            "Pre-approved loan of Rs 50,000 for you. No paperwork. Apply today https://shopdemo.example/l",
            "Your account will be blocked if you do not recharge today. Recharge now https://shopdemo.example/r",
            "Complete your KYC to go on using your ShopDemo wallet. Open the app or visit https://shopdemo.example/kyc",
        )) {
            assertTrue(read(shop, body).kind !in setOf(MessageKind.SPAM, MessageKind.SCAM), body)
            assertTrue(read("SHOPDEMO", body).kind in setOf(MessageKind.SPAM, MessageKind.SCAM), body)
        }
    }

    @Test fun fraud_is_still_found() {
        for (body in listOf(
            "Dear customer, your HDFC Bank account will be blocked today. Update your KYC now: http://hdfc-kyc-update.xyz/login and share the OTP",
            "Congratulations! You won Rs 25,00,000 in the lucky draw. Send your card number and CVV to claim: http://bit.ly/claim-now",
        )) for (sender in listOf(shop, "hdfcbank_a1b2c3d4_agent@rbm.goog")) assertEquals(MessageKind.SCAM, read(sender, body).kind, "$sender $body")
    }

    /** The id is random: a zero after a letter says nothing about the sender. */
    @Test fun the_id_is_no_lookalike() {
        val body = "Your account needs an update today, or it will be blocked: https://shopdemo.example/x"
        assertEquals(read(shop, body).scamReasons, read("shopdemo_a0b0c0d0_agent@rbm.goog", body).scamReasons)
        assertTrue(ScamReason.LOOKALIKE_SENDER !in read("shopdemo_a0b0c0d0_agent@rbm.goog", body).scamReasons)
    }
}
