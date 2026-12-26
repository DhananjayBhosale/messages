package com.dhananjaytech.messages.data

import com.dhananjaytech.messages.intel.Detail
import com.dhananjaytech.messages.intel.Detail.Parcel.Stage
import com.dhananjaytech.messages.intel.MessageKind
import com.dhananjaytech.messages.intel.Money
import com.dhananjaytech.messages.intel.RuleIntel
import com.dhananjaytech.messages.model.MessageId
import com.dhananjaytech.messages.model.Reminder
import com.dhananjaytech.messages.model.ReminderFilter
import com.dhananjaytech.messages.model.ReminderKind
import com.dhananjaytech.messages.model.Repeat
import kotlinx.coroutines.flow.first
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The same messages give the same reminders, in whatever order they are read. */
class OrderTest : DataTest() {
    private class Text(val sender: String, val body: String, val at: Long)

    private val facts = HashMap<String, Pair<MessageKind, Detail>>()
    private fun day(day: Int, hour: Int = 0, minute: Int = 0, month: Int = 12, year: Int = 2026) =
        LocalDate.of(year, month, day).atTime(hour, minute).atZone(ZoneId.of("Asia/Kolkata")).toInstant().toEpochMilli()

    private fun says(sender: String, body: String, at: Long, detail: Detail): Text {
        facts[body] = when (detail) { is Detail.Trip -> MessageKind.TRAVEL; is Detail.Parcel -> MessageKind.ORDER; is Detail.Bill -> MessageKind.BILL; else -> MessageKind.APPOINTMENT } to detail
        intel.facts = facts::get
        return Text(sender, body, at)
    }
    private fun parcel(stage: Stage, item: String? = null, tracking: String? = null, code: String? = null) = Detail.Parcel(item, null, tracking, stage, null, code, dayOnly = true)
    private fun bill(rupees: Int?, due: Long? = null, ending: String? = null, minimum: Int? = null, paid: Boolean = false, by: String = "Airtel") =
        Detail.Bill(by, rupees?.let { Money(it * 100L) }, minimum?.let { Money(it * 100L) }, due, ending, "bills", paid)
    private fun train(status: String?, departs: Long? = null, number: String? = null, seats: List<String> = emptyList(), from: String? = null, dayOnly: Boolean = false) =
        Detail.Trip(Detail.Trip.Mode.TRAIN, number, null, from, from?.let { "Mumbai" }, departs, null, seats, "4512345678", status, dayOnly)
    private fun paid(body: String, at: Long) = Text("VM-HDFCBK-S", body, at)

    private suspend fun all() = data.reminders.reminders(ReminderFilter.ALL).first()
    private suspend fun body(id: MessageId?) = id?.let { data.messages.message(it).first()?.body }

    /** Everything a person sees of the reminders; ids are left out. */
    private suspend fun shown(): String = all().map { r ->
        listOf(r.title, r.kind, r.at, r.allDay, r.amount, r.minimumDue, r.note, r.done, r.doneAt, r.over, r.waitlist, r.alerts, r.detail, body(r.sourceMessageId), body(r.paidByMessageId), body(r.maybePaidByMessageId)).joinToString(" | ")
    }.sorted().joinToString("\n")

    private fun empty() { close(); context.deleteDatabase(dbName); phone.db.delete("sms", null, null); start() }

    /** Reads [texts] in many orders, and gives the reminders after the oldest-first one. */
    private suspend fun inEveryOrder(texts: List<Text>): List<Reminder> {
        clock.time = maxOf(NOW, texts.maxOf { it.at })
        val old = texts.sortedBy { it.at }
        suspend fun oneByOne(list: List<Text>): String { empty(); for (t in list) data.arrival(Ref(0, phone.sms(t.sender, t.body, t.at))); return shown() }
        val expected = oneByOne(old)
        empty()
        texts.forEach { phone.sms(it.sender, it.body, it.at) }
        data.syncer.sync()
        assertEquals(expected, shown(), "the first read")
        data.rebuildIndex()
        assertEquals(expected, shown(), "a rebuild")
        assertEquals(expected, oneByOne(old.reversed()), "newest first")
        for (seed in 1..6) assertEquals(expected, oneByOne(old.shuffled(Random(seed))), "mixed, $seed")
        assertEquals(expected, oneByOne(old))
        return all()
    }

