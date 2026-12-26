package com.dhananjaytech.messages.inbox

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.dhananjaytech.messages.design.theme.DesignSpec
import com.dhananjaytech.messages.design.theme.contrast
import com.dhananjaytech.messages.fake.FakeAppGraph
import com.dhananjaytech.messages.fake.FakeData
import com.dhananjaytech.messages.inbox.common.HomeMemory
import com.dhananjaytech.messages.inbox.home.CardUi
import com.dhananjaytech.messages.inbox.home.CardsUi
import com.dhananjaytech.messages.inbox.home.Doorbell
import com.dhananjaytech.messages.inbox.home.SectionMaker
import com.dhananjaytech.messages.inbox.home.byTime
import com.dhananjaytech.messages.inbox.home.landing
import com.dhananjaytech.messages.inbox.home.veilOver
import com.dhananjaytech.messages.inbox.row.Fact
import com.dhananjaytech.messages.inbox.row.RowMaker
import com.dhananjaytech.messages.inbox.row.RowPrefs
import com.dhananjaytech.messages.inbox.row.RowUi
import com.dhananjaytech.messages.inbox.row.styles
import com.dhananjaytech.messages.inbox.text.Words
import com.dhananjaytech.messages.intel.Money
import com.dhananjaytech.messages.model.AppGraph
import com.dhananjaytech.messages.model.BackupRepository
import com.dhananjaytech.messages.model.BackupState
import com.dhananjaytech.messages.model.CategoryId
import com.dhananjaytech.messages.model.ConversationId
import com.dhananjaytech.messages.model.ConversationKind
import com.dhananjaytech.messages.model.MessageId
import com.dhananjaytech.messages.model.Reminder
import com.dhananjaytech.messages.model.ReminderId
import com.dhananjaytech.messages.model.ReminderKind
import com.dhananjaytech.messages.model.SearchQuery
import com.dhananjaytech.messages.model.SimLook
import com.dhananjaytech.messages.model.SimSettings
import com.dhananjaytech.messages.model.UndoKind
import com.dhananjaytech.messages.model.settings.ChatWallpaper
import com.dhananjaytech.messages.model.settings.HomeSectionKind
import com.dhananjaytech.messages.model.settings.NotifyMode
import com.dhananjaytech.messages.model.settings.SectionSize
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

private const val WIDE = "en-rIN-w900dp-h1700dp-xhdpi"

/** What the third review changed. */
class ReviewTest : Stage() {
    private val zone = ZoneId.of("Asia/Kolkata")
    private val today = LocalDate.of(2026, 12, 25)
    private fun maker() = RowMaker(Words(ApplicationProvider.getApplicationContext(), zone, Locale.forLanguageTag("en-IN"), false), today, RowPrefs(), emptyList())
    private fun rowOf(id: String): RowUi = maker().row(graph().chat(id)!!)
    private fun nodes(text: String) = rule.onAllNodes(hasText(text, true) or hasContentDescription(text, true), useUnmergedTree = true).fetchSemanticsNodes()
    private fun texts(text: String) = rule.onAllNodesWithText(text, substring = true, useUnmergedTree = true).fetchSemanticsNodes().size
    private fun row(title: String) = rule.onAllNodesWithText(title, useUnmergedTree = true).onFirst()
    private fun tab(name: String) = rule.onNode(hasContentDescription(name, substring = true) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
    private fun seen() = memory().getString("seen", null).orEmpty().split('\n').filter { it.isNotEmpty() }

    // ---------- bold until it was seen ----------

    @Test @Config(qualifiers = WIDE) fun aCompanyIsSeenAfterTwoSecondsAndStaysUnread() {
        val chats = OwnChats(graph().conversations) { if (it.kind == ConversationKind.COMPANY) it.copy(unreadCount = 2) else it }
        rule.mainClock.autoAdvance = true
        home(graph().with(chats))
        assertEquals("too early", emptyList<String>(), seen())
        rule.mainClock.advanceTimeBy(2_200)
        rule.waitForIdle()
        val ids = seen()
        val offer = chats.all.value.first { it.id.value == "t12" }
        assertTrue("$ids", offer.last!!.id.value in ids)
        // People are not part of this, and the phone's own count does not change.
        val people = chats.all.value.filter { it.kind != ConversationKind.COMPANY }.map { it.last!!.id.value }
        assertTrue(ids.none { it in people })
        assertTrue(chats.all.value.filter { it.kind == ConversationKind.COMPANY }.all { it.unreadCount == 2 })
    }

    @Test fun moneyOutScamsAndDueBillsStayBoldUntilTheyAreOpened() {
        val memory = HomeMemory()
        val model = InboxModel(graph(), memory)
        fun bold(id: String): Pair<Boolean, Boolean> {
            val row = rowOf(id).copy(unread = 1)
            val before = model.isBold(row)
            model.saw(row.messageId!!)
            return before to model.isBold(row)
        }
        // Money that left, a bill that is due, a scam: only opening them helps.
        listOf("t3", "t4", "t10").forEach { assertEquals(it, true to true, bold(it)) }
        // A parcel, an offer, a salary: seen is enough.
        listOf("t6", "t12", "t13").forEach { assertEquals(it, true to false, bold(it)) }
        // A person is bold until the chat is read.
        assertEquals(true to true, bold("t2"))
        assertFalse("read", model.isBold(rowOf("t3").copy(unread = 0)))
    }

    @Test fun boldUntilSeenCanBeSwitchedOff() {
        val s = Proto.copy(screens = Proto.screens.copy(inbox = Proto.screens.inbox.copy(boldUntilSeen = false)))
        val model = InboxModel(graph(s))
        val row = rowOf("t6").copy(unread = 1)
        model.saw(row.messageId!!)
        assertTrue(model.isBold(row))
    }

    @Test fun whatWasSeenIsRememberedByTheNextStart() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        HomeMemory.of(context).run { see(MessageId("a")); ask(ConversationId("c")) }
        val next = HomeMemory.of(context)
        assertEquals(setOf("a"), next.seen)
        assertEquals(setOf("c"), next.asked)
    }

