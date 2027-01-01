package com.dhananjaytech.messages.data

import com.dhananjaytech.messages.data.db.ChatState
import com.dhananjaytech.messages.data.db.Source
import com.dhananjaytech.messages.data.index.Fingerprint
import com.dhananjaytech.messages.data.repo.UserData
import com.dhananjaytech.messages.intel.Money
import com.dhananjaytech.messages.intel.RuleIntel
import com.dhananjaytech.messages.model.CategoryId
import com.dhananjaytech.messages.model.Conversation
import com.dhananjaytech.messages.model.ConversationAction
import com.dhananjaytech.messages.model.ConversationFilter
import com.dhananjaytech.messages.model.ConversationId
import com.dhananjaytech.messages.model.ConversationKind
import com.dhananjaytech.messages.model.Correction
import com.dhananjaytech.messages.model.Draft
import com.dhananjaytech.messages.model.Folder
import com.dhananjaytech.messages.model.MessageAction
import com.dhananjaytech.messages.model.Reminder
import com.dhananjaytech.messages.model.ReminderFilter
import com.dhananjaytech.messages.model.ReminderId
import com.dhananjaytech.messages.model.ReminderKind
import com.dhananjaytech.messages.model.SearchQuery
import com.dhananjaytech.messages.model.settings.ChatOverrides
import com.dhananjaytech.messages.model.settings.NotifyMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What Google Messages leaves of RCS in Android's store: its own records in the fields for words, and addresses that are no people. */
class RcsTest : DataTest() {
    private val record = "proto:" + java.util.Base64.getEncoder().encodeToString(kotlin.random.Random(3).nextBytes(150))
    private val asha = "+919000000001"
    private val ravi = "+919000000002"
    private val agent = "somebank_ab12cd34_agent@rbm.goog"
    private val group = "Qm9va0NsdWI@rcs.google.com"

    private fun subject(sms: Long, text: String) = phone.db.execSQL("UPDATE sms SET subject = ? WHERE _id = ?", arrayOf<Any>(text, sms))
    private fun sub(mms: Long, text: String, charset: Int = 106) = phone.db.execSQL("UPDATE mms SET sub = ?, sub_cs = ?, tr_id = ? WHERE _id = ?", arrayOf<Any>(text, charset, text, mms))
    private fun part(mms: Long, text: String) = phone.db.execSQL("INSERT INTO part(mid, ct, text) VALUES(?, 'text/plain', ?)", arrayOf<Any>(mms, text))
    private fun sql(text: String, vararg args: Any?) = data.db.openHelper.writableDatabase.execSQL(text, args)
    private fun emptyPhone() = listOf("sms", "mms", "part", "addr").forEach { phone.db.execSQL("DELETE FROM $it") }
    private suspend fun everywhere(): List<Conversation> = data.conversations.top(ConversationFilter(), 100).first()
    private suspend fun found(text: String) = data.search.search(SearchQuery(text)).all().size

    // ---- Records

    @Test fun aRecordIsNoTextInAnyMessage() = test {
        val thread = phone.thread(asha)
        val at = NOW / 1000
        subject(phone.sms(asha, "with a record", NOW), record)
        subject(phone.sms(asha, "with a subject", NOW - MIN), "proto: draft 2")
        phone.sms(asha, record, NOW - 2 * MIN)
        sub(phone.mms(asha, "a picture", at - 180, thread), record)
        sub(phone.mms(asha, "in another charset", at - 240, thread), record, 1000)
        part(phone.mms(asha, "words and a record", at - 300, thread, picture = false), record)
        part(phone.mms(asha, record, at - 360, thread, picture = false), "words behind a record")
        phone.mms(asha, record, at - 420, thread, picture = false)
        data.syncer.sync()
        val all = texts(chat(asha))
        assertEquals(listOf("with a record", "with a subject", "", "a picture", "in another charset", "words and a record", "words behind a record", ""), all.map { it.body })
        assertEquals(listOf(null, "proto: draft 2", null, null, null, null, null, null), all.map { it.subject })
        assertEquals(1, found("proto"))
        assertEquals(record, phone.db.rawQuery("SELECT subject FROM sms WHERE body = 'with a record'", null).use { it.moveToFirst(); it.getString(0) }, "Android's store is as it was")
    }

    @Test fun theNotificationHasNoRecordEither() = test {
        data.syncer.sync()
        val shown = data.preview(asha, "hello", record, NOW, NOW, 1)!!.message
        assertEquals("hello" to null, shown.body to shown.subject)
        assertEquals("", data.preview(asha, record, null, NOW, NOW, 1)!!.message.body)
    }