    private val parcels by lazy {
        listOf(
            says("VM-DLVRY-S", "shoes sent", NOW - 5 * DAY, parcel(Stage.SHIPPED, "Shoes", "A1")),
            says("VM-DLVRY-S", "delivered", NOW - DAY, parcel(Stage.DELIVERED)),
            // Two on the way: the code and the end belong to the one that is still open.
            says("VM-MYNTRA-S", "lamp sent", NOW - 9 * DAY, parcel(Stage.SHIPPED, "Lamp", "B2")),
            says("VM-MYNTRA-S", "shirt sent", NOW - 6 * DAY, parcel(Stage.SHIPPED, "Shirt", "C3")),
            says("VM-MYNTRA-S", "one of them came", NOW - 5 * DAY, parcel(Stage.DELIVERED)),
            says("VM-MYNTRA-S", "lamp came", NOW - 4 * DAY, parcel(Stage.DELIVERED, tracking = "B2")),
            says("VM-MYNTRA-S", "code", NOW - 2 * DAY, parcel(Stage.OUT_FOR_DELIVERY, code = "4821")),
            // An end without a parcel.
            says("VM-SHOPX-S", "something came", NOW - 3 * DAY, parcel(Stage.DELIVERED)),
        )
    }

    @Test fun aDeliveredThatIsReadBeforeItsParcelIsNotLost() = test {
        val list = inEveryOrder(parcels)
        assertEquals(mapOf("Shoes" to true, "Lamp" to true, "Shirt" to false), list.associate { it.title to it.done })
        assertEquals("4821", (list.first { it.title == "Shirt" }.detail as Detail.Parcel).deliveryCode)
        assertEquals(NOW - DAY, list.first { it.title == "Shoes" }.doneAt)
    }

    private fun order(stage: Stage, order: String? = null, tracking: String? = null) = Detail.Parcel(null, null, tracking, stage, null, null, dayOnly = true, orderId = order, amount = order?.let { Money(49900) })

    /** The order number comes first, the courier's number later. One message has both, so it is one parcel; another order is another one. */
    @Test fun theNumberOfTheOrderAndOfTheCourierAreOneParcel() = test {
        val list = inEveryOrder(listOf(
            says("VM-SHOPX-S", "order 1", NOW - 6 * DAY, order(Stage.ORDERED, "OD1")),
            says("VM-SHOPX-S", "order 2", NOW - 5 * DAY, order(Stage.ORDERED, "OD2")),
            says("VM-SHOPX-S", "order 1 sent", NOW - 4 * DAY, order(Stage.SHIPPED, "OD1", "T1")),
            says("VM-SHOPX-S", "T1 came", NOW - DAY, order(Stage.DELIVERED, tracking = "T1")),
        ))
        assertEquals(mapOf<String?, Triple<String?, Money?, Boolean>>("OD1" to Triple("T1", Money(49900), true), "OD2" to Triple(null, Money(49900), false)), list.associate { r -> (r.detail as Detail.Parcel).let { it.orderId to Triple(it.trackingId, it.amount, r.done) } })
    }

    /** The courier's number, then the order number, and only then a message with both. */
    @Test fun aLaterMessageWithBothNumbersMakesThemOneParcel() = test {
        val apart = listOf(
            says("VM-SHOPX-S", "T1 sent", NOW - 6 * DAY, order(Stage.SHIPPED, tracking = "T1")),
            says("VM-SHOPX-S", "order 1 packed", NOW - 5 * DAY, order(Stage.ORDERED, "OD1")),
        )
        val both = says("VM-SHOPX-S", "order 1 is T1", NOW - 4 * DAY, order(Stage.SHIPPED, "OD1", "T1"))
        assertEquals(2, inEveryOrder(apart).size)
        val one = inEveryOrder(apart + both).single().detail as Detail.Parcel
        assertEquals("OD1" to "T1", one.orderId to one.trackingId)
        // What the user did with one of the two stays, whichever it was.
        for (mine in listOf("T1", "OD1")) for (what in listOf("done", "name", "gone")) {
            empty()
            for (t in apart) data.arrival(Ref(0, phone.sms(t.sender, t.body, t.at)))
            val old = all().single { r -> (r.detail as Detail.Parcel).let { it.trackingId ?: it.orderId } == mine }
            when (what) { "done" -> data.reminders.setDone(old.id, true); "name" -> data.reminders.save(old.copy(title = "Gift")); else -> data.reminders.delete(old.id) }
            data.arrival(Ref(0, phone.sms(both.sender, both.body, both.at)))
            if (what == "gone") { assertEquals(emptyList(), all(), mine); continue }
            val now = all().single()
            assertEquals(listOf(old.id, what == "done", if (what == "name") "Gift" else old.title), listOf(now.id, now.done, now.title), "$mine $what")
        }
    }

