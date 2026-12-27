package com.dhananjaytech.messages.data.index

import com.dhananjaytech.messages.data.DetailJson
import com.dhananjaytech.messages.data.dataJson
import com.dhananjaytech.messages.data.db.MessageRow
import com.dhananjaytech.messages.data.db.ReminderDao
import com.dhananjaytech.messages.data.db.ReminderRow
import com.dhananjaytech.messages.data.decodeOrNull
import com.dhananjaytech.messages.data.detailOf
import com.dhananjaytech.messages.data.insightOf
import com.dhananjaytech.messages.data.json
import com.dhananjaytech.messages.data.model
import com.dhananjaytech.messages.data.repo.enumOr
import com.dhananjaytech.messages.data.search.SearchText
import com.dhananjaytech.messages.intel.Detail
import com.dhananjaytech.messages.intel.MessageKind
import com.dhananjaytech.messages.intel.SmsInsight
import com.dhananjaytech.messages.model.ReminderKind
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.time.ZoneId
import kotlin.math.abs

/**
 * What one message says about a reminder. A reminder keeps all its parts and is worked out from them, oldest first. So it
 * does not matter in which order the messages were read, and what a message said stays when the message is gone.
 */
@Serializable
internal class Part(
    val at: Long, /** Fingerprint of the message. */ val by: Long, val kind: ReminderKind, val chat: String, val name: String, private val facts: DetailJson,
    /** It came to a parcel that the user had touched before. Unlike what was there then, it can still turn out to belong to another one. */
    val late: Boolean = false,
    /** One cancellation can belong to several journeys. It carries facts, never another journey's Ignore. */
    val shared: Boolean = false,
) {
    val detail: Detail by lazy(LazyThreadSafetyMode.NONE) { facts.model() }
    fun late(late: Boolean) = if (late == this.late) this else Part(at, by, kind, chat, name, facts, late, shared)
    fun shared() = if (shared) this else Part(at, by, kind, chat, name, facts, late, shared = true)
}

internal val ORDER = compareBy<Part>({ it.at }, { it.by })

internal fun partsText(parts: List<Part>): String = dataJson.encodeToString(ListSerializer(Part.serializer()), parts)

/** For what the user does with a reminder: all that it is made of now stays with it. */
internal fun ReminderRow.held(): ReminderRow = if (parts?.contains(LATE) == true) copy(parts = parts.replace(LATE, "")) else this
private const val LATE = ",\"late\":true"

/** A row of an older version, or from a backup, has only its facts: they count as one part. */
internal fun partsOf(row: ReminderRow): List<Part> = decodeOrNull(ListSerializer(Part.serializer()), row.parts)
    ?: detailOf(row.detail)?.takeIf { row.sourceFingerprint != null }?.let { listOf(Part(row.sourceAt, row.sourceFingerprint!!, enumOr(row.kind, ReminderKind.OWN), row.senderKey.orEmpty(), row.title, it.json())) }.orEmpty()

/** A cancellation for the whole booking may be read before the other journey, or come from an older index. */
internal fun List<Part>.forIgnore(): List<Part> = filterNot { part ->
    val trip = part.detail as? Detail.Trip
    part.shared || size > 1 && trip != null && trip.cancelled && trip.reference != null && trip.number == null && trip.from == null && trip.to == null && trip.departsAt == null
}

internal fun ReminderRow.ownMessages(): List<Long> {
    val parts = partsOf(this)
    return if (parts.isEmpty()) listOfNotNull(sourceFingerprint) else parts.forIgnore().map { it.by }.distinct()
}

internal suspend fun ReminderDao.owners(message: Long, deleted: Boolean? = null): List<ReminderRow> =
    withMessage(message, deleted).filter { message in it.ownMessages() }

