package com.dhananjaytech.messages.model

import java.util.Base64

/**
 * "proto:CjoKEw…": Google Messages keeps its own record of an RCS message in Android's store, in a field for words.
 * Nobody wrote it and nobody can read it, so it is never shown. Android's store keeps it.
 */
object RcsRecord {
    private const val START = "proto:"
    /** One word in base64. A person's "proto: draft 2" is none. */
    private val begin = Regex("""(?m)^[ \t]*proto:([A-Za-z0-9+/_-]{40,}={0,2})[ \t]*(?:\r?\n|\z)""")
    /** Base64 can also come in lines of [LINE] characters. */
    private val more = Regex("""([A-Za-z0-9+/_-]{2,76}={0,2})[ \t]*(?:\r?\n|\z)""")
    private const val LINE = 76

    private fun isMixed(text: String) = text.any { it in 'a'..'z' } && text.any { it in 'A'..'Z' } && text.any { it in '0'..'9' }

    /** [text] without the lines of such a record: empty when nothing else is there. */
    fun without(text: String): String {
        if (START !in text) return text
        val records = begin.findAll(text).filter { isMixed(it.groupValues[1]) }.map { it.range.first until end(text, it) }.toList()
        return if (records.isEmpty()) text else records.asReversed().fold(text) { rest, record -> rest.removeRange(record) }.trim('\n', '\r')
    }

    /** Where the record that begins with [found] ends. The line behind a full one can also be a word of the user, such as "Good" or "1234". */
    private fun end(text: String, found: MatchResult): Int {
        var record = found.groupValues[1]
        var line = record
        var end = found.range.last + 1
        while (line.length == LINE && '=' !in line) {
            val next = more.matchAt(text, end) ?: break
            line = next.groupValues[1]
            if (line.length % 4 != 0 || line.length < LINE && '=' !in line && !(isCut(record) ?: isMixed(line))) break
            record += line
            end = next.range.last + 1
        }
        return end
    }

    /** A record is a row of fields, each with its number, type and length (protobuf). True = its last field goes on. Null = these are no such fields. */
    private fun isCut(record: String): Boolean? = try {
        val bytes = Base64.getDecoder().decode(record.replace('-', '+').replace('_', '/'))
        var at = 0
        fun number(): Long {
            var value = 0L
            for (place in 0..63 step 7) bytes[at++].toLong().let { value = value or ((it and 0x7F) shl place); if (it >= 0) return value }
            throw IllegalArgumentException()
        }
        while (at < bytes.size) {
            val key = number()
            val length = when ((key and 7).toInt()) { 0 -> { number(); 0 } 1 -> 8L; 2 -> number(); 5 -> 4L; else -> -1 }
            require(key ushr 3 > 0 && length >= 0)
            at += minOf(length, bytes.size + 1L).toInt()
        }
        at > bytes.size
    } catch (_: IndexOutOfBoundsException) { true } catch (_: IllegalArgumentException) { null }
}