    /** One order in two boxes stays two parcels. */
    @Test fun twoCourierNumbersOfOneOrderAreTwoParcels() = test {
        val list = inEveryOrder(listOf(
            says("VM-SHOPX-S", "box 1", NOW - 6 * DAY, order(Stage.SHIPPED, "OD1", "T1")),
            says("VM-SHOPX-S", "box 2", NOW - 5 * DAY, order(Stage.SHIPPED, "OD1", "T2")),
        ))
        assertEquals(setOf<String?>("T1", "T2"), list.map { (it.detail as Detail.Parcel).trackingId }.toSet())
    }

    /** A detail is stored and read again as it was; a row from before the new fields still opens. */
    @Test fun ordersAndBalancesAreStored() {
        for (d in listOf(order(Stage.SHIPPED, "OD1", "T1"), Detail.Balance(Money(511050), "4821", NOW), Detail.Balance(Money(100, "USD"), null))) assertEquals(d, detailOf(detailText(d)))
        assertEquals(order(Stage.SHIPPED, tracking = "T1"), detailOf("{\"type\":\"parcel\",\"tracking\":\"T1\",\"stage\":\"SHIPPED\",\"day\":true}"))
    }

    /**
     * Shops that use a number or a name twice, have many parcels on the way, and often do not say which one came. [seed]
     * makes the store; the times go over the whole 120 days.
     */
    private fun shops(seed: Int): List<Text> {
        val random = Random(seed)
        return (0 until 3).flatMap { shop ->
            (0 until 40).map { i ->
                val tracking = "T${random.nextInt(7)}".takeIf { random.nextInt(3) > 0 }
                val order = "OD${random.nextInt(5)}".takeIf { random.nextInt(4) == 0 }
                val item = listOf("Shoes", "Lamp", "Shirt")[random.nextInt(3)].takeIf { random.nextInt(4) == 0 }
                val stage = Stage.entries[random.nextInt(Stage.entries.size)]
                val at = NOW - random.nextLong(118 * DAY / MIN) * MIN
                says("VM-SHOP${"ABC"[shop]}-S", "$seed $shop $i", at, Detail.Parcel(item, null, tracking, stage, (at + 3 * DAY).takeIf { random.nextBoolean() }, "4821".takeIf { random.nextInt(9) == 0 }, dayOnly = true, orderId = order))
            }
        }
    }

    /** Everything about the parcels, with the ids. */
    private suspend fun exact() = all().map { r -> listOf(r.id.value, r.title, r.at, r.allDay, r.done, r.doneAt, r.over, r.snoozedUntil, r.edited, r.doneByHand, r.detail, body(r.sourceMessageId)).joinToString(" | ") }.sorted().joinToString("\n")
    private fun put(list: List<Text>) = list.mapTo(ArrayList()) { phone.sms(it.sender, it.body, it.at) }

    /** The same messages are the same parcels, with the same ids: read at once, one by one, in parts, and after some left the phone and came back. */
    @Test fun parcelsDoNotDependOnTheOrderOfReading() = test(seconds = 300) {
        for (seed in 1..3) {
            val texts = shops(seed)
            empty()
            val ids = put(texts)
            data.syncer.sync()
            val expected = exact()
            assertTrue(all().size > 20 && all().any { it.done })
            data.rebuildIndex()
            assertEquals(expected, exact(), "$seed: a rebuild")
            for (round in 1..2) {
                val gone = texts.indices.shuffled(Random(seed * 10 + round)).take(texts.size / round / 2)
                gone.forEach { phone.remove(ids[it]) }
                data.syncer.sync()
                // They come back in two parts, as a restore writes them.
                for (part in gone.chunked(gone.size / 2 + 1)) { put(part.map { texts[it] }).forEachIndexed { i, id -> ids[part[i]] = id }; data.syncer.sync() }
                assertEquals(expected, exact(), "$seed: away and back, $round")
            }
            for (round in 1..2) {
                empty()
                for (t in texts.shuffled(Random(seed * 100 + round))) data.arrival(Ref(0, phone.sms(t.sender, t.body, t.at)))
                assertEquals(expected, exact(), "$seed: one by one, $round")
            }
        }
    }

