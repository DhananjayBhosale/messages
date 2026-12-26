package com.dhananjaytech.messages.telephony.mms

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import com.dhananjaytech.messages.telephony.R
import java.io.File

/** Its own class, so that it does not clash with a file provider of another module. */
class TelephonyFiles : FileProvider(R.xml.telephony_files)

/** Picture messages on their way in or out. Android's phone process reads and writes them through [uri]. */
class MmsFiles(private val context: Context) {
    private val folder get() = File(context.filesDir, "mms").apply { mkdirs() }

    fun file(name: String) = File(folder, name)

    fun uri(file: File): Uri = FileProvider.getUriForFile(context, "${context.packageName}.telephony.files", file)

    /** On the disk completely, or not there at all. */
    fun write(name: String, bytes: ByteArray): File {
        val target = file(name)
        val part = file("$name.part")
        part.outputStream().use { it.write(bytes); it.fd.sync() }
        check(part.renameTo(target)) { "file cannot be written" }
        return target
    }

    fun pictures(message: String): List<File> = folder.listFiles { file -> file.name.startsWith("$message-") }?.sortedBy { it.name }.orEmpty()

    fun deleteAll(message: String) { folder.listFiles { file -> file.name.startsWith(message) }?.forEach { it.delete() } }

    /** [inUse] = message files that are still needed. Others stay for some time: a draft may show their pictures. */
    fun clean(inUse: Set<String>, now: Long) {
        val names = inUse.map { it.substringBefore('.') }
        folder.listFiles()?.filter { file -> now - file.lastModified() > KEEP && names.none { file.name.startsWith(it) } }?.forEach { it.delete() }
    }

    private companion object { const val KEEP = 30L * 86_400_000 }
}
