package com.dhananjaytech.messages.data

import com.dhananjaytech.messages.data.db.Source
import com.dhananjaytech.messages.data.provider.TelephonyStore
import com.dhananjaytech.messages.model.ConversationKind
import com.dhananjaytech.messages.model.MessageAction
import com.dhananjaytech.messages.model.SimId
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.Test

class ProviderSafetyTest : DataTest() {
    private val sender = "+919000000001"
    private val friend = "+919000000002"
    private val other = "+919000000003"

    @Test fun theBinReportsAnAlreadyReadMessageAsSoonAsItCommits() = test {
        val ref = Ref(Source.SMS, phone.sms(sender, "Already read", NOW))
        data.syncer.sync()
        val ids = setOf(data.messageId(ref))
        data.messages.apply(ids, MessageAction.MARK_READ)
        coroutineScope {
            val event = async(start = CoroutineStart.UNDISPATCHED) { data.conversations.binned.first() }
            data.messages.apply(ids, MessageAction.DELETE)
            assertEquals(listOf(ref), event.await())
            assertTrue(inbox().isEmpty())
        }
    }

    @Test fun groupContentWaitsForVerifiedPeopleAndRecoversOnFirstResolution() = test {
        val thread = phone.thread(sender, friend)
        val id = phone.mms(sender, "Private", NOW / 1000, thread)
        phone.db.execSQL("INSERT INTO addr VALUES($id, '$friend', 151)")
        phone.refuses = { uri, _, _ -> uri.authority == "mms-sms" }
        val first = data.arrival(Ref(Source.MMS, id))
        assertTrue(first == null || first.conversation.kind == ConversationKind.GROUP)
        assertTrue(inbox().none { it.kind == ConversationKind.PERSON && it.last?.body == "Private" })
        phone.refuses = null
        data.syncer.sync()
        assertEquals(setOf(sender, friend), inbox().single().participants.map { it.address }.toSet())
    }

    @Test fun aReusedThreadCannotSupplyAFormerParticipantWhenRefreshFails() = test {
        val thread = phone.thread(sender, friend)
        phone.mms(sender, "First", NOW / 1000 - 10, thread)
        data.syncer.sync()
        phone.db.execSQL("UPDATE canonical SET address='$other' WHERE address='$friend'")
        val id = phone.mms(sender, "Second", NOW / 1000, thread)
        phone.db.execSQL("INSERT INTO addr VALUES($id, '$other', 151)")
        phone.refuses = { uri, _, _ -> uri.authority == "mms-sms" }
        val second = data.arrival(Ref(Source.MMS, id))
        assertFalse(second?.conversation?.participants.orEmpty().any { it.address == friend })
        phone.refuses = null
        val resolved = assertNotNull(data.arrival(Ref(Source.MMS, id)))
        assertEquals(setOf(sender, other), resolved.conversation.participants.map { it.address }.toSet())
    }

    @Test fun completionBetweenThePartsAndEnvelopeCannotProduceABlankMessage() = test {
        val id = phone.mmsWaiting(sender, NOW / 1000)
        var partsRead = false
        phone.refuses = { uri, _, _ ->
            if (uri == TelephonyStore.MMS_PART) partsRead = true
            if (uri == TelephonyStore.MMS && partsRead) {
                phone.refuses = null
                phone.mmsArrived(id, "Ready")
            }
            false
        }
        val store = TelephonyStore(context, access)
        val row = store.read(Source.MMS, listOf(id)).single()
        assertTrue(row.waiting != null || row.body == "Ready")
    }

    @Test fun namedChangesRefreshBodyAndFullComparisonFindsASimOnlyChange() = test {
        val id = phone.sms(sender, "Old", NOW)
        val ref = Ref(Source.SMS, id)
        data.syncer.sync()
        data.messages.apply(setOf(data.messageId(ref)), MessageAction.STAR)
        phone.db.execSQL("UPDATE sms SET sub_id=2")
        data.syncer.sync()
        assertEquals(SimId(2), inbox().single().last?.simId)
        phone.db.execSQL("UPDATE sms SET body='Corrected'")
        data.changed(ref)
        val message = assertNotNull(inbox().single().last)
        assertEquals("Corrected", message.body)
        assertTrue(message.starred)
    }

    @Test fun localCompletionRefreshesEvenAnAlreadyCompleteHeader() = test {
        val id = phone.mms(sender, "", NOW / 1000, phone.thread(sender), picture = false)
        data.syncer.sync()
        phone.db.execSQL("UPDATE part SET text='Filled'")
        assertEquals("Filled", data.arrival(Ref(Source.MMS, id))?.message?.body)
    }
}