    /** What the user did stays with its parcel, whatever is read after it and in whatever order. */
    @Test fun whatTheUserDidWithAParcelStaysInEveryOrder() = test(seconds = 300) {
        for (seed in 1..3) {
            val texts = shops(seed)
            val (first, later) = texts.shuffled(Random(seed)).chunked(texts.size / 2)
            var expected: String? = null
            for (round in 1..4) {
                empty()
                val ids = put(first)
                data.syncer.sync()
                val (done, open, time, gone, later1) = all().sortedBy { it.id.value }.let { list -> listOf(list.first { !it.done || it.over }, list.first { it.done && !it.over }, list[5], list[9], list[12]) }
                val chosen = NOW + 40 * DAY + 7 * MIN
                data.reminders.setDone(done.id, true)
                data.reminders.setDone(open.id, false)
                data.reminders.save(data.reminders.reminder(time.id).first()!!.copy(at = chosen, allDay = false, title = "Mine"))
                data.reminders.snooze(later1.id, NOW + DAY)
                data.reminders.delete(gone.id)
                val goneBody = body(gone.sourceMessageId)
                fun check(text: String, list: List<Reminder>) {
                    val now = list.associateBy { it.id }
                    assertEquals(listOf(true, false), listOf(now.getValue(done.id).done, now.getValue(open.id).let { it.done && !it.over }), text)
                    assertEquals(chosen to "Mine", now.getValue(time.id).let { it.at to it.title }, text)
                    assertEquals(NOW + DAY, now.getValue(later1.id).snoozedUntil, text)
                    assertNull(now[gone.id], text)
                }
                check("$seed at once", all())
                when (round) {
                    1 -> { put(later); data.syncer.sync() }
                    2 -> { ids.shuffled(Random(seed)).take(20).forEach { phone.remove(it) }; data.syncer.sync(); put(later); data.syncer.sync(); put(first); data.syncer.sync() }
                    else -> for (t in later.shuffled(Random(seed * 100 + round))) data.arrival(Ref(0, phone.sms(t.sender, t.body, t.at)))
                }
                check("$seed, round $round", all())
                assertTrue(data.reminders.forMessage(all().first().sourceMessageId!!).first() != null && goneBody != null)
                if (expected == null) expected = exact() else assertEquals(expected, exact(), "$seed, round $round")
                data.rebuildIndex()
                assertEquals(expected, exact(), "$seed, round $round: a rebuild")
            }
        }
    }

    /** The backup is read before the messages: the parcel that the user changed must not be written over by its own first message. */
    @Test fun aParcelFromABackupIsNotReplaced() = test {
        val texts = listOf(says("VM-DLVRY-S", "T1 sent", NOW - 5 * DAY, parcel(Stage.SHIPPED, tracking = "T1")), says("VM-DLVRY-S", "T1 today", NOW - DAY, parcel(Stage.OUT_FOR_DELIVERY, tracking = "T1")))
        put(texts); data.syncer.sync()
        data.reminders.save(all().single().copy(title = "Mine"))
        val kept = data.reminders.ofUser().single().first
        empty()
        data.reminders.keep(kept, null, null)
        for (t in texts) { data.arrival(Ref(0, phone.sms(t.sender, t.body, t.at))); assertEquals(listOf(1, 1), all().partition { it.title == "Mine" }.toList().map { it.size }) }
        assertEquals(2, all().size)
        assertEquals(kept.id, all().single { it.title == "Mine" }.id)
    }

