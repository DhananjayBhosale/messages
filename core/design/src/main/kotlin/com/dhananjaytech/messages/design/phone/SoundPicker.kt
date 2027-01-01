package com.dhananjaytech.messages.design.phone

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.dhananjaytech.messages.design.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Opens Android's own list of sounds at the present one. [onPick] with null = the phone's normal sound. */
@Composable
fun rememberSoundPicker(onNoApp: () -> Unit, onPick: (String?) -> Unit): (now: String?) -> Unit {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { answer ->
        if (answer.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        @Suppress("DEPRECATION") val sound = answer.data?.getParcelableExtra<Uri>(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
        // The phone's normal sound is what the app uses anyway.
        onPick(sound?.toString()?.takeUnless { chosen -> chosen == Normal.toString() })
    }
    return { now -> runCatching { picker.launch(soundPicker(now)) }.onFailure { onNoApp() } }
}

private val Normal: Uri get() = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)

private fun soundPicker(now: String?): Intent = Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
    .putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_NOTIFICATION)
    .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
    .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
    .putExtra(RingtoneManager.EXTRA_RINGTONE_DEFAULT_URI, Normal)
    .putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, now?.let(Uri::parse) ?: Normal)

/** "Chime". [none] = the words for no choice. */
@Composable
fun soundName(sound: String?, none: String): String {
    val own = stringResource(R.string.common_sound_own)
    val context = LocalContext.current.applicationContext
    val name by produceState(if (sound == null) none else own, sound) { value = if (sound == null) none else withContext(Dispatchers.IO) { context.titleOf(sound) } ?: own }
    return name
}

private fun Context.titleOf(sound: String): String? = runCatching { RingtoneManager.getRingtone(this, Uri.parse(sound))?.getTitle(this) }.getOrNull()
