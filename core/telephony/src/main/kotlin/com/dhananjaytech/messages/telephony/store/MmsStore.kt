package com.dhananjaytech.messages.telephony.store

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.Telephony.Mms
import android.provider.Telephony.Threads
import com.dhananjaytech.messages.telephony.R
import com.dhananjaytech.messages.telephony.mms.Charsets
import com.dhananjaytech.messages.telephony.mms.MULTIPART_RELATED
import com.dhananjaytech.messages.telephony.mms.MessageType
import com.dhananjaytech.messages.telephony.mms.NotificationInd
import com.dhananjaytech.messages.telephony.mms.PduPart
import com.dhananjaytech.messages.telephony.mms.RetrieveConf
import com.dhananjaytech.messages.telephony.mms.SMIL
import com.dhananjaytech.messages.telephony.mms.SendReq
import com.dhananjaytech.messages.telephony.mms.identity
import com.dhananjaytech.messages.telephony.receive.IncomingSms

/**
 * Android's MMS tables. A message gets its row first, then its people and parts, and one last update makes it valid.
 * After a crash the parts are written again into the same row, so there is never a second copy.
 */
class MmsStore(private val context: Context) {
    private val resolver get() = context.contentResolver

    /** "A picture message is waiting." Shown in the chat until the content is there. */
    fun insertWaiting(note: NotificationInd, from: String, at: Long, sub: Int): Long {
        val id = insert(
            Mms.Inbox.CONTENT_URI,
            base(at, sub, Threads.getOrCreateThreadId(context, setOf(from)), MessageType.NOTIFICATION_IND).apply {
                put(Mms.READ, 0)
                put(Mms.SEEN, 0)
                put(Mms.TRANSACTION_ID, note.transactionId)
                put(Mms.CONTENT_LOCATION, note.contentLocation)
                put(Mms.MESSAGE_CLASS, note.messageClass)
                put(Mms.MESSAGE_SIZE, note.sizeBytes)
                note.expiry?.let { put(Mms.EXPIRY, if (note.expiryIsRelative) at / 1000 + it else it) }
                subject(note.subject)
            },
        )
        addAddresses(id, listOf(from to FROM))
        return id
    }

    fun findWaiting(note: NotificationInd): Long? = find("${Mms.CONTENT_LOCATION}=? AND ${Mms.TRANSACTION_ID}=?", note.contentLocation, note.transactionId)