    /** The index of an older version, with the marks of the user. */
    @Test fun recordsThatAreInTheIndexGoAfterTheUpdate() = test {
        val ids = listOf(phone.sms(asha, "one", NOW), phone.sms(asha, "two", NOW - MIN), phone.sms(asha, "three", NOW - 2 * MIN))
        ids.forEach { subject(it, record) }
        val picture = phone.mms(asha, record, NOW / 1000 - 180, phone.thread(asha))
        data.syncer.sync()
        data.messages.apply(setOf(data.messageId(Ref(Source.SMS, ids[1]))), MessageAction.STAR)
        data.messages.apply(setOf(data.messageId(Ref(Source.SMS, ids[2]))), MessageAction.DELETE)
        later(MIN)
        val now = everything()
        sql("UPDATE message SET subject = ? WHERE source = 0", record)
        sql("UPDATE message SET body = ? WHERE source = 1 AND providerId = ?", record, picture)
        sql("DELETE FROM message_fts WHERE rowid IN (SELECT `row` FROM message)")
        sql("INSERT INTO message_fts(rowid, body, sender) SELECT `row`, 'proto cjok', address FROM message")
        sql("DELETE FROM meta WHERE `key` = 'rcs'")
        restart()
        data.syncer.sync(onlyIfChanged = true)
        assertEquals(now, everything())
        assertEquals(0, found("proto"))
        assertEquals("one", texts(chat(asha)).first().body)
        intel.calls = 0
        restart()
        data.syncer.sync(onlyIfChanged = true)
        assertTrue(intel.calls <= 1, "only once: the one call asks for the version")
    }

    /** What the user did hangs on the fingerprint, and older versions made it of the words with the record. */
    @Test fun remindersAndCorrectionsStayWithACleanedMessage() = test {
        val words = "Rs.500 debited XX1234 to Ravi"
        val raw = "$words\n$record"
        fun fill() = listOf(phone.sms("VM-HDFCBK-S", raw, NOW), phone.sms(asha, "", NOW - MIN).also { subject(it, record) }, phone.mms(asha, record, NOW / 1000 - 180, phone.thread(asha), picture = false))
        val prints = listOf(Fingerprint.of(false, "VM-HDFCBK-S", NOW, raw), Fingerprint.of(false, asha, NOW - MIN, record), Fingerprint.of(false, asha, NOW - 180_000, record))
        suspend fun check(ids: List<Long>, own: ReminderId?) {
            assertEquals(prints.map { "$it" }, rows("SELECT fingerprint FROM message ORDER BY at DESC"))
            val payment = data.messageId(Ref(Source.SMS, ids[0]))
            assertEquals(words, data.messages.message(payment).first()!!.body)
            assertEquals(Money(120_00), data.money.entry(payment).first()!!.amount)
            val reminder = data.reminders.reminders(ReminderFilter.ALL).first().single { it.title == "Buy shoes" }
            assertEquals(data.messageId(Ref(Source.SMS, ids[1])), reminder.sourceMessageId)
            if (own != null) assertEquals(own, reminder.id)
            assertEquals(1, data.messages.starred().all().size)
        }
        val ids = fill()
        data.syncer.sync()
        data.money.correct(data.messageId(Ref(Source.SMS, ids[0])), Correction(amount = Money(120_00)), remember = false)
        data.messages.apply(setOf(data.messageId(Ref(Source.MMS, ids[2]))), MessageAction.STAR)
        val own = data.reminders.save(Reminder(ReminderId(""), ReminderKind.OWN, "Buy shoes", NOW + DAY, sourceMessageId = data.messageId(Ref(Source.SMS, ids[1]))))
        check(ids, own)
        // The index of 0.3.6.
        sql("UPDATE message SET body = ? WHERE address = 'VM-HDFCBK-S'", raw)
        sql("UPDATE message SET subject = ? WHERE source = 0 AND address = ?", record, asha)
        sql("UPDATE message SET body = ? WHERE source = 1", record)
        sql("DELETE FROM meta WHERE `key` = 'rcs'")
        restart()
        data.syncer.sync(onlyIfChanged = true)
        check(ids, own)
        data.rebuildIndex()
        check(ids, own)

        // Another phone.
        val from = data.userData
        val old = listOf(Ref(Source.SMS, ids[0]), Ref(Source.SMS, ids[1]), Ref(Source.MMS, ids[2]))
        val marks = from.marks(old)
        val reminders = from.reminders()
        emptyPhone()
        val new = fill()
        val place = old.zip(listOf(Ref(Source.SMS, new[0]), Ref(Source.SMS, new[1]), Ref(Source.MMS, new[2]))).toMap()
        close(); context.deleteDatabase(dbName); start()
        data.userData.keepMarks(marks.mapKeys { place.getValue(it.key) })
        data.userData.keepReminders(reminders.map { it.copy(source = it.source?.let(place::get)) })
        data.syncer.sync()
        check(new, own)
    }