    private val bills by lazy {
        listOf(
            // One bill, with and without its date.
            says("VM-AIRTEL-S", "airtel 799", NOW - 12 * DAY, bill(799)),
            says("VM-AIRTEL-S", "airtel 799 by 28", NOW - 9 * DAY, bill(799, day(28, 9))),
            says("VM-AIRTEL-S", "airtel 799 again", NOW - DAY, bill(799)),
            // Two accounts, the same amount.
            says("VM-WATER-S", "water 1111", NOW - 9 * DAY, bill(500, day(27, 9), "1111", by = "Water")),
            says("VM-WATER-S", "water 2222", NOW - 8 * DAY, bill(500, day(29, 9), "2222", by = "Water")),
            says("VM-WATER-S", "water 2222 again", NOW - 2 * DAY, bill(500, ending = "2222", by = "Water")),
            says("VM-WATER-S", "water which", NOW - 2 * DAY + MIN, bill(500, by = "Water")),
        )
    }

    @Test fun aBillWithAndWithoutItsDateIsOneBill() = test {
        val list = inEveryOrder(bills)
        assertEquals(listOf(Triple("Water", day(27, 9), "1111"), Triple("Airtel", day(28, 9), null), Triple("Water", day(29, 9), "2222")), list.sortedBy { it.at }.map { Triple(it.title, it.at, it.note) })
        assertEquals("airtel 799 again", body(list.first { it.title == "Airtel" }.sourceMessageId))
    }

    @Test fun anotherAmountOrAnotherMonthStaysItsOwnBill() = test {
        val list = inEveryOrder(
            listOf(
                says("VM-AIRTEL-S", "799 by 28", NOW - 9 * DAY, bill(799, day(28, 9))),
                says("VM-AIRTEL-S", "broadband 1178", NOW - 8 * DAY, bill(1178)),
                says("VM-WATER-S", "water in October", NOW - 70 * DAY, bill(500, by = "Water")),
                says("VM-WATER-S", "water by 28", NOW - 2 * DAY, bill(500, day(28, 9), by = "Water")),
            ),
        )
        assertEquals(4, list.size)
    }

    /** The payment lies between the two: it was for the bill of the month before, and the new one must not count as paid. */
    @Test fun aPaymentForTheLastBillDoesNotPayTheNextOne() = test {
        val list = inEveryOrder(
            listOf(
                says("VM-AIRTEL-S", "november", NOW - 25 * DAY, bill(799)),
                paid("Rs.799 debited XX1234 to Airtel", NOW - 20 * DAY),
                says("VM-AIRTEL-S", "december by 28", NOW - 10 * DAY, bill(799, day(28, 9))),
            ),
        )
        assertEquals(listOf(null to true, day(28, 9) to false), list.sortedBy { it.at ?: 0 }.map { it.at to it.done })
    }

    private val payments by lazy {
        listOf(
            // Paid with the minimum: the amount of the payment is not the amount of the bill.
            says("VM-ICICIB-S", "card statement", NOW - 10 * DAY, bill(20_000, day(30, 9), "7777", minimum = 1_000, by = "ICICI")),
            paid("Rs.1,000 debited XX1234 to ICICI", NOW - 3 * DAY),
            // The biller itself says that it is paid, and still sends a reminder later.
            says("VM-AIRTEL-S", "799 by 28", NOW - 9 * DAY, bill(799, day(28, 9))),
            says("VM-AIRTEL-S", "thank you", NOW - 4 * DAY, bill(799, paid = true)),
            says("VM-AIRTEL-S", "799 by 28, if not paid", NOW - 2 * DAY, bill(799, day(28, 9))),
            // Two months of one biller, two payments.
            says("VM-WATER-S", "water november", NOW - 40 * DAY, bill(500, day(28, 9, month = 11), by = "Water")),
            paid("Rs.500 debited XX1234 to Water", NOW - 30 * DAY),
            says("VM-WATER-S", "water december", NOW - 10 * DAY, bill(500, day(28, 9), by = "Water")),
            paid("Rs.500 debited XX5555 to Water", NOW - DAY),
            // The same amount to somebody else is only a question.
            says("VM-GASCO-S", "gas", NOW - 6 * DAY, bill(640, day(29, 9), by = "Gas")),
            paid("Rs.640 debited XX1234 to Ravi", NOW - 5 * DAY),
        )
    }

    @Test fun aPaymentThatIsReadBeforeItsBillPaysIt() = test {
        val list = inEveryOrder(payments)
        assertEquals(listOf("Water", "Airtel", "Water", "Gas", "ICICI"), list.sortedBy { it.at }.map { it.title })
        assertEquals(
            listOf("Rs.500 debited XX1234 to Water", "thank you", "Rs.500 debited XX5555 to Water", null, "Rs.1,000 debited XX1234 to ICICI"),
            list.sortedBy { it.at }.map { body(it.paidByMessageId) },
        )
        assertEquals("Rs.640 debited XX1234 to Ravi", body(list.first { it.title == "Gas" }.maybePaidByMessageId))
    }

