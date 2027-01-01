package com.dhananjaytech.messages.data

import com.dhananjaytech.messages.data.index.RailAnswer
import com.dhananjaytech.messages.intel.Detail
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What the railway answers about a PNR. The answers are invented: nobody has seen a real one of 139 yet. */
class RailAnswerTest {
    private val head = "PNR 2400000123 Train 12124 DOJ 27/12/2026 "

    private fun trip(status: String? = "engine", seats: List<String> = listOf("X1 1")) =
        Detail.Trip(Detail.Trip.Mode.TRAIN, "12124", null, "Pune", "CSMT Cls", null, null, seats, "2400000123", status)
    private fun read(body: String) = RailAnswer.read(body)?.on(trip())
    private fun status(body: String) = assertNotNull(read(body), body).status

    @Test fun onlyTheStatusOfNowCounts() {
        for ((body, now) in listOf(
            "Booking Status: GNWL/24 Current Status: GNWL/12 Charting Status: Chart Not Prepared" to "Waitlist 12",
            "Current Status: WL 12, CHART NOT PREPARED. Booking Status: WL 24" to "Waitlist 12",
            "Booking Status: RAC 5 Current Status: CNF/C2/41 Charting Status: Chart Prepared" to "Confirmed",
            "Booking RAC 5, Current CNF, Chart Not Prepared" to "Confirmed",
            "Booking Status: RLWL 7 Current Status: RAC 12" to "RAC 12",
            "Booking Status: CNF/B2/34 Current Status: CAN" to "Cancelled",
            "P1-CNF P2-CNF Chart Prepared" to "Confirmed",
            "Passenger 1: PQWL/9 Chart not prepared" to "Waitlist 9",
            "P1-W/L 24 Chart Not Prepared" to "Waitlist 24",
            "Status: Waiting List 3. Chart not prepared" to "Waitlist 3",
        )) assertEquals(now, status(head + body), body)
    }

    /** One of them is the booking, or one passenger has a seat and another has none. */
    @Test fun whatCanBeReadInTwoWaysSaysNothing() {
        for (body in listOf(
            "P1-W/L 24,RAC 12 Chart Not Prepared",
            "P1-W/L 24,CNF P2-W/L 25,CNF Chart Not Prepared",
            "Booking Status: CNF RAC 4 Current Status: CNF, WL 2",
            "Booking Status: WL 24. Chart not prepared",
            "Booking Status: WL 24 Current Status: NR",
            "Current Status: Can/Mod",
            "Your ticket is not confirmed. Chart prepared",
        )) read(head + body)!!.let { assertNull(it.status, body); assertTrue(it.seats.isEmpty(), body) }
        // The same word for all, but not the same place.
        assertEquals("Waitlist", status(head + "P1-W/L 24,W/L 12 P2-W/L 25,W/L 13 Chart Not Prepared"))
        assertEquals("RAC", status(head + "Current Status: RAC 4, RAC 5"))
    }

    /** Every named passenger must have a clear status, and all of them the same one. */
    @Test fun oneUnclearPassengerMakesItUnclear() {
        for (body in listOf(
            "P1-CNF/B2/34 P2-NR Chart Prepared",
            "P1-CNF/B2/34 P2 NR Chart Prepared",
            "P1-CNF P2-CNF P3-NR Chart Prepared",
            "P1-CNF P2-WL 4 P3-CNF Chart Not Prepared",
            "P1-CNF P2-RAC 4 P3-WL 1 P4-CNF Chart Not Prepared",
            "P1-CNF P2-CNF P3-CAN Chart Prepared",
            "P1-CNF P2-CNF P3-NOT CNF Chart Prepared",
            "P1-CNF P2- P3-CNF Chart Prepared",
            "P1-CNF P2-C2,41 Chart Prepared",
            "P1-CNF/B2/34 P2-REGRET P3-CNF/B2/35 Chart Prepared",
            "P1-CNF P2-CNF but P3 waits. Chart Prepared",
            "P1-P3 CNF Chart Prepared",
            "Passenger 1: Current Status: CNF Passenger 2: NR",
            "Passenger 1: Booking Status: WL 4 Current Status: CNF Passenger 2: Booking Status: WL 5 Current Status: WL 1",
            "Passenger 1: Booking Status: CNF Current Status: CNF Passenger 2: Booking Status: CNF",
            "Current Status: P1-CNF P2-NR",
            "Current Status: P1-CNF P2-RAC 2 P3-CNF",
            "Current Status: CNF/B2/34 Current Status: NR",
            "P1-CNF P2-\u092a\u094d\u0930\u0924\u0940\u0915\u094d\u0937\u093e Chart Prepared",
        )) read(head + body)!!.let { assertNull(it.status, body); assertTrue(it.seats.isEmpty(), body) }
        for ((body, now) in listOf(
            "P1-CNF P2-CNF P3-CNF Chart Prepared" to "Confirmed",
            "P1 CNF, P2 CNF, P3 CNF. Chart Prepared" to "Confirmed",
            "P1-WL 4 P2-WL 5 P3-WL 6 Chart Not Prepared" to "Waitlist",
            "Current Status: P1-CNF P2-CNF Booking Status: P1-WL 4 P2-WL 5" to "Confirmed",
            "Booking Status: P1-WL 4 P2-WL 5 Current Status: P1-RAC 2 P2-RAC 2" to "RAC 2",
            "Passenger 1: Booking Status: WL 4 Current Status: CNF Passenger 2: Booking Status: WL 5 Current Status: CNF" to "Confirmed",
        )) assertEquals(now, status(head + body), body)
    }

