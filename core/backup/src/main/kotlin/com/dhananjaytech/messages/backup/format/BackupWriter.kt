package com.dhananjaytech.messages.backup.format

import com.dhananjaytech.messages.backup.appdata.MessageMarks
import com.dhananjaytech.messages.backup.store.MessageRef
import com.dhananjaytech.messages.backup.store.MessageStore
import com.dhananjaytech.messages.backup.store.MmsRecord
import com.dhananjaytech.messages.backup.store.SmsRecord
import com.dhananjaytech.messages.backup.store.StoredMms
import com.dhananjaytech.messages.backup.store.StoredSms
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Writes one backup. Holds at most a few hundred messages in memory. Closes [out]. */
internal class BackupWriter(
    out: OutputStream,
    private val info: BackupInfo,
    private val marks: suspend (List<MessageRef>) -> Map<MessageRef, MessageMarks>,
    private val onProgress: (done: Int) -> Unit = {},
) {
    private val zip = ZipOutputStream(out)
    private val hash = ContentHash()
    private var sms = 0
    private var mms = 0
    private var pictures = 0
    private var pictureBytes = 0L
    private var firstDate: Long? = null
    private var lastDate: Long? = null

    suspend fun write(app: Map<String, String>, store: MessageStore): Manifest = zip.use {
        entry(INFO) { it.writeJson(BackupInfo.serializer(), info) }
        app.forEach { (name, json) -> entry(appEntry(name)) { it.write(json.jsonBytes()) } }
        writeSms(store)
        store.readMms { writeMms(it, store) }
        val manifest = Manifest(FORMAT, FORMAT_VERSION, info.createdAt, sms, mms, pictures, pictureBytes, firstDate, lastDate, hash.entries, hash.result())
        entry(MANIFEST) { it.writeJson(Manifest.serializer(), manifest) }
        manifest
    }

    private suspend fun writeSms(store: MessageStore) {
        var open: EntryOutputStream? = null
        store.readSms { group ->
            currentCoroutineContext().ensureActive()
            val found = marks(group.map(StoredSms::ref))
            group.forEach { stored ->
                if (sms % SMS_IN_ONE_ENTRY == 0) {
                    open?.let { finish(smsEntry(sms / SMS_IN_ONE_ENTRY), it) }
                    open = start(smsEntry(sms / SMS_IN_ONE_ENTRY + 1))
                }
                val record = stored.sms.copy(marks = found[stored.ref] ?: MessageMarks())
                open!!.write((backupJson.encodeToString(SmsRecord.serializer(), record) + "\n").jsonBytes())
                sms++
                seen(record.date)
            }
            onProgress(sms + mms)
        }
        open?.let { finish(smsEntry((sms - 1) / SMS_IN_ONE_ENTRY + 1), it) }
    }

    private suspend fun writeMms(stored: StoredMms, store: MessageStore) {
        currentCoroutineContext().ensureActive()
        mms++
        val streams = mutableListOf<InputStream>()
        try {
            val parts = stored.mms.parts.mapIndexed { index, part ->
                val wanted = part.text == null && (info.pictures || !part.contentType.isMedia())
                val stream = if (wanted) store.openPart(stored.partIds[index]) else null
                if (stream == null) part.copy(file = null) else part.copy(file = streams.size.toString()).also { streams += stream }
            }
            val record = stored.mms.copy(parts = parts, marks = marks(listOf(stored.ref))[stored.ref] ?: MessageMarks())
            entry(mmsEntry(mms, "message.json")) { it.writeJson(MmsRecord.serializer(), record) }
            // Pictures are compressed already. Trying it again was the slowest part of a backup.
            zip.setLevel(Deflater.NO_COMPRESSION)
            streams.forEachIndexed { index, stream ->
                val size = entry(mmsEntry(mms, index.toString())) { copyPart(stream, it) }
                pictures++
                pictureBytes += size
            }
            seen(record.date)
        } finally {
            zip.setLevel(Deflater.DEFAULT_COMPRESSION)
            streams.forEach { runCatching { it.close() } }
        }
        onProgress(sms + mms)
    }

    /** One damaged picture on the phone must not stop every backup: it is saved as far as it can be read. */
    private suspend fun copyPart(from: InputStream, to: OutputStream) {
        val buffer = ByteArray(32 * 1024)
        while (true) {
            currentCoroutineContext().ensureActive()
            val read = try { from.read(buffer) } catch (_: IOException) { -1 }
            if (read < 0) return
            to.write(buffer, 0, read)
        }
    }

    private fun seen(date: Long) {
        firstDate = minOf(firstDate ?: date, date)
        lastDate = maxOf(lastDate ?: date, date)
    }

    private fun start(name: String): EntryOutputStream {
        // A fixed time keeps two backups of the same data equal.
        zip.putNextEntry(ZipEntry(name).apply { time = info.createdAt })
        return EntryOutputStream(zip)
    }

    private fun finish(name: String, entry: EntryOutputStream): Long {
        zip.closeEntry()
        hash.add(name, entry.size, entry.sha256())
        return entry.size
    }

    private inline fun entry(name: String, write: (OutputStream) -> Unit): Long {
        val entry = start(name)
        write(entry)
        return finish(name, entry)
    }

    private fun <T> OutputStream.writeJson(serializer: kotlinx.serialization.KSerializer<T>, value: T) =
        write(backupJson.encodeToString(serializer, value).jsonBytes())
}

internal fun String.isMedia() = !startsWith("text/") && this != "application/smil"
