package com.dhananjaytech.messages.data

import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.ContactsContract.CommonDataKinds.Phone
import org.robolectric.Robolectric

/** The phone's contacts: number to name. */
class FakeContacts : ContentProvider() {
    val people = LinkedHashMap<String, String>()
    /** More rows of the same kind: number, name, and whether it is the default number. */
    val others = ArrayList<Triple<String, String?, Boolean>>()
    /** The connection breaks after this many numbers: the cursor still knows its size. */
    var cutAfter: Int? = null
    /** The provider stops in the middle with an error. */
    var breaks = false
    /** When a contact last changed. 0 = this phone does not say. */
    var changedAt = 0L
    /** How often all numbers were read. */
    var reads = 0
    override fun onCreate() = true
    override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?): Cursor = MatrixCursor(projection!!).apply {
        if (uri.lastPathSegment == "contacts") { repeat(people.size + others.size) { addRow(arrayOf(changedAt)) }; return@apply }
        reads++
        (people.map { (number, name) -> Triple(number, name, false) } + others)
            .forEach { (number, name, first) -> addRow(projection.map { when (it) { Phone.NUMBER -> number; Phone.DISPLAY_NAME_PRIMARY -> name; Phone.PHOTO_THUMBNAIL_URI -> "content://photo/$name"; Phone.IS_SUPER_PRIMARY -> if (first) 1 else 0; else -> null } }) }
    }.let { Cut(it) }

    private inner class Cut(c: Cursor) : android.database.CursorWrapper(c) {
        private val after = cutAfter
        override fun moveToNext(): Boolean { check(!breaks || position < 0) { "contacts" }; return (after == null || position + 1 < after) && super.moveToNext() }
    }
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0

    companion object {
        fun install(): FakeContacts = Robolectric.buildContentProvider(FakeContacts::class.java).create(ProviderInfo().apply { authority = "com.android.contacts" }).get()
    }
}