    /** The user stars a message after the repair looked for records and before it writes. */
    @Test fun theRepairOverwritesNoMarkThatIsNew() = test {
        val id = phone.sms(asha, "one", NOW, read = false).also { subject(it, record) }
        data.syncer.sync()
        sql("UPDATE message SET subject = ?", record)
        sql("DELETE FROM meta WHERE `key` = 'rcs'")
        val seen = java.util.concurrent.CopyOnWriteArrayList<String>()
        statements = seen
        coroutineScope {
            val holds = CompletableDeferred<Unit>()
            launch(Dispatchers.Default) {
                indexer.change {
                    holds.complete(Unit)
                    while (seen.none { "instr(subject" in it }) delay(5)
                    delay(200)
                    data.db.messages().setStarred(data.db.messages().byProviders(Source.SMS, listOf(id)).map { it.row }, true)
                    data.db.messages().setRead(data.db.messages().byProviders(Source.SMS, listOf(id)).map { it.row }, true)
                }
            }
            holds.await()
            indexer.repairRcs()
        }
        assertEquals(listOf("one|-|1|1"), rows("SELECT body, subject, starred, read FROM message"))
    }

    // ---- Companies

    @Test fun aCompanyThatWritesByRcsIsNoPerson() = test {
        phone.sms(agent, "Your OTP is 4417", NOW)
        phone.sms(agent, "Rs.500 debited to Ravi", NOW - MIN)
        phone.sms(agent, "see you at the branch", NOW - 2 * MIN)
        phone.sms("asha@example.com", "see you at six", NOW - 3 * MIN)
        data.syncer.sync()
        val (bank, people) = everywhere().partition { it.kind == ConversationKind.COMPANY }
        assertEquals(setOf(CategoryId.OTP, CategoryId.MONEY, CategoryId.SERVICES), bank.mapTo(HashSet()) { it.category })
        assertEquals(setOf("Somebank"), bank.mapTo(HashSet()) { it.title })
        assertTrue(bank.none { it.canReply })
        val person = people.single()
        assertEquals("asha@example.com", person.title)
        assertEquals(CategoryId.PERSONAL, person.category)
        assertTrue(person.canReply, "real mail to SMS stays a person")
        assertEquals(CategoryId.SERVICES, data.preview(agent, "see you at the branch", null, NOW + MIN, NOW, 1)!!.conversation.category)
    }

    @Test fun theNameInTheAddressIsReadable() = test {
        fun name(address: String) = com.dhananjaytech.messages.data.provider.RcsAddress.company(address)
        assertEquals("Some Bank", name("some_bank_ab12cd34_agent@rbm.goog"))
        assertEquals("Some Bank", name("sip:some-bank_ab12cd34_agent@rbm.goog;user=x"))
        assertEquals("Somebank", name("SomeBank_agent@RBM.goog".lowercase()))
        assertEquals("Shop", name("shop@botplatform.rcs.example.com"))
        assertEquals("12345 Ab12cd34 Agent", name("12345_ab12cd34_agent@rbm.goog"))
        for (other in listOf("asha@example.com", "agent@example.com", asha, "VM-HDFCBK-S", "asha@notrbm.goog", "")) assertNull(name(other))
    }

    /** With the real engine: the chat and the account of the bank are the ones that its SMS have. */
    @Test fun aKnownBankIsTheSameByRcsAndBySms() = test {
        close(); start(RuleIntel())
        phone.sms("VM-HDFCBK-S", "Rs.500.00 debited from A/c XX1234 on 24-12-26 to Ravi. Avl bal Rs.9,500.00", NOW)
        phone.sms("hdfc_bank_ab12cd34_agent@rbm.goog", "Rs.200.00 debited from A/c XX1234 on 25-12-26 to Asha. Avl bal Rs.9,300.00", NOW - MIN)
        data.syncer.sync()
        val bank = everywhere().single()
        assertEquals("HDFC Bank", bank.title)
        assertEquals(CategoryId.MONEY, bank.category)
        assertEquals(1, rows("SELECT id FROM account").size)
    }

    /** As version 0.3.6 had it: one chat with the address as its name, filed as a person. */
    private suspend fun asBefore(address: String) {
        val old = "mail:$address"
        val now = rows("SELECT DISTINCT conversation FROM message WHERE address = '$address'")
        sql("UPDATE message SET chat = ?, conversation = ?, category = 'money' WHERE address = ?", old, old, address)
        now.forEach { sql("UPDATE reminder SET senderKey = ?, parts = replace(parts, ?, ?)", old, it.substringBeforeLast('/'), old) }
        sql("DELETE FROM meta WHERE `key` IN ('rcs')")
        indexer.change { indexer.summarise(now + old) }
        assertEquals(address, everywhere().first { it.id.value == old }.title)
    }