    // ---------- one fact, one place ----------

    @Test fun aRowBesideItsCardSaysOnlyTheDay() {
        val bill = rowOf("t4")
        assertNotNull(bill.fact)
        assertEquals("Due 28 Dec", bill.brief!!.snippet.text)
        assertNull(bill.brief.fact)
        assertFalse(bill.brief.spoken.contains("2,084"))
        assertTrue((rowOf("t6").fact as Fact.Code).code == "6071")
        assertNull("the code is on the card", rowOf("t6").brief!!.fact)
        assertNull("the seat is on the card", rowOf("t7").brief!!.fact)
        assertNull("no card for a payment", rowOf("t3").brief)
        // A one-line list says the time in the row, and beside the card it does not.
        val one = maker().lines(true).row(graph().chat("t7")!!)
        assertTrue(one.snippet.text, "7:15" in one.snippet.text)
        assertEquals("Tomorrow Pune to Mumbai CSMT", one.brief!!.snippet.text)
    }

    @Test @Config(qualifiers = WIDE) fun homeDoesNotSayAFactTwice() {
        val graph = home()
        // "₹2,084, in 3 days" on the card, "6071" on the parcel, "C2 41" on the trip.
        listOf("2,084", "6071", "C2 41").forEach { assertEquals(it, 1, texts(it)) }
        assertEquals("Due 28 Dec", 1, texts("Due 28 Dec"))
        // Without the card the row says it all again.
        runBlocking { graph.settings.update { it.section(HomeSectionKind.BILLS, on = false) } }
        rule.waitUntil(8_000) { texts("in 3 days") == 1 && rule.onAllNodesWithText("₹2,084", useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
    }

    // ---------- the SIM ----------

    @Test fun twoSimsWithTheSameLetterGetNumbersAndTheNameIsAChoice() {
        val sims = runBlocking { graph().sims.sims.first() }.map { it.copy(label = "Jio " + it.id, shortName = null) }
        assertEquals(listOf("1", "2"), sims.styles().map { it.short })
        val s = Proto.copy(screens = Proto.screens.copy(inbox = Proto.screens.inbox.copy(simNames = true)))
        home(graph(s))
        assertTrue("the whole name", texts("Airtel") > 1)
        shoot("inbox_sim_names")
    }

    // ---------- the strip ----------

    @Test fun theSoonestCardStandsFirstWhateverItsKind() {
        fun card(key: String, kind: HomeSectionKind, day: Int?) = rowOf("t6").let { CardUi(key, kind, key, "", it.picture as com.dhananjaytech.messages.inbox.row.Picture.Icon, null, null, at = day?.let { d -> FakeData.dec(d, 9, 0) }) }
        val sections = listOf(
            CardsUi(HomeSectionKind.BILLS, Proto.home.sections[1].size, listOf(card("bill in 8 days", HomeSectionKind.BILLS, 31), card("late bill", HomeSectionKind.BILLS, 23)), null, null),
            CardsUi(HomeSectionKind.TRIPS, Proto.home.sections[1].size, listOf(card("trip", HomeSectionKind.TRIPS, 26)), null, null),
            CardsUi(HomeSectionKind.PARCELS, Proto.home.sections[1].size, listOf(card("parcel", HomeSectionKind.PARCELS, 25), card("no day", HomeSectionKind.PARCELS, null)), null, null),
        )
        assertEquals(listOf("late bill", "parcel", "trip", "bill in 8 days", "no day"), sections.byTime().map { it.second.key })
    }

    @Test fun aLateBillSaysWhichWordsAreRed() {
        fun bill(day: Int) = SectionMaker(maker()).reminder(Reminder(ReminderId("x"), ReminderKind.BILL, "Airtel", FakeData.dec(day, 9, 0), amount = Money(49_900)), HomeSectionKind.BILLS)
        assertEquals("₹499, 2 days late", bill(23).sub)
        assertEquals("2 days late", bill(23).late)
        assertNull(bill(25).late)
        assertNull(bill(28).late)
    }

    // ---------- the trip of today ----------

    private fun travelDay(hour: Int = 6): FakeAppGraph = graph().also { it.clock.time = FakeData.dec(26, hour, 0) }

    @Test @Config(qualifiers = WIDE) fun theTripOfTodayTakesTheTicketPlace() {
        home(travelDay(), waitFor = "PNR 0000000123")
        val ticket = rule.onNode(hasContentDescription("PNR 0000000123", substring = true)).fetchSemanticsNode()
        val says = ticket.config[SemanticsProperties.ContentDescription].single()
        listOf("Pune to Mumbai CSMT", "7:15 AM", "C2 41").forEach { assertTrue("$says: $it", it in says) }
        await("Rohan Kulkarni", substring = true)
        shoot("trip_today")
        // The card is gone: one fact, one place.
        assertEquals(0, rule.onAllNodesWithText("Pune to Mumbai CSMT").fetchSemanticsNodes().size)
        rule.runOnIdle { ticket.config[SemanticsActions.CustomActions].single { it.label == "Copy PNR" }.action() }
        await("PNR copied")
        val clip = ApplicationProvider.getApplicationContext<Context>().getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text?.toString()
        assertEquals("0000000123", clip)
        rule.runOnIdle { ticket.config[SemanticsActions.OnClick].action!!() }
        assertEquals("message m7", opened.last())
    }

    @Test fun aLiveCodeAndATripThatIsOverLeaveThePlaceAlone() {
        val trips = runBlocking { graph().reminders.reminder(ReminderId("r3")).first()!! }
        val place = Proto.home.sections.first { it.kind == HomeSectionKind.CODE_TICKET }
        val onTheDay = RowMaker(maker().words, today.plusDays(1), RowPrefs(), emptyList())
        assertNotNull(SectionMaker(onTheDay).tripOfToday(listOf(trips), place, FakeData.dec(26, 6, 0), null))
        assertNull("arrived", SectionMaker(onTheDay).tripOfToday(listOf(trips), place, FakeData.dec(26, 12, 0), null))
        assertNull("tomorrow", SectionMaker(maker()).tripOfToday(listOf(trips), place, FakeData.NOW, null))
        // Today there is a code, so Home shows the code.
        home()
        assertTrue(nodes("PNR ").isEmpty())
    }

    // ---------- the ticket after a copy ----------

    @Test fun theTicketIsOneLineThreeSecondsAfterACopy() {
        home(spec = Moving)
        // The next part of Home moves up with the end of the ticket.
        fun below() = rule.onAllNodesWithText("Today", useUnmergedTree = true).fetchSemanticsNodes().minOf { it.boundsInRoot.top }
        val whole = below()
        say("Copy").performClick()
        rule.mainClock.advanceTimeBy(2_000)
        rule.waitForIdle()
        assertEquals("still whole", whole, below(), 2f)
        rule.mainClock.advanceTimeBy(2_000)
        rule.waitForIdle()
        assertTrue("$whole to ${below()}", whole - below() > 60f)
    }

    // ---------- heading ----------

    @Test @Config(qualifiers = WIDE) fun selectStandsOnceOnAPage() {
        home()
        assertTrue(texts("Yesterday") > 0)
        assertEquals(1, rule.onAllNodesWithText("Select", useUnmergedTree = true).fetchSemanticsNodes().size)
        assertEquals("pinned chats need no heading", 0, rule.onAllNodesWithText("Pinned", useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    @Test fun allTabsHoldsTheRowSizeAndTheOtherPlaces() {
        val graph = home()
        say("All tabs").performClick()
        await("One-line list")
        text("One-line list").performClick()
        rule.waitUntil(8_000) { graph.settings.settings.value.look.density == com.dhananjaytech.messages.model.settings.ListDensity.ONE_LINE }
        rule.onNode(hasContentDescription("Archive, ", substring = true)).performClick()
        rule.waitUntil(8_000) { opened.lastOrNull() == "archive" }
    }

    // ---------- mute, block, tabs ----------

    @Test fun moreHoldsPinMuteBlockAndSpam() {
        val graph = home()
        row("Rohan Kulkarni").performTouchInput { longClick() }
        await("1 selected")
        text("More").performClick()
        await("Mute")
        listOf("Pin", "Block", "Spam").forEach { assertTrue(it, rule.onAllNodesWithText(it).fetchSemanticsNodes().isNotEmpty()) }
        text("Mute").performClick()
        rule.waitUntil(8_000) { graph.chat("t5")!!.muted }
        assertEquals(UndoKind.MUTE, graph.undo.pending.value!!.kind)
        await("Messages")
    }

    @Test fun holdingATabMutesOrReadsIt() {
        val graph = home()
        tab("Transactions").performTouchInput { longClick() }
        await("Mark all read")
        text("Mute").performClick()
        rule.waitUntil(8_000) { graph.settings.settings.value.notifications.categories[CategoryId.MONEY] == NotifyMode.SILENT }
        rule.waitForIdle()
        // The long press was not a tap: "All" is still open.
        tab("All").fetchSemanticsNode().let { assertEquals(true, it.config.getOrNull(SemanticsProperties.Selected)) }
        tab("Transactions").performTouchInput { longClick() }
        await("Unmute")
    }

    @Test fun theMessagesSortThemselvesOnlyAtTheFirstVisit() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertFalse(HomeMemory.of(context).sorted)
        home(spec = Moving)
        rule.mainClock.advanceTimeBy(1_500)
        rule.waitUntil(8_000) { HomeMemory.of(context).sorted }
        // A phone that used the app before this was remembered.
        memory().edit().clear().commit()
        HomeMemory.of(context).see(MessageId("a"))
        assertTrue(HomeMemory.of(context).sorted)
    }

    @Test fun manyUnreadOffersAreAskedAboutOnce() {
        val chats = OwnChats(graph().conversations) { if (it.id.value == "t12") it.copy(unreadCount = 6, last = it.last!!.copy(at = FakeData.NOW - 60_000)) else it }
        home(graph().with(chats))
        await("Mute, Swiggy")
        assertEquals(setOf("t12"), HomeMemory.of(ApplicationProvider.getApplicationContext()).asked)
        say("Close").performClick()
        awaitGone("Mute, Swiggy")
        // Another start of Home does not ask again.
        val model = InboxModel(graph().with(chats), HomeMemory.of(ApplicationProvider.getApplicationContext()))
        assertTrue("t12" in model.memory.asked)
    }

    // ---------- backup ----------

    @Test fun afterAWeekWithoutABackupHomeSaysSoUntilItIsHidden() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        shadowOf(context.packageManager).getInternalMutablePackageInfo(context.packageName).firstInstallTime = FakeData.NOW - 8 * 86_400_000L
        val base = graph()
        val never = object : AppGraph by base { override val backup = object : BackupRepository by base.backup { override val state = MutableStateFlow(BackupState()) } }
        val to = InboxNav(nav.openChat, nav.openMessage, nav.openSearch, nav.newMessage, nav.openArchive, nav.openStarred, nav.openBin, nav.editReminder, nav.openTabs, openBackup = { opened += "backup" })
        home(never, waitFor = "No backup yet", nav = to)
        await("Rohan Kulkarni", true)
        shoot("inbox_no_backup")
        text("Back up").performClick()
        assertEquals("backup", opened.last())
        text("Hide").performClick()
        awaitGone("No backup yet")
        assertTrue(base.settings.settings.value.backup.reminderHidden)
    }

    // ---------- movements ----------

    @Test fun theBellRingsForANewMessageOnly() {
        val bell = Doorbell()
        val old = rowOf("t5").copy(messageId = MessageId("a"), at = 1_000_000)
        assertNull("the first look", bell.ring(old, 1_000_000, true, 10_000))
        assertNull("the same", bell.ring(old, 1_000_500, true, 11_000))
        val new = old.copy(messageId = MessageId("b"), at = 1_002_000)
        assertEquals(MessageId("b"), bell.ring(new, 1_002_100, true, 12_000))
        assertNull("a burst rings once", bell.ring(old.copy(messageId = MessageId("c"), at = 1_002_500), 1_002_600, true, 12_300))
        assertNull("history", bell.ring(old.copy(messageId = MessageId("d"), at = 1_003_000), 9_000_000, true, 20_000))
        assertNull("while scrolling", bell.ring(old.copy(messageId = MessageId("e"), at = 9_100_000), 9_100_000, false, 30_000))
    }

    /** The title beside two long SIM names, on normal and narrow phones: smaller, but whole. */
    private fun head(name: String, text: Float, second: String = "Business") {
        home(graph(Proto.copy(sims = SimSettings(looks = mapOf(1 to SimLook("Personal"), 2 to SimLook(second))))), Light.copy(textScale = text), "Today")
        val seen = mutableListOf<TextLayoutResult>()
        rule.onNode(hasText("Messages") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(seen) }
        val line = seen.single()
        assertFalse("the title is cut", line.hasVisualOverflow || line.getLineRight(0) > line.size.width + 0.5f)
        // TalkBack says the whole name, also where the switch shows only a part of it. The title is the largest text.
        listOf("Personal", second).forEach { sim ->
            val part = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton) and hasContentDescription(sim)
            rule.onNode(part).assertWidthIsAtLeast(44.dp).assertHeightIsAtLeast(48.dp)
            val name = mutableListOf<TextLayoutResult>()
            rule.onAllNodes(hasText(sim) and SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult)).fetchSemanticsNodes().firstOrNull()?.config?.get(SemanticsActions.GetTextLayoutResult)?.action?.invoke(name)
            name.firstOrNull()?.let { assertTrue("the title is the largest: ${fontOf(line)} and ${fontOf(it)}", fontOf(line) > fontOf(it) * 1.1f) }
        }
        shoot(name)
    }
    private fun fontOf(line: TextLayoutResult) = with(line.layoutInput.density) { line.layoutInput.style.fontSize.toPx() }
    @Test fun theTitleAt130WithWork() = head("head_130_work", 1.3f, "Work")

    /** 7.21: words beside the cards can be read on any photo, however little the user dims it. */
    @Test fun wordsCanBeReadOnEveryPhoto() {
        listOf(Color(0xFF5A5F71) to Color(0xFFF8F4EE), Color(0xFFAEB3C4) to Color(0xFF07080E)).forEach { (ink, page) ->
            listOf(0f, 0.4f, 0.8f, 1f).forEach { dim ->
                val veil = veilOver(dim, ink, page)
                listOf(Color.Black, Color.White, Color(0xFF808080), Color.Red, Color.Yellow).forEach { photo ->
                    val seen = page.copy(alpha = veil).compositeOver(page.copy(alpha = dim).compositeOver(photo))
                    assertTrue("dim $dim on $photo", contrast(ink, seen) >= 4.45f)
                }
            }
            assertEquals("a photo that is dimmed enough gets no layer", 0f, veilOver(0.95f, ink, page))
        }
    }

    /** A photo with hard edges in black, white and strong colours. */
    private fun busyPhoto(): String {
        val file = java.io.File.createTempFile("busy", ".png")
        val picture = android.graphics.Bitmap.createBitmap(390, 844, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(picture)
        val random = kotlin.random.Random(7)
        val colours = listOf(0xFF000000, 0xFFFFFFFF, 0xFFE4572E, 0xFF17BEBB, 0xFFFFC914, 0xFF2E282A, 0xFF76B041, 0xFF3A5FCD)
        repeat(900) {
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = colours[random.nextInt(colours.size)].toInt() }
            canvas.drawCircle(random.nextInt(390).toFloat(), random.nextInt(844).toFloat(), 8f + random.nextInt(34), paint)
        }
        file.outputStream().use { picture.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        return android.net.Uri.fromFile(file).toString()
    }
    private fun onPhoto(spec: DesignSpec, name: String, faces: Boolean = false) {
        val settings = if (faces) Proto.section(HomeSectionKind.PINNED, size = SectionSize.SMALL) else Proto
        home(graph(settings.copy(look = settings.look.copy(homePhoto = ChatWallpaper.Photo(busyPhoto())))), spec, "Today")
        // The photo is read on a thread of its own.
        repeat(10) { Thread.sleep(50); rule.waitForIdle() }
        shoot(name)
    }
    @Test fun homeOnAPhoto() = onPhoto(Light, "inbox_photo")
    @Test fun homeOnAPhotoDark() = onPhoto(Dark, "inbox_photo_dark")
    @Test fun facesOnAPhoto() = onPhoto(Light, "inbox_photo_faces", faces = true)
    @Test fun theTitleIsWholeAtNormalText() = head("head_100", 1f)
    @Test fun theTitleIsWholeAt130() = head("head_130", 1.3f)
    @Test fun theTitleIsWholeAt200() = head("head_200", 2f)
    @Test @Config(qualifiers = "en-rIN-w320dp-h640dp-xhdpi") fun theTitleIsWholeOnANarrowPhone() = head("head_320", 1f)
    @Test @Config(qualifiers = "en-rIN-w320dp-h640dp-xhdpi") fun theTitleIsWholeOnANarrowPhoneAt200() = head("head_320_200", 2f)

    @Test fun aMessageLandsAlsoWhenTheListSaysSoALittleLater() {
        var id by mutableStateOf(MessageId("a"))
        var plays by mutableStateOf(false)
        var landed = 0
        show(Moving) { Box(Modifier.size(40.dp).landing(plays, id) { landed++ }) }
        rule.runOnIdle { id = MessageId("b") }
        rule.waitForIdle()
        assertEquals("history does not land", 0, landed)
        rule.runOnIdle { plays = true }
        rule.waitForIdle()
        rule.runOnIdle { plays = false }
        rule.waitForIdle()
        assertEquals("once", 1, landed)
    }

    @Test fun aRowComesBackFromTheSideItLeftTo() {
        val model = InboxModel(graph())
        val id = ConversationId("t5")
        assertEquals(0, model.returnsFrom(id))
        model.swipedAway(id, -1)
        assertEquals(-1, model.returnsFrom(id))
        assertEquals("once", 0, model.returnsFrom(id))
    }

    // ---------- search ----------

    @Test fun pickedResultsAreDeletedAndTheirChatsStay() {
        val graph = graph()
        show { SearchScreen(graph, list) }
        rule.onNode(hasSetTextAction()).performTextInput("cake")
        await("1 message")
        rule.onNode(hasContentDescription("Can you bring a cake", substring = true)).performTouchInput { longClick() }
        await("1 selected")
        text("Delete").performClick()
        await("Nothing found")
        assertTrue(opened.isEmpty())
        assertTrue("the chat stays", "t2" in graph.ids())
        val there = { id: String -> runBlocking { graph.messages.indexOf(ConversationId("t2"), MessageId(id)) } != null }
        assertFalse("the message goes", there("m2e"))
        assertTrue("the others stay", there("m2"))
    }

    @Test fun allResultsCanBePickedAndTheirChatsArchived() {
        val graph = graph()
        show { SearchScreen(graph, list) }
        rule.onNode(hasSetTextAction()).performTextInput("Aai")
        await(" message", true)
        await("Aai, ", true)
        val hits = runBlocking { graph.search.count(SearchQuery("Aai")).first() }
        rule.onAllNodes(hasContentDescription("Aai, ", substring = true) and SemanticsMatcher.keyIsDefined(SemanticsActions.OnLongClick)).onFirst().performTouchInput { longClick() }
        await("1 selected")
        text("All $hits").performClick()
        await("$hits selected")
        text("Archive").performClick()
        rule.waitUntil(8_000) { "t2" !in graph.ids() }
    }

    @Test fun insideOneChatResultsAreOnlyStarredOrDeleted() {
        show { SearchScreen(graph(), list, inChat = ConversationId("t2")) }
        rule.onNode(hasSetTextAction()).performTextInput("cake")
        await("1 message")
        rule.onNode(hasContentDescription("Can you bring a cake", substring = true)).performTouchInput { longClick() }
        await("1 selected")
        text("Star").assertExists()
        assertTrue(rule.onAllNodesWithText("Archive").fetchSemanticsNodes().isEmpty())
        assertTrue(rule.onAllNodesWithText("Move").fetchSemanticsNodes().isEmpty())
    }
}
