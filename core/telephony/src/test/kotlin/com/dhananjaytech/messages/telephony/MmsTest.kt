package com.dhananjaytech.messages.telephony

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.Telephony.Mms
import android.telephony.SmsManager
import com.dhananjaytech.messages.model.Attachment
import com.dhananjaytech.messages.model.DeliveryState
import com.dhananjaytech.messages.model.MmsWaiting
import com.dhananjaytech.messages.model.SendError
import com.dhananjaytech.messages.telephony.Phone.Companion.ASHA
import com.dhananjaytech.messages.telephony.Phone.Companion.RAVI
import com.dhananjaytech.messages.telephony.alarm.SystemAlarms
import com.dhananjaytech.messages.telephony.mms.DeliveryInd
import com.dhananjaytech.messages.telephony.mms.MessageType
import com.dhananjaytech.messages.telephony.mms.MmsFiles
import com.dhananjaytech.messages.telephony.mms.MmsInbound
import com.dhananjaytech.messages.telephony.mms.MmsLimits
import com.dhananjaytech.messages.telephony.mms.NotificationInd
import com.dhananjaytech.messages.telephony.mms.PduPart
import com.dhananjaytech.messages.telephony.mms.PduReader
import com.dhananjaytech.messages.telephony.mms.PduWriter
import com.dhananjaytech.messages.telephony.mms.RetrieveConf
import com.dhananjaytech.messages.telephony.mms.SendConf
import com.dhananjaytech.messages.telephony.mms.SendReq
import com.dhananjaytech.messages.telephony.mms.Writer
import com.dhananjaytech.messages.telephony.mms.smil
import com.dhananjaytech.messages.telephony.receive.ArrivalNotifier
import com.dhananjaytech.messages.telephony.receive.Entry
import com.dhananjaytech.messages.telephony.receive.IncomingKind
import com.dhananjaytech.messages.telephony.receive.Recovery
import com.dhananjaytech.messages.telephony.receive.Step
import com.dhananjaytech.messages.telephony.send.OutboxItem
import com.dhananjaytech.messages.telephony.send.Outgoing
import com.dhananjaytech.messages.telephony.store.MmsStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Picture messages. Every format is checked against the MMS code inside Android itself. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MmsTest {
    private val phone = Phone()
    private val radio get() = phone.radio
    private val outbox get() = phone.telephony.outbox
    private val photo by lazy { jpeg(1600, 1200) }

    @After fun stop() = phone.stop()

    private fun jpeg(width: Int, height: Int): ByteArray {
        val random = Random(7)
        val picture = Bitmap.createBitmap(IntArray(width * height) { random.nextInt() or (0xFF shl 24) }, width, height, Bitmap.Config.ARGB_8888)
        return ByteArrayOutputStream().also { picture.compress(Bitmap.CompressFormat.JPEG, 95, it) }.toByteArray()
    }

    private fun attachment(bytes: ByteArray = photo, mime: String = "image/jpeg", name: String = "photo.jpg"): Attachment = phone.picked(bytes, mime, name)

    // ---- What the message centre sends

    private fun announcement(id: String = "T1", from: String = ASHA, subject: String? = "Beach") = Centre.announcement(id, from, subject)

    private fun message(id: String = "M1", from: String = ASHA, to: List<String> = listOf("+919000000010"), text: String = "Look! 🏖️", picture: ByteArray = byteArrayOf(1, 2, 3)) =
        Centre.message(phone.time, id, from, to, listOf(PduPart("image/jpeg", picture, name = "beach.jpg", contentId = "p", contentLocation = "beach.jpg"), PduPart("text/plain", text.toByteArray(), 106, contentId = "t", contentLocation = "t.txt")))

    private fun download(bytes: ByteArray?, code: Int = Activity.RESULT_OK, which: Int = radio.downloads.lastIndex) = runBlocking {
        val job = radio.downloads[which]
        bytes?.let { data -> phone.app.contentResolver.openOutputStream(job.into)!!.use { it.write(data) } }
        phone.telephony.mmsInbound.onDownloaded(job.entry, job.attempt, code)
    }

    private fun mms() = phone.store.rows("mms")
    private fun announce(bytes: ByteArray = announcement()) = runBlocking { phone.announce(bytes) }

    // ---- Format

    private fun android(name: String) = Class.forName("com.google.android.mms.pdu.$name")
    /** Android's own reader. */
    private fun androidRead(bytes: ByteArray): Any? = android("PduParser").getConstructor(ByteArray::class.java, Boolean::class.java).newInstance(bytes, true).let { it.javaClass.getMethod("parse").invoke(it) }
    private fun Any.call(name: String): Any? = javaClass.getMethod(name).invoke(this)
    private fun Any?.words() = this!!.call("getString")

    @Test fun `Android reads what we write`() {
        val picture = byteArrayOf(5, 6, 7)
        val parts = listOf(PduPart("image/jpeg", picture, contentId = "p1", contentLocation = "p1.jpg"), PduPart("text/plain", "नमस्ते".toByteArray(), 106, contentId = "text", contentLocation = "text.txt"))
        val written = PduWriter.write(SendReq("Tx", listOf("+91 90000-00001", "a@b.example"), "Subject ₹", 1_790_000_000, true, listOf(smil(parts)) + parts))
        assertTrue("+919000000001/TYPE=PLMN" in String(written, Charsets.ISO_8859_1))
        val read = androidRead(written)!!
        assertEquals("SendReq", read.javaClass.simpleName)
        assertEquals(listOf("+919000000001", "a@b.example"), (read.call("getTo") as Array<*>).map { it.words() })
        assertEquals("Subject ₹", read.call("getSubject").words())
        assertEquals(128, read.call("getDeliveryReport"))
        val body = read.call("getBody")!!
        assertEquals(3, body.call("getPartsNum"))
        val first = (0..2).map { body.javaClass.getMethod("getPart", Int::class.java).invoke(body, it)!! }
        assertEquals(listOf("application/smil", "image/jpeg", "text/plain"), first.map { String(it.call("getContentType") as ByteArray) })
        assertContentEquals(picture, first[1].call("getData") as ByteArray)
        assertEquals("नमस्ते", String(first[2].call("getData") as ByteArray))
        assertEquals("NotifyRespInd", androidRead(PduWriter.received("Tx"))!!.javaClass.simpleName)
        assertEquals("AcknowledgeInd", androidRead(PduWriter.acknowledged("Tx"))!!.javaClass.simpleName)
    }

    @Test fun `we read what Android writes`() {
        val send = android("SendReq").getConstructor().newInstance()
        val words = android("EncodedStringValue")
        fun value(text: String) = words.getConstructor(String::class.java).newInstance(text)
        send.javaClass.getMethod("addTo", words).invoke(send, value(ASHA))
        send.javaClass.getMethod("setSubject", words).invoke(send, value("Hallo Grüße"))
        val body = android("PduBody").getConstructor().newInstance()
        val part = android("PduPart").getConstructor().newInstance()
        part.javaClass.getMethod("setContentType", ByteArray::class.java).invoke(part, "image/png".toByteArray())
        part.javaClass.getMethod("setContentId", ByteArray::class.java).invoke(part, "x".toByteArray())
        part.javaClass.getMethod("setContentLocation", ByteArray::class.java).invoke(part, "x.png".toByteArray())
        part.javaClass.getMethod("setName", ByteArray::class.java).invoke(part, "x.png".toByteArray())
        part.javaClass.getMethod("setData", ByteArray::class.java).invoke(part, ByteArray(500) { it.toByte() })
        body.javaClass.getMethod("addPart", part.javaClass).invoke(body, part)
        send.javaClass.getMethod("setBody", body.javaClass).invoke(send, body)
        val bytes = android("PduComposer").getConstructor(Context::class.java, android("GenericPdu")).newInstance(phone.app, send).call("make") as ByteArray
        val read = assertIs<SendReq>(PduReader.read(bytes))
        assertEquals(listOf(ASHA), read.to)
        assertEquals("Hallo Grüße", read.subject)
        assertEquals("image/png", read.parts.single().mime)
        assertContentEquals(ByteArray(500) { it.toByte() }, read.parts.single().data)
    }

    @Test fun `the test messages are real ones for Android too`() {
        assertEquals("NotificationInd", androidRead(announcement())!!.javaClass.simpleName)
        assertEquals("RetrieveConf", androidRead(message())!!.javaClass.simpleName)
        val note = assertIs<NotificationInd>(PduReader.read(announcement()))
        assertEquals(listOf(ASHA, "Beach", "http://mms.example/T1", "T1"), listOf(note.from, note.subject, note.contentLocation, note.transactionId))
        assertEquals(259_200L, note.expiry)
        assertTrue(note.expiryIsRelative)
        val full = assertIs<RetrieveConf>(PduReader.read(message()))
        assertEquals("Look! 🏖️", full.parts.last().text)
        assertEquals(3, full.parts.size)
    }

    @Test fun `broken bytes never break the app`() {
        val good = message(picture = ByteArray(200) { it.toByte() })
        val random = Random(1)
        for (cut in good.indices) PduReader.read(good.copyOf(cut))
        repeat(3_000) { PduReader.read(good.copyOf().also { bytes -> repeat(4) { bytes[random.nextInt(bytes.size)] = random.nextInt().toByte() } }) }
        repeat(2_000) { PduReader.read(random.nextBytes(random.nextInt(80))) }
        assertNull(PduReader.read(ByteArray(0)))
    }

    // ---- Receive

    @Test fun `announced, downloaded, shown, answered`() {
        announce()
        assertEquals("130", mms().single()["m_type"])
        assertEquals("http://mms.example/T1", radio.downloads.single().url)
        assertEquals(1, phone.shown.size, "told at the announcement")

        download(message())
        val row = mms().single()
        assertEquals(listOf("132", "M1", "1", "0"), listOf(row["m_type"], row["m_id"], row["msg_box"], row["read"]))
        assertEquals(listOf("application/smil", "image/jpeg", "text/plain"), phone.store.rows("part").map { it["ct"] })
        assertEquals("Look! 🏖️", phone.store.rows("part").last()["text"])
        assertContentEquals(byteArrayOf(1, 2, 3), phone.store.partFile(2).readBytes())
        assertEquals(ASHA, phone.store.rows("addr", "type=137").single()["address"])
        assertEquals(listOf("Look! 🏖️"), phone.shown.single().notification.lines())
        assertEquals("NotifyRespInd", androidRead(radio.answers.single())!!.javaClass.simpleName)
        assertTrue(phone.journal.open().isEmpty())
        assertTrue(File(phone.app.filesDir, "mms").listFiles()!!.none { it.name.startsWith("in-") }, "no file stays behind")
    }

    @Test fun `a group message stands in the chat of the whole group`() {
        announce()
        download(message(to = listOf("+919000000010", RAVI)))
        val thread = mms().single()["thread_id"]
        assertEquals(thread, phone.telephony.run { com.dhananjaytech.messages.telephony.store.SmsStore(phone.app).threadId(setOf(ASHA, RAVI, "+919000000010")) }.toString())
    }

    @Test fun `announced two times is one message`() {
        announce(); announce()
        assertEquals(1, mms().size)
        download(message())
        announce()
        assertEquals(1, mms().size)
        assertEquals(1, radio.downloads.size)
    }

    @Test fun `the same message under a second announcement is one message`() {
        announce(); download(message())
        announce(announcement("T2")); download(message())
        assertEquals(1, mms().size)
        assertTrue(phone.journal.open().isEmpty())
    }

    @Test fun `the download fails - tried again, then it waits for the user`() {
        announce()
        repeat(4) { round ->
            assertEquals(round + 1, radio.downloads.size)
            download(null, SmsManager.MMS_ERROR_NO_DATA_NETWORK)
            phone.time += 11 * 60_000
            runBlocking { phone.telephony.resume() }
        }
        assertEquals(4, radio.downloads.size)
        assertEquals("130", mms().single()["m_type"], "the waiting message stays in the chat")
        assertEquals(listOf(false, true), phone.telephony.waitingMms.value.values.single().run { listOf(downloading, failed) })
        assertEquals(listOf("Download"), phone.shown.single().notification.buttons())

        runBlocking { phone.telephony.download(StoredRef(Store.MMS, 1)) }
        download(message())
        assertEquals("132", mms().single()["m_type"])
        assertEquals(listOf("Look! 🏖️"), phone.shown.single().notification.lines())
        assertEquals(listOf("NotifyRespInd", "AcknowledgeInd"), radio.answers.map { androidRead(it)!!.javaClass.simpleName }, "later, and then: I have it")
    }

    @Test fun `automatic download is off - it waits for the tap, and the chat sees each step`() {
        phone.ports.settingsState.value = phone.ports.settingsState.value.let { it.copy(sending = it.sending.copy(autoDownloadMms = false)) }
        announce()
        assertTrue(radio.downloads.isEmpty())
        val ref = StoredRef(Store.MMS, 1)
        assertEquals(mapOf(ref to MmsWaiting(120_000, phone.time + 259_200_000)), phone.telephony.waitingMms.value)
        assertEquals(listOf("Download"), phone.shown.single().notification.buttons())
        phone.start()
        phone.telephony.start()
        eventually("known after a restart") { ref in phone.telephony.waitingMms.value }

        assertTrue(runBlocking { phone.telephony.download(ref) })
        assertTrue(phone.telephony.waitingMms.value.getValue(ref).downloading)
        assertTrue(runBlocking { phone.telephony.download(ref) }, "a second tap")
        assertEquals(1, radio.downloads.size)
        download(message())
        assertTrue(phone.telephony.waitingMms.value.isEmpty())
        assertEquals(3, phone.store.rows("part").size)
        assertFalse(runBlocking { phone.telephony.download(ref) }, "nothing is left to download")
    }

    @Test fun `half a file is not taken for the message`() {
        announce()
        val whole = message(picture = ByteArray(300) { it.toByte() })
        val half = (whole.size - 1 downTo 1).map { whole.copyOf(it) }.first { (PduReader.read(it) as? RetrieveConf)?.whole == false }
        val file = radio.downloads.single().into
        phone.app.contentResolver.openOutputStream(file)!!.use { it.write(half) }
        runBlocking { phone.telephony.resume() }
        assertEquals("130", mms().single()["m_type"], "Android is still writing it")
        download(whole)
        assertEquals(3, phone.store.rows("part").size)
        assertEquals(1, radio.downloads.size)
    }

    @Test fun `nothing can be shown - a message that waits for a tap is not forgotten`() = runBlocking {
        var fails = true
        val shown = mutableListOf<String>()
        val notifier = object : ArrivalNotifier {
            private fun show(what: String) { if (fails) error("Android is restarting"); shown += what }
            override suspend fun plain(entry: Entry) = true.also { show("plain") }
            override suspend fun sorted(entry: Entry, arrival: Arrival, improves: Boolean) = true.also { show("sorted") }
            override suspend fun waiting(entry: Entry) = show("waiting")
        }
        val inbound = MmsInbound(
            phone.journal, MmsStore(phone.app), MmsFiles(phone.app), radio, notifier, phone.ports::index, {}, { _, _ -> }, mayDownload = { false }, ownNumber = { null },
            sameNumber = { a, b -> a == b }, recovery = Recovery(phone.journal, SystemAlarms(phone.app).recovery), scope = this, now = { phone.time }, bootCount = { 1 },
        )
        val push = announcement()
        inbound.receive(phone.journal.add(MmsInbound.announcement(push, 1, phone.time, Phone.UNKNOWN)!!, IncomingKind.MMS, push))
        assertEquals(Step.RECEIVED, phone.journal.open().single().step)
        assertNotNull(phone.alarm(SystemAlarms.RECOVER))
        fails = false
        inbound.resume(phone.journal.open().single())
        assertEquals(listOf("plain", "waiting"), shown)
        assertEquals(Step.ON_DEMAND, phone.journal.open().single().step)
        assertEquals(1, mms().size)
    }

    @Test fun `killed during the download - the file is used after the restart`() {
        announce()
        phone.app.contentResolver.openOutputStream(radio.downloads.single().into)!!.use { it.write(message()) }
        phone.start()
        runBlocking { phone.telephony.resume() }
        assertEquals("132", mms().single()["m_type"])
        assertEquals(1, radio.downloads.size)
    }

    @Test fun `killed at each write of the full message - complete after the restart, no second copy`() {
        for (place in listOf("insert mms/#/addr", "insert mms/#/part", "write mms/part/#", "update mms/#")) {
            announce(announcement(place.hashCode().toString()))
            val job = radio.downloads.last()
            phone.app.contentResolver.openOutputStream(job.into)!!.use { it.write(message(id = place)) }
            val hook: (String) -> Unit = { if (it == place) phone.kill() }
            if (place.startsWith("write")) phone.store.before = hook else phone.store.after = hook
            phone.launch { phone.telephony.mmsInbound.onDownloaded(job.entry, job.attempt, Activity.RESULT_OK) }
            phone.awaitKill()
            phone.store.before = {}; phone.store.after = {}
            phone.start()
            runBlocking { phone.telephony.resume() }
            val row = mms().single { it["m_id"] == place }
            assertEquals("132", row["m_type"], place)
            assertEquals(3, phone.store.rows("part", "mid=${row["_id"]}").size, place)
        }
        assertEquals(4, mms().size)
        assertTrue(phone.journal.open().isEmpty())
    }

    @Test fun `the store refuses the announcement - shown, and stored later`() {
        phone.store.refuses = true
        announce()
        assertEquals(1, phone.shown.size)
        assertEquals(Step.RECEIVED, phone.journal.open().single().step)
        phone.store.refuses = false
        runBlocking { phone.telephony.resume() }
        assertEquals(1, mms().size)
        assertEquals(1, radio.downloads.size)
    }

    // ---- Send

    private fun send(vararg to: String = arrayOf(ASHA), body: String = "Look!", attachments: List<Attachment> = listOf(attachment()), change: (Outgoing) -> Outgoing = { it }): OutboxItem =
        runBlocking { outbox.submit(change(Outgoing(to.toList(), body, 1, phone.ports.person(ASHA).id, attachments, asMms = true))) }

    private fun confirmation(id: String = "S1", status: Int = 128) = Writer().apply {
        start(MessageType.SEND_CONF, "x"); header(0x92).octet(status); header(0x8B).text(id)
    }.bytes()

    @Test fun `a photo is made small enough, sent, and its report arrives`() {
        radio.limits = MmsLimits(maxBytes = 300 * 1024)
        assertTrue(photo.size > 600 * 1024, "the test photo is large: ${photo.size}")
        val item = send()
        val sent = assertIs<SendReq>(PduReader.read(radio.mms.single().pdu))
        assertTrue(radio.mms.single().pdu.size <= 300 * 1024, "${radio.mms.single().pdu.size}")
        assertEquals(listOf(ASHA), sent.to)
        val picture = sent.parts.single { it.mime == "image/jpeg" }.data
        assertNotNull(BitmapFactory.decodeByteArray(picture, 0, picture.size))
        assertEquals("4", mms().single()["msg_box"])
        assertEquals(3, phone.store.rows("part").size)

        assertIs<SendConf>(PduReader.read(confirmation()))
        runBlocking { outbox.onMmsSent(item.id, 1, Activity.RESULT_OK, confirmation()) }
        assertEquals(Mms.MESSAGE_BOX_SENT.toString(), mms().single()["msg_box"])
        assertEquals("S1", mms().single()["m_id"])
        assertTrue(File(phone.app.filesDir, "mms").listFiles()!!.none { it.name.startsWith("M") }, "the copy is deleted")

        val report = Writer().apply { start(MessageType.DELIVERY_IND, null); header(0x8B).text("S1"); header(0x97).encoded(ASHA); header(0x85).longInteger(1); header(0x95).octet(129) }.bytes()
        assertIs<DeliveryInd>(PduReader.read(report))
        assertEquals("DeliveryInd", androidRead(report)!!.javaClass.simpleName)
        runBlocking { phone.telephony.mmsInbound.report(report) }
        assertEquals(DeliveryState.DELIVERED, outbox.item(item.id)!!.state)
    }

    @Test fun `a group gets one message with everybody in it`() {
        send(ASHA, RAVI, attachments = emptyList())
        assertEquals(listOf(ASHA, RAVI), assertIs<SendReq>(PduReader.read(radio.mms.single().pdu)).to)
        assertEquals(1, mms().size)
        assertTrue(radio.sent.isEmpty(), "and no SMS")
    }

    @Test fun `the message centre says no`() {
        val item = send()
        runBlocking { outbox.onMmsSent(item.id, 1, Activity.RESULT_OK, confirmation(status = 129)) }
        assertEquals(DeliveryState.FAILED, outbox.item(item.id)!!.state)
        assertEquals(Mms.MESSAGE_BOX_FAILED.toString(), mms().single()["msg_box"])
        runBlocking { outbox.retry(StoredRef(Store.MMS, 1)) }
        assertEquals(2, radio.mms.size)
        assertEquals(1, mms().size)
        assertContentEquals(radio.mms[0].pdu, radio.mms[1].pdu)
    }

    @Test fun `a video goes out without its place`() {
        fun box(type: String, body: ByteArray) = java.nio.ByteBuffer.allocate(4).putInt(body.size + 8).array() + type.toByteArray(kotlin.text.Charsets.ISO_8859_1) + body
        val film = box("ftyp", ByteArray(8)) + box("moov", box("udta", box("\u00A9xyz", "____+18.5204+073.8567/".toByteArray()))) + box("mdat", ByteArray(50) { 7 })
        send(attachments = listOf(attachment(film, "video/mp4", "film.mp4")))
        val sent = assertIs<SendReq>(PduReader.read(radio.mms.single().pdu)).parts.single { it.mime == "video/mp4" }.data
        assertEquals(film.size, sent.size)
        assertFalse("18.52" in String(sent, kotlin.text.Charsets.ISO_8859_1))
        assertContentEquals(film.takeLast(50).toByteArray(), sent.takeLast(50).toByteArray())
    }

    @Test fun `too large is told before anything is sent`() {
        radio.limits = MmsLimits(maxBytes = 100 * 1024)
        val video = attachment(ByteArray(400 * 1024), "video/mp4", "film.mp4")
        val item = send(attachments = listOf(video))
        assertEquals(SendError.TOO_LARGE, item.error)
        assertTrue(radio.mms.isEmpty())
        assertEquals(1, phone.telephony.unsent().size, "it stays visible in the chat")
    }

    @Test fun `too many people for one group message`() {
        radio.limits = MmsLimits(maxRecipients = 1)
        assertEquals(SendError.TOO_LARGE, send(ASHA, RAVI, attachments = emptyList()).error)
    }

    @Test fun `killed after the hand-over - never a second time`() {
        radio.after = { phone.kill() }
        phone.launch { outbox.submit(Outgoing(listOf(ASHA), "Look!", 1, attachments = listOf(attachment()))) }
        phone.awaitKill()
        radio.after = {}
        phone.start()
        runBlocking { outbox.tick(); outbox.tick() }
        assertEquals(1, radio.mms.size)
        assertEquals(1, mms().size)
    }

    @Test fun `a scheduled photo does not need the picked file any more`() {
        val picked = attachment(name = "picked.jpg")
        send(attachments = listOf(picked)) { it.copy(sendAt = phone.time + 60_000) }
        assertEquals(1, phone.telephony.unsent().single().parts.size, "the chat shows the picture")
        File(Uri.parse(picked.uri).path!!).delete()
        phone.time += 60_001
        phone.start()
        runBlocking { outbox.tick() }
        assertEquals(1, assertIs<SendReq>(PduReader.read(radio.mms.single().pdu)).parts.count { it.mime == "image/jpeg" })
    }

    @Test fun `the undo gives the picture back`() = runBlocking<Unit> {
        phone.ports.settingsState.value = phone.ports.settingsState.value.let { it.copy(sending = it.sending.copy(delaySeconds = 5)) }
        val chat = phone.ports.person(ASHA)
        phone.telephony.composer!!.send(com.dhananjaytech.messages.model.SendRequest(chat.id, "Look!", com.dhananjaytech.messages.model.SimId(1), listOf(attachment())))
        phone.ports.undo!!.invoke()
        val draft = phone.ports.drafts.value[chat.id]!!
        assertEquals("Look!", draft.body)
        val bytes = phone.app.contentResolver.openInputStream(Uri.parse(draft.attachments.single().uri))!!.use { it.readBytes() }
        assertNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
    }
}
