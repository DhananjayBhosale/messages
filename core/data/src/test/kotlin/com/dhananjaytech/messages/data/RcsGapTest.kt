package com.dhananjaytech.messages.data

import android.content.ContentValues
import com.dhananjaytech.messages.data.index.Senders
import com.dhananjaytech.messages.data.provider.RcsCard
import com.dhananjaytech.messages.intel.RuleIntel
import com.dhananjaytech.messages.model.CategoryId
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Business RCS that Google Messages left in Android's store. All names and texts are invented. */
class RcsGapTest : DataTest() {
    private val own = "+919000000091"

    private fun envelope(sender: String, thread: Long, secondsAgo: Long): Long {
        val id = phone.db.insertOrThrow("mms", null, ContentValues().apply {
            put("thread_id", thread); put("date", NOW / 1000 - secondsAgo); put("msg_box", 1); put("m_type", 132); put("sub_id", 1); put("tr_id", "proto:abc")
        })
        for ((who, type) in listOf(sender to 137, sender to 130, own to 151)) phone.db.execSQL("INSERT INTO addr VALUES(?, ?, ?)", arrayOf<Any>(id, who, type))
        return id
    }

    private fun card(sender: String, title: String, text: String, thread: Long, secondsAgo: Long = 60) {
        val id = envelope(sender, thread, secondsAgo)
        val json = """{"message":{"generalPurposeCard":{"layout":{"cardOrientation":"VERTICAL"},"content":{"media":{"mediaUrl":"https://example.com/a.jpg","mediaContentType":"image/jpeg"},"title":"$title","description":"$text","suggestions":[{"action":{"displayText":"Open","urlAction":{"openUrl":{"url":"https://example.com/x"}},"postback":{"data":"p"}}}]}}}}"""
        val part = phone.db.insertOrThrow("part", null, ContentValues().apply { put("mid", id); put("ct", "application/vnd.gsma.botmessage.v1.0+json") })
        phone.files[part] = json.encodeToByteArray()
        phone.files[phone.db.insertOrThrow("part", null, ContentValues().apply { put("mid", id); put("ct", "image/jpeg") })] = "photo".encodeToByteArray()
    }

    private fun plain(sender: String, text: String, thread: Long, secondsAgo: Long = 60) {
        val id = envelope(sender, thread, secondsAgo)
        phone.db.execSQL("INSERT INTO part(mid, ct, text) VALUES(?, 'text/plain', ?)", arrayOf<Any>(id, text))
    }

    private fun real() { close(); start(engine = RuleIntel()) }
    private fun stored() = rows("SELECT address, body, category, chat FROM message ORDER BY at")

    @Test fun plainBusinessTextIsShown() = test {
        real(); plain("shopdemo_ab12_agent@rbm.goog", "Your order 4471 has been shipped", phone.thread("bot-77x@bot.rcs.google.com"))
        data.syncer.sync()
        assertEquals(1, stored().size)
    }

    @Test fun businessCardIsShownWithItsText() = test {
        real(); card("shopdemo_ab12_agent@rbm.goog", "Weekend sale", "Flat 50% off on shoes. Use code SHOE50 till Sunday", phone.thread("bot-77x@bot.rcs.google.com"))
        data.syncer.sync()
        assertTrue(stored().single().contains("Flat 50% off on shoes"), stored().toString())
    }

    @Test fun businessCardsAreSorted() = test {
        real()
        val thread = phone.thread("bot-77x@bot.rcs.google.com")
        card("shopdemo_ab12_agent@rbm.goog", "Weekend sale", "Flat 50% off on shoes. Use code SHOE50 till Sunday. Shop now", thread, 300)
        plain("shopdemo_ab12_agent@rbm.goog", "482913 is your OTP to log in to ShopDemo. Do not share it with anyone.", thread, 200)
        data.syncer.sync()
        assertEquals(listOf("offers", "otp"), rows("SELECT category FROM message ORDER BY at"))
    }

    @Test fun aBusinessIsNotAPerson() = test {
        real(); plain("shopdemo_ab12_agent@rbm.goog", "Your order 4471 has been shipped", phone.thread("bot-77x@bot.rcs.google.com"))
        data.syncer.sync()
        val chat = rows("SELECT chat FROM message").single()
        assertFalse(Senders.isPerson(chat), chat)
    }

    /** A guard for the fix: a stranger in a chat of somebody else must still wait. */
    @Test fun aBusinessInAChatOfAPersonStillWaits() = test {
        real(); plain("shopdemo_ab12_agent@rbm.goog", "Private", phone.thread("+919000000001"))
        data.syncer.sync()
        assertEquals(0, stored().size)
    }