/** Null when this message is about nothing that comes. */
internal fun partOf(row: MessageRow, insight: SmsInsight? = insightOf(row.insight)): Part? {
    if (row.outgoing || insight == null || insight.kind == MessageKind.SPAM || insight.kind == MessageKind.SCAM) return null
    val kind = when (val d = insight.detail) {
        is Detail.Bill -> when {
            d.spendCategory == "insurance" || SearchText.words(row.body).mapTo(HashSet()) { it.text }.let { "premium" in it && (d.spendCategory != "health" || "policy" in it || "insurance" in it) } -> ReminderKind.INSURANCE
            d.minimumDue != null -> ReminderKind.CARD
            else -> ReminderKind.BILL
        }
        is Detail.Trip -> when (d.mode) {
            Detail.Trip.Mode.TRAIN -> ReminderKind.TRAIN
            Detail.Trip.Mode.FLIGHT -> ReminderKind.FLIGHT
            Detail.Trip.Mode.BUS -> ReminderKind.BUS
            Detail.Trip.Mode.SHIP -> ReminderKind.EVENT
            // A cab or metro ride is now, not later.
            Detail.Trip.Mode.CAB, Detail.Trip.Mode.METRO -> return null
        }
        is Detail.Event -> when (d.type) {
            Detail.Event.Type.FILM, Detail.Event.Type.SHOW -> ReminderKind.FILM
            Detail.Event.Type.DOCTOR -> ReminderKind.DOCTOR
            // Every booking is an appointment for the engine, but no doctor has seats.
            null -> if (d.seats.isNotEmpty()) ReminderKind.FILM else if (insight.kind == MessageKind.APPOINTMENT) ReminderKind.DOCTOR else ReminderKind.EVENT
            else -> ReminderKind.EVENT
        }
        is Detail.Parcel -> ReminderKind.PARCEL
        else -> return null
    }
    return Part(row.at, row.fingerprint, kind, row.chat, insight.sender.name ?: row.address, insight.detail!!.json())
}

/** The facts of all [parts] together; they must be in [ORDER]. */
internal fun factsOf(parts: List<Part>, zone: ZoneId): Detail = parts.drop(1).fold(parts.first().detail) { all, part -> joined(part.detail, all, zone) }

/** "Bill" and "event" are what a message says that does not know it better. */
internal fun kindOf(parts: List<Part>): ReminderKind = parts.map { it.kind }.reduce { all, kind -> if (kind == ReminderKind.BILL || kind == ReminderKind.EVENT) all else kind }

/** "Waitlist 12" */
private val WAITS = Regex("""(?<=Waitlist )\d+""")

/** The places of the waiting list, oldest first. */
internal fun waitlistOf(parts: List<Part>): List<Int> =
    parts.mapNotNull { part -> (part.detail as? Detail.Trip)?.status?.let { WAITS.find(it) }?.value?.toIntOrNull() }.fold(emptyList()) { list, place -> if (list.lastOrNull() == place) list else list + place }

/** Some parts that belong together. [row] = the reminder that has them already, and that the user changed, closed or removed. */
internal class Group(val row: ReminderRow?, val parts: MutableList<Part>) {
    fun last(until: Long) = parts.lastOrNull { it.at <= until } ?: parts.first()
    /** The user ignored one of its messages. */
    fun isIn(ignored: Set<Long>) = ignored.isNotEmpty() && parts.any { it.by in ignored }
}

// ---- Parcels

private const val DAY = 86_400_000L

/**
 * Which messages of one sender are about the same parcel. "Delivered" often names neither the item nor the number: it
 * belongs to the one parcel that is on the way at that time. When that is not sure, it says nothing. [groups] = the
 * parcels that the user touched; their parts stay with them. [free] = all other messages. A later message without a name
 * goes to a parcel that the user [ignored] only when no other one is on the way, and one with a name never does by guess.
 */
