package com.dhananjaytech.messages.backup

import android.Manifest
import android.app.AppOpsManager
import android.app.Application
import android.app.role.RoleManager
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.Process
import com.dhananjaytech.messages.backup.format.BackupReader
import com.dhananjaytech.messages.backup.restore.Restorer
import com.dhananjaytech.messages.backup.store.AndroidMessageStore
import com.dhananjaytech.messages.backup.store.HALF_WRITTEN
import com.dhananjaytech.messages.backup.store.MessageRef
import com.dhananjaytech.messages.backup.store.MmsPart
import com.dhananjaytech.messages.backup.store.PartSource
import com.dhananjaytech.messages.backup.store.SmsRecord
import com.dhananjaytech.messages.backup.store.StoredMms
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowTelephony
import java.io.File
import java.io.InputStream
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/** The real queries against a small copy of Android's telephony provider (its tables, addresses and part files). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class AndroidMessageStoreTest {
    private lateinit var provider: FakeTelephony
    private lateinit var store: AndroidMessageStore
    private val app: Application get() = RuntimeEnvironment.getApplication()

    @Before fun setUp() {
        provider = FakeTelephony()
        for (authority in listOf("sms", "mms", "mms-sms")) {
            Robolectric.buildContentProvider(FakeTelephony::class.java).create(ProviderInfo().also { it.authority = authority }).get().db = provider.db
        }
        ShadowTelephony.ShadowSms.setDefaultSmsPackage(app.packageName)
        shadowOf(app).grantPermissions(Manifest.permission.READ_SMS)
        provider.noAddresses = false
        provider.refuse = null
        store = AndroidMessageStore(app)
    }

    private fun rows(sql: String): List<List<String?>> = provider.db.rawQuery(sql, null).use { c -> buildList { while (c.moveToNext()) add(List(c.columnCount) { c.getString(it) }) } }

    @Test fun `a backup goes into Android's store and comes out the same`() = runBlocking {
        val old = FakePhone().apply {
            INDIAN.forEachIndexed { i, text -> store.add(sms(i, text)) }
            store.add(sms(70, "was waiting", type = 6))
            store.add(mms(1, "फोटो 😀"), picture(90_000))
        }
        val file = old.write()
        val result = Restorer(store, {}).restore({ BackupReader(file.inputStream()).read(it) }) {}.first
        assertEquals(listOf(12, 0), listOf(result.added, result.failed))

        val smsBack = mutableListOf<SmsRecord>()
        store.readSms { group -> smsBack += group.map { it.sms } }
        assertEquals(old.store.sms.values.map { if (it.type == 6) it.copy(type = 5) else it }, smsBack)
        assertEquals(listOf(listOf("1", "-1")), rows("SELECT DISTINCT seen, sub_id FROM sms"))

        store.readMms { back ->
            val before = old.store.mms.values.single()
            assertEquals(before, back.mms.copy(version = null, contentType = null)) // Android needs these two, so they get a value
            assertNull(store.openPart(back.partIds[0])) // the text is in the row
            assertContentEquals(picture(90_000), store.openPart(back.partIds[1])!!.readBytes())
        }
        assertEquals(1, store.counts().mms)

        val again = Restorer(store, {}).restore({ BackupReader(file.inputStream()).read(it) }) {}.first
        assertEquals(listOf(0, 12), listOf(again.added, again.alreadyThere))
    }

    @Test fun `drafts, notices and reports are left out`() = runBlocking {
        provider.db.execSQL("INSERT INTO sms(address, body, date, type) VALUES ('1','draft',1,3), ('1','real',2,1)")
        provider.db.execSQL("INSERT INTO pdu(date, msg_box, m_type, thread_id) VALUES (1,1,130,1), (1,1,134,1), (1,3,128,1), (1,2,128,1)")
        assertEquals(listOf(1, 1), store.counts().run { listOf(sms, mms) })
    }

    @Test fun `a group is not doubled when one row of it is refused`() = runBlocking {
        provider.refuse = "poison"
        val ids = store.insertSms(listOf(sms(1), sms(2), sms(3, "poison"), sms(4)))
        assertEquals(listOf(false, false, true, false), ids.map { it == null })
        assertEquals(3, rows("SELECT _id FROM sms").size)
    }

    @Test fun `a refused group keeps every copy of an equal message`() = runBlocking {
        store.insertSms(listOf(sms(1), sms(5)))
        provider.refuse = "poison"
        val ids = store.insertSms(listOf(sms(1), sms(3, "poison"), sms(1), sms(1), sms(5)))
        assertEquals(listOf(4, 2), listOf(1, 5).map { n -> rows("SELECT _id FROM sms WHERE body='Test message $n'").size })
        assertEquals(4, ids.filterNotNull().toSet().size)
        assertEquals(emptySet(), ids.toSet() intersect setOf(1L, 2L))
    }

    @Test fun `the copies of a message are counted inside its second`() = runBlocking {
        val date = 1_700_000_000_000
        fun row(at: Long, body: String, type: Int = 1) = provider.db.execSQL("INSERT INTO sms(thread_id, address, body, date, type) VALUES (1,'VM-SHOP','$body',$at,$type)")
        row(date, "Ok"); row(date + 999, "Ok"); row(date + 500, "Other"); row(date + 1, "Ok", type = 3); row(date + 1_000, "Ok"); row(date + 2, "Ok")
        assertEquals(listOf(0, 1, 0, 0, 2), listOf(1L, 2L, 3L, 5L, 6L).map { store.copyNumber(MessageRef(MessageRef.Kind.SMS, it)) })
        val pictures = List(2) { store.insertMms(mms(1), object : PartSource { override suspend fun next() = null })!! }
        assertEquals(listOf(0, 1), pictures.map { store.copyNumber(MessageRef(MessageRef.Kind.MMS, it)) })
        assertEquals(0, store.copyNumber(MessageRef(MessageRef.Kind.SMS, 99)))
    }

    @Test fun `a message that came twice comes back twice, and once more adds nothing`() = runBlocking {
        val file = FakePhone().apply { repeat(2) { store.add(sms(1)) }; repeat(2) { store.add(mms(1), picture(10)) } }.write()
        store.insertSms(listOf(sms(1)))
        suspend fun restore() = Restorer(store, {}).restore({ BackupReader(file.inputStream()).read(it) }) {}.first
        assertEquals(listOf(3, 1), restore().run { listOf(added, alreadyThere) })
        assertEquals(listOf(0, 4), restore().run { listOf(added, alreadyThere) })
    }

    @Test fun `an SMS to several people comes back into their chat`() = runBlocking {
        val both = sms(1, "Dinner at 8", address = "+919000000001;+919000000002", type = 2)
        provider.refuse = "poison"
        store.insertSms(listOf(both))
        store.insertSms(listOf(both.copy(date = 5), sms(2, "poison"))) // one by one, after the group was refused
        store.insertSms(listOf(sms(3)))
        val chat = android.provider.Telephony.Threads.getOrCreateThreadId(app, setOf("+919000000002", "+919000000001"))
        assertEquals(listOf(listOf("$chat"), listOf("$chat"), listOf(null)), rows("SELECT thread_id FROM sms ORDER BY _id")) // Android itself finds the chat of one person
    }

    @Test fun `an MMS that was being written when the app died is removed, others are not`() = runBlocking {
        provider.db.execSQL("INSERT INTO pdu(date, msg_box, m_type, thread_id, tr_id) VALUES (1,1,132,1,'$HALF_WRITTEN'), (2,1,132,1,'normal'), (3,1,132,1,NULL)")
        store.removeHalfWrittenMms()
        assertEquals(listOf(listOf("normal"), listOf(null)), rows("SELECT tr_id FROM pdu ORDER BY _id"))
    }

    @Test fun `an MMS that cannot be written leaves nothing behind`() = runBlocking {
        val broken = object : PartSource {
            override suspend fun next() = MmsPart("image/jpeg") to object : InputStream() { override fun read(): Int = throw java.io.IOException("damaged") }
        }
        assertNull(store.insertMms(mms(1), broken))
        assertEquals(0, rows("SELECT _id FROM pdu").size)
    }

    @Test fun `only the default app may write`() {
        assertEquals(true, store.canWrite())
        ShadowTelephony.ShadowSms.setDefaultSmsPackage("com.example.other")
        assertEquals(false, store.canWrite())
    }

    private object NoParts : PartSource { override suspend fun next() = null }

    private fun noReadIsAnswered(problem: BackupProblem) = runBlocking {
        for (read in listOf<suspend () -> Unit>({ store.counts() }, { store.readSms { } }, { store.readMms { } }, { store.openPart(1) }, { store.insertSms(listOf(sms(1))) }, { store.insertMms(mms(1), NoParts) })) {
            assertEquals(problem, assertFailsWith<BackupException> { read() }.problem)
        }
    }

    @Test fun `only the default app reads, from the moment another app takes the place`() {
        assertEquals(0, store.counts().sms)
        ShadowTelephony.ShadowSms.setDefaultSmsPackage("com.example.other")
        noReadIsAnswered(BackupProblem.NOT_DEFAULT_APP)
        ShadowTelephony.ShadowSms.setDefaultSmsPackage(app.packageName)
        assertEquals(0, store.counts().sms)
    }

    @Test fun `a permission that was taken away is an error and not an empty phone`() {
        assertEquals(0, store.counts().sms)
        shadowOf(app).denyPermissions(Manifest.permission.READ_SMS)
        noReadIsAnswered(BackupProblem.SMS_ACCESS_OFF)
        shadowOf(app).grantPermissions(Manifest.permission.READ_SMS)
        shadowOf(app.getSystemService(AppOpsManager::class.java)).setMode(AppOpsManager.OPSTR_READ_SMS, Process.myUid(), app.packageName, AppOpsManager.MODE_IGNORED)
        noReadIsAnswered(BackupProblem.SMS_ACCESS_OFF)
        // As on Android 16: the role is held, and the old question has no answer.
        askWith(role = true, oldAnswer = null)
        noReadIsAnswered(BackupProblem.SMS_ACCESS_OFF)
    }

    /** Android 16 gives no package while one app-op of the default app is not "allow", also when the app holds the role. */
    private fun askWith(role: Boolean?, oldAnswer: String?): Boolean {
        ShadowTelephony.ShadowSms.setDefaultSmsPackage(oldAnswer)
        val phone = shadowOf(app)
        if (role == null) phone.removeSystemService(Context.ROLE_SERVICE) else shadowOf(app.getSystemService(RoleManager::class.java)).run {
            addAvailableRole(RoleManager.ROLE_SMS)
            if (role) addHeldRole(RoleManager.ROLE_SMS)
        }
        return store.canWrite()
    }

    @Test fun `the app that holds the SMS role may write, also when the old question has no answer`() = runBlocking {
        assertEquals(true, askWith(role = true, oldAnswer = null))
        val file = FakePhone().apply { store.add(sms(1)) }.write()
        assertEquals(1, Restorer(store, {}).restore({ BackupReader(file.inputStream()).read(it) }) {}.first.added)
    }

    @Test fun `without the role the old question decides`() {
        assertEquals(false, askWith(role = false, oldAnswer = null))
        assertEquals(false, askWith(role = false, oldAnswer = "com.example.other"))
        assertEquals(true, askWith(role = false, oldAnswer = app.packageName))
    }

    @Test fun `a phone without a role manager has only the old question`() {
        assertEquals(true, askWith(role = null, oldAnswer = app.packageName))
        assertEquals(false, askWith(role = null, oldAnswer = "com.example.other"))
        assertEquals(false, askWith(role = null, oldAnswer = null))
    }

    @Config(sdk = [28])
    @Test fun `Android 9 has no roles`() {
        assertEquals(true, store.canWrite())
        ShadowTelephony.ShadowSms.setDefaultSmsPackage(null)
        assertEquals(false, store.canWrite())
    }

    @Test fun `a phone without address tables can still be backed up`() = runBlocking {
        provider.db.execSQL("INSERT INTO pdu(date, msg_box, m_type, thread_id) VALUES (1,1,132,1)")
        provider.noAddresses = true
        val seen = mutableListOf<StoredMms>()
        store.readMms { seen += it }
        assertEquals(1, seen.size)
    }

    @Test fun `a half-written MMS is not part of a backup`() = runBlocking {
        provider.db.execSQL("INSERT INTO pdu(date, msg_box, m_type, thread_id, tr_id) VALUES (1,1,132,1,'$HALF_WRITTEN'), (2,1,132,1,'normal'), (3,1,132,1,NULL)")
        val seen = mutableListOf<Long>()
        store.readMms { seen += it.mms.date }
        assertEquals(listOf(2_000L, 3_000L), seen)
        assertEquals(2, store.counts().mms)
    }

    @Test fun `a later restore fills in the pictures of an MMS on the phone`() = runBlocking {
        val old = FakePhone().apply { store.add(mms(1), picture(90_000)); store.add(mms(2, id = null), picture(80_000, 2)) }
        val without = old.write(pictures = false)
        val with = old.write()
        suspend fun restore(file: ByteArray) = Restorer(store, {}).restore({ BackupReader(file.inputStream()).read(it) }) {}.first
        assertEquals(2, restore(without).added)
        repeat(2) { assertEquals(listOf(0, 2), restore(with).run { listOf(added, alreadyThere) }) }
        val pictures = mutableListOf<ByteArray>()
        store.readMms { mms -> mms.partIds.forEach { id -> store.openPart(id)?.use { pictures += it.readBytes() } } }
        assertContentEquals(picture(90_000), pictures[0])
        assertContentEquals(picture(80_000, 2), pictures[1])
        assertEquals(listOf(listOf("4")), rows("SELECT count(*) FROM part")) // two messages with a text and a picture each
        assertEquals(listOf(listOf(null)), rows("SELECT DISTINCT cd FROM part"))
    }

    @Test fun `a picture that was half added counts as missing and is added again`() = runBlocking {
        val old = FakePhone().apply { store.add(mms(1), picture(90_000)) }
        Restorer(store, {}).restore({ BackupReader(old.write(pictures = false).inputStream()).read(it) }) {}
        val id = rows("SELECT _id FROM pdu").single().single()!!.toLong()
        // The app dies in the middle of the picture.
        val dying = object : PartSource {
            override suspend fun next() = MmsPart("image/jpeg", name = "a.jpg") to object : InputStream() {
                private var left = 40_000
                override fun read(): Int = if (left-- > 0) 7 else throw Died()
            }
        }
        assertEquals("killed", runCatching { store.addPictures(id, dying) }.exceptionOrNull()?.message)
        store.readMms { assertNull(store.openPart(it.partIds[1])) } // half a picture is not in a backup
        assertEquals(true, store.lacksPictures(id))
        assertEquals(1, Restorer(store, {}).restore({ BackupReader(old.write().inputStream()).read(it) }) {}.first.filled)
        store.readMms { assertContentEquals(picture(90_000), store.openPart(it.partIds[1])!!.readBytes()) }
        assertEquals(false, store.lacksPictures(id))
        assertEquals(1, rows("SELECT _id FROM part WHERE ct='image/jpeg'").size)
    }
}

