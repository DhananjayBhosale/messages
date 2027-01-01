package com.dhananjaytech.messages.chat.talk

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.dhananjaytech.messages.chat.R
import com.dhananjaytech.messages.chat.write.style
import com.dhananjaytech.messages.design.R as DesignR
import com.dhananjaytech.messages.design.component.AppCard
import com.dhananjaytech.messages.design.component.AppSheet
import com.dhananjaytech.messages.design.component.AppText
import com.dhananjaytech.messages.design.component.RadioRow
import com.dhananjaytech.messages.design.component.SettingRow
import com.dhananjaytech.messages.design.component.SolidTile
import com.dhananjaytech.messages.design.component.ToggleRow
import com.dhananjaytech.messages.design.component.ref
import com.dhananjaytech.messages.design.icon.LineIcons
import com.dhananjaytech.messages.design.phone.rememberSoundPicker
import com.dhananjaytech.messages.design.phone.soundName
import com.dhananjaytech.messages.design.theme.AppTheme
import com.dhananjaytech.messages.model.Sim
import com.dhananjaytech.messages.model.settings.ChatOverrides

/** This chat's own sound, whether its notifications show the text, and the SIM that always answers here. */
@Composable
internal fun OwnSheet(own: ChatOverrides, /** False: the text of no chat is shown. */ showsText: Boolean, sims: List<Sim>, change: ((ChatOverrides) -> ChatOverrides) -> Unit, onNoApp: () -> Unit, onDismiss: () -> Unit) {
    val pick = rememberSoundPicker(onNoApp) { sound -> change { it.copy(sound = sound) } }
    AppSheet(onDismiss, title = stringResource(R.string.chat_notify_sim)) {
        AppCard {
            SettingRow(stringResource(DesignR.string.common_sound), value = soundName(own.sound, stringResource(DesignR.string.common_same_as_app)), onClick = { pick(own.sound) })
            ToggleRow(stringResource(R.string.chat_hide_text), own.hideText == true || !showsText, { on -> change { it.copy(hideText = true.takeIf { on }) } }, divider = true, enabled = showsText)
        }
        if (sims.size < 2 && own.simId == null) return@AppSheet
        AppText(stringResource(R.string.chat_always_reply), Modifier.padding(start = 4.dp, top = 16.dp, bottom = 8.dp).semantics { heading() }, AppTheme.type.label, AppTheme.colors.inkSoft)
        AppCard {
            RadioRow(stringResource(DesignR.string.common_same_sim), own.simId == null, { change { it.copy(simId = null) } })
            sims.forEach { sim ->
                RadioRow(sim.style.name, sim.id == own.simId, { change { it.copy(simId = sim.id) } }, leading = { SolidTile(LineIcons.Sim.ref, color = Color(sim.colour)) }, divider = true)
            }
        }
    }
}