    /** Two bills of one biller with the same sum. One payment fits both, so the app asks, first about the older one. */
    @Test fun aPaymentThatFitsTwoBillsIsAQuestion() = test {
        val texts = listOf(
            says("VM-AIRTEL-S", "599 by 10", NOW - 30 * DAY, bill(599, day(10, 9))),
            says("VM-AIRTEL-S", "599 by 28", NOW - 10 * DAY, bill(599, day(28, 9))),
            paid("Rs.599 debited XX1234 to Airtel", NOW - 8 * DAY),
        )
        suspend fun check(list: List<Reminder>, vararg asked: String?) {
            assertEquals(listOf(false, false), list.map { it.done })
            assertEquals(asked.toList(), list.sortedBy { it.at }.map { body(it.maybePaidByMessageId) })
        }
        check(inEveryOrder(texts), "Rs.599 debited XX1234 to Airtel", null)
        check(inEveryOrder(texts + paid("Rs.599 debited XX5555 to Airtel", NOW - DAY)), "Rs.599 debited XX1234 to Airtel", "Rs.599 debited XX5555 to Airtel")
        // The older one can no longer be meant: exactly one is left.
        clock.time = NOW + 6 * DAY
        data.arrival(Ref(0, phone.sms("VM-HDFCBK-S", "Rs.599 debited XX7777 to Airtel", clock.time)))
        assertEquals(listOf(false, true), all().sortedBy { it.at }.map { it.done })
    }

    /** The number of the account says which bill it is, whatever the dates say. */
    @Test fun theNumberOfTheAccountDecidesBeforeTheDate() = test {
        val water = listOf(
            says("VM-WATER-S", "water 1111", NOW - 9 * DAY, bill(500, day(27, 9), "1111", by = "Water")),
            says("VM-WATER-S", "water 2222", NOW - 8 * DAY, bill(500, day(29, 9), "2222", by = "Water")),
        )
        suspend fun paid(list: List<Reminder>) = list.associate { it.note to it.done }
        val second = mapOf<String?, Boolean>("1111" to false, "2222" to true)
        assertEquals(second, paid(inEveryOrder(water + paid("Rs.500 debited XX1234 to Water for consumer 90002222", NOW - DAY))))
        assertEquals(second, paid(inEveryOrder(water + says("VM-WATER-S", "thanks 2222", NOW - DAY, bill(500, ending = "2222", paid = true, by = "Water")))))
        val asked = inEveryOrder(water + says("VM-WATER-S", "thanks", NOW - DAY, bill(500, paid = true, by = "Water")))
        assertEquals(mapOf<String?, String?>("1111" to "thanks", "2222" to null), asked.associate { it.note to body(it.maybePaidByMessageId) })
    }

    /** The bank, a wallet and the biller write about one payment. After the user's answer the other bill must not count as paid. */
    @Test fun threeMessagesAboutOnePaymentAreOnePayment() = test {
        val list = inEveryOrder(
            listOf(
                says("VM-AIRTEL-S", "599 by 20", NOW - 30 * DAY, bill(599, day(20, 9))),
                says("VM-AIRTEL-S", "599 by 28", NOW - 10 * DAY, bill(599, day(28, 9))),
                paid("Rs.599 debited XX1234 to Airtel", NOW - 3 * DAY),
                Text("VM-PAYTMB-S", "Rs.599 debited to Airtel", NOW - 3 * DAY + MIN),
                says("VM-AIRTEL-S", "thanks", NOW - 2 * DAY, bill(599, paid = true)),
            ),
        ).sortedBy { it.at }
        assertEquals(listOf("Rs.599 debited XX1234 to Airtel", null), list.map { body(it.maybePaidByMessageId) })
        data.reminders.setDone(list.first().id, true)
        data.rebuildIndex()
        assertEquals(listOf(true, false), all().sortedBy { it.at }.map { it.done })
        assertNull(all().single { !it.done }.maybePaidByMessageId)
    }

