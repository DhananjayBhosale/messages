package com.dhananjaytech.messages.intel

import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What a payment, an order or an appointment is about: Health, Food and the others. All names and messages are invented. */
class SpendRulesTest {
    private val now = LocalDateTime.of(2026, 12, 25, 9, 32).atZone(ZoneId.of("Asia/Kolkata")).toInstant().toEpochMilli()
    private val intel = RuleIntel()

    @Test fun every_message_of_the_table_gets_its_category() {
        val rows = javaClass.getResourceAsStream("/intel/spending.txt")!!.bufferedReader().readLines().filter { it.isNotBlank() && it[0] != '#' }
        assertTrue(rows.size >= 60, "only ${rows.size}")
        val wrong = rows.mapNotNull { line ->
            val (kind, sender, want, body) = line.split('~', limit = 4)
            val got = intel.read(SmsInput(sender, body, now))
            val about = (got.detail as? Detail.Transaction)?.spendCategory ?: got.topic ?: "-"
            if (got.kind.name == kind && about == want) null else "${got.kind} $about, not $kind $want\n    $sender | $body"
        }
        assertEquals(0, wrong.size, "\n" + wrong.joinToString("\n"))
    }

    @Test fun the_name_of_a_payee_says_what_it_sells() = names(
        "Health" to "Sai Medical Store, City Hospital Canteen, Apollo, 1 MG, Dr Mehta, Dr. Rao, SAIHOSPITALPUNE, Ganesh Chemist & Druggist, Pristine Eyecare, Titan Hospital, Max Healthcare, Niva Bupa, Lotus Fitness, अस्पताल",
        "Food" to "School Canteen, Hotel Om Sai, Fitness Cafe, Uber Eats, Swiggy Limited, SWIGGYUPI, Barbeque Nation, HungerBox, Hotel Surya Veg, Sagar Restaurant and Bar, MCD, Burger Singh, Cafe near City School",
        "Travel" to "Hotel Taj, Hotel Residency Inn, OYO Rooms, Delhi Metro, DELHIMETRO, Sharma Travels, FASTag Recharge, City Bus Service, Blue Sky Airlines, Yatra",
        "Fuel" to "Hotel Om Petrol Pump, CITYPETROLPUMP, Shell Fuel Station, HP Petrol Pump",
        "Education" to "Sahyadri Medical College, Modern School Store, SAHYADRICOLLEGE, Bright Coaching, Chemistry Tuition, Vedantu, Institute of Design",
        "Bills" to "Metro Water, Torrent Power, City Electricity Board, Act, BSES Rajdhani, Hathway, FASTINTERNET, Delhi Jal Board, Credit Card Dues",
        "Groceries" to "BigBasket, Blinkit, Kirana Hospital Road, More Retail, Shree Supermarket, Zepto Marketplace",
        "Shopping" to "Flipkart Internet, Myntra, Laxmi Traders, Om Emporium, Woodland, Titan",
        "Entertainment" to "Netflix, JioSaavn, BookMyShow, Aha, District by Zomato",
        "SIP/Investment" to "Smallcase, Motilal Oswal, HDFC Securities, Zerodha",
        null to "Rohan Patil, Pristine Hospitality, Metropolitan Trading, Chemistry Lovers, Accidental Partners, Business Partners, Bundle of Joy, Aharon Works, Dr 500, Asha Boatwala, Current Works",
    )

    private fun names(vararg expected: Pair<String?, String>) {
        val wrong = expected.flatMap { (want, names) -> names.split(", ").map { want to it } }.filter { (want, name) -> SpendRules.ofName(name, Readers.data) != want }
        assertEquals(emptyList(), wrong.map { (want, name) -> "$name is ${SpendRules.ofName(name, Readers.data)}, not $want" })
    }

    @Test fun a_saved_contact_and_a_phone_number_get_no_topic() {
        val body = "Dear patient, your appointment with Dr. Rane is confirmed for 28 Dec 2026 at 5:15 PM at Sunrise Clinic."
        assertEquals("Health", intel.read(SmsInput("VM-SNRHSP-S", body, now)).topic)
        assertEquals(null, intel.read(SmsInput("+919000012345", body, now)).topic)
        assertEquals(null, intel.read(SmsInput("VM-SNRHSP-S", body, now, isSavedContact = true)).topic)
    }

    @Test fun the_topic_follows_the_model() {
        val input = SmsInput("VM-SNRHSP-S", "Dear patient, your appointment with Dr. Rane is confirmed for 28 Dec 2026 at 5:15 PM at Sunrise Clinic.", now)
        val offer = intel.read(input).copy(kind = MessageKind.OFFER, detail = null)
        assertEquals(null, SpendRules.again(input, offer).topic)
        assertEquals("Health", SpendRules.again(input, offer.copy(kind = MessageKind.SERVICE)).topic)
    }
}
