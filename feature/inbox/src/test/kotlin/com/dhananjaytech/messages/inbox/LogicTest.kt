package com.dhananjaytech.messages.inbox

import androidx.test.core.app.ApplicationProvider
import com.dhananjaytech.messages.inbox.row.RowMaker
import com.dhananjaytech.messages.inbox.row.RowPrefs
import com.dhananjaytech.messages.inbox.row.companyLetters
import com.dhananjaytech.messages.inbox.search.AmountRange
import com.dhananjaytech.messages.inbox.search.DayRange
import com.dhananjaytech.messages.inbox.search.Filters
import com.dhananjaytech.messages.inbox.search.dayChoices
import com.dhananjaytech.messages.inbox.search.excerpt
import com.dhananjaytech.messages.inbox.search.range
import com.dhananjaytech.messages.inbox.select.Pick
import com.dhananjaytech.messages.inbox.select.Picks
import com.dhananjaytech.messages.inbox.select.Selection
import com.dhananjaytech.messages.inbox.select.picks
import com.dhananjaytech.messages.inbox.text.Words
import com.dhananjaytech.messages.inbox.text.dots
import com.dhananjaytech.messages.inbox.text.signed
import com.dhananjaytech.messages.inbox.text.spaced
import com.dhananjaytech.messages.inbox.text.text
import com.dhananjaytech.messages.intel.Money
import com.dhananjaytech.messages.model.CategoryId
import com.dhananjaytech.messages.model.ChatMark
import com.dhananjaytech.messages.model.ConversationId
import com.dhananjaytech.messages.model.SimFilter
import com.dhananjaytech.messages.model.SimId
import com.dhananjaytech.messages.model.settings.CodeGrouping
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LogicTest {
    @Test fun amounts() {
        assertEquals("₹1,73,144", Money(17314400).text())
        assertEquals("−₹1,856.50", Money(185650).signed(incoming = false))
        assertEquals("+₹92,500", Money(9250000).signed(incoming = true))
        assertEquals("$1,234,567", Money(123456700, "USD").text())
    }

    @Test fun codes() {
        assertEquals("482 916", spaced("482916"))
        assertEquals("6071", spaced("6071"))
        assertEquals("G-81920", spaced("G-81920"))
        assertEquals("48 29 16", spaced("482916", CodeGrouping.PAIRS))
        assertEquals("482916", spaced("482916", CodeGrouping.NONE))
        assertEquals("••• •••", dots(spaced("482916")))
    }

    @Test fun companiesShowTwoLetters() {
        assertEquals(listOf("SH", "Sw", "SB", "AS", "Ai"), listOf("Star Health", "Swiggy", "State Bank of India", "AK-SCHOOL", "airtel").map { companyLetters(it) })
        assertEquals("मह", companyLetters("महावितरण"))
        assertEquals(null, companyLetters("56161"))
    }

    @Test fun aLongMessageIsCutAroundTheMatch() {
        val body = "Dear customer,\nthank you for your order with us today.\nYour cake   arrives at five and the driver will call."
        val at = body.indexOf("cake")
        val (text, matches) = excerpt(body, listOf(at until at + 4))
        assertTrue(text.startsWith("… "))
        assertFalse('\n' in text)
        assertEquals("cake", text.substring(matches.single()))
        val (whole, first) = excerpt("cake at 5", listOf(0..3))
        assertEquals("cake at 5", whole)
        assertEquals(0..3, first.single())
        assertEquals("" to emptyList<IntRange>(), excerpt("", emptyList()))
    }

    @Test fun filtersBecomeAQuery() {
        val zone = ZoneId.of("Asia/Kolkata")
        assertTrue(Filters().query("  ", zone, null).isEmpty)
        assertFalse(Filters(sim = SimFilter.One(SimId(1))).query("", zone, null).isEmpty)
        val day = LocalDate.of(2026, 12, 25)
        val q = Filters(amount = AmountRange(100, null), days = DayRange(day, day)).query(" tea ", zone, ConversationId("t1"))
        assertEquals("tea", q.text)
        assertEquals(10_000L, q.minAmount!!.minor)
        assertEquals(86_400_000L, q.until!! - q.from!!)
        assertEquals(ConversationId("t1"), q.conversationId)
        val (days, months) = dayChoices(day)
        assertEquals(LocalDate.of(2026, 12, 19), days[1].from)
        assertEquals(12, months.size)
        assertEquals(LocalDate.of(2026, 2, 28), months[10].range().to)
    }

    @Test fun aDragCanGrowAndShrink() {
        fun ids(vararg n: Int) = n.map { ConversationId("c$it") }.toSet()
        val s = Selection<ConversationId>()
        s.start(ConversationId("c1"))
        s.dragFrom(ConversationId("c3"))
        s.dragOver(ids(3, 4, 5))
        assertEquals(ids(1, 3, 4, 5), s.ids)
        s.dragOver(ids(3, 4))
        assertEquals(ids(1, 3, 4), s.ids)
        // Starting on a picked row takes rows out.
        s.dragFrom(ConversationId("c4"))
        s.dragOver(ids(3, 4))
        assertEquals(ids(1), s.ids)
        s.keep(ids(2))
        assertEquals(0, s.size)
    }

    /** Every set holds what a question to each chat would give. */
    @Test fun picksAreMadeInOnePass() {
        val zone = ZoneId.of("Asia/Kolkata")
        val today = LocalDate.of(2026, 12, 25)
        val maker = RowMaker(Words(ApplicationProvider.getApplicationContext(), zone, Locale.forLanguageTag("en-IN"), false), today, RowPrefs(), emptyList())
        val chats = List(400) { n ->
            val at = today.minusDays(n / 2L).atTime(9, 0).atZone(zone).toInstant().toEpochMilli().takeIf { n != 7 }
            ChatMark(ConversationId("c$n"), at, n % 3, if (n % 5 == 0) CategoryId.OFFERS else CategoryId.PERSONAL, n % 50 == 0, n % 7 == 0, n % 11 == 0)
        }
        fun ids(test: (ChatMark) -> Boolean) = chats.filter(test).mapTo(HashSet()) { it.id }
        val picks = maker.picks(chats) { it.pinned }
        val old = today.minusDays(30).atStartOfDay(zone).toInstant().toEpochMilli()
        assertEquals(ids { true }, picks.all)
        assertEquals(ids { it.pinned }, picks.pinned)
        assertEquals(ids { it.muted }, picks.muted)
        assertEquals(
            mapOf(
                Pick.UNREAD to ids { it.unread > 0 }, Pick.READ to ids { it.unread == 0 }, Pick.CODES to ids { it.code },
                Pick.OFFERS to ids { it.category == CategoryId.OFFERS }, Pick.OLDER to ids { (it.at ?: Long.MAX_VALUE) < old },
            ),
            picks.quick,
        )
        assertEquals(chats.groupBy({ if (it.pinned) Picks.PINNED else maker.group(it.at).key }, { it.id }).mapValues { it.value.toSet() }, picks.groups)
        assertFalse("no empty choice", Pick.CODES in maker.picks(chats.filter { !it.code }) { false }.quick)
    }
}
