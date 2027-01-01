package com.dhananjaytech.messages.chat

import com.dhananjaytech.messages.chat.detail.PnrPage
import com.dhananjaytech.messages.chat.detail.TrainPage
import com.dhananjaytech.messages.chat.detail.isPast
import com.dhananjaytech.messages.chat.text.flightPage
import com.dhananjaytech.messages.chat.text.trackPage
import com.dhananjaytech.messages.intel.Detail
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pages that the app itself opens, and what it puts in their addresses. */
class TrackingTest {
    @Test fun aSureCourierHasItsPage() {
        val number = "0000012345"
        for ((courier, address) in listOf(
            "Blue Dart" to "https://www.bluedart.com/trackdartresultthirdparty?trackFor=0&trackNo=0000012345",
            "Ekart" to "https://ekartlogistics.com/shipmenttrack/0000012345",
            "Delhivery" to "https://www.delhivery.com/track-v2/package/0000012345",
        )) trackPage(courier, number)!!.let { assertEquals(address, it.link.target); assertFalse(courier, it.copies) }
        for ((courier, address) in listOf(
            "DTDC" to "https://www.dtdc.com/track-your-shipment/",
            "XpressBees" to "https://www.xpressbees.com/shipment/tracking",
            "Shadowfax" to "https://www.shadowfax.in/track",
            "India Post" to "https://www.indiapost.gov.in/",
        )) trackPage(courier, number)!!.let { assertEquals(address, it.link.target); assertTrue(courier, it.copies) }
        assertEquals("www.bluedart.com", trackPage("Blue Dart", number)!!.link.host)
    }

    @Test fun whatIsNotSureOpensNothing() {
        for (courier in listOf(null, "Amazon", "Ecom Express", "Flipkart", "Sample Courier")) assertNull(courier, trackPage(courier, "0000012345"))
        for (number in listOf(null, "", "12 34 56 78", "123456&x=1", "../../login", "१२३४५६७८", "12345")) assertNull(number, trackPage("Blue Dart", number))
    }

    @Test fun aFlightIsNamedByItsAirline() {
        for ((number, code) in listOf("6E 2341" to "IGO2341", "6E-0202" to "IGO202", "AI101" to "AIC101", "SG 8157" to "SEJ8157", "qp 1102" to "AKJ1102"))
            assertEquals("https://www.flightaware.com/live/flight/$code", flightPage(number)!!.target)
        for (number in listOf(null, "", "IX 1234", "EK 500", "6E", "6E 12345", "6E 202/../x")) assertNull(number, flightPage(number))
    }

    @Test fun theRailwayPagesNameNoTicket() {
        assertEquals("https://www.indianrail.gov.in/enquiry/PNR/PnrEnquiry.html?locale=en" to "www.indianrail.gov.in", PnrPage.target to PnrPage.host)
        assertEquals("https://enquiry.indianrail.gov.in/mntes/", TrainPage.target)
    }

    @Test fun aTripThatIsOverIsPast() {
        val day = 86_400_000L
        val came = 1_000 * day
        fun trip(leaves: Long?, arrives: Long? = null) = Detail.Trip(Detail.Trip.Mode.TRAIN, "12124", null, null, null, leaves, arrives, emptyList(), "2400000123", "Confirmed")
        assertFalse(trip(came + day, came + 2 * day).isPast(came + 2 * day, came))
        assertTrue(trip(came + day, came + 2 * day).isPast(came + 2 * day + 1, came))
        assertFalse(trip(came + day).isPast(came + 2 * day, came))
        assertTrue(trip(came + day).isPast(came + 2 * day + 1, came))
        assertFalse(trip(null).isPast(came + 120 * day, came))
        assertTrue(trip(null).isPast(came + 121 * day, came))
    }
}
