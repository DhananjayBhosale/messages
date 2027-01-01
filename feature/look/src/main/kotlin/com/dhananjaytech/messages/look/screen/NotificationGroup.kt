package com.dhananjaytech.messages.look.screen

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.dhananjaytech.messages.design.R as DesignR
import com.dhananjaytech.messages.design.component.AppButton
import com.dhananjaytech.messages.design.component.AppCard
import com.dhananjaytech.messages.design.component.AppIcon
import com.dhananjaytech.messages.design.component.AppSheet
import com.dhananjaytech.messages.design.component.RadioRow
import com.dhananjaytech.messages.design.component.ReorderGrip
import com.dhananjaytech.messages.design.component.ReorderList
import com.dhananjaytech.messages.design.component.RoundButton
import com.dhananjaytech.messages.design.component.SettingRow
import com.dhananjaytech.messages.design.component.TileTint
import com.dhananjaytech.messages.design.component.ToastState
import com.dhananjaytech.messages.design.component.ref
import com.dhananjaytech.messages.design.icon.LineIcons
import com.dhananjaytech.messages.design.icon.icon
import com.dhananjaytech.messages.design.icon.label
import com.dhananjaytech.messages.design.phone.rememberSoundPicker
import com.dhananjaytech.messages.design.phone.soundName
import com.dhananjaytech.messages.design.theme.AppTheme
import com.dhananjaytech.messages.look.R
import com.dhananjaytech.messages.look.common.Editor
import com.dhananjaytech.messages.model.CategoryId
import com.dhananjaytech.messages.model.Sim
import com.dhananjaytech.messages.model.nameOf
import com.dhananjaytech.messages.model.settings.NotificationButton
import com.dhananjaytech.messages.model.settings.NotificationSettings
import com.dhananjaytech.messages.model.settings.Vibration

private const val MAX_BUTTONS = 3

/** The messages that can vibrate in their own way: the key in [NotificationSettings.vibrations], its name and its picture. */
private enum class Vibrates(val key: CategoryId, @param:StringRes val title: Int, val icon: ImageVector) {
    MONEY(CategoryId.MONEY, DesignR.string.common_category_transactions, LineIcons.Wallet),
    OTP(CategoryId.OTP, DesignR.string.common_category_otp, LineIcons.Key),
    OTHER(CategoryId.ALL, R.string.look_dev_other_messages, LineIcons.Message),
}