    /** "NOT CNF" is no CNF, and neither is one with a "but" behind it or a word that nobody here knows. */
    @Test fun aNotCountsBeforeTheStatus() {
        for (words in listOf("NOT CNF", "Not CNF", "NO CNF", "not confirmed", "not yet confirmed", "Not Yet CNF", "NOT YET BEEN CONFIRMED", "isn't confirmed", "UNCONFIRMED", "to be confirmed", "likely CNF", "CNF but not for all", "CNF, but wait",
            "CNF if chart is made", "CNF subject to chart", "CNF 80%", "CNF?", "CNF chance", "CNF NR", "not RAC", "NO WL", "CNF \u0928\u0939\u0940\u0902", "\u0915\u0928\u094d\u092b\u0930\u094d\u092e", "\u0baa\u0bc1\u0b95\u0bcd CNF")) {
            for (body in listOf("Current Status: $words", "P1-$words Chart Prepared", "Booking Status: WL 4 Current Status: $words Chart Prepared")) assertNull(read(head + body)!!.status, body)
        }
        for (body in listOf("Current NOT CNF", "Your seat is not yet confirmed", "Ticket not CNF", "Chart not prepared. CNF \u0928\u0939\u0940\u0902", "Current Status: CNF. Your ticket is not confirmed")) assertNull(read(head + body)!!.status, body)
    }

    @Test fun berthsBelongToTheStatusOfNow() {
        assertEquals(listOf("B4 12"), read(head + "Booking Status: CNF/B2/34 Current Status: CNF/B4/12")!!.seats)
        assertEquals(listOf("B2 34", "B2 35"), read(head + "P1-CNF/B2/34 P2-CNF/B2,35 Chart Prepared")!!.seats)
        assertEquals(emptyList(), read(head + "P1-CNF/B2/34,CNF/B4/12 Chart Prepared")!!.seats, "which of the two is the old one?")
        assertEquals("CSMT", read(head + "P1-CNF Chart Prepared")!!.to)
    }

    @Test fun theChartIsReadyOnlyWhenTheMessageSaysSo() {
        for (body in listOf("Chart Prepared", "Charting Status: Chart Prepared", "The chart has been prepared.")) assertTrue(RailAnswer.read(body)!!.chart, body)
        for (body in listOf("Chart Not Prepared", "Chart is not prepared", "You get your berth after chart prepared", "Once the chart is prepared we write again", "Chart prepared: No")) assertFalse(RailAnswer.read(body)!!.chart, body)
    }

    /** Without the words of such an answer the engine's reading stays, and so it does when there is no status in it. */
    @Test fun everyOtherMessageStaysAsItWas() {
        for (body in listOf("PNR:2400000123,TRN:12124,DOJ:27-12-26,CC,PUNE-CSMT,DP:07:15,WL 24,Fare:350. IRCTC", "Your ticket with PNR 2400000123 is confirmed, you can check your seat C2 41", "Train 12124 is delayed")) assertNull(RailAnswer.read(body), body)
        assertEquals(trip().copy(to = "CSMT", seats = listOf("C2 41", "C2 42")), read(head + "P1-C2,41 P2-C2,42 Chart Prepared"), "only the berths are new")
        assertEquals(trip().copy(to = "CSMT", status = "Confirmed"), read(head + "CNF. Chart Prepared"), "the engine may know the berth from other words")
        assertEquals("Delayed", RailAnswer.read("Chart prepared, CNF. Train is late")!!.on(trip("Delayed")).status)
    }
}