    @Test fun aCompanyChatThatWasAPersonMovesWithWhatTheUserChose() = test {
        val star = phone.sms(agent, "Your OTP is 4417", NOW - MIN)
        phone.sms(agent, "Rs.500 debited to Ravi", NOW)
        phone.sms(agent, "Your bill of Rs.799 is due on 2026-12-28", NOW - 2 * MIN)
        phone.sms(agent, "STOP", NOW - 3 * MIN, incoming = false)
        val binned = phone.sms(agent, "a sale", NOW - 4 * MIN)
        data.syncer.sync()
        data.messages.apply(setOf(data.messageId(Ref(Source.SMS, star))), MessageAction.STAR)
        data.messages.apply(setOf(data.messageId(Ref(Source.SMS, binned))), MessageAction.DELETE)
        later(MIN)
        val now = everything()
        asBefore(agent)
        val old = "mail:$agent"
        val id = ConversationId(old)
        data.conversations.apply(setOf(id), ConversationAction.PIN)
        data.conversations.apply(setOf(id), ConversationAction.MUTE)
        data.drafts.save(id, Draft("STOP it"))
        data.settings.update { it.copy(lock = it.lock.copy(chats = setOf(id))) }
        restart()
        data.syncer.sync(onlyIfChanged = true)
        for (table in listOf("message", "words", "money", "account", "reminder")) assertEquals(now[table], everything()[table], table)
        val chats = everywhere().filter { it.kind == ConversationKind.COMPANY }
        assertEquals(chats.size, everywhere().size, "no person is left")
        assertEquals(setOf(CategoryId.OTP, CategoryId.MONEY, CategoryId.BILLS), chats.mapTo(HashSet()) { it.category })
        assertTrue(chats.all { it.muted })
        assertEquals(listOf(CategoryId.MONEY), chats.filter { it.pinned }.map { it.category }, "the newest message is there")
        assertEquals(1, rows("SELECT * FROM draft WHERE conversation LIKE 'hdr:SOMEBANK/%'").size)
        assertEquals(emptyList(), rows("SELECT * FROM chat_state WHERE conversation = '$old'"))
        assertTrue(chats.all { it.id in data.settings.settings.value.lock.chats }, "what was locked stays locked")
    }

    /** The user sent "STOP", and nothing else is there. */
    @Test fun aChatWithOnlySentTextsKeepsItsChoices() = test {
        phone.sms(agent, "STOP", NOW, incoming = false)
        data.syncer.sync()
        asBefore(agent)
        indexer.change { data.db.user().put(ChatState("mail:$agent", "mail:$agent", pinned = true, muted = true, archivedAt = NOW)); indexer.choose(listOf("mail:$agent")) }
        restart()
        data.syncer.sync(onlyIfChanged = true)
        val now = data.conversations.top(ConversationFilter(Folder.ARCHIVE), 10).first().single()
        assertEquals("Somebank", now.title)
        assertTrue(now.pinned && now.muted)
    }

    /** The SMS chat of the bank has its own choices. A text that the user hid in one of the two stays hidden. */
    @Test fun whatWasHiddenStaysHiddenInTheChatOfTheBank() = test {
        close(); start(RuleIntel())
        val bank = "hdfc_bank_ab12cd34_agent@rbm.goog"
        phone.sms("VM-HDFCBK-S", "Rs.500.00 debited from A/c XX1234 on 24-12-26 to Ravi. Avl bal Rs.9,500.00", NOW - DAY)
        phone.sms(bank, "Rs.200.00 debited from A/c XX1234 on 25-12-26 to Asha. Avl bal Rs.9,300.00", NOW)
        data.syncer.sync()
        val id = everywhere().single().id
        asBefore(bank)
        val old = ConversationId("mail:$bank")
        data.settings.update { it.copy(chats = mapOf(id to ChatOverrides(notify = NotifyMode.SILENT), old to ChatOverrides(notify = NotifyMode.NONE, hideText = true)), lock = it.lock.copy(chats = setOf(old))) }
        close(); start(RuleIntel())
        data.syncer.sync(onlyIfChanged = true)
        val now = data.settings.settings.value
        assertEquals(mapOf(id to ChatOverrides(notify = NotifyMode.SILENT, hideText = true)), now.chats)
        assertEquals(setOf(id), now.lock.chats)
    }

    /** An address without a name, only a number, is never the person or the short number with these digits. */
    @Test fun aNumberInTheAddressOfACompanyIsNobodysNumber() = test {
        for (real in listOf(false, true)) {
            if (real) { close(); context.deleteDatabase(dbName); start(RuleIntel()) }
            else {
                phone.sms("139", "PNR status", NOW)
                phone.sms("139@rbm.goog", "PNR status from somebody else", NOW - MIN)
                phone.sms(asha, "hello", NOW - 2 * MIN)
                phone.sms("9000000001@rbm.goog", "hello from somebody else", NOW - 3 * MIN)
                phone.sms("+919000000001_agent@rbm.goog", "hello again", NOW - 4 * MIN)
                phone.sms("\u0967\u0969\u096F@rbm.goog", "in other digits", NOW - 5 * MIN)
                phone.sms("sip:139@rbm.goog;user=phone", "the same as an address of a call", NOW - 6 * MIN)
            }
            data.syncer.sync()
            val companies = rows("SELECT DISTINCT chat FROM message WHERE address LIKE '%@%'")
            assertEquals(if (real) 3 else 4, companies.size, "the real engine reads the digits of all scripts")
            assertTrue(companies.all { it.startsWith("hdr:") }, "$companies")
            assertEquals(listOf("num:139", "tel:$asha"), rows("SELECT DISTINCT chat FROM message WHERE address NOT LIKE '%@%' ORDER BY chat"))
            val all = everywhere()
            assertEquals(setOf("139", asha), all.filter { it.canReply }.mapTo(HashSet()) { it.title })
            assertTrue(all.any { it.title == "139@rbm.goog" })
            assertFalse(data.preview("139@rbm.goog", "PNR status", null, NOW + MIN, NOW, 1)!!.conversation.canReply)
        }
    }

