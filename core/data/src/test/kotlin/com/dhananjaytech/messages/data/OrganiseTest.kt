package com.dhananjaytech.messages.data

import com.dhananjaytech.messages.data.db.Source
import com.dhananjaytech.messages.intel.Detail
import com.dhananjaytech.messages.intel.WhyCode
import com.dhananjaytech.messages.intel.MessageKind
import com.dhananjaytech.messages.model.BlockKind
import com.dhananjaytech.messages.model.BlockRule
import com.dhananjaytech.messages.model.Category
import com.dhananjaytech.messages.model.CategoryId
import com.dhananjaytech.messages.model.CategoryOrigin
import com.dhananjaytech.messages.model.ConversationAction
import com.dhananjaytech.messages.model.ConversationFilter
import com.dhananjaytech.messages.model.ConversationId
import com.dhananjaytech.messages.model.Draft
import com.dhananjaytech.messages.model.Folder
import com.dhananjaytech.messages.model.HomeContent
import com.dhananjaytech.messages.model.MessageAction
import com.dhananjaytech.messages.model.RuleCondition
import com.dhananjaytech.messages.model.RuleSource
import com.dhananjaytech.messages.model.SimFilter
import com.dhananjaytech.messages.model.SimId
import com.dhananjaytech.messages.model.SortRule
import com.dhananjaytech.messages.model.leftOutOfAll
import com.dhananjaytech.messages.model.settings.ChatOverrides
import com.dhananjaytech.messages.model.settings.CleanUpRule
import com.dhananjaytech.messages.model.settings.HomeSectionKind
import com.dhananjaytech.messages.model.settings.OtpAutoDelete
import com.dhananjaytech.messages.model.settings.SpamStrictness
import kotlinx.coroutines.flow.first
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OrganiseTest : DataTest() {
    private val school = Category(CategoryId("school"), "School", CategoryOrigin.OWN, 0, "education")

    private suspend fun undo() { data.undo.undo(assertNotNull(data.undo.pending.value).id) }

    @Test fun oneCompanyIsOneChatInEachCategory() = test {
        phone.sms("VM-HDFCBK-T", "OTP 111222", NOW - 4 * MIN)
        phone.sms("AD-HDFCBK-S", "OTP 333444", NOW - 3 * MIN)
        phone.sms("JX-HDFCBK-S", "Rs.500 debited XX1234 to Ravi", NOW - 2 * MIN)
        data.syncer.sync()
        assertEquals(2, inbox().size)
        val codes = chat("HDFC Bank", CategoryId.OTP)
        assertEquals(listOf("AD-HDFCBK-S", "VM-HDFCBK-T"), codes.senderIds)
        assertFalse(codes.canReply)
        assertEquals(CategoryId.MONEY, data.conversations.siblings(codes.id).first().single().category)
        assertEquals(mapOf(CategoryId.OTP to 2, CategoryId.MONEY to 1, CategoryId.ALL to 3), data.categories.unreadCounts().first())
    }

    @Test fun allMessagesOfACompanyAreOneListWithoutSpam() = test {
        phone.sms("VM-HDFCBK-T", "OTP 111222", NOW - 5 * MIN)
        phone.sms("JX-HDFCBK-S", "Rs.500 debited XX1234 to Ravi", NOW - 4 * MIN)
        phone.sms("AD-HDFCBK-S", "OTP 333444", NOW - 3 * MIN)
        phone.sms("JX-HDFCBK-S", "Rs.700 debited XX1234 to Ravi", NOW - 2 * MIN)
        phone.sms("VM-AIRTEL-S", "Your bill of Rs.300", NOW - MIN)
        data.syncer.sync()
        val codes = chat("HDFC Bank", CategoryId.OTP)
        val money = chat("HDFC Bank", CategoryId.MONEY)
        suspend fun whole() = data.messages.ofSender(codes.id).all()
        assertEquals(listOf("Rs.700 debited XX1234 to Ravi", "OTP 333444", "Rs.500 debited XX1234 to Ravi", "OTP 111222"), whole().map { it.body })
        assertEquals(whole().map { it.id }, data.messages.ofSender(money.id).all().map { it.id })
        assertEquals(listOf(0, 1, 2, 3), whole().map { data.messages.indexOfSender(codes.id, it.id) })
        assertNull(data.messages.indexOfSender(codes.id, texts(chat("Airtel", CategoryId.BILLS)).single().id))
        // The search inside it finds the same messages.
        suspend fun found(text: String) = data.search.search(com.dhananjaytech.messages.model.SearchQuery(text, conversationId = codes.id, ofSender = true)).all().map { it.message.id }
        assertEquals(texts(money).map { it.id }, found("debited"))
        assertEquals(emptyList(), found("bill"))

        // Seen there, a message is read in its own tab, and only that one.
        data.messages.apply(setOf(texts(money).first().id), MessageAction.MARK_READ)
        assertEquals(mapOf(CategoryId.OTP to 2, CategoryId.MONEY to 1, CategoryId.BILLS to 1, CategoryId.ALL to 4), data.categories.unreadCounts().first())
        // One in the bin is in no list.
        val old = texts(codes).last().id
        data.messages.apply(setOf(old), MessageAction.DELETE)
        assertEquals(3, whole().size)
        assertNull(data.messages.indexOfSender(codes.id, old))
        undo()
        assertEquals(4, whole().size)
        // What the user calls spam is not in "All" of the app, and not in this one.
        data.conversations.move(setOf(money.id), CategoryId.SPAM, always = false)
        assertEquals(texts(codes).map { it.id }, whole().map { it.id })
        assertEquals(emptyList(), found("debited"))
    }

    @Test fun aChatOfAPersonSaysThatTheUserMovedIt() = test {
        phone.sms("+919876500001", "see you at six", NOW - DAY)
        data.syncer.sync()
        val id = inbox().single().id
        suspend fun why() = data.conversations.conversation(id).first()!!.why.map { it.code }
        assertFalse(WhyCode.MOVED in why())
        data.conversations.move(setOf(id), CategoryId.MONEY, always = false)
        assertEquals(WhyCode.MOVED, why().first())
        undo()
        assertFalse(WhyCode.MOVED in why())
    }

    @Test fun simFilterCountsAndShowsItsOwnNewestMessage() = test {
        phone.sms("+919876500001", "on sim one", NOW - 4 * MIN, sim = 1)
        phone.sms("+919876500001", "on sim two", NOW - 3 * MIN, sim = 2)
        phone.sms("+919876500002", "old phone", NOW - 9 * MIN, sim = -1)
        data.syncer.sync()
        suspend fun list(sim: SimFilter) = data.conversations.top(ConversationFilter(sim = sim), 10).first().map { it.last!!.body to it.unreadCount }
        assertEquals(listOf("on sim two" to 2, "old phone" to 1), list(SimFilter.All))
        assertEquals(listOf("on sim one" to 1), list(SimFilter.One(SimId(1))))
        assertEquals(listOf("old phone" to 1), list(SimFilter.Unknown))
        assertEquals(1, data.categories.unreadCounts(SimFilter.One(SimId(2))).first()[CategoryId.ALL])
    }

    /** The list, its number, "Select all" and "Mark all read" are about the same chats, and the rest of the app knows nothing of it. */
    @Test fun whatTheUserKeepsOutOfAllIsInItsOwnTabOnly() = test {
        phone.sms("+919000000001", "hello", NOW - 5 * MIN)
        phone.sms("VM-HDFCBK-T", "OTP 111222", NOW - 4 * MIN)
        phone.sms("JX-HDFCBK-S", "Rs.500 debited XX1234 to Ravi", NOW - 3 * MIN)
        phone.sms("VM-AIRTEL-S", "Your bill of Rs.300", NOW - 2 * MIN, sim = 2)
        phone.sms("VM-AIRTEL-S", "Rs.300 debited XX1234 to Airtel", NOW - MIN, sim = 2)
        data.syncer.sync()
        suspend fun without() = data.settings.leftOutOfAll(data.categories.categories).first()
        assertEquals(emptySet(), without())
        data.settings.update { it.copy(tabs = it.tabs.copy(outOfAll = setOf(CategoryId.MONEY, CategoryId.OTP, CategoryId("gone")))) }
        val all = ConversationFilter(without = without())
        assertEquals(setOf(CategoryId.MONEY, CategoryId.OTP), all.without)

        suspend fun shown(f: ConversationFilter = all) = data.conversations.paged(f).all().map { it.id }
        assertEquals(listOf(CategoryId.BILLS, CategoryId.PERSONAL), data.conversations.top(all, 10).first().map { it.category })
        assertEquals(shown(), data.conversations.top(all, 10).first().map { it.id })
        assertEquals(shown(), data.conversations.marks(all).first().map { it.id })
        assertEquals(shown().toSet(), data.conversations.ids(all).first())
        assertEquals(2, data.conversations.count(all).first())
        assertEquals(1, shown(all.copy(sim = SimFilter.One(SimId(2)))).size)
        assertEquals(2, data.categories.unreadCounts(without = all.without).first()[CategoryId.ALL])
        assertEquals(1, data.categories.unreadCounts(SimFilter.One(SimId(2)), all.without).first()[CategoryId.ALL])
        // Its own tab, the archive and the search are complete.
        assertEquals(2, shown(all.copy(category = CategoryId.MONEY)).size)
        assertEquals(2, data.search.search(com.dhananjaytech.messages.model.SearchQuery("debited")).all().size)

        // A pinned chat stays in "All" with its number.
        val bank = chat("HDFC Bank", CategoryId.MONEY)
        data.conversations.apply(setOf(bank.id), ConversationAction.PIN)
        assertEquals(listOf(CategoryId.BILLS, CategoryId.MONEY, CategoryId.PERSONAL), data.conversations.top(all, 10).first().map { it.category })
        assertEquals(listOf(bank.id), shown(all.copy(pinned = true)))
        assertEquals(3, data.categories.unreadCounts(without = all.without).first()[CategoryId.ALL])

        // The unread chats on Home are those of "All".
        data.settings.update { it.copy(home = it.home.copy(sections = it.home.sections.map { s -> s.copy(on = s.kind == HomeSectionKind.UNREAD) })) }
        suspend fun unread() = data.home.content(SimFilter.All).first().single() as HomeContent.Unread
        assertEquals(3 to shown(), unread().let { it.total to it.items.map { c -> c.id } })

        data.conversations.markAllRead(all)
        assertEquals(0, data.categories.unreadCounts(without = all.without).first()[CategoryId.ALL])
        assertEquals(setOf(CategoryId.OTP, CategoryId.MONEY), inbox().filter { it.unreadCount > 0 }.map { it.category }.toSet())

        data.conversations.apply(setOf(chat("HDFC Bank", CategoryId.OTP).id), ConversationAction.ARCHIVE)
        assertEquals(CategoryId.OTP, data.conversations.top(all.copy(folder = Folder.ARCHIVE), 10).first().single().category)

        // Without a tab nobody would find them.
        val money = data.categories.categories.first().first { it.id == CategoryId.MONEY }
        data.categories.save(money.copy(hidden = true))
        assertEquals(setOf(CategoryId.OTP), without())
    }

    @Test fun ruleMovesOldAndNewMessagesAndPreviewTellsHowMany() = test {
        repeat(5) { phone.sms("VM-GVSCHL-S", "Fees notice $it", NOW - it * MIN) }
        phone.sms("+919876500001", "fees please", NOW - DAY)
        data.syncer.sync()
        data.categories.save(school)
        val rule = SortRule("r1", school.id, listOf(RuleCondition.SenderContains("gvschl"), RuleCondition.BodyContains("fees")))
        val preview = data.categories.preview(rule).first()
        assertEquals(5, preview.messageCount)
        assertEquals("Fees notice 0", preview.samples.first().body)
        data.categories.saveRule(rule)
        assertEquals(5, texts(inbox(school.id).single()).size)
        assertEquals(WhyCode.RULE, inbox(school.id).single().why.first().code)
        assertEquals(0, data.categories.preview(rule).first().messageCount)
        val id = phone.sms("AX-GVSCHL-S", "Fees due", NOW)
        assertEquals(school.id, data.arrival(Ref(Source.SMS, id))!!.conversation.category)
        data.categories.deleteRule("r1")
        assertEquals(0, inbox(school.id).size)
        undo()
        assertEquals(6, texts(inbox(school.id).single()).size)
    }

    @Test fun alwaysPutHereMakesAVisibleRuleAndKeepsThePin() = test {
        phone.sms("VM-GVSCHL-S", "Holiday tomorrow", NOW)
        data.syncer.sync()
        data.categories.save(school)
        val chat = inbox().single()
        data.conversations.apply(setOf(chat.id), ConversationAction.PIN)
        data.settings.update { it.copy(chats = mapOf(chat.id to ChatOverrides(hideText = true))) }
        data.conversations.move(setOf(chat.id), school.id, always = true)
        val moved = inbox(school.id).single()
        assertTrue(moved.pinned)
        assertEquals(setOf(moved.id), data.settings.settings.value.chats.keys)
        assertEquals(RuleSource.CORRECTION, data.categories.rules.first().single().source)
        undo()
        assertEquals(chat.id, inbox(CategoryId.PERSONAL).single().id)
        assertTrue(data.categories.rules.first().isEmpty())
    }

    @Test fun moveOnceMovesAPersonAndSurvivesARebuild() = test {
        phone.sms("+919876500001", "hello", NOW)
        data.syncer.sync()
        data.categories.save(school)
        data.conversations.move(setOf(inbox().single().id), school.id, always = false)
        phone.sms("+919876500001", "again", NOW + MIN)
        data.syncer.sync()
        data.rebuildIndex()
        assertEquals(2, inbox(school.id).single().unreadCount)
        data.categories.delete(school.id)
        assertEquals(CategoryId.PERSONAL, inbox().single().category)
        undo()
        assertEquals(school.id, inbox().single().category)
    }

    @Test fun spamOnOffersOfABankDoesNotHideItsCodes() = test {
        phone.sms("VM-HDFCBK-P", "Big sale on cards", NOW - 3 * MIN)
        phone.sms("VM-HDFCBK-S", "OTP 123456", NOW - 2 * MIN)
        data.syncer.sync()
        data.conversations.apply(setOf(chat("HDFC Bank", CategoryId.OFFERS).id), ConversationAction.SPAM)
        assertEquals(CategoryId.OTP, inbox().single().category)
        assertEquals(1, inbox(CategoryId.SPAM).size)
        assertEquals(1, data.spam.blockedSince(NOW - DAY).first().size)
        val id = phone.sms("AD-HDFCBK-P", "Another sale", NOW)
        assertEquals(CategoryId.SPAM, data.arrival(Ref(Source.SMS, id))!!.conversation.category)
        data.conversations.apply(setOf(inbox(CategoryId.SPAM).single().id), ConversationAction.NOT_SPAM)
        assertEquals(2, texts(chat("HDFC Bank", CategoryId.OFFERS)).size)
        assertTrue(data.spam.blockRules.first().single().allow)
    }

    @Test fun blockAllowAndStrictness() = test {
        phone.sms("+919876500001", "you won a lottery", NOW - 3 * MIN)
        phone.sms("+919876500002", "maybe a lottery for you", NOW - 2 * MIN)
        phone.sms("+919876500003", "plain text", NOW - MIN)
        data.syncer.sync()
        assertEquals(1, inbox(CategoryId.SPAM).size)
        assertEquals(WhyCode.NOT_SURE, chat("+919876500002").why.first().code)
        data.conversations.apply(setOf(chat("+919876500003").id), ConversationAction.BLOCK)
        assertTrue(chat("+919876500003").blocked)
        assertEquals("+919876500003", data.spam.blockRules.first().single().value)
        assertEquals(2, inbox(CategoryId.SPAM).size)
        undo()
        assertEquals(1, inbox(CategoryId.SPAM).size)
        data.spam.save(BlockRule("w", BlockKind.WORD, "plain"))
        assertEquals(2, inbox(CategoryId.SPAM).size)
        data.spam.save(BlockRule("a", BlockKind.NUMBER, "98765 00003", allow = true))
        assertEquals(1, inbox(CategoryId.SPAM).size)
        data.spam.save(BlockRule("p", BlockKind.PATTERN, "+9198765*2"))
        assertEquals(2, inbox(CategoryId.SPAM).size)
    }

    @Test fun binRestoreUndoAndPurge() = test {
        phone.sms("+919876500001", "one", NOW - 3 * MIN)
        phone.sms("+919876500001", "two", NOW - 2 * MIN)
        data.syncer.sync()
        val id = inbox().single().id
        data.conversations.apply(setOf(id), ConversationAction.DELETE)
        assertEquals(0, inbox().size)
        assertEquals(2, inbox(folder = Folder.BIN).single().let { texts(it, binned = true) }.size)
        assertEquals(2, phone.count())
        restart()
        data.syncer.sync()
        assertEquals(0, inbox().size)
        data.conversations.apply(setOf(id), ConversationAction.RESTORE)
        assertEquals(2, texts(inbox().single()).size)
        data.conversations.apply(setOf(id), ConversationAction.DELETE)
        undo()
        assertEquals(1, inbox().size)
        data.conversations.apply(setOf(id), ConversationAction.DELETE)
        later(29 * DAY)
        assertEquals(0, data.cleanUp.purge())
        later(2 * DAY)
        assertEquals(2, data.cleanUp.purge())
        assertEquals(0, phone.count())
        assertEquals(0, total())
    }

    /** "Starred messages are never deleted." Also not with their chat: they stay in the bin, without an end. */
    @Test fun aStarredMessageIsNotErasedWithItsChat() = test {
        for (bin in listOf(true, false)) {
            data.settings.update { it.copy(bin = it.bin.copy(on = bin)) }
            val star = phone.sms("+919000000001", "Door code of the flat 4471", clock.time - MIN)
            phone.sms("+919000000001", "ok", clock.time)
            data.syncer.sync()
            data.messages.apply(setOf(data.messageId(Ref(0, star))), MessageAction.STAR)
            data.conversations.apply(setOf(inbox().single().id), ConversationAction.DELETE)
            later(31 * DAY)
            assertEquals(1, data.cleanUp.purge(), "bin $bin")
            assertEquals(1, phone.count("_id = $star"), "bin $bin")
            // It can come back, and the user can still erase it.
            assertEquals(1, texts(inbox(folder = Folder.BIN).single(), binned = true).size)
            data.messages.emptyBin()
            assertEquals(0, phone.count())
        }
    }

    @Test fun withoutABinAMessageStaysUntilUndoIsOver() = test {
        phone.sms("+919876500001", "one", NOW)
        data.syncer.sync()
        data.settings.update { it.copy(bin = it.bin.copy(on = false)) }
        val id = inbox().single().id
        data.conversations.apply(setOf(id), ConversationAction.DELETE)
        assertEquals(1, phone.count())
        undo()
        assertEquals(1, inbox().size)
        data.conversations.apply(setOf(id), ConversationAction.DELETE)
        later(11_000)
        assertEquals(1, data.cleanUp.purge())
        assertEquals(0, phone.count())
    }

    @Test fun deletedUnreadMessageIsUnreadAgainAfterUndo() = test {
        phone.sms("+919876500001", "one", NOW)
        data.syncer.sync()
        data.conversations.apply(setOf(inbox().single().id), ConversationAction.DELETE)
        assertEquals(1, phone.count("read = 1"))
        undo()
        assertEquals(1, inbox().single().unreadCount)
        assertEquals(1, phone.count("read = 0"))
    }

    @Test fun purgeWithoutTheRoleKeepsTheMessage() = test {
        phone.sms("+919876500001", "one", NOW)
        data.syncer.sync()
        data.conversations.apply(setOf(inbox().single().id), ConversationAction.DELETE)
        clock.time += 40 * DAY
        access.default = false
        assertEquals(0, data.cleanUp.purge())
        assertEquals(1, total())
    }

    @Test fun readUnreadArchiveMuteAndUndo() = test {
        phone.sms("+919876500001", "one", NOW - 3 * MIN)
        data.syncer.sync()
        val id = inbox().single().id
        data.conversations.markAllRead(ConversationFilter())
        assertEquals(0, inbox().single().unreadCount)
        assertEquals(1, phone.count("read = 1"))
        undo()
        assertEquals(1, inbox().single().unreadCount)
        data.conversations.apply(setOf(id), ConversationAction.MARK_READ)
        data.conversations.apply(setOf(id), ConversationAction.MARK_UNREAD)
        assertEquals(1, inbox().single().unreadCount)
        data.conversations.apply(setOf(id), ConversationAction.ARCHIVE)
        assertEquals(0, inbox().size)
        assertEquals(id, inbox(folder = Folder.ARCHIVE).single().id)
        undo()
        assertEquals(1, inbox().size)
        data.conversations.apply(setOf(id), ConversationAction.ARCHIVE)
        val new = phone.sms("+919876500001", "back", NOW + MIN)
        assertEquals(Folder.INBOX, data.arrival(Ref(Source.SMS, new))!!.conversation.folder)
    }

    @Test fun onlyTheNewestActionCanBeUndone() = test {
        phone.sms("+919876500001", "one", NOW)
        data.syncer.sync()
        val id = inbox().single().id
        data.conversations.apply(setOf(id), ConversationAction.PIN)
        val old = data.undo.pending.value!!.id
        data.conversations.apply(setOf(id), ConversationAction.ARCHIVE)
        data.undo.undo(old)
        assertTrue(inbox(folder = Folder.ARCHIVE).single().pinned)
        data.undo.dismiss(data.undo.pending.value!!.id)
        assertNull(data.undo.pending.value)
    }

    @Test fun draftsLiveWithTheChat() = test {
        val id = data.conversations.findOrCreate(listOf("+91 98765 00001"))
        assertEquals(id, data.conversations.findOrCreate(listOf("9876500001")))
        data.drafts.save(id, Draft("half a", simId = SimId(2)))
        restart()
        assertEquals("half a", inbox().single().draft)
        assertEquals(Draft("half a", simId = SimId(2)), data.drafts.draft(id).first())
        data.drafts.save(id, null)
        assertEquals(0, inbox().size)
        val group = data.conversations.findOrCreate(listOf("+919876500001", "+919876500002"))
        assertEquals(group, data.conversations.findOrCreate(listOf("9876500002", "9876500001")))
    }

    @Test fun cleanUpCountsExpiredOffersOnceAndHonoursTheDisplayedLimit() = test {
        intel.facts = { if ("expired" in it) MessageKind.OFFER to Detail.Offer(null, null, NOW - MIN) else null }
        phone.sms("VM-SHOPPY-P", "expired sale", NOW - DAY)
        phone.sms("VM-SHOPPY-P", "old expired sale", NOW - 40 * DAY)
        phone.sms("VM-SHOPPY-P", "old sale", NOW - 41 * DAY)
        phone.sms("VM-SHOPPY-P", "current sale", NOW - DAY)
        data.syncer.sync()
        val expired = data.settings.settings.value.cleanUp.copy(deleteExpiredOffers = true)
        assertEquals(2, data.cleanUp.preview(expired).first())
        val choice = expired.copy(rules = listOf(CleanUpRule("a", CategoryId.OFFERS, 30)))
        data.settings.update { it.copy(cleanUp = choice) }
        assertEquals(3, data.cleanUp.preview(choice).first())
        assertEquals(0, data.cleanUp.runNow(2))
        assertEquals(3, data.cleanUp.runNow(3))
        assertEquals(listOf("current sale"), bodies(inbox(CategoryId.OFFERS).single()))
    }

    @Test fun cleanUpNeverTouchesStarredAndCodesGoAfterAnHour() = test {
        phone.sms("VM-SHOPPY-P", "old sale", NOW - 40 * DAY)
        phone.sms("VM-SHOPPY-P", "old sale, starred", NOW - 41 * DAY)
        phone.sms("VM-SHOPPY-P", "new sale", NOW - DAY)
        phone.sms("VM-HDFCBK-S", "OTP 123456", NOW - 61 * MIN)
        phone.sms("VM-HDFCBK-S", "OTP 999999", NOW - 10 * MIN)
        data.syncer.sync()
        data.messages.apply(texts(inbox(CategoryId.OFFERS).single()).filter { "starred" in it.body }.map { it.id }.toSet(), MessageAction.STAR)
        val rule = CleanUpRule("c", CategoryId.OFFERS, 30)
        assertEquals(1, data.cleanUp.preview(rule).first())
        data.settings.update { it.copy(cleanUp = it.cleanUp.copy(rules = listOf(rule)), otp = it.otp.copy(autoDelete = OtpAutoDelete.ONE_HOUR)) }
        assertEquals(1, data.cleanUp.runNow())
        assertEquals(listOf("new sale", "old sale, starred"), bodies(inbox(CategoryId.OFFERS).single()))
        undo()
        assertEquals(3, bodies(inbox(CategoryId.OFFERS).single()).size)
        assertEquals(1, data.cleanUp.deleteOldCodes())
        assertEquals(NOW + 50 * MIN, data.cleanUp.nextCodeAt())
    }

    @Test fun spendingTabCollectsItsPayments() = test {
        phone.sms("VM-HDFCBK-S", "Rs.250 debited XX1234 to Zomato", NOW - MIN)
        phone.sms("VM-HDFCBK-S", "Rs.900 debited XX1234 to Ravi", NOW - 2 * MIN)
        data.syncer.sync()
        val food = Category(CategoryId("food"), "Food", CategoryOrigin.SPENDING, 0, "food", spendCategory = "food")
        data.categories.save(food)
        assertEquals(1, texts(inbox(food.id).single()).size)
        assertEquals(1, texts(inbox(CategoryId.MONEY).single()).size)
        assertEquals(CategoryId.SPAM, data.categories.categories.first().last().id)
    }

    @Test fun strictnessChangesWhatIsSpam() = test {
        phone.sms("+919876500002", "maybe a lottery for you", NOW)
        data.syncer.sync()
        data.start()
        kotlinx.coroutines.delay(500)
        data.settings.update { it.copy(spam = it.spam.copy(strictness = SpamStrictness.STRICT)) }
        kotlinx.coroutines.withTimeout(10_000) { while (inbox(CategoryId.SPAM).isEmpty()) kotlinx.coroutines.delay(50) }
    }

    /** The first SMS can make the sorter before the settings are read, or before anybody watches them. */
    @Test fun strictnessThatComesBeforeTheWatchCountsToo() = test {
        phone.sms("+919876500002", "maybe a lottery for you", NOW)
        data.syncer.sync()
        assertEquals(emptyList(), inbox(CategoryId.SPAM))
        data.settings.update { it.copy(spam = it.spam.copy(strictness = SpamStrictness.STRICT)) }
        data.start()
        kotlinx.coroutines.withTimeout(10_000) { while (inbox(CategoryId.SPAM).isEmpty()) kotlinx.coroutines.delay(50) }
    }

    @Test fun kindRuleOnOneSim() = test {
        phone.sms("VM-HDFCBK-S", "OTP 123456", NOW - MIN, sim = 1)
        phone.sms("VM-HDFCBK-S", "OTP 654321", NOW, sim = 2)
        data.syncer.sync()
        data.categories.save(school)
        data.categories.saveRule(SortRule("k", school.id, listOf(RuleCondition.KindIs(MessageKind.OTP), RuleCondition.OnSim(SimId(2)))))
        assertEquals(listOf("OTP 654321"), bodies(inbox(school.id).single()))
        assertEquals(ConversationId("hdr:HDFCBK/school"), inbox(school.id).single().id)
    }

    /** It was in no list at all: Spam leaves out the archive, and the archive left out Spam. */
    @Test fun anArchivedChatOfSpamIsInTheArchive() = test {
        phone.sms("+919876500009", "You won a prize", NOW)
        data.syncer.sync()
        val id = chat("+919876500009").id
        data.conversations.apply(setOf(id), ConversationAction.SPAM)
        data.conversations.apply(setOf(id), ConversationAction.ARCHIVE)
        assertEquals(emptyList(), inbox(CategoryId.SPAM).map { it.id })
        assertEquals(listOf(id), inbox(folder = Folder.ARCHIVE).map { it.id })
        assertEquals(1, data.conversations.count(ConversationFilter(Folder.ARCHIVE)).first())
        data.conversations.apply(setOf(id), ConversationAction.UNARCHIVE)
        assertEquals(listOf(id), inbox(CategoryId.SPAM).map { it.id })
    }

    @Test fun aChatWithOnlyADraftKeepsItsPerson() = test {
        phone.sms("+919000041001", "hello", NOW)
        data.syncer.sync()
        val id = chat("+919000041001").id
        data.drafts.save(id, Draft("on my way"))
        data.conversations.apply(setOf(id), ConversationAction.DELETE)
        later(MIN)
        data.conversations.apply(setOf(id), ConversationAction.DELETE_FOREVER)
        assertEquals(0, phone.count())
        assertEquals(listOf("+919000041001"), assertNotNull(data.conversations.now(id)).participants.map { it.address })
        data.rebuildIndex()
        val left = assertNotNull(data.conversations.now(id))
        assertEquals(listOf("+919000041001"), left.participants.map { it.address })
        assertEquals("on my way", left.draft)
    }

    @Test fun undoOfUnarchiveLeavesAChatWithANewMessageInTheInbox() = test {
        phone.sms("+919000041001", "hello", NOW - DAY)
        phone.sms("+919000041002", "hi", NOW - DAY)
        data.syncer.sync()
        val ids = inbox().mapTo(HashSet()) { it.id }
        data.conversations.apply(ids, ConversationAction.ARCHIVE)
        clock.time += MIN
        data.conversations.apply(ids, ConversationAction.UNARCHIVE)
        data.arrival(Ref(Source.SMS, phone.sms("+919000041001", "are you there?", NOW + MIN)))
        undo()
        assertEquals(listOf("+919000041001"), inbox().map { it.title })
        assertEquals(listOf("+919000041002"), inbox(folder = Folder.ARCHIVE).map { it.title })
    }

    @Test fun theBinCountsTheDaysOfTheMessageThatGoesFirst() = test {
        phone.sms("+919000041001", "old", NOW - 2 * DAY)
        phone.sms("+919000041001", "new", NOW - DAY)
        data.syncer.sync()
        val id = chat("+919000041001").id
        val (old, new) = texts(chat("+919000041001")).sortedBy { it.at }
        data.messages.apply(setOf(old.id), MessageAction.DELETE)
        later(5 * DAY)
        data.messages.apply(setOf(new.id), MessageAction.DELETE)
        data.drafts.save(id, Draft("half"))
        val bin = inbox(folder = Folder.BIN).single()
        assertEquals("new", bin.last!!.body)
        assertEquals(NOW, bin.binnedAt)
        assertNull(bin.draft)
        assertEquals("half", inbox().single().draft)
    }

    @Test fun aDeletedTabLeavesNoChatBehind() = test {
        phone.sms("+919000041001", "I wrote this", NOW, type = 2)
        data.syncer.sync()
        data.categories.save(school)
        val draft = data.conversations.findOrCreate(listOf("+919000041002"))
        data.drafts.save(draft, Draft("half"))
        data.conversations.move(inbox().mapTo(HashSet()) { it.id }, school.id, always = false)
        assertEquals(2, inbox(school.id).size)
        data.categories.delete(school.id)
        assertEquals(listOf(CategoryId.PERSONAL, CategoryId.PERSONAL), inbox().map { it.category })
        undo()
        assertEquals(2, inbox(school.id).size)
    }

    @Test fun anOldChatThatGoesToSpamIsNewThere() = test {
        phone.sms("VM-HDFCBK-P", "Big sale on cards", NOW - 9 * DAY)
        data.syncer.sync()
        data.conversations.apply(setOf(chat("HDFC Bank", CategoryId.OFFERS).id), ConversationAction.SPAM)
        assertEquals(1, data.spam.blockedSince(NOW - DAY).first().size)
        data.conversations.apply(setOf(inbox(CategoryId.SPAM).single().id), ConversationAction.NOT_SPAM)
        data.conversations.apply(setOf(chat("HDFC Bank", CategoryId.OFFERS).id), ConversationAction.BLOCK)
        assertEquals(1, data.spam.blockedSince(NOW - DAY).first().size)
    }
}