    /** The announcement that stands in row [id], or null when the row is gone or has its content already. */
    fun waiting(id: Long): Pair<NotificationInd, IncomingSms>? = guarded("read") {
        val from = resolver.query(Uri.withAppendedPath(uri(id), "addr"), arrayOf(Mms.Addr.ADDRESS), "${Mms.Addr.TYPE}=$FROM", null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
        val columns = arrayOf(Mms.MESSAGE_TYPE, Mms.TRANSACTION_ID, Mms.CONTENT_LOCATION, Mms.DATE, Mms.SUBSCRIPTION_ID, Mms.MESSAGE_SIZE, Mms.EXPIRY)
        resolver.query(uri(id), columns, null, null, null)?.use {
            if (!it.moveToFirst() || it.getInt(0) != MessageType.NOTIFICATION_IND) return@use null
            val note = NotificationInd(it.getString(1) ?: return@use null, it.getString(2) ?: return@use null, from, null, "personal", it.getLong(5), it.getLong(6).takeIf { at -> at > 0 }, false)
            val sub = if (it.isNull(4)) -1 else it.getInt(4)
            note to IncomingSms(identity(note, sub), from ?: context.getString(R.string.tel_unknown_sender), "", it.getLong(3) * 1000, sub)
        }
    }

    /** Another row that already holds this message: the message centre announced it twice. */
    fun findRetrieved(messageId: String, except: Long): Long? =
        find("${Mms.MESSAGE_ID}=? AND ${Mms.MESSAGE_TYPE}=${MessageType.RETRIEVE_CONF} AND ${Mms._ID}<>?", messageId, except)

    /** Turns the waiting row into the full message. */
    fun complete(id: Long, message: RetrieveConf, from: String, others: List<String>, thread: Long) = guarded("complete") {
        clearContent(id)
        addAddresses(id, listOf(from to FROM) + message.to.map { it to TO } + message.cc.map { it to CC })
        addParts(id, message.parts)
        update(id) {
            put(Mms.MESSAGE_TYPE, MessageType.RETRIEVE_CONF)
            put(Mms.CONTENT_TYPE, message.contentType)
            put(Mms.THREAD_ID, thread)
            message.messageId?.let { put(Mms.MESSAGE_ID, it) }
            message.date?.let { put(Mms.DATE_SENT, it) }
            put(Mms.MESSAGE_SIZE, message.parts.sumOf { it.data.size })
            putNull(Mms.STATUS)
            subject(message.subject)
        }
        // The first row stood in the chat of the sender alone; that chat may now be empty.
        if (others.isNotEmpty()) runCatching { resolver.delete(Threads.OBSOLETE_THREADS_URI, null, null) }
    }

    fun insertOutgoing(message: SendReq, at: Long, sub: Int, thread: Long): Long = insert(
        Mms.Outbox.CONTENT_URI,
        base(at, sub, thread, MessageType.SEND_REQ).apply {
            put(Mms.READ, 1)
            put(Mms.SEEN, 1)
            put(Mms.TRANSACTION_ID, message.transactionId)
            put(Mms.CONTENT_TYPE, MULTIPART_RELATED)
            put(Mms.MESSAGE_CLASS, "personal")
            put(Mms.DELIVERY_REPORT, if (message.deliveryReport) YES else NO)
            put(Mms.MESSAGE_SIZE, message.parts.sumOf { it.data.size })
            subject(message.subject)
        },
    )

    fun fillOutgoing(id: Long, message: SendReq) = guarded("fill") {
        clearContent(id)
        addAddresses(id, listOf(OWN to FROM) + message.to.map { it to TO })
        addParts(id, message.parts)
    }

    fun findOutgoing(transactionId: String): Long? =
        find("${Mms.TRANSACTION_ID}=? AND ${Mms.MESSAGE_TYPE}=${MessageType.SEND_REQ}", transactionId)

    fun setOutgoing(id: Long, box: Int, messageId: String? = null, responseStatus: Int? = null) = update(id) {
        put(Mms.MESSAGE_BOX, box)
        messageId?.let { put(Mms.MESSAGE_ID, it) }
        responseStatus?.let { put(Mms.RESPONSE_STATUS, it) }
    }

    /** Row of the message that the message centre calls [messageId]. */
    fun findSent(messageId: String): Long? = find("${Mms.MESSAGE_ID}=? AND ${Mms.MESSAGE_TYPE}=${MessageType.SEND_REQ}", messageId)

    fun setStatus(id: Long, status: Int) = update(id) { put(Mms.STATUS, status) }

    fun markRead(id: Long) = update(id) { put(Mms.READ, 1); put(Mms.SEEN, 1) }

    fun isRead(id: Long): Boolean? = guarded("read") {
        resolver.query(uri(id), arrayOf(Mms.READ), null, null, null)?.use { if (it.moveToFirst()) it.getInt(0) != 0 else null }
    }

    fun delete(id: Long): Boolean = guarded("delete") { resolver.delete(uri(id), null, null) > 0 }

    /** Did one of these people write to all of them? Android puts only such a message into the chat of several people. */
    fun hasGroupMms(people: Set<String>): Boolean =
        find("${Mms.THREAD_ID}=${threadId(people)} AND ${Mms.MESSAGE_BOX}=${Mms.MESSAGE_BOX_INBOX} AND ${Mms.MESSAGE_TYPE}=${MessageType.RETRIEVE_CONF}") != null

    fun threadId(addresses: Set<String>): Long = guarded("thread") { Threads.getOrCreateThreadId(context, addresses) }

    private fun base(at: Long, sub: Int, thread: Long, type: Int) = ContentValues().apply {
        put(Mms.THREAD_ID, thread)
        put(Mms.DATE, at / 1000)
        put(Mms.MESSAGE_TYPE, type)
        put(Mms.MMS_VERSION, MMS_1_2)
        put(Mms.PRIORITY, NORMAL)
        put(Mms.READ_REPORT, NO)
        if (sub >= 0) put(Mms.SUBSCRIPTION_ID, sub)
    }

    /** Android's table keeps the bytes of a subject as Latin-1 characters and the real character set beside it. */
    private fun ContentValues.subject(text: String?) {
        if (text.isNullOrBlank()) return
        put(Mms.SUBJECT, String(text.toByteArray(kotlin.text.Charsets.UTF_8), kotlin.text.Charsets.ISO_8859_1))
        put(Mms.SUBJECT_CHARSET, Charsets.UTF8)
    }

    private fun clearContent(id: Long) {
        resolver.delete(Uri.withAppendedPath(uri(id), "part"), null, null)
        resolver.delete(Uri.withAppendedPath(uri(id), "addr"), null, null)
    }

    private fun addAddresses(id: Long, people: List<Pair<String, Int>>) = people.forEach { (address, type) ->
        val values = ContentValues().apply {
            put(Mms.Addr.ADDRESS, address)
            put(Mms.Addr.TYPE, type)
            put(Mms.Addr.CHARSET, Charsets.UTF8)
        }
        resolver.insert(Uri.withAppendedPath(uri(id), "addr"), values) ?: throw StoreException("address was refused")
    }

    private fun addParts(id: Long, parts: List<PduPart>) = parts.forEachIndexed { i, part ->
        val mime = part.mime.lowercase()
        // Android keeps these two in the row. Anything else, also a contact card, is a file that other apps can open.
        val inline = mime == "text/plain" || mime == SMIL
        val values = ContentValues().apply {
            put(Mms.Part.MSG_ID, id)
            put(Mms.Part.CONTENT_TYPE, mime)
            put(Mms.Part.SEQ, if (mime == SMIL) -1 else i)
            part.name?.let(::safeName)?.let { put(Mms.Part.NAME, it); put(Mms.Part.FILENAME, it) }
            part.contentId?.let { put(Mms.Part.CONTENT_ID, "<$it>") }
            part.contentLocation?.let(::safeName)?.let { put(Mms.Part.CONTENT_LOCATION, it) }
            if (inline) {
                put(Mms.Part.CHARSET, Charsets.UTF8)
                put(Mms.Part.TEXT, part.text)
            }
        }
        val uri = resolver.insert(Uri.withAppendedPath(uri(id), "part"), values) ?: throw StoreException("part was refused")
        if (!inline) {
            val out = resolver.openOutputStream(uri) ?: throw StoreException("part cannot be written")
            out.use { it.write(part.data) }
        }
    }

    private fun find(where: String, vararg args: Any): Long? = guarded("query") {
        val found = resolver.query(Mms.CONTENT_URI, arrayOf(Mms._ID), where, Array(args.size) { args[it].toString() }, null)
            ?: throw StoreException("no answer from the MMS store")
        found.use { if (it.moveToFirst()) it.getLong(0) else null }
    }

    private fun insert(box: Uri, values: ContentValues): Long = guarded("insert") {
        val uri = resolver.insert(box, values) ?: throw StoreException("insert gave no row")
        ContentUris.parseId(uri).also { if (it <= 0) throw StoreException("insert was refused") }
    }

    private fun update(id: Long, values: ContentValues.() -> Unit): Boolean =
        guarded("update") { resolver.update(uri(id), ContentValues().apply(values), null, null) > 0 }

    private fun uri(id: Long) = ContentUris.withAppendedId(Mms.CONTENT_URI, id)

    companion object {
        private const val LONGEST_NAME = 60

        /** Android makes a file name of it, so a path, a control character or a very long name from the network could stop the message. */
        private fun safeName(name: String): String? {
            val last = name.substringAfterLast('/').substringAfterLast('\\').filterNot { it.isISOControl() }.trim()
            if (last.length <= LONGEST_NAME) return last.ifEmpty { null }
            val end = last.substringAfterLast('.', "").take(8).let { if (it.isEmpty()) "" else ".$it" }
            return last.take(LONGEST_NAME - end.length) + end
        }

        /** Address types, the numbers of the MMS headers. */
        const val FROM = 137
        const val TO = 151
        const val CC = 130
        /** Android's mark for "this phone". */
        const val OWN = "insert-address-token"
        private const val YES = 128
        private const val NO = 129
        private const val NORMAL = 129
        private const val MMS_1_2 = 18
    }
}