    // ---- A backup of version 0.3.6

    /** There all messages of the company were one chat with a person, and its lock is for each of them. */
    @Test fun aLockedCompanyOfAnOldBackupIsLockedInEachTab() = test {
        phone.sms("+919000000009", "first", NOW - DAY)
        data.syncer.sync()
        // The backup writes the messages into Android's store. The index has not read them yet.
        phone.sms(agent, "Your OTP is 4417", NOW - 3 * MIN)
        phone.sms(agent, "Rs.500 debited to Ravi", NOW - MIN)
        phone.sms(agent, "see you at the branch", NOW - 2 * MIN)
        val old = ConversationId("mail:$agent")
        val saved = UserData.Chat(old, listOf(agent), null, CategoryId.PERSONAL, pinned = true, muted = true, archived = true, blocked = false)
        repeat(2) {
            val places = data.userData.keepChats(listOf(saved)).getValue(old)
            assertEquals(setOf("otp", "money", "services").mapTo(HashSet()) { "hdr:SOMEBANK/$it" }, places.mapTo(HashSet()) { it.value })
            val chats = data.conversations.top(ConversationFilter(Folder.ARCHIVE), 10).first()
            assertEquals(places, chats.mapTo(HashSet()) { it.id })
            assertTrue(chats.all { it.muted })
            assertEquals(listOf(CategoryId.MONEY), chats.filter { it.pinned }.map { it.category }, "one pin, where the newest message is")
        }
        // A file with settings only knows the id and nothing else.
        assertEquals(3, data.userData.keepChats(listOf(saved.copy(participants = emptyList(), pinned = false, muted = false, archived = false))).getValue(old).size)
    }

    /** Two addresses of one company in one thread were a group. Its lock is for the messages of both. */
    @Test fun aGroupThatIsOneCompanyNowKeepsItsLockInAllTabs() = test {
        val other = "somebank_ef56ab78_agent@rbm.goog"
        phone.sms(agent, "123456 is your OTP", NOW - 3 * MIN)
        phone.sms(other, "Your request is closed", NOW - 2 * MIN)
        phone.sms("VM-SOMEBANK", "Rs.500 debited from A/c XX1234", NOW - MIN)
        data.syncer.sync()
        suspend fun places(id: String, people: List<String> = emptyList()) =
            data.userData.keepChats(listOf(UserData.Chat(ConversationId(id), people, null, CategoryId.PERSONAL, pinned = false, muted = false, archived = false, blocked = false))).values.single().mapTo(HashSet()) { it.value }
        fun tabs(vararg from: String) = from.flatMapTo(HashSet()) { rows("SELECT conversation FROM message WHERE address = '$it'") }
        assertEquals(2, tabs(agent, other).size)
        for (people in listOf(emptyList(), listOf(agent, other))) assertEquals(tabs(agent, other), places("g:mail:$agent,mail:$other", people))
        assertEquals(tabs(agent, other, "VM-SOMEBANK"), places("g:hdr:SOMEBANK,mail:$agent"), "the id does not say which SMS were in it")
    }

    /** A damaged id in a file must not stop the restore of all the others. */
    @Test fun anIdThatNamesNoGroupStaysAsItIs() = test {
        for (id in listOf("g:", "g:,", "g:hdr:UNKNOWN", "g:brand:hdfc-bank", "g:hdr:mail:x", "g:mail:")) {
            val chat = UserData.Chat(ConversationId(id), emptyList(), null, CategoryId.PERSONAL, pinned = false, muted = false, archived = false, blocked = false)
            assertEquals(setOf(ConversationId(id)), data.userData.keepChats(listOf(chat)).values.single(), id)
        }
        data.userData.keepChats(listOf(UserData.Chat(ConversationId("g:hdr:A,hdr:A"), emptyList(), null, CategoryId.PERSONAL, pinned = true, muted = true, archived = true, blocked = false)))
    }

    @Test fun anOldBackupDoesNotSilenceTheSmsOfTheBank() = test {
        close(); start(RuleIntel())
        val bank = "hdfc_bank_ab12cd34_agent@rbm.goog"
        phone.sms("VM-HDFCBK-S", "Rs.500.00 debited from A/c XX1234 on 24-12-26 to Ravi. Avl bal Rs.9,500.00", NOW - DAY)
        phone.sms(bank, "Rs.200.00 debited from A/c XX1234 on 25-12-26 to Asha. Avl bal Rs.9,300.00", NOW)
        val old = ConversationId("mail:$bank")
        val places = data.userData.keepChats(listOf(UserData.Chat(old, listOf(bank), null, CategoryId.PERSONAL, pinned = true, muted = true, archived = true, blocked = false))).getValue(old)
        val chat = everywhere().single()
        assertEquals(setOf(chat.id), places)
        assertTrue(chat.pinned && !chat.muted && chat.folder == Folder.INBOX)
    }

