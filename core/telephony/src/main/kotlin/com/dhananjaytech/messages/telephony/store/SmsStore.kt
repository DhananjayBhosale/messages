package com.dhananjaytech.messages.telephony.store

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.Telephony.Sms
import android.provider.Telephony.Threads
import com.dhananjaytech.messages.telephony.receive.IncomingSms

/** Android's store refused a write: we are not the default SMS app, the phone is locked, or the disk is full. */
class StoreException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Reads and writes Android's own SMS table, the master copy of every message. */
class SmsStore(private val context: Context) {
    private val resolver get() = context.contentResolver

    /**
     * The row of a message that an earlier, interrupted attempt already stored. Our received time is unique, but not when our
     * disk is full: then the same words on the other SIM are another message.
     */
    fun findIncoming(sms: IncomingSms, receivedAt: Long): Long? {
        val same = "${Sms.DATE}=? AND ${Sms.ADDRESS}=? AND ${Sms.BODY}=? AND ${Sms.TYPE}=${Sms.MESSAGE_TYPE_INBOX}"
        if (sms.sub < 0) return find(same, receivedAt, sms.address, sms.body)
        return find("$same AND (${Sms.SUBSCRIPTION_ID} IS NULL OR ${Sms.SUBSCRIPTION_ID}<0 OR ${Sms.SUBSCRIPTION_ID}=${sms.sub})", receivedAt, sms.address, sms.body)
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

    fun findOutgoing(address: String, body: String, at: Long): Long? =
        find("${Sms.DATE}=? AND ${Sms.ADDRESS}=? AND ${Sms.BODY}=? AND ${Sms.TYPE}<>${Sms.MESSAGE_TYPE_INBOX}", at, address, body)

    fun insertOutgoing(address: String, body: String, at: Long, sub: Int, thread: Long, report: Boolean): Long = insert(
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

    fun setOutgoing(id: Long, type: Int, errorCode: Int = 0) = update(id) {
        put(Sms.TYPE, type)
        put(Sms.ERROR_CODE, errorCode)
    }

    fun setStatus(id: Long, status: Int) = update(id) { put(Sms.STATUS, status) }

    fun markRead(id: Long) = update(id) { put(Sms.READ, 1); put(Sms.SEEN, 1) }

    /** The texts that went, or were to go, to [address] after [since]. */
    fun sentTo(address: String, since: Long): List<String> = guarded("read") {
        val where = "${Sms.ADDRESS}=? AND ${Sms.DATE}>? AND ${Sms.TYPE} NOT IN (${Sms.MESSAGE_TYPE_INBOX},${Sms.MESSAGE_TYPE_DRAFT})"
        resolver.query(Sms.CONTENT_URI, arrayOf(Sms.BODY), where, arrayOf(address, since.toString()), null)?.use { buildList { while (it.moveToNext()) add(it.getString(0).orEmpty()) } }.orEmpty()
    }

    /** Null when the row is gone. */
    fun isRead(id: Long): Boolean? = guarded("read") {
        resolver.query(uri(id), arrayOf(Sms.READ), null, null, null)?.use { if (it.moveToFirst()) it.getInt(0) != 0 else null }
    }

    class Outgoing(val address: String, val body: String, val at: Long, val sub: Int, val thread: Long)

    /** Null when the row is gone, or is anything else than a message that could not be sent. */
    fun failed(id: Long): Outgoing? = guarded("read") {
        resolver.query(uri(id), arrayOf(Sms.ADDRESS, Sms.BODY, Sms.DATE, Sms.SUBSCRIPTION_ID, Sms.THREAD_ID, Sms.TYPE), null, null, null)?.use {
            if (it.moveToFirst() && it.getInt(5) == Sms.MESSAGE_TYPE_FAILED) Outgoing(it.getString(0).orEmpty(), it.getString(1).orEmpty(), it.getLong(2), if (it.isNull(3)) -1 else it.getInt(3), it.getLong(4)) else null
        }
    }

    fun delete(id: Long): Boolean = guarded("delete") { resolver.delete(uri(id), null, null) > 0 }

    /** Can the store be read now? Used by the health check. */
    fun readable(): Boolean = runCatching { resolver.query(Sms.CONTENT_URI, arrayOf(Sms._ID), null, null, "${Sms.DATE} DESC LIMIT 1")?.use { true } }.getOrNull() == true

    fun threadId(addresses: Set<String>): Long = guarded("thread") { Threads.getOrCreateThreadId(context, addresses) }

    private fun find(where: String, vararg args: Any): Long? = guarded("query") {
        val found = resolver.query(Sms.CONTENT_URI, arrayOf(Sms._ID), where, Array(args.size) { args[it].toString() }, null)
            ?: throw StoreException("no answer from the SMS store")
        found.use { if (it.moveToFirst()) it.getLong(0) else null }
    }

    /** Android answers a refused insert with row 0 instead of an error, so the row number is checked. */
    private fun insert(table: Uri, values: ContentValues): Long = guarded("insert") {
        val uri = resolver.insert(table, values) ?: throw StoreException("insert gave no row")
        val id = ContentUris.parseId(uri)
        if (id <= 0) throw StoreException("insert was refused")
        id
    }

    private fun update(id: Long, values: ContentValues.() -> Unit): Boolean =
        guarded("update") { resolver.update(uri(id), ContentValues().apply(values), null, null) > 0 }

    private fun uri(id: Long) = ContentUris.withAppendedId(Sms.CONTENT_URI, id)
}

internal inline fun <T> guarded(what: String, block: () -> T): T = try {
    block()
} catch (e: StoreException) {
    throw e
} catch (e: RuntimeException) {
    throw StoreException("$what failed", e)
}