/** The buttons, sounds and vibrations of the notifications. */
@Composable
internal fun NotificationRows(editor: Editor, sims: List<Sim>, toast: ToastState) {
    val now = editor.value.notifications
    val context = LocalContext.current
    var buttons by rememberSaveable { mutableStateOf(false) }
    var asking by rememberSaveable { mutableStateOf<Vibrates?>(null) }
    fun change(edit: (NotificationSettings) -> NotificationSettings) = editor.change { it.copy(notifications = edit(it.notifications)) }
    val sound = stringResource(DesignR.string.common_sound)
    val vibration = stringResource(R.string.look_haptics)
    val noApp = stringResource(R.string.look_dev_no_app)

    @Composable
    fun SoundRow(title: String, icon: ImageVector, chosen: String?, color: Color = TileTint.Green, onPick: (String?) -> Unit) {
        val pick = rememberSoundPicker({ toast.show(noApp) }, onPick)
        SettingRow(title, value = soundName(chosen, stringResource(R.string.look_dev_default)), leading = { RowIcon(icon.ref, color) }, onClick = { pick(chosen) }, divider = true)
    }

    SettingRow(
        stringResource(DesignR.string.common_buttons), value = now.buttons.map { it.label() }.joinToString().ifEmpty { stringResource(DesignR.string.common_off) },
        leading = { RowIcon(LineIcons.Grid.ref, TileTint.Violet) }, onClick = { buttons = true },
    )
    SoundRow(sound, LineIcons.Bell, now.sound) { pick -> change { it.copy(sound = pick) } }
    SoundRow("$sound: ${stringResource(DesignR.string.common_category_otp)}", LineIcons.Key, now.codeSound) { pick -> change { it.copy(codeSound = pick) } }
    for (sim in sims.filter { sims.size > 1 || it.id.value in now.simSounds }) key(sim.id.value) {
        SoundRow("$sound: ${sims.nameOf(sim.id)}", LineIcons.Sim, now.simSounds[sim.id.value], Color(sim.colour)) { pick ->
            change { it.copy(simSounds = if (pick == null) it.simSounds - sim.id.value else it.simSounds + (sim.id.value to pick)) }
        }
    }
    for (one in Vibrates.entries) SettingRow(
        "$vibration: ${stringResource(one.title)}", value = stringResource(now.vibrationOf(one.key).title), leading = { RowIcon(one.icon.ref, TileTint.Teal) },
        onClick = { asking = one }, divider = true, enabled = now.vibrate,
    )

    if (buttons) AppSheet({ buttons = false }, title = stringResource(R.string.look_dev_buttons_title)) { closer ->
        ButtonsEditor(now.buttons) { next -> change { it.copy(buttons = next) } }
        AppButton(stringResource(DesignR.string.common_done), { closer.close { } }, Modifier.padding(top = 14.dp).fillMaxWidth())
    }
    asking?.let { one ->
        AppSheet({ asking = null }, title = "$vibration: ${stringResource(one.title)}") { closer ->
            AppCard {
                Vibration.entries.forEachIndexed { i, option ->
                    RadioRow(stringResource(option.title), option == now.vibrationOf(one.key), divider = i > 0, onClick = {
                        context.feel(option)
                        change { it.copy(vibrations = if (option == Vibration.DEFAULT) it.vibrations - one.key else it.vibrations + (one.key to option)) }
                        closer.close { }
                    })
                }
            }
        }
    }
}

private val Vibration.title: Int
    get() = when (this) {
        Vibration.DEFAULT -> R.string.look_dev_default
        Vibration.SHORT -> R.string.look_vibration_short
        Vibration.LONG -> R.string.look_vibration_long
        Vibration.DOUBLE -> R.string.look_vibration_double
        Vibration.PULSE -> R.string.look_vibration_pulse
        Vibration.OFF -> DesignR.string.common_off
    }

/** One time, as strong as a notification. The one before ends. */
@SuppressLint("MissingPermission") // The app has it, from :core:telephony.
private fun Context.feel(vibration: Vibration) {
    val motor = getSystemService(Vibrator::class.java) ?: return
    motor.cancel()
    if (vibration != Vibration.OFF) motor.vibrate(VibrationEffect.createWaveform(vibration.pattern, -1), AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build())
}

/** Chosen buttons on top in their order, the rest below. */
@Composable
private fun ButtonsEditor(chosen: List<NotificationButton>, onChange: (List<NotificationButton>) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (chosen.isNotEmpty()) AppCard {
            ReorderList(chosen, key = { it.name }, onMove = onChange) { item, handle, _ ->
                SettingRow(
                    item.label(), leading = { RowIcon(item.icon().ref) },
                    trailing = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RoundButton(LineIcons.Close, stringResource(DesignR.string.common_remove_named, item.label()), { onChange(chosen - item) }, filled = false)
                            ReorderGrip(handle)
                        }
                    },
                )
            }
        }
        val full = chosen.size >= MAX_BUTTONS
        AppCard {
            (NotificationButton.entries - chosen.toSet()).forEachIndexed { i, item ->
                SettingRow(
                    item.label(), leading = { RowIcon(item.icon().ref, TileTint.Grey) }, divider = i > 0, enabled = !full, arrow = false,
                    onClick = { onChange(chosen + item) }, trailing = { AppIcon(LineIcons.Plus, size = 20.dp, tint = AppTheme.colors.inkSoft) },
                )
            }
        }
    }
}