    @Test fun aThankYouThatFitsTwoBillsIsAQuestion() = test {
        val list = inEveryOrder(
            listOf(
                says("VM-AIRTEL-S", "599 by 10", NOW - 30 * DAY, bill(599, day(10, 9))),
                says("VM-AIRTEL-S", "599 by 28", NOW - 10 * DAY, bill(599, day(28, 9))),
                says("VM-AIRTEL-S", "thanks", NOW - 8 * DAY, bill(599, paid = true)),
            ),
        )
        assertEquals(listOf("thanks", null), list.sortedBy { it.at }.map { body(it.maybePaidByMessageId) })
        assertTrue(list.none { it.done })
    }

    private val trips by lazy {
        listOf(
            says("VM-IRCTCI-S", "waiting 24", NOW - 6 * DAY, train("Waitlist 24", day(27, 7, 15), "12124", from = "Pune")),
            says("VM-IRCTCI-S", "waiting 3", NOW - 4 * DAY, train("Waitlist 3")),
            says("AD-IRCTCI-S", "another train", NOW - 3 * DAY, train("Confirmed", day(27, 9), "22106", from = "Dadar")),
            says("VM-IRCTCI-S", "seat", NOW - DAY, train("Confirmed", day(27), seats = listOf("C2 41"), dayOnly = true)),
        )
    }

    @Test fun aTicketIsTheSameInEveryOrder() = test {
        val trip = inEveryOrder(trips).single()
        assertEquals(train("Confirmed", day(27, 9), "22106", listOf("C2 41"), "Dadar"), trip.detail)
        assertEquals(listOf(24, 3), trip.waitlist)
    }

    private val events by lazy {
        listOf(
            says("VM-CLINIC-S", "doctor on 28", NOW - 3 * DAY, Detail.Event("Dr Rao", "Clinic", day(28, 9), emptyList(), null, dayOnly = true)),
            says("VM-CLINIC-S", "doctor on 28 at 17", NOW - 2 * DAY, Detail.Event("Dr Rao", null, day(28, 17), emptyList(), null)),
            says("VM-CLINIC-S", "doctor, do not forget", NOW - DAY, Detail.Event("Dr Rao", null, day(28, 9), emptyList(), null, dayOnly = true)),
            says("VM-SALON-S", "salon on 30", NOW - DAY, Detail.Event("Salon visit", null, day(30, 9), emptyList(), null, dayOnly = true)),
            says("VM-SALON-S", "salon, some day", NOW - DAY + MIN, Detail.Event("Salon visit", null, null, emptyList(), null, dayOnly = true)),
        )
    }

    @Test fun anEventWithoutATimeIsAWholeDay() = test {
        val list = inEveryOrder(events).sortedBy { it.at }
        assertEquals(listOf(Triple("Dr Rao", day(28, 17), false), Triple("Salon visit", day(30, 9), true)), list.map { Triple(it.title, it.at, it.allDay) })
        assertTrue(data.reminders.alertsBetween(day(30), day(31)).isNotEmpty())
    }

    /** "Confirmed at 5:30 PM" names no day: the day that another message of the same booking names counts, whichever came first. */
    @Test fun aNamedDayWinsOverAGuessedOne() = test {
        fun visit(text: String, at: Long, time: Long, guessed: Boolean) =
            says("VM-CLINIC-S", text, at, Detail.Event("Dr Rao", null, time, emptyList(), "B77", dayOnly = !guessed, dayGuessed = guessed))
        val visits = listOf(visit("B77 at 18", NOW - 3 * DAY, day(23, 18), true), visit("B77 on 28", NOW - 2 * DAY, day(28, 9), false), visit("B77 at 17:30", NOW - DAY, day(25, 17, 30), true))
        val reminder = inEveryOrder(visits).single()
        assertEquals(day(28, 17, 30) to false, reminder.at to reminder.allDay)
        assertEquals(false, (reminder.detail as Detail.Event).dayGuessed)
    }

    /** Everything at once. */
    @Test fun allKindsTogether() = test(seconds = 120) { assertEquals(3 + 5 + 1 + 2, inEveryOrder(parcels + payments + trips + events).size) }

