package com.dhananjaytech.messages.telephony.notify

import android.content.Context
import android.net.Uri
import com.dhananjaytech.messages.model.settings.AppSettings
import com.dhananjaytech.messages.model.settings.NotifyMode
import com.dhananjaytech.messages.telephony.backgroundScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import java.io.FileNotFoundException

/** Android plays nothing at all when the file of a sound was deleted. So the app looks first, and such a sound counts as not chosen. */
internal class Sounds(private val context: Context) {
    private class Look(val uris: Set<String>, val gone: Set<String>, val at: Long)
    @Volatile private var last: Look? = null

    /** [all] without the sounds that are gone; a chat that had one rings all the same. A message does not wait long for the answer: the last one counts then, else the sound is there. */
    suspend fun present(all: AppSettings): AppSettings {
        val now = all.notifications
        val uris = (listOfNotNull(now.sound, now.codeSound) + now.simSounds.values + all.chats.values.mapNotNull { it.sound }).toSet()
        if (uris.isEmpty()) return all
        val before = last?.takeIf { it.uris == uris }
        val gone = if (before != null && clock() - before.at in 0 until KEPT) before.gone else {
            // In a job of its own: a provider that hangs does not stop when it is asked to.
            val look = backgroundScope.async(Dispatchers.IO) { uris.filterTo(HashSet(), ::isGone).also { last = Look(uris, it, clock()) } }
            withTimeoutOrNull(WAIT) { look.await() } ?: before?.gone.orEmpty()
        }
        if (gone.isEmpty()) return all
        return all.copy(
            notifications = now.copy(sound = now.sound?.takeIf { it !in gone }, codeSound = now.codeSound?.takeIf { it !in gone }, simSounds = now.simSounds.filterValues { it !in gone }),
            chats = all.chats.mapValues { (_, own) -> if (own.sound in gone) own.copy(sound = null, notify = own.notify ?: NotifyMode.SOUND) else own },
        )
    }

    /** Only "there is no such file". Android itself may play a sound that this app may not open. */
    private fun isGone(uri: String): Boolean = try {
        context.contentResolver.openAssetFileDescriptor(Uri.parse(uri), "r")?.close()
        false
    } catch (stop: CancellationException) {
        throw stop
    } catch (none: FileNotFoundException) {
        true
    } catch (other: Exception) {
        false
    }

    private fun clock() = System.nanoTime() / 1_000_000

    private companion object {
        /** One message asks several times. */
        const val KEPT = 5_000L
        const val WAIT = 150L
    }
}
