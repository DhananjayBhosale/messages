package com.dhananjaytech.messages.model

import java.util.Base64
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

class RcsRecordTest {
    private val bytes = Random(7).nextBytes(180)
    private val record = "proto:" + Base64.getEncoder().encodeToString(bytes)

    @Test fun aRecordIsNoText() {
        assertEquals("", RcsRecord.without(record))
        assertEquals("", RcsRecord.without(" $record\n"))
        assertEquals("", RcsRecord.without("proto:" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)))
        for (size in listOf(57, 114, 115, 180)) assertEquals("", RcsRecord.without("proto:" + Base64.getMimeEncoder(76, "\n".encodeToByteArray()).encodeToString(bytes.copyOf(size))), "$size bytes in lines")
    }

    @Test fun theWordsBesideItStay() {
        assertEquals("See you at six", RcsRecord.without("See you at six\n$record"))
        assertEquals("See you at six\nBring tea", RcsRecord.without("$record\nSee you at six\nBring tea"))
    }

    /** A full line of 76 characters can be the end of the record, and the next line a word that also is base64. */
    @Test fun aWordBehindAFullLineStays() {
        fun lines(bytes: ByteArray) = "proto:" + Base64.getMimeEncoder(76, "\n".encodeToByteArray()).encodeToString(bytes)
        /** One field with [size] bytes, as Google Messages writes them. */
        fun field(size: Int) = byteArrayOf(0x0A, size.toByte()) + Random(5).nextBytes(size)
        for (word in listOf("Hello", "Good", "1234", "Seeyou", "482913", "Tomorrow", "9000000001", "Ab12")) {
            for (end in listOf("", "\n", "\nand more words")) assertEquals((word + end).trimEnd('\n'), RcsRecord.without(lines(field(55)) + "\n$word$end"), "$word behind a whole record")
            if (word != "Ab12") assertEquals(word, RcsRecord.without(lines(bytes.copyOf(57)) + "\n$word"), "$word behind bytes that are no fields")
        }
        // The rest of a record that goes on is no word, however short it is.
        for (size in 56..125) assertEquals("", RcsRecord.without(lines(field(size))), "a field of $size bytes")
        assertEquals("Good", RcsRecord.without(lines(field(58)) + "\nGood"))
    }

    @Test fun whatAPersonWritesStays() {
        for (text in listOf("proto: draft 2", "proto:draft", "proto:", "The proto: field starts with $record", "proto:https://example.com/a/very/long/address/of/a/page/2026", "proto:src/main/java/com/example/messages/store", "$record and more words", "PROTO:" + record.drop(6)))
            assertEquals(text, RcsRecord.without(text))
    }
}
