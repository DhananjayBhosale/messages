package com.dhananjaytech.messages.telephony.store

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.Telephony.Sms
import android.provider.Telephony.Threads
import com.dhananjaytech.messages.design.phone.isDefaultSmsApp
import com.dhananjaytech.messages.telephony.db.int
import com.dhananjaytech.messages.telephony.db.long
import com.dhananjaytech.messages.telephony.db.longOrNull
import com.dhananjaytech.messages.telephony.db.text
import com.dhananjaytech.messages.telephony.receive.IncomingSms
import com.dhananjaytech.messages.telephony.sameNumber

/** Android's store refused a write: we are not the default SMS app, the phone is locked, or the disk is full. */
class StoreException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Reads and writes Android's own SMS table, the master copy of every message. */
class SmsStore(private val context: Context) {
    private val resolver get() = context.messageStore()

    /**
     * The row of a message that an earlier, interrupted attempt already stored. Our received time is unique, but not when our
     * disk is full: then the same words on the other SIM are another message.
     */
    fun findIncoming(sms: IncomingSms, receivedAt: Long): Long? {
        val same = "${Sms.DATE}=? AND ${Sms.ADDRESS}=? AND ${Sms.BODY}=? AND ${Sms.TYPE}=${Sms.MESSAGE_TYPE_INBOX}"
        return find(same + onSim(sms.sub), receivedAt, sms.address, sms.body)
    }

    fun insertIncoming(sms: IncomingSms, receivedAt: Long): Long = insert(
        Sms.Inbox.CONTENT_URI,
        ContentValues().apply {
            put(Sms.ADDRESS, sms.address)
            put(Sms.BODY, sms.body)
            put(Sms.DATE, receivedAt)
            put(Sms.DATE_SENT, if (sms.sentAt > 0) sms.sentAt else receivedAt)
            put(Sms.READ, 0)
            put(Sms.SEEN, 0)
            put(Sms.PROTOCOL, sms.protocol)
            put(Sms.REPLY_PATH_PRESENT, if (sms.replyPath) 1 else 0)
            sms.serviceCenter?.let { put(Sms.SERVICE_CENTER, it) }
            sms.subject?.let { put(Sms.SUBJECT, it) }
            if (sms.sub >= 0) put(Sms.SUBSCRIPTION_ID, sms.sub)
            put(Sms.THREAD_ID, threadId(setOf(sms.address)))
        },
    )

    /** Returns the row and whether it was inserted here. Some stores have no subscription column. */
    fun saveOutgoing(address: String, body: String, at: Long, sub: Int, thread: Long, report: Boolean): Pair<Long, Boolean> = context.guarded("save") {
        val where = "${Sms.DATE}=? AND ${Sms.ADDRESS}=? AND ${Sms.BODY}=? AND ${Sms.TYPE}=${Sms.MESSAGE_TYPE_OUTBOX}"
        val rows = resolver.query(Sms.CONTENT_URI, null, where, arrayOf(at.toString(), address, body), null)
            ?: throw StoreException("no answer from the SMS store")
        val hasSim = rows.use {
            while (it.moveToNext()) if (sameSim(it.sub(), sub)) return@guarded it.long(Sms._ID) to false
            runCatching { it.getColumnIndex(Sms.SUBSCRIPTION_ID) >= 0 }.getOrDefault(false)
        }
        insertOutgoing(address, body, at, if (hasSim) sub else -1, thread, report) to true
    }

    private fun insertOutgoing(address: String, body: String, at: Long, sub: Int, thread: Long, report: Boolean): Long = insert(
        Sms.CONTENT_URI,
        ContentValues().apply {
            put(Sms.ADDRESS, address)
            put(Sms.BODY, body)
            put(Sms.DATE, at)
            put(Sms.READ, 1)
            put(Sms.SEEN, 1)
            put(Sms.TYPE, Sms.MESSAGE_TYPE_OUTBOX)
            put(Sms.STATUS, if (report) Sms.STATUS_PENDING else Sms.STATUS_NONE)
            if (sub >= 0) put(Sms.SUBSCRIPTION_ID, sub)
            put(Sms.THREAD_ID, thread)
        },
    )

    /** [report] = what the delivery reports say, if anything. In one write: Android takes both or refuses both. */
    fun setOutgoing(id: Long, type: Int, report: Int?) = update(id) {
        put(Sms.TYPE, type)
        put(Sms.ERROR_CODE, 0)
        report?.let { put(Sms.STATUS, it) }
    }

    fun markRead(id: Long) = update(id) { put(Sms.READ, 1); put(Sms.SEEN, 1) }

    /** The texts that went, or were to go, to [address] after [since]. */
    fun sentTo(address: String, since: Long): List<String> = context.guarded("read") {
        val where = "${Sms.ADDRESS}=? AND ${Sms.DATE}>? AND ${Sms.TYPE} NOT IN (${Sms.MESSAGE_TYPE_INBOX},${Sms.MESSAGE_TYPE_DRAFT})"
        resolver.query(Sms.CONTENT_URI, arrayOf(Sms.BODY), where, arrayOf(address, since.toString()), null)?.use { buildList { while (it.moveToNext()) add(it.getString(0).orEmpty()) } }.orEmpty()
    }

