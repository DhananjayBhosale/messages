package com.dhananjaytech.messages.data

import android.Manifest
import android.app.Application
import com.dhananjaytech.messages.model.ConversationKind
import com.dhananjaytech.messages.model.settings.AppLanguage
import kotlinx.coroutines.flow.first
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ContactsTest : DataTest() {
    private val app get() = shadowOf(context as Application)
    private val asha = "+919000000001"
    private fun contacts() = FakeContacts.install().also { app.grantPermissions(Manifest.permission.READ_CONTACTS) }
    private suspend fun all() = data.contacts.all().first()
    private suspend fun names() = all().map { it.name }

    @Test fun everybodyIsThereInTheOrderOfTheLanguage() = test {
        val phone = contacts()
        phone.people += mapOf("90000 00001" to "ravi", "90000 00002" to "Asha", "90000 00003" to "Émile", "90000 00004" to "Zoya", "90000 00005" to "1 Taxi", "90000 00006" to "*Milk", "90000 00007" to "कमला", "90000 00008" to "Farah")
        data.syncer.refreshContacts()
        assertEquals(listOf("*Milk", "1 Taxi", "Asha", "Émile", "Farah", "ravi", "Zoya", "कमला"), names())
        assertEquals(names(), data.contacts.search("9").map { it.name }, "a search has no end at 20 either")
        assertEquals("कमला", data.contacts.search("कम").single().name)
    }

    @Test fun thousandsAreAllThere() = test {
        val phone = contacts()
        repeat(5_000) { phone.people["+9190000%05d".format(it)] = "Person $it" }
        data.syncer.refreshContacts()
        assertEquals(5_000, all().size)
        assertEquals(5_000, data.contacts.search("person").size)
        val from = System.nanoTime()
        repeat(5) { data.contacts.search("pers") }
        println("CONTACTS search in 5000: ${(System.nanoTime() - from) / 5_000_000} ms")
    }

    @Test fun eachNumberOfAPersonOnce() = test {
        val phone = contacts()
        phone.others += listOf(Triple("090000 00001", "Asha", false), Triple("+91 90000 00001", "Asha", false), Triple("90000 00002", "Asha", false), Triple("57575", "Taxi", false))
        data.syncer.refreshContacts()
        assertEquals(listOf("Asha", "Asha", "Taxi"), names())
        assertEquals(3, all().map { data.contacts.numberKey(it.address) }.distinct().size)
        assertEquals("Taxi", data.contacts.search("5757").single().name)
    }

    /** A family with one number: the chat has one name, and each of them can be found. */
    @Test fun twoContactsWithOneNumber() = test {
        val phone = contacts()
        phone.others += listOf(Triple("90000 00001", "Ravi", true), Triple("+919000000001", "Asha", false), Triple("90000 00001", "9000000001", false), Triple("90000 00001", "+", false))
        this.phone.sms(asha, "hello", NOW)
        data.syncer.sync()
        data.syncer.refreshContacts()
        assertEquals("Ravi", inbox().single().title, "his default number")
        assertEquals("Asha", data.contacts.search("ash").single().name)
        assertEquals("Ravi", data.contacts.named("90000 00001").name)
        phone.others.removeAt(0)
        data.syncer.refreshContacts()
        assertEquals("Asha", inbox().single().title, "never the number or the sign that some app wrote as a name")
    }

    @Test fun aContactWithoutANameIsThereWithItsNumber() = test {
        contacts().others += Triple("90000 00001", null, false)
        data.syncer.refreshContacts()
        assertEquals("90000 00001", all().single().let { it.name ?: it.address })
    }

    /** The first read was cut off, and nothing in the contacts changed since then. */
    @Test fun aReadThatWasCutOffIsDoneAgain() = test {
        val phone = contacts()
        phone.changedAt = NOW
        phone.people += mapOf("90000 00001" to "Asha", "90000 00002" to "Ravi", "90000 00003" to "Zoya")
        phone.cutAfter = 1
        data.syncer.refreshContacts(onlyIfChanged = true)
        phone.cutAfter = null
        phone.breaks = true
        data.syncer.refreshContacts(onlyIfChanged = true)
        phone.breaks = false
        data.syncer.refreshContacts(onlyIfChanged = true)
        assertEquals(listOf("Asha", "Ravi", "Zoya"), names())
        phone.cutAfter = 1
        data.syncer.refreshContacts()
        assertEquals(3, all().size, "nobody goes")
        val reads = phone.reads
        phone.cutAfter = null
        data.syncer.refreshContacts(onlyIfChanged = true)
        assertEquals(reads, phone.reads, "and nothing is read when nothing changed")
    }

    @Test fun thePermissionComesLater() = test {
        val phone = FakeContacts.install()
        phone.changedAt = NOW
        phone.people["90000 00001"] = "Asha"
        data.syncer.refreshContacts(onlyIfChanged = true)
        assertEquals(emptyList(), names())
        app.grantPermissions(Manifest.permission.READ_CONTACTS)
        data.syncer.refreshContacts(onlyIfChanged = true)
        assertEquals(listOf("Asha"), names())
    }

    /** A short or foreign number that ends alike is somebody else. */
    @Test fun aContactTakesNoOtherChat() = test {
        contacts().people += mapOf("00001" to "Taxi", "+1 900 000 0001" to "Aarav", "4000 00001" to "Bina")
        phone.sms(asha, "hello", NOW)
        phone.sms("VM-SHOPIN-S", "a sale", NOW - MIN)
        data.syncer.sync()
        data.syncer.refreshContacts()
        assertEquals(setOf(asha, "Shopin"), inbox().mapTo(HashSet()) { it.title })
        assertEquals(1, inbox().count { it.kind == ConversationKind.COMPANY })
    }

    @Test fun theOrderFollowsTheLanguage() = test {
        val before = Locale.getDefault()
        try {
            contacts().people += mapOf("90000 00001" to "Zoya", "90000 00002" to "कमला", "90000 00003" to "अजय", "90000 00004" to "ऍनी", "90000 00005" to "एकता")
            data.syncer.refreshContacts()
            assertEquals("Zoya", names().first())
            assertTrue(names().indexOf("ऍनी") < names().indexOf("एकता"), "English does not know the order of Hindi")
            Locale.setDefault(Locale.forLanguageTag("hi-IN"))
            assertTrue(names().indexOf("अजय") < names().indexOf("कमला"))
            Locale.setDefault(before)
            data.settings.update { it.copy(language = it.language.copy(app = AppLanguage.HINDI)) }
            assertTrue(names().indexOf("एकता") < names().indexOf("ऍनी"), "the language of the app counts more than the one of the phone")
        } finally { Locale.setDefault(before) }
    }
}