/** What Android's telephony provider does, as far as a backup needs it. */
class FakeTelephony : ContentProvider() {
    var db: SQLiteDatabase = SQLiteDatabase.create(null).apply {
        execSQL("CREATE TABLE sms(_id INTEGER PRIMARY KEY, thread_id INTEGER, address TEXT, person INTEGER, date INTEGER, date_sent INTEGER DEFAULT 0, protocol INTEGER, read INTEGER DEFAULT 0, status INTEGER DEFAULT -1, type INTEGER, reply_path_present INTEGER, subject TEXT, body TEXT, service_center TEXT, locked INTEGER DEFAULT 0, sub_id INTEGER DEFAULT -1, error_code INTEGER DEFAULT 0, creator TEXT, seen INTEGER DEFAULT 0)")
        execSQL("CREATE TABLE pdu(_id INTEGER PRIMARY KEY, thread_id INTEGER, date INTEGER, date_sent INTEGER DEFAULT 0, msg_box INTEGER, read INTEGER DEFAULT 0, m_id TEXT, sub TEXT, sub_cs INTEGER, ct_t TEXT, ct_l TEXT, exp INTEGER, m_cls TEXT, m_type INTEGER, v INTEGER, m_size INTEGER, pri INTEGER, rr INTEGER, rpt_a INTEGER, resp_st INTEGER, st INTEGER, tr_id TEXT, retr_st INTEGER, d_rpt INTEGER, locked INTEGER DEFAULT 0, sub_id INTEGER DEFAULT -1, seen INTEGER DEFAULT 0, creator TEXT, text_only INTEGER DEFAULT 0)")
        execSQL("CREATE TABLE part(_id INTEGER PRIMARY KEY, mid INTEGER, seq INTEGER DEFAULT 0, ct TEXT, name TEXT, chset INTEGER, cd TEXT, fn TEXT, cid TEXT, cl TEXT, ctt_s INTEGER, ctt_t TEXT, _data TEXT, text TEXT)")
        execSQL("CREATE TABLE addr(_id INTEGER PRIMARY KEY, msg_id INTEGER, contact_id INTEGER, address TEXT, type INTEGER, charset INTEGER)")
        execSQL("CREATE TABLE people(thread INTEGER, address TEXT)")
    }
    var noAddresses: Boolean get() = addressless; set(value) { addressless = value }
    var refuse: String? get() = refused; set(value) { refused = value }