    @Test fun onePaymentToldByRcsAndSmsCountsOnce() = test {
        real()
        phone.sms("VM-HDFCBK-S", "Rs.499.00 debited from a/c XX1234 on 25-12-26 to VPA shop@upi. UPI Ref 636012345678", NOW - 120_000)
        plain("hdfcdemo_cd34_agent@rbm.goog", "Rs.499.00 debited from a/c XX1234 on 25-12-26 to VPA shop@upi. UPI Ref 636012345678", phone.thread("bot-88y@bot.rcs.google.com"))
        data.syncer.sync()
        assertEquals(listOf("2|1"), rows("SELECT COUNT(*), SUM(same IS NULL) FROM money_entry"))
    }

    private val shop = "shopdemo_a1b2c3d4_agent@rbm.goog"
    private val bot = "bot-77x@bot.rcs.google.com"

    private fun reply(text: String, thread: Long, secondsAgo: Long): Long {
        val id = phone.db.insertOrThrow("mms", null, ContentValues().apply {
            put("thread_id", thread); put("date", NOW / 1000 - secondsAgo); put("msg_box", 2); put("m_type", 128); put("sub_id", 1); put("tr_id", "proto:def")
        })
        for ((who, type) in listOf(own to 137, bot to 151)) phone.db.execSQL("INSERT INTO addr VALUES(?, ?, ?)", arrayOf<Any>(id, who, type))
        phone.db.execSQL("INSERT INTO part(mid, ct, text) VALUES(?, 'text/plain', ?)", arrayOf<Any>(id, text))
        return id
    }

    @Test fun aReplyIsInTheChatOfTheBusinessAndNobodyCanAnswerThere() = test {
        real()
        val thread = phone.thread(bot)
        plain(shop, "Your order 4471 has been shipped", thread, 300)
        reply("STOP", thread, 200)
        data.syncer.sync()
        assertEquals(1, rows("SELECT DISTINCT chat FROM message").size)
        val chat = inbox().single()
        assertEquals("Shopdemo", chat.title)
        assertFalse(chat.canReply)
        assertEquals(listOf("STOP", "Your order 4471 has been shipped"), bodies(chat))
    }

    @Test fun aReplyAloneIsNoChatWithAPerson() = test {
        real(); reply("Hello", phone.thread(bot), 200)
        data.syncer.sync()
        val chat = inbox().single()
        assertFalse(chat.canReply)
        assertFalse(Senders.isPerson(rows("SELECT chat FROM message").single()))
    }

    /** What an app from before this change left behind: a message that waits for ever, and a reply in a chat of its own. */
    @Test fun anUpdateBringsBackWhatWasHidden() = test {
        real()
        val thread = phone.thread(bot)
        plain(shop, "Your order 4471 has been shipped", thread, 300)
        reply("STOP", thread, 200)
        data.syncer.sync()
        phone.db.execSQL("UPDATE canonical SET address = '+919000000001' WHERE address = '$bot'")
        plain(shop, "Your order 4471 is out for delivery", thread, 100)
        data.syncer.sync()
        assertEquals(2, stored().size)
        phone.db.execSQL("UPDATE canonical SET address = '$bot' WHERE address = '+919000000001'")
        val now = data.db.user().meta("readBy")!!
        val waits = data.db.user().meta("compared")!!.split('#')
        assertEquals(2, waits.size)
        val picture = waits[1].split(' ')
        data.db.openHelper.writableDatabase.apply {
            execSQL("UPDATE meta SET value = ? WHERE `key` = 'compared'", arrayOf("${waits[0]}#${picture[0]} ${picture[1]} ${listOf(bot).hashCode()} ${Long.MAX_VALUE} 3"))
            execSQL("UPDATE message SET address = '$bot', chat = 'mail:$bot', conversation = 'mail:$bot', starred = 1 WHERE outgoing = 1")
        }
        restarted()
        data.syncer.sync(onlyIfChanged = true)
        assertEquals(2, stored().size, "the same engine does not look again")

        data.db.openHelper.writableDatabase.execSQL("UPDATE meta SET value = '27.${now.substringAfter('.')}' WHERE `key` = 'readBy'")
        restarted()
        data.syncer.sync(onlyIfChanged = true)
        assertEquals(3, stored().size)
        assertEquals(1, rows("SELECT DISTINCT chat FROM message").size, stored().toString())
        assertEquals(listOf("STOP|1"), rows("SELECT body, starred FROM message WHERE outgoing = 1"))
        assertTrue(inbox().none { it.canReply })
        assertEquals(now, data.db.user().meta("readBy"))
    }

    private fun restarted() { close(); start(engine = RuleIntel()) }

    @Test fun aCardThatIsNoneIsNoText() {
        for (json in listOf("", "{}", "[]", "no json", """{"message":{}}""", """{"message":{"generalPurposeCard":{"content":{}}}}""")) assertEquals(null, RcsCard.text(json), json)
        val two = """{"message":{"generalPurposeCardCarousel":{"content":[{"title":"One"},{"title":"Two","description":"More"}]}}}"""
        assertEquals("One\nTwo\nMore", RcsCard.text(two))
    }
}