    private suspend fun place(old: String, people: List<String>) = data.userData.keepChats(listOf(UserData.Chat(ConversationId(old), people, null, CategoryId.PERSONAL, pinned = true, muted = false, archived = false, blocked = false))).values.single().single().value

    /** A lock or a pin on a group belongs to the group, whoever wrote in it. */
    @Test fun aGroupOfABackupIsNeverTheChatOfTheOneWhoWrote() = test {
        val id = "g:rcs:" + group.lowercase()
        val mail = "mail:" + group.lowercase()
        for (people in listOf(emptyList(), listOf(asha), listOf(asha, ravi))) assertEquals(id, place(id, people))
        // As 0.3.6 had it: the technical address is one of the people, or it stands in the id only.
        for (people in listOf(emptyList(), listOf(group))) assertEquals(id, place(mail, people))
        for (people in listOf(listOf(group, asha), listOf(asha), emptyList())) assertEquals(id, place("g:$mail,tel:$asha", people))
        val both = data.conversations.findOrCreate(listOf(asha, ravi)).value
        for (people in listOf(listOf(asha, group, ravi), listOf(asha, ravi), emptyList())) assertEquals(both, place("g:$mail,tel:$asha,tel:$ravi", people))
        assertFalse(rows("SELECT conversation FROM chat_state").contains("tel:$asha"))
    }

    /** A company or an unknown sender in a group can stand in the id only. Without it the lock of the group would go to the chat of another one. */
    @Test fun aGroupOfAnOldSettingsFileKeepsAllItsPeople() = test {
        close(); start(RuleIntel())
        val bank = "VM-HDFCBK-S"
        val mail = "asha@example.com"
        val senders = indexer.senders
        val groups = listOf(listOf("UNKNOWN", mail), listOf(bank, mail), listOf(bank, mail, asha), listOf(bank, group, asha), listOf(bank, group), listOf(mail, asha))
        val here = groups.map { people ->
            // As 0.3.6 had it: everything with an "@" was a mail address.
            val old = "g:" + people.map { if ('@' in it) "mail:" + it.lowercase() else senders.chat(it) }.sorted().joinToString(",")
            senders.chat(people.first(), people).also { assertEquals(it, place(old, emptyList()), old) }
        }
        assertEquals(here.toSet(), rows("SELECT conversation FROM chat_state").toSet(), "and nobody else")
    }

    /** The backup of this version, with the messages on both phones. */
    @Test fun aGroupKeepsItsIdOnAnotherPhone() = test {
        for (writers in listOf(emptyList(), listOf(asha), listOf(asha, ravi))) {
            val thread = phone.thread(group)
            phone.sms(asha, "only to you", NOW - DAY)
            (writers.ifEmpty { listOf(group) }).forEachIndexed { i, from -> phone.mms(from, "hello $i", NOW / 1000 - i, thread, picture = false) }
            data.syncer.sync()
            val club = everywhere().single { it.kind == ConversationKind.GROUP }
            data.conversations.apply(setOf(club.id), ConversationAction.PIN)
            val saved = data.userData.chats(setOf(club.id))
            close(); context.deleteDatabase(dbName); start()
            assertEquals(mapOf(club.id to setOf(club.id)), data.userData.keepChats(saved))
            data.syncer.sync()
            assertEquals(listOf(club.id), everywhere().filter { it.pinned }.map { it.id }, "with ${writers.size} writers")
            assertEquals(writers.ifEmpty { null } ?: listOf("Unknown sender"), club.title.split(", "))
            emptyPhone()
            close(); context.deleteDatabase(dbName); start()
        }
    }

    // ---- The bank of both ways

    /** The bank of a silent RCS chat has loud SMS too. */
    @Test fun aMutedRcsChatDoesNotSilenceTheSmsOfTheBank() = test {
        close(); start(RuleIntel())
        val bank = "hdfc_bank_ab12cd34_agent@rbm.goog"
        phone.sms("VM-HDFCBK-S", "Rs.500.00 debited from A/c XX1234 on 24-12-26 to Ravi. Avl bal Rs.9,500.00", NOW - DAY)
        phone.sms(bank, "Rs.200.00 debited from A/c XX1234 on 25-12-26 to Asha. Avl bal Rs.9,300.00", NOW)
        data.syncer.sync()
        val chat = rows("SELECT DISTINCT chat FROM message").single()
        asBefore(bank)
        indexer.change { data.db.user().put(ChatState("mail:$bank", "mail:$bank", muted = true, archivedAt = NOW)); indexer.choose(listOf("mail:$bank")) }
        close(); start(RuleIntel())
        data.syncer.sync(onlyIfChanged = true)
        assertEquals(listOf(chat), rows("SELECT DISTINCT chat FROM message"))
        assertFalse(everywhere().single().muted)
        assertEquals(Folder.INBOX, everywhere().single().folder)
    }