internal fun groupParcels(groups: List<Group>, free: List<Part>, zone: ZoneId, ignored: Set<Long> = emptySet()): List<Group> {
    val all = groups.toMutableList()
    // A message with both numbers says which courier number is of which order, also for the messages before it.
    val numbers = (groups.flatMap { it.parts } + free).mapNotNullTo(HashSet()) { part -> (part.detail as? Detail.Parcel)?.let { pair(it.orderId, it.trackingId) } }
    fun Detail.Parcel.linked(other: Detail.Parcel) = trackingId == null && pair(orderId, other.trackingId) in numbers || other.trackingId == null && pair(other.orderId, trackingId) in numbers
    for (part in free.sortedWith(ORDER)) {
        val p = part.detail as Detail.Parcel
        fun Group.facts() = factsOf(parts.filter { it.at <= part.at }.ifEmpty { parts.take(1) }, zone) as Detail.Parcel
        fun near(days: Int) = all.filter { abs(part.at - it.last(part.at).at) <= days * DAY }
        fun Group.open() = parts.first().at <= part.at && !facts().stage.ended && row?.let { it.deleted && !isIn(ignored) || (it.doneByUser && it.done && (it.doneAt ?: 0) <= part.at) } != true
        val wrong = part.by in ignored
        val home = if (p.nameless) near(30).filter { it.open() }.let { fit -> fit.filter { it.isIn(ignored) == wrong }.ifEmpty { if (wrong) emptyList() else fit.filter { abs(part.at - it.last(part.at).at) <= 14 * DAY } } } else {
            val same = near(30).run { filter { p.names(it.facts()) }.ifEmpty { filter { p.linked(it.facts()) } } }
            // A message without a name came first. Its code must not go to another parcel, so then it must be of the same day.
            same.sortedBy { it.last(part.at).at }.takeLast(1).ifEmpty { near(14).filter { g -> g.open() && g.isIn(ignored) == wrong && g.facts().let { it.nameless && (it.deliveryCode == null || part.at - g.last(part.at).at <= DAY) } } }
        }
        when {
            home.size == 1 -> home.single().parts.run { add(part); sortWith(ORDER) }
            p.stage.ended -> Unit
            p.nameless && home.isNotEmpty() && p.deliveryCode == null -> Unit
            else -> all += Group(null, mutableListOf(part))
        }
    }
    return all
}

private fun pair(order: String?, tracking: String?) = if (order == null || tracking == null) null else order.uppercase() to tracking.uppercase()

// ---- Journeys

/**
 * Which messages of one booking are about the same journey ([sameJourney]). A message that fits several equally well is about the one
 * that was still to come. When that is not one either, a cancellation is for all of them, and anything else says nothing.
 * [groups] = the journeys that the user touched; their parts stay with them. [all] = every message, also theirs.
 */
internal fun groupJourneys(groups: List<Group>, all: Collection<Part>, zone: ZoneId): List<Group> {
    val journeys = groups.toMutableList()
    val kept = groups.flatMapTo(HashSet()) { g -> g.parts.map { it.by } }
    for (part in all.sortedWith(ORDER)) {
        fun Group.facts() = (if (parts.isEmpty()) detailOf(row?.detail) else factsOf(parts.filter { it.at <= part.at }.ifEmpty { parts }, zone)) as? Detail.Trip
        val fits = journeys.map { Triple(it, it.facts(), sameJourney(part.detail as Detail.Trip, it.facts(), zone)) }
        val best = fits.maxOfOrNull { it.third } ?: 0
        val home = if (best == 0) emptyList() else fits.filter { it.third == best }
            .let { list -> list.filter { (_, facts) -> facts?.departsAt.let { it == null || day(it, zone) >= day(part.at, zone) } }.ifEmpty { list } }.map { it.first }
        val everywhere = home.size > 1 && part.detail.cancelled
        when {
            part.by in kept && !everywhere -> Unit
            home.isEmpty() -> journeys += Group(null, mutableListOf(part))
            home.size == 1 || everywhere -> for (g in home) {
                val index = g.parts.indexOfFirst { it.by == part.by }
                if (index < 0) g.parts.run { add(if (everywhere) part.shared() else part); sortWith(ORDER) }
                else if (everywhere) g.parts[index] = part.shared()
            }
        }
    }
    return journeys
}

// ---- Bills

private val Part.bill get() = detail as Detail.Bill
private fun Group.ending() = parts.firstNotNullOfOrNull { it.bill.accountEnding }
private fun Group.dated() = parts.lastOrNull { it.bill.dueAt != null }

/** The same company, and not another account of it; or the same account in the words of another sender. */
private fun Group.fits(part: Part): Boolean {
    val theirs = ending()
    val own = part.bill.accountEnding
    return if (parts.any { it.chat == part.chat }) own == null || theirs == null || own == theirs else own != null && own == theirs
}

