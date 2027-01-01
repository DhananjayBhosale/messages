package com.dhananjaytech.messages.data.index

import com.dhananjaytech.messages.intel.Detail
import com.dhananjaytech.messages.intel.SmsInsight

/**
 * What the railway answers about a PNR, read with care: such a message can name the status at booking, the status now, and both for
 * several passengers, and the engine takes the first one that it finds. Nobody has seen a real answer of 139 yet: the wordings in the
 * test are made from what the railway's own pages write. So each named passenger and each "current status" is read on its own, to its
 * last word. All must be clear and agree, or the message says nothing about the status: then [status] is null.
 */
internal class RailAnswer private constructor(private val status: String?, private val read: Boolean, private val seats: List<String>?, val chart: Boolean) {
    fun on(trip: Detail.Trip): Detail.Trip = trip.copy(status = if (read && trip.status !in LATE) status else trip.status, seats = seats ?: trip.seats, to = trip.to?.replace(CLASS, ""))

    private class State(val kind: String, val number: String?, val berth: String?)
    /** The words behind a label, up to the next one. [now] = null when nothing says whether it is the status of now or of the booking. */
    private class Said(val passenger: String?, val now: Boolean?, val text: String)
    private class Label(val range: IntRange, val passenger: String? = null, val now: Boolean? = null)

