package com.dhananjaytech.messages.backup.store

import com.dhananjaytech.messages.backup.format.isHalfCharacter
import com.dhananjaytech.messages.backup.format.isMedia
import java.nio.ByteBuffer
import java.security.MessageDigest

/**
 * A 64-bit fingerprint: the same message has the same key on every phone and in every file format.
 * The time counts in whole seconds, because some apps drop the milliseconds.
 */
internal object MessageKey {
    fun of(sms: SmsRecord): Long = of(sms, addressKey(sms.address))

    private fun of(sms: SmsRecord, people: String) = hash("S", people, (sms.date / 1000).toString(), direction(sms.type), plain(sms.body))

    /** The key of an SMS to several people in older files, where only the last person counted. Null for one person. */
    fun old(sms: SmsRecord): Long? = if (SEVERAL in sms.address) of(sms, onePerson(sms.address)) else null

    fun of(mms: MmsRecord): Long {
        val id = mms.messageId?.trim().orEmpty()
        val time = (mms.date / 1000).toString()
        if (id.isNotEmpty()) return hash("M", time, direction(mms.box), "id:$id")
        // Several photos sent at once have the same second and no text, so the people and the pictures count too.
        val text = mms.parts.filter { it.contentType == "text/plain" }.joinToString("\n") { plain(it.text.orEmpty()) }
        return hash("M", time, direction(mms.box), text, people(mms), mms.parts.filter { it.contentType.isMedia() }.joinToString("\n") { it.label })
    }

    /** The sender, or the receivers. The addresses first: they come back the same, the chat's list depends on another table. */
    private fun people(mms: MmsRecord): String {
        val own = mms.addresses.filter { (it.type == MMS_FROM) == (mms.box == Box.INBOX) }.map { it.address }
        return own.real().ifEmpty { mms.recipients.real() }.joinToString(",")
    }

    private fun List<String>.real() = filterNot { it.isBlank() || it == OWN_NUMBER || it == UNKNOWN_SENDER }.map(::addressKey).distinct().sorted()

    /** One SMS to several people is one row with the address "a;b". Their order does not matter. */
    fun addressKey(address: String): String =
        if (SEVERAL !in address) onePerson(address) else address.split(SEVERAL).filter(String::isNotBlank).map(::onePerson).distinct().sorted().joinToString(";")

    /** +91 98765 43210, 098765-43210 and 9876543210 are one person. VM-HDFCBK stays as it is. */
    private fun onePerson(address: String): String {
        val trimmed = address.trim()
        if (trimmed.any { it.isLetter() || it == '@' }) return trimmed.uppercase()
        val digits = trimmed.filter { it.isDigit() }
        return if (digits.length > 10) digits.takeLast(10) else digits.ifEmpty { trimmed }
    }

    private fun direction(box: Int) = if (box == Box.INBOX) "in" else "out"

    /** XML and CSV files cannot carry control characters or half an emoji, so these do not count. */
    private fun plain(text: String) =
        text.filterIndexed { i, c -> c == '\n' || !c.isISOControl() && c !in '\uFFFD'..'\uFFFF' && !text.isHalfCharacter(i) }.trimEnd()

    private fun hash(vararg fields: String): Long {
        val digest = MessageDigest.getInstance("SHA-256")
        fields.forEach { digest.update(it.toByteArray()); digest.update(0) }
        return ByteBuffer.wrap(digest.digest()).long
    }

    /** Between the people of one SMS in Android's store. */
    const val SEVERAL = ';'
}

/**
 * Keys and ids of all messages on the phone. 32 bytes for each message or less, so 100,000 need about 4 MB.
 * The network brings some messages twice in one second. Such copies have one key, and each has its own entry, in the
 * order in which they were added. A file [take]s one copy for each of its own, so what is left over must be written.
 */
internal class KnownMessages(expected: Int = 0) {
    private var keys = LongArray(capacityFor(expected))
    private var refs = LongArray(keys.size)
    private val oldKeys = HashMap<Long, MessageRef>()
    var size = 0
        private set

    /** The copy with this number, or the last one when there are fewer. */
    fun find(key: Long, copy: Int = 0): MessageRef? {
        var found = EMPTY
        var left = copy
        var at = start(key)
        while (refs[at] != EMPTY && left >= 0) {
            if (keys[at] == key) { found = refs[at]; left-- }
            at = after(at)
        }
        return refOf(found)
    }

    /** The first copy that was not taken yet. Null = the phone has no more of them. */
    fun take(key: Long): MessageRef? {
        var at = start(key)
        while (refs[at] != EMPTY) {
            if (keys[at] == key && refs[at] and TAKEN == 0L) { refs[at] = refs[at] or TAKEN; return refOf(refs[at]) }
            at = after(at)
        }
        return null
    }

    /** For a link to a message, such as the bill of a reminder: files from before have another key for some messages. */
    fun findLinked(key: Long, copy: Int = 0): MessageRef? = find(key, copy) ?: oldKeys[key]

    fun add(sms: SmsRecord, ref: MessageRef, taken: Boolean = false) {
        add(MessageKey.of(sms), ref, taken)
        MessageKey.old(sms)?.let { oldKeys.putIfAbsent(it, ref) }
    }

    /** [taken] = it was just written for a message of the file. */
    fun add(key: Long, ref: MessageRef, taken: Boolean = false) {
        if ((size + 1) * 2 > keys.size) grow()
        put(key, (ref.id shl 2) or (if (taken) TAKEN else 0L) or (if (ref.kind == MessageRef.Kind.MMS) MMS else 0L))
        size++
    }

    private fun refOf(stored: Long) = if (stored == EMPTY) null else MessageRef(if (stored and MMS == MMS) MessageRef.Kind.MMS else MessageRef.Kind.SMS, stored shr 2)

    private fun start(key: Long) = (key xor (key ushr 32)).toInt() and (keys.size - 1)
    private fun after(at: Int) = (at + 1) and (keys.size - 1)

    private fun put(key: Long, stored: Long) {
        var at = start(key)
        while (refs[at] != EMPTY) at = after(at)
        keys[at] = key
        refs[at] = stored
    }

    private fun grow() {
        val oldKeys = keys
        val oldRefs = refs
        keys = LongArray(oldKeys.size * 2)
        refs = LongArray(keys.size)
        // From a gap on, so that copies which go over the end of the table keep their order.
        val gap = oldRefs.indexOf(EMPTY)
        for (i in oldRefs.indices) ((gap + i) and (oldRefs.size - 1)).let { if (oldRefs[it] != EMPTY) put(oldKeys[it], oldRefs[it]) }
    }

    companion object {
        /** Android ids start at 1, so an encoded ref is never 0. */
        private const val EMPTY = 0L
        private const val MMS = 1L
        private const val TAKEN = 2L
        private fun capacityFor(expected: Int) = Integer.highestOneBit(maxOf(512, expected) * 2 - 1) * 2

        suspend fun of(store: MessageStore): KnownMessages {
            val known = KnownMessages(store.counts().total)
            store.readSms { group -> group.forEach { known.add(it.sms, it.ref) } }
            store.readMms { known.add(MessageKey.of(it.mms), it.ref) }
            return known
        }
    }
}