    /** The real engine, not the one with fixed sentences. */
    @Test fun theRealEngineGivesAWholeDayOnlyForASureDate() = test {
        close(); start(RuleIntel())
        suspend fun read(text: String): Reminder? {
            val m = data.arrival(Ref(0, phone.sms("AD-APOLLO-S", text, NOW)))!!.message
            return data.reminders.forMessage(m.id).first()
        }
        val whole = read("Your appointment with Dr Rao is confirmed for 28 Dec 2026. Apollo Clinic")!!
        assertEquals(ReminderKind.DOCTOR to true, whole.kind to whole.allDay)
        assertEquals(LocalDate.of(2026, 12, 28), java.time.Instant.ofEpochMilli(whole.at!!).atZone(ZoneId.of(clock.zone)).toLocalDate())
        assertNull(read("Your appointment with Dr Mehta is confirmed. Apollo Clinic"))
    }

    // ---- What the user did stays

    @Test fun whatTheUserChangedStaysWhenTheDateComesLater() = test {
        val first = says("VM-AIRTEL-S", "airtel 799", NOW - 3 * DAY, bill(799))
        val second = says("VM-AIRTEL-S", "airtel 799 by 28", NOW, bill(799, day(28, 9)))
        data.arrival(Ref(0, phone.sms(first.sender, first.body, first.at)))
        data.reminders.save(all().single().copy(title = "Phone", repeat = Repeat.MONTHLY))
        val id = all().single().id
        data.arrival(Ref(0, phone.sms(second.sender, second.body, second.at)))
        assertEquals(listOf(id, "Phone", day(28, 9), Repeat.MONTHLY), all().single().let { listOf(it.id, it.title, it.at, it.repeat) })
        data.reminders.delete(id)
        data.rebuildIndex()
        assertTrue(all().isEmpty(), "a removed reminder must not come back")
    }

    @Test fun aParcelThatTheUserClosedTakesNoLaterMessage() = test {
        for (t in parcels.filter { it.body in setOf("lamp sent", "shirt sent") }) data.arrival(Ref(0, phone.sms(t.sender, t.body, t.at)))
        data.reminders.setDone(all().single { it.title == "Lamp" }.id, true)
        clock.time += MIN
        says("VM-MYNTRA-S", "came", clock.time, parcel(Stage.DELIVERED)).let { data.arrival(Ref(0, phone.sms(it.sender, it.body, it.at))) }
        assertTrue(all().all { it.done })
        assertEquals(Stage.SHIPPED, (all().single { it.title == "Lamp" }.detail as Detail.Parcel).stage)
    }

    /** The same thing bought twice, without a number. The older message is read after the user changed the newer parcel. */
    @Test fun anOldParcelDoesNotJoinAMuchNewerOne() = test {
        suspend fun read(t: Text) = data.arrival(Ref(0, phone.sms(t.sender, t.body, t.at)))
        read(says("VM-DLVRY-S", "shoes in December", NOW - 5 * DAY, parcel(Stage.SHIPPED, "Shoes")))
        data.reminders.save(all().single().copy(title = "Birthday"))
        read(says("VM-DLVRY-S", "shoes in October", NOW - 60 * DAY, parcel(Stage.SHIPPED, "Shoes")))
        assertEquals(setOf("Birthday", "Shoes"), all().map { it.title }.toSet())
        // Ten days before is still the same parcel.
        read(says("VM-DLVRY-S", "shoes packed", NOW - 15 * DAY, parcel(Stage.SHIPPED, "Shoes")))
        assertEquals(2, all().size)
    }

    /** The message left the phone. What it said stays. */
    @Test fun aReminderOutlivesItsMessages() = test {
        val ids = (parcels.take(1) + payments.filter { it.sender == "VM-AIRTEL-S" }.take(2)).map { phone.sms(it.sender, it.body, it.at) }
        data.syncer.sync()
        assertEquals(setOf("Shoes" to false, "Airtel" to true), all().map { it.title to it.done }.toSet())
        ids.forEach { phone.remove(it) }
        data.syncer.sync()
        assertEquals(0, total())
        data.arrival(Ref(0, phone.sms("VM-DLVRY-S", "delivered", NOW - DAY).also { parcels }))
        data.arrival(Ref(0, phone.sms("VM-AIRTEL-S", "799 by 28, if not paid", NOW)))
        assertEquals(setOf("Shoes" to true, "Airtel" to true), all().map { it.title to it.done }.toSet())
    }
}