    override fun onCreate() = true
    override fun getType(uri: Uri): String? = null

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?): Cursor? = when (uri.authority) {
        "sms" -> db.query("sms", projection, selection, args, null, null, order)
        "mms" -> when {
            uri.lastPathSegment == "part" -> db.query("part", projection, "mid=${uri.pathSegments[0]}", null, null, null, null)
            uri.lastPathSegment == "addr" && addressless -> null
            uri.lastPathSegment == "addr" -> db.query("addr", projection, "msg_id=${uri.pathSegments[0]}", null, null, null, null)
            else -> db.query("pdu", projection, selection, args, null, null, order)
        }
        else -> when (uri.lastPathSegment) {
            "threadID" -> {
                val people = uri.getQueryParameters("recipient").sorted()
                val known = db.rawQuery("SELECT thread, group_concat(address) FROM (SELECT * FROM people ORDER BY address) GROUP BY thread", null).use { c -> buildMap { while (c.moveToNext()) put(c.getString(1), c.getLong(0)) } }
                val id = known[people.joinToString(",")] ?: (known.size + 1L).also { id -> people.forEach { db.execSQL("INSERT INTO people VALUES (?,?)", arrayOf<Any>(id, it)) } }
                MatrixCursor(arrayOf("_id")).apply { addRow(arrayOf<Any>(id)) }
            }
            "canonical-addresses" -> if (addressless) null else db.rawQuery("SELECT rowid AS _id, address FROM people", null)
            else -> db.rawQuery("SELECT thread AS _id, group_concat(rowid, ' ') AS recipient_ids FROM people GROUP BY thread", null)
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri {
        val path = uri.pathSegments
        if (refused != null && values?.getAsString("body") == refused) throw IllegalArgumentException("refused")
        if (uri.authority == "sms") return ContentUris.withAppendedId(uri, db.insertOrThrow("sms", null, values))
        return when (path.lastOrNull()) {
            "part" -> {
                val file = File.createTempFile("part", null).also { it.deleteOnExit() }
                values!!.put("mid", path[0].toLong())
                if (values.getAsString("text") == null) values.put("_data", file.path)
                Uri.parse("content://mms/part/${db.insertOrThrow("part", null, values)}")
            }
            "addr" -> { values!!.put("msg_id", path[0].toLong()); Uri.parse("content://mms/addr/${db.insertOrThrow("addr", null, values)}") }
            else -> ContentUris.withAppendedId(Uri.parse("content://mms"), db.insertOrThrow("pdu", null, values))
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val file = db.rawQuery("SELECT _data FROM part WHERE _id=${uri.lastPathSegment}", null).use { if (it.moveToFirst()) it.getString(0) else null } ?: throw java.io.FileNotFoundException()
        return ParcelFileDescriptor.open(File(file), ParcelFileDescriptor.parseMode(mode))
    }

    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = db.update(if (uri.pathSegments[0] == "part") "part" else "pdu", values, "_id=${uri.lastPathSegment}", null)
    override fun delete(uri: Uri, selection: String?, args: Array<String>?) =
        db.delete("pdu", if (uri.pathSegments.isEmpty()) selection else "_id=${uri.lastPathSegment}", args)

    private companion object { @Volatile var refused: String? = null; @Volatile var addressless = false }
}