    companion object {
        /** Null for every message that is no such answer: the engine's own reading stays. */
        fun read(body: String): RailAnswer? {
            if (listOf(NOW, CHART, PASSENGER, NEVER).none { it.containsMatchIn(body) }) return null
            val chart = READY.findAll(body).any { found -> !NOT_YET.containsMatchIn(body.substring(0, found.range.first).takeLastWhile { it !in ".!?;\n" }) }
            fun nothing(read: Boolean = true) = RailAnswer(null, read, if (read) emptyList() else null, chart)
            val labels = labels(body)
            val named = labels.mapNotNull { it.passenger }.distinct()
            val (said, rest) = said(body, labels)
            // "P1-C2,41" of a chart names only the berth, and nothing about the status. The engine reads none before a full stop, and then the ticket would keep the old one.
            if (said.none { it.now != null } && said.isNotEmpty() && said.all { SEAT.matches(it.text) }) return RailAnswer(null, read = false, said.flatMap { berths(it.text) }.distinct(), chart)
            val now = said.filter { it.now == true }.ifEmpty { if (said.any { it.now == false }) emptyList() else said }
            if (now.isEmpty()) return states(body).let { all ->
                if (all.isEmpty()) nothing(read = labels.any { it.now == true || it.passenger != null })
                else if (labels.any { it.now != null || it.passenger != null }) nothing()
                // "CNF, Coach D2 Berth 45": the berth stands in other words, which the engine reads.
                else all.singleOrNull()?.takeIf { it.kind == CONFIRMED && it.berth == null }?.let { RailAnswer(it.kind, read = true, null, chart) } ?: agreed(all, 1, chart) ?: nothing()
            }
            // Each passenger that it names must have a status.
            if (named.isNotEmpty() && !now.mapTo(HashSet()) { it.passenger }.containsAll(named)) return nothing()
            val current = now.flatMap { whole(it.text) ?: return nothing() }
            // Another status outside, and nobody knows whose.
            if (states(rest).any { it.kind != current.first().kind }) return nothing()
            return agreed(current, maxOf(named.size, now.size), chart) ?: nothing()
        }

        /** The one status of all [passengers]; null when they do not have the same. */
        private fun agreed(all: List<State>, passengers: Int, chart: Boolean): RailAnswer? {
            val kind = all.map { it.kind }.distinct().singleOrNull()?.takeIf { it != UNCLEAR } ?: return null
            val number = all.map { it.number }.distinct().singleOrNull()
            // More states than passengers: some of them are older, and so are their berths.
            val seats = if (kind == CONFIRMED && all.size <= passengers) all.mapNotNull { it.berth }.distinct() else emptyList()
            return RailAnswer(if (number == null) kind else "$kind $number", read = true, seats, chart)
        }

        private fun labels(body: String): List<Label> {
            val all = PASSENGER.findAll(body).map { Label(it.range, passenger = it.value.filter(Char::isDigit)) } + NOW.findAll(body).map { Label(it.range, now = true) } +
                BOOKED.findAll(body).map { Label(it.range, now = false) } + OTHER.findAll(body).map { Label(it.range) }
            return all.sortedWith(compareBy({ it.range.first }, { -it.range.last })).fold(ArrayList()) { list, label -> if (list.isEmpty() || label.range.first > list.last().range.last) list += label; list }
        }

        /** What each label says, and all words that belong to none. "Current Status: P1-CNF P2-CNF" is about all that follow, "P1 Current Status: CNF" only about that one. */
        private fun said(body: String, labels: List<Label>): Pair<List<Said>, String> {
            val list = ArrayList<Said>()
            val rest = StringBuilder(body.substring(0, labels.firstOrNull()?.range?.first ?: body.length))
            var passenger: String? = null
            var now: Boolean? = null
            var heading = false
            labels.forEachIndexed { i, label ->
                val next = labels.getOrNull(i + 1)
                val text = body.substring(label.range.last + 1, next?.range?.first ?: body.length)
                val blank = text.none(Char::isLetterOrDigit)
                when {
                    label.passenger != null -> { passenger = label.passenger; if (!heading) now = null }
                    label.now != null -> { now = label.now; heading = blank && next?.passenger != null }
                    else -> { rest.append(' ').append(text).append('\n'); return@forEachIndexed }
                }
                if (!blank) list += Said(passenger, now, text)
            }
            return list to rest.toString()
        }

        /** The states in [text] when it has nothing else; null = something stands there that nobody knows. */
        private fun whole(text: String): List<State>? {
            val list = ArrayList<State>()
            var at = 0
            while (true) {
                while (at < text.length && (text[at].isWhitespace() || text[at] in BETWEEN)) at++
                if (at == text.length) return list
                val found = STATE.matchAt(text, at) ?: return null
                list += state(found, text)
                at = found.range.last + 1
            }
        }

        private fun states(text: String): List<State> = STATE.findAll(text).map { state(it, text) }.toList()

        private fun berths(text: String) = BERTH.findAll(text).map { found -> found.destructured.let { (coach, place) -> "${coach.uppercase()} $place" } }.toList()

        private fun state(found: MatchResult, text: String): State {
            val (no, sure, berth, rac, wait, off) = found.destructured
            // "CNF but not for all", "CNF if", and a "not" of another language, which stands behind.
            val behind = text.substring(found.range.last + 1).trimStart { it.isWhitespace() || it in ",-:(" }
            return when {
                no.isNotEmpty() || DOUBT.matchesAt(behind, 0) || behind.firstOrNull()?.let { it.isLetter() && it > '\u007f' } == true -> State(UNCLEAR, null, null)
                sure.isNotEmpty() -> State(CONFIRMED, null, berths(berth).firstOrNull())
                off.isNotEmpty() -> State("Cancelled", null, null)
                rac.isNotEmpty() -> State("RAC", rac.filter(Char::isDigit).trimStart('0').ifEmpty { null }, null)
                else -> State("Waitlist", wait.takeLastWhile(Char::isDigit).trimStart('0').ifEmpty { null }, null)
            }
        }

        /** The engine's words, see `Detail.Trip.status`. */
        private const val CONFIRMED = "Confirmed"
        private const val UNCLEAR = ""
        /** What the train does, and not the ticket. */
        private val LATE = setOf("Delayed", "Rescheduled")
        private val IC = RegexOption.IGNORE_CASE
        private const val BETWEEN = ",/&-:.()*"
        private const val PLACE = """(?!p\d)[a-z]{1,2}\d{1,2}[\s/,-]{1,3}\d{1,3}\b(?:[\s/,-]{1,3}(?:lb|mb|ub|sl|su|ws|gn|tq|pt|ss|hp|ld|cc)\b)?"""
        private const val WAIT = """(?:(?:gn|rl|pq|tq|rs|rq|ck|ld|no)?w/?l|wait(?:ing)?[ -]?list(?:ed)?)(?![a-z])"""
        private const val ANY = """(?:cnf\b|confirmed\b|rac(?![a-z])|$WAIT)"""
        private const val NOT = """(?:not|no|nt|non|never|cannot|(?:is|was|are)n['’]?t|to be|will be|may be|likely|if|unless)\b(?:[\s-]+(?:yet|been|be|get|got|fully|still|all|a)\b){0,3}[\s-]+$ANY"""
        /** 1 = unclear, 2 and 3 = confirmed and its berth, 4 = RAC, 5 = waiting list, 6 = cancelled. A "not" counts before the word that it is about. "CAN" counts only in capitals and alone: "you can check", "Can/Mod". */
        private val STATE = Regex("""(?i)\b($NOT|unconfirmed\b|can/mod\b|modified\b)|\b(cnf|confirmed)\b(?:[\s/:,-]{1,3}($PLACE))?|\b(rac(?![a-z])[\s/:-]{0,3}\d{0,4})|\b($WAIT(?:[\s/:#-]{0,3}\d{1,4}\b)?)|\b((?-i:CAN)(?=\s*(?:[,;.|)\n]|P\d|${'$'}))|cancell?ed)\b""")
        private val DOUBT = Regex("""(?:but|if|subject|after|when|once|only|except|unless|until|till|chance|prob\w*|not|no(?! of\b|\.)|nahi|yet|soon|or)\b|[%?]|\d{1,3} ?%""", IC)
        private val NEVER = Regex("""\b$NOT""", IC)
        private val BERTH = Regex("""([a-z]{1,2}\d{1,2})[\s/,-]{1,3}(\d{1,3})""", IC)
        private val SEAT = Regex("""[\s,.;:-]*(?:$PLACE[\s,.;:-]*)+""", IC)
        private const val STATUS = """(?=[\s:/-]{1,3}(?:cnf|confirmed|rac|[a-z]{0,2}w/?l|wait|can|not|no)\b)"""
        /** "Current Status:", or "Current CNF". */
        private val NOW = Regex("""\bcurr(?:ent)?\.? ?(?:status|sts)\b[\s:.-]*|\bcurrent$STATUS""", IC)
        private val BOOKED = Regex("""\b(?:booking|bkg)\.? ?(?:status|sts)\b[\s:.-]*|\bbooking$STATUS""", IC)
        private val PASSENGER = Regex("""\b(?:P ?|(?i:passenger|psgr|pax)[ -]?)[1-6](?:\s*[-:.)/=]+|(?=\s+[A-Za-z]))""")
        /** Where the words about a passenger end: a sentence, or another thing that such a message names. */
        private val OTHER = Regex("""[;|!\n]|\.(?=\s|$)|\b(?:chart(?:ing)?|train|trn|doj|date|dt|from|frm|cls|class|fare|boarding|brdg|dep|dp|pnr|quota|coach|berth|seat|irctc|have|happy|wish|thanks?|for|sms|call|dial)\b""", IC)
        private val CHART = Regex("""\bchart(?:ing)?\b""", IC)
        private val READY = Regex("""\bchart(?:ing)?(?: status)?[\s:-]{1,3}(?:chart )?(?:(?:is|was|has been|now|already) )*prepared\b(?!\s*[:-]\s*n)""", IC)
        /** "Berths are given after chart prepared." */
        private val NOT_YET = Regex("""\b(?:after|once|when|until|till|before|if|unless|will|not)\b""", IC)
        /** "Frm PUNE to CSMT Cls:CC": the engine takes the word for the class along. */
        private val CLASS = Regex("""\s+cls$""", IC)
    }
}

/** The insight as the app shows and joins it. */
internal fun SmsInsight.checked(body: String): SmsInsight {
    val trip = (detail as? Detail.Trip)?.takeIf { it.mode == Detail.Trip.Mode.TRAIN } ?: return this
    return RailAnswer.read(body)?.let { copy(detail = it.on(trip)) } ?: this
}