    @Test fun aChatThatTheUserMovedStaysInItsTab() = test {
        phone.sms(agent, "Rs.500 debited to Ravi", NOW)
        phone.sms(agent, "hello", NOW - MIN)
        data.syncer.sync()
        asBefore(agent)
        indexer.change { data.db.user().put(ChatState("mail:$agent", "mail:$agent", movedTo = "offers")); indexer.summarise(listOf("mail:$agent")) }
        restart()
        data.syncer.sync(onlyIfChanged = true)
        assertEquals(listOf(CategoryId.OFFERS), everywhere().map { it.category })
    }

    /** A block and a rule of the time when the address was a person. */
    @Test fun blockingTheRcsAddressBlocksOnlyThat() = test {
        close(); start(RuleIntel())
        val bank = "hdfc_bank_ab12cd34_agent@rbm.goog"
        phone.sms("VM-HDFCBK-S", "Rs.500.00 debited from A/c XX1234 on 24-12-26 to Ravi. Avl bal Rs.9,500.00", NOW)
        phone.sms(bank, "Rs.200.00 debited from A/c XX1234 on 25-12-26 to Asha. Avl bal Rs.9,300.00", NOW - MIN)
        indexer.change { data.db.user().put(com.dhananjaytech.messages.data.db.BlockRow("block:mail:$bank", "NUMBER", bank, allow = false, at = NOW)); indexer.forgetRules() }
        data.syncer.sync()
        assertEquals(listOf("$bank|spam", "VM-HDFCBK-S|money"), rows("SELECT address, category FROM message ORDER BY at"))
        // Who blocks the company now means all of it.
        data.conversations.apply(everywhere().mapTo(HashSet()) { it.id }, ConversationAction.UNBLOCK)
        data.conversations.apply(everywhere().filter { it.category == CategoryId.MONEY }.mapTo(HashSet()) { it.id }, ConversationAction.BLOCK)
        assertEquals(listOf("spam"), rows("SELECT DISTINCT category FROM message"))
    }

    // ---- Groups and numbers

    @Test fun theAddressOfAGroupIsNoneOfItsPeople() = test {
        val thread = phone.thread(asha, ravi, group)
        val id = phone.mms(asha, "hello all", NOW / 1000, thread, picture = false)
        for (to in listOf(group, ravi)) phone.db.execSQL("INSERT INTO addr VALUES(?, ?, 151)", arrayOf<Any>(id, to))
        data.syncer.sync()
        val club = everywhere().single()
        assertEquals(ConversationKind.GROUP, club.kind)
        assertEquals(setOf(asha, ravi), club.participants.mapTo(HashSet()) { it.address })
        // The list of threads as version 0.3.6 read it.
        val old = "g:" + listOf("mail:" + group.lowercase(), "tel:$asha", "tel:$ravi").sorted().joinToString(",")
        sql("UPDATE thread SET recipients = ?, chat = ?", stringsText(listOf(asha, ravi, group)), old)
        sql("UPDATE message SET chat = ?, conversation = ?", old, old)
        sql("DELETE FROM meta WHERE `key` = 'rcs'")
        indexer.change { indexer.summarise(listOf(club.id.value, old)) }
        data.conversations.apply(setOf(ConversationId(old)), ConversationAction.PIN)
        restart()
        data.syncer.sync(onlyIfChanged = true)
        val now = everywhere().single()
        assertEquals(club.id, now.id)
        assertEquals(setOf(asha, ravi), now.participants.mapTo(HashSet()) { it.address })
        assertTrue(now.pinned)
    }

