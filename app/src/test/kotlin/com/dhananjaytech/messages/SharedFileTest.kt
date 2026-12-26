package com.dhananjaytech.messages

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.dhananjaytech.messages.model.DeepLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Another app shares a file to us. Only a `content:` address of another app may become an attachment. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class SharedFileTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val ours get() = context.packageName

    @Test
    fun aFileAddressIsRefused() {
        assertFalse(Uri.parse("file:///data/data/$ours/files/settings.json").isFromAnotherApp(context))
        assertFalse(Uri.parse("file:///sdcard/Download/photo.jpg").isFromAnotherApp(context))
        assertFalse(Uri.parse("/data/data/$ours/databases/messages.db").isFromAnotherApp(context))
        assertFalse(Uri.parse("android.resource://$ours/raw/x").isFromAnotherApp(context))
    }

    @Test
    fun ourOwnProvidersAreRefused() {
        assertFalse(Uri.parse("content://$ours/x").isFromAnotherApp(context))
        assertFalse(Uri.parse("content://$ours.files/files/settings.json").isFromAnotherApp(context))
        assertFalse(Uri.parse("content://10@$ours.files/files/settings.json").isFromAnotherApp(context))
        assertFalse(Uri.parse("content:///no-provider").isFromAnotherApp(context))
    }

    @Test
    fun aContentAddressOfAnotherAppIsTaken() {
        assertTrue(Uri.parse("content://media/external/images/media/12").isFromAnotherApp(context))
        assertTrue(Uri.parse("content://10@media/external/images/media/12").isFromAnotherApp(context))
        assertTrue(Uri.parse("content://com.android.providers.downloads.documents/document/5").isFromAnotherApp(context))
    }

    /** We may read these and the sender may not: a received picture, the list of chats, a contact's data. */
    @Test
    fun whatOnlyAnSmsAppMayReadIsRefused() {
        assertFalse(Uri.parse("content://mms/part/5").isFromAnotherApp(context))
        assertFalse(Uri.parse("content://sms/inbox").isFromAnotherApp(context))
        assertFalse(Uri.parse("content://mms-sms/conversations").isFromAnotherApp(context))
        assertFalse(Uri.parse("content://0@mms/part/5").isFromAnotherApp(context))
        assertFalse(Uri.parse("content://com.android.contacts/data/12").isFromAnotherApp(context))
        assertFalse(Uri.parse("content://com.android.contacts/contacts/7/photo").isFromAnotherApp(context))
        // "Share contact" of the Contacts app.
        assertTrue(Uri.parse("content://com.android.contacts/contacts/as_vcard/0r1-2A").isFromAnotherApp(context))
    }

    @Test
    fun aShareKeepsOnlyTheFilesOfOtherApps() {
        val good = Uri.parse("content://media/external/images/media/12")
        val one = Intent(Intent.ACTION_SEND).setType("image/jpeg").putExtra(Intent.EXTRA_STREAM, Uri.parse("file:///data/data/$ours/files/settings.json")).putExtra(Intent.EXTRA_TEXT, "look")
        val link = one.toDeepLink(context) as DeepLink.Compose
        assertEquals("look", link.body)
        assertTrue(link.attachments.isEmpty())

        val many = Intent(Intent.ACTION_SEND_MULTIPLE).setType("image/*")
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(good, Uri.parse("file:///data/data/$ours/databases/messages.db"), Uri.parse("content://$ours.files/x")))
        assertEquals(listOf(good.toString()), (many.toDeepLink(context) as DeepLink.Compose).attachments.map { it.uri })
    }
}
