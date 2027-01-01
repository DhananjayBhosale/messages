package com.dhananjaytech.messages.model

/** India's railway enquiry by SMS: "PNR 2400000123" to 139 asks for the status of a ticket. Only the user sends it, each time by hand. */
object Rail {
    const val NUMBER = "139"

    fun isPnr(reference: String?): Boolean = reference != null && reference.length == 10 && reference.all { it in '0'..'9' }

    fun question(pnr: String): String = "PNR $pnr"

    /** Whether [body] names exactly this PNR, and not a longer number that holds it. */
    fun names(body: String, pnr: String): Boolean = Regex("(?<![0-9])$pnr(?![0-9])").containsMatchIn(body)
}

/** A 10-digit PNR as the railway prints it: 000 0000 123. */
fun groupReference(reference: String): String =
    if (Rail.isPnr(reference)) "${reference.take(3)} ${reference.substring(3, 7)} ${reference.takeLast(3)}" else reference

/** A question to [Rail.NUMBER], and the newest message with this PNR that came after it, whoever sent it but a person. */
data class Asked(val question: Message, val answer: Message?)
