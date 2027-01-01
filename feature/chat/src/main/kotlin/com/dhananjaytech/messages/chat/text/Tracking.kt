package com.dhananjaytech.messages.chat.text

/** The company's own page for one number. [copies]: the page asks for the number, so it must be in the clipboard. */
internal class TrackPage(val link: TextLink, val copies: Boolean)

/**
 * Couriers by the engine's names. `%s` = the number stands in the address; without it the page takes none. The page of Delhivery comes
 * from the site's own code, it was never tried with a real number. Amazon and Ecom Express have no page that anybody can open.
 */
private val Couriers = mapOf(
    "Blue Dart" to "https://www.bluedart.com/trackdartresultthirdparty?trackFor=0&trackNo=%s",
    "Ekart" to "https://ekartlogistics.com/shipmenttrack/%s",
    "Delhivery" to "https://www.delhivery.com/track-v2/package/%s",
    "DTDC" to "https://www.dtdc.com/track-your-shipment/",
    "XpressBees" to "https://www.xpressbees.com/shipment/tracking",
    "Shadowfax" to "https://www.shadowfax.in/track",
    "India Post" to "https://www.indiapost.gov.in/",
)

/** Airlines whose flights FlightAware lists under the same number, with their code of three letters. */
private val Airlines = mapOf("6E" to "IGO", "AI" to "AIC", "SG" to "SEJ", "QP" to "AKJ")

private val Number = Regex("[A-Za-z0-9]{6,30}")
private val Flight = Regex("""([0-9A-Z]{2})[ -]?(\d{1,4})""")

/** Null when it is not sure whose number it is, or when the number could be something else than a number. */
internal fun trackPage(courier: String?, number: String?): TrackPage? {
    val page = Couriers[courier] ?: return null
    if (number == null || !Number.matches(number)) return null
    return TrackPage(webPage(page.replace("%s", number)), copies = "%s" !in page)
}

internal fun flightPage(number: String?): TextLink? {
    val (airline, digits) = Flight.matchEntire(number?.trim()?.uppercase().orEmpty())?.destructured ?: return null
    return Airlines[airline]?.let { webPage("https://www.flightaware.com/live/flight/$it${digits.toInt()}") }
}

/** A page that the app itself names, not a message. */
internal fun webPage(address: String) = TextLink(0..0, LinkKind.WEB, address, hostOf(address))