    /** Null when the row is gone. */
    fun isRead(id: Long): Boolean? = context.guarded("read") {
        val found = resolver.query(uri(id), arrayOf(Sms.READ), null, null, null) ?: throw StoreException("no answer from the SMS store")
        found.use { if (it.moveToFirst()) it.getInt(0) != 0 else null }
    }

    private fun Cursor.sub() = runCatching { longOrNull(Sms.SUBSCRIPTION_ID)?.toInt() }.getOrNull() ?: -1

    class Outgoing(val address: String, val body: String, val at: Long, val sub: Int, val thread: Long, val type: Int) {
        fun matches(recipients: List<String>, text: String, date: Long, sim: Int, allowSent: Boolean): Boolean {
            if (body != text || !sameSim(sub, sim)) return false
            // Older adoptions used the time of the retry. Some stores also round our date.
            when (type) {
                Sms.MESSAGE_TYPE_FAILED, Sms.MESSAGE_TYPE_OUTBOX -> Unit
                Sms.MESSAGE_TYPE_SENT -> if (!allowSent || at != date) return false
                Sms.MESSAGE_TYPE_QUEUED -> if (at != date) return false
                else -> return false
            }
            val stored = address.split(';')
            return stored.size == recipients.size && stored.indices.all { i ->
                val a = stored[i]
                val b = recipients[i]
                a == b || a.count(Char::isDigit) >= 10 && b.count(Char::isDigit) >= 10 &&
                    a.none(Char::isLetter) && b.none(Char::isLetter) && sameNumber(a, b)
            }
        }
    }

    /** Query the provider's own columns so a missing optional sub_id cannot prevent a send. */
    fun outgoing(id: Long): Outgoing? = context.guarded("read") {
        val row = resolver.query(uri(id), null, null, null, null) ?: throw StoreException("no answer from the SMS store")
        row.use {
            if (!it.moveToFirst()) return@guarded null
            Outgoing(it.text(Sms.ADDRESS).orEmpty(), it.text(Sms.BODY).orEmpty(), it.long(Sms.DATE), it.sub(), it.long(Sms.THREAD_ID), it.int(Sms.TYPE))
        }
    }

    fun delete(id: Long): Boolean = context.guarded("delete") { resolver.delete(uri(id), null, null) > 0 }

    /** Can the store be read now? Used by the health check. */
    fun readable(): Boolean = runCatching { resolver.query(Sms.CONTENT_URI, arrayOf(Sms._ID), null, null, "${Sms.DATE} DESC LIMIT 1")?.use { true } }.getOrNull() == true

    fun threadId(addresses: Set<String>): Long = context.guarded("thread") { Threads.getOrCreateThreadId(context, addresses) }

    private fun find(where: String, vararg args: Any): Long? = context.guarded("query") {
        val found = resolver.query(Sms.CONTENT_URI, arrayOf(Sms._ID), where, Array(args.size) { args[it].toString() }, null)
            ?: throw StoreException("no answer from the SMS store")
        found.use { if (it.moveToFirst()) it.getLong(0) else null }
    }

    /** Android answers a refused insert with row 0 instead of an error, so the row number is checked. */
    private fun insert(table: Uri, values: ContentValues): Long = context.guarded("insert") {
        val uri = resolver.insert(table, values) ?: throw StoreException("insert gave no row")
        val id = ContentUris.parseId(uri)
        if (id <= 0) throw StoreException("insert was refused")
        id
    }

    private fun update(id: Long, values: ContentValues.() -> Unit): Boolean =
        context.guarded("update") { resolver.update(uri(id), ContentValues().apply(values), null, null) > 0 }

    private fun uri(id: Long) = ContentUris.withAppendedId(Sms.CONTENT_URI, id)
}

private fun sameSim(a: Int, b: Int) = a < 0 || b < 0 || a == b

/** Only rows of this SIM, and those that do not say which one. The column has the same name for SMS and MMS. */
internal fun onSim(sub: Int): String =
    if (sub < 0) "" else " AND (${Sms.SUBSCRIPTION_ID} IS NULL OR ${Sms.SUBSCRIPTION_ID}<0 OR ${Sms.SUBSCRIPTION_ID}=$sub)"

/** Nothing of Android's message store is read or changed without the role: see [isDefaultSmsApp]. */
internal fun Context.messageStore(): ContentResolver = if (isDefaultSmsApp()) contentResolver else throw StoreException("not the default SMS app")

internal inline fun <T> Context.guarded(what: String, block: () -> T): T = try {
    messageStore()
    block()
} catch (e: StoreException) {
    throw e
} catch (e: RuntimeException) {
    throw StoreException("$what failed", e)
}