/** An offer that was no bill, and the real bill of that shop for the same day: only the same number or sum makes them one. */
private fun Group.sameAs(part: Part, ignored: Set<Long>): Boolean {
    if ((row?.deleted == true || isIn(ignored)) == (part.by in ignored)) return true
    val sums = parts.mapNotNull { it.bill.amount }
    return part.bill.accountEnding != null && part.bill.accountEnding == ending() || part.bill.amount == null || sums.isEmpty() || part.bill.amount in sums
}

/**
 * Which messages are about the same bill: the same due day of one account. A message without a date belongs to the bill
 * with the same amount whose billing period it lies in. [paidBetween] = that sum was paid between two times: what was
 * asked before was then another bill. Two bills that fit equally well: the message says nothing new. What the user [ignored]
 * takes no other bill along, see [sameAs].
 */
internal suspend fun groupBills(groups: List<Group>, free: List<Part>, zone: ZoneId, ignored: Set<Long> = emptySet(), paidBetween: suspend (Part, Long, Long) -> Boolean): List<Group> {
    val all = groups.toMutableList()
    fun Group.put(part: Part) { parts.add(part); parts.sortWith(ORDER) }
    // First what names its account, so that the rest can find it.
    val order = compareBy<Part> { it.bill.accountEnding == null }.then(ORDER)
    val (dated, undated) = free.sortedWith(order).partition { it.bill.dueAt != null }
    val fresh = ArrayList<Group>()
    val byDay = HashMap<String, MutableList<Group>>()
    for (g in all) g.parts.mapNotNullTo(LinkedHashSet()) { p -> p.bill.dueAt?.let { day(it, zone) } }.forEach { byDay.getOrPut(it) { ArrayList(1) } += g }
    for (part in dated) {
        val sameDay = byDay.getOrPut(day(part.bill.dueAt!!, zone)) { ArrayList(1) }
        val home = sameDay.filter { g -> g.parts.any { it.chat == part.chat } && g.ending() == part.bill.accountEnding && g.sameAs(part, ignored) }
            .ifEmpty { sameDay.filter { g -> g.fits(part) && part.bill.amount != null && g.parts.any { it.bill.amount == part.bill.amount } } }
        when {
            home.size == 1 -> home.single().put(part)
            home.isEmpty() -> Group(null, mutableListOf(part)).let { fresh += it; sameDay += it }
        }
    }

    suspend fun same(part: Part, g: Group): Boolean {
        val with = g.dated() ?: return false
        val due = with.bill.dueAt!!
        val first = g.parts.first().at
        if (part.bill.amount == null || g.parts.none { it.bill.amount == part.bill.amount } || !g.fits(part) || part.at !in due - 31 * DAY..due + 7 * DAY) return false
        return if (part.at < first) !paidBetween(part, part.at, first) else part.at <= due || !paidBetween(part, first, part.at)
    }

    // The user already has this bill without its date: the date comes to it.
    for (g in groups) if (g.dated() == null) {
        val more = fresh.filter { f -> g.parts.any { same(it, f) } }.singleOrNull() ?: continue
        more.parts.forEach { g.put(it) }
        fresh -= more
    }
    all += fresh
    for (part in undated) {
        val fits = all.filter { same(part, it) }
        val one = if (fits.map { it.ending() }.distinct().size > 1) null
        else fits.sortedWith(compareBy({ it.parts.first().at > part.at }, { it.dated()!!.bill.dueAt!! < part.at }, { abs(it.dated()!!.bill.dueAt!! - part.at) })).firstOrNull()
        if (one != null) one.put(part)
        if (fits.isNotEmpty()) continue
        val month = all.firstOrNull { g -> g.dated() == null && g.sameAs(part, ignored) && g.parts.any { it.chat == part.chat && it.bill.accountEnding == part.bill.accountEnding && day(it.at, zone).take(7) == day(part.at, zone).take(7) } }
        if (month != null) month.put(part) else all += Group(null, mutableListOf(part))
    }
    return all
}