    /** Android names only the group: its people are the ones who wrote, and their own chats stay apart. */
    @Test fun aGroupWithoutItsPeopleShowsNoTechnicalAddress() = test {
        val thread = phone.thread(group)
        val at = NOW / 1000
        phone.sms(asha, "only to you", NOW - DAY)
        phone.mms(asha, "hello all", at, thread, picture = false)
        phone.mms(ravi, "hello", at - 60, thread, picture = false)
        phone.mms(group, "who am I", at - 120, thread, picture = false)
        phone.mms("Tm9ib2R5@rcs.google.com", "nobody", at - 180, phone.thread("Tm9ib2R5@rcs.google.com"), picture = false)
        data.syncer.sync()
        suspend fun check() {
            val all = everywhere()
            assertEquals(mapOf("$asha, $ravi" to ConversationKind.GROUP, asha to ConversationKind.PERSON, "Unknown sender" to ConversationKind.GROUP), all.associate { it.title to it.kind })
            assertTrue(all.none { c -> c.participants.any { '@' in it.address } || c.senderIds.any { '@' in it } })
            assertEquals(setOf(asha), all.filter { it.canReply }.mapTo(HashSet()) { it.title })
            val texts = texts(chat("$asha, $ravi"))
            assertEquals(listOf("hello all", "hello", "who am I"), texts.map { it.body })
            assertEquals(listOf(asha, ravi, ""), texts.map { it.address })
            assertEquals("Unknown sender", texts.last().senderName)
            assertEquals(CategoryId.PERSONAL, chat("$asha, $ravi").category)
        }
        check()
        // As version 0.3.6 filed them: in the chat of the one who wrote, or as a person with this address.
        val now = everything()
        sql("UPDATE message SET chat = 'tel:' || address, conversation = 'tel:' || address WHERE address LIKE '+%'")
        sql("UPDATE message SET chat = 'mail:' || lower(address), conversation = 'mail:' || lower(address) WHERE address LIKE '%@%'")
        sql("UPDATE thread SET chat = replace(chat, 'g:rcs:', 'mail:')")
        sql("DELETE FROM meta WHERE `key` = 'rcs'")
        indexer.change { indexer.summarise(now.getValue("conversation").map { it.substringBefore('|') } + rows("SELECT DISTINCT conversation FROM message")) }
        restart()
        data.syncer.sync(onlyIfChanged = true)
        check()
        assertEquals(now, everything())
    }

    /** Android names the group and one person. It is not the chat with this person: an answer would go to one alone. */
    @Test fun aGroupWithOneKnownPersonIsNotTheChatWithThisPerson() = test {
        val thread = phone.thread(asha, group)
        phone.sms(asha, "only to you", NOW - DAY)
        phone.mms(ravi, "hello all", NOW / 1000, thread, picture = false)
        phone.mms(asha, "hello", NOW / 1000 - 60, thread, picture = false)
        data.syncer.sync()
        val (club, person) = everywhere().partition { it.kind == ConversationKind.GROUP }
        assertEquals(listOf("only to you"), bodies(person.single()))
        assertEquals(listOf("hello all", "hello"), bodies(club.single()))
        assertEquals("$ravi, $asha", club.single().title)
        assertFalse(club.single().canReply)
    }

    /** Google Messages can name the group itself as the sender, in a chat where Android knows the people too. */
    @Test fun aMessageFromTheGroupItselfIsShownBesideItsKnownPeople() = test {
        val thread = phone.thread(asha, ravi, group)
        phone.mms(asha, "hello all", NOW / 1000, thread, picture = false)
        phone.mms(group, "who am I", NOW / 1000 - 60, thread, picture = false)
        val named = phone.mms(group, "to all of us", NOW / 1000 - 120, thread, picture = false)
        for (to in listOf(group, ravi)) phone.db.execSQL("INSERT INTO addr VALUES(?, ?, 151)", arrayOf<Any>(named, to))
        data.syncer.sync()
        val club = everywhere().single()
        assertEquals(setOf(asha, ravi), club.participants.mapTo(HashSet()) { it.address })
        assertEquals(listOf("hello all", "who am I", "to all of us"), bodies(club))
        // One that comes later.
        phone.mms(group, "later", NOW / 1000 + 60, thread, picture = false)
        data.syncer.sync(onlyIfChanged = true)
        assertEquals("later", bodies(everywhere().single()).first())
    }

    /** Android knows the group and one of its people. Who blocks the group does not block this person. */
    @Test fun blockingAGroupWithOneKnownPersonDoesNotBlockThePerson() = test {
        val thread = phone.thread(asha, group)
        phone.sms(asha, "only to you", NOW - DAY)
        phone.mms(asha, "hello all", NOW / 1000, thread, picture = false)
        data.syncer.sync()
        suspend fun places() = rows("SELECT body, category FROM message ORDER BY at")
        val club = setOf(everywhere().single { it.kind == ConversationKind.GROUP }.id)
        val before = places()
        data.conversations.apply(club, ConversationAction.BLOCK)
        phone.sms(asha, "and this", NOW + MIN)
        data.syncer.sync(onlyIfChanged = true)
        assertEquals(listOf("only to you|personal", "hello all|spam", "and this|personal"), places())
        data.conversations.apply(club, ConversationAction.UNBLOCK)
        assertEquals(before + "and this|personal", places())
        assertEquals(emptyList(), rows("SELECT value FROM block_rule"))
        data.conversations.apply(club, ConversationAction.BLOCK)
        data.conversations.apply(club, ConversationAction.NOT_SPAM)
        assertEquals(before + "and this|personal", places())
        assertTrue(rows("SELECT value FROM block_rule").none { it == asha })
    }

    @Test fun oneNumberInOtherWritingIsOnePerson() = test {
        for ((i, written) in listOf(asha, "sip:$asha@ims.example.com;user=phone", "tel:$asha", "\u202A$asha\u202C", "+91\u201190000\u201100001").withIndex()) phone.sms(written, "text $i", NOW - i * MIN)
        data.syncer.sync()
        val one = everywhere().single()
        assertEquals(asha, one.title)
        assertEquals(5, texts(one).size)
    }
}
