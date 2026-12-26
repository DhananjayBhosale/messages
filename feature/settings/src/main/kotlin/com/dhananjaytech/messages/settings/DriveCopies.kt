package com.dhananjaytech.messages.settings

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.dhananjaytech.messages.design.R as DesignR
import com.dhananjaytech.messages.design.component.AppButton
import com.dhananjaytech.messages.design.component.AppCard
import com.dhananjaytech.messages.design.component.AppDialog
import com.dhananjaytech.messages.design.component.AppIcon
import com.dhananjaytech.messages.design.component.AppText
import com.dhananjaytech.messages.design.component.ButtonKind
import com.dhananjaytech.messages.design.component.EmptyState
import com.dhananjaytech.messages.design.component.RoundButton
import com.dhananjaytech.messages.design.component.ref
import com.dhananjaytech.messages.design.component.rowDivider
import com.dhananjaytech.messages.design.component.tap
import com.dhananjaytech.messages.design.icon.LineIcons
import com.dhananjaytech.messages.design.phone.SafeWrites
import com.dhananjaytech.messages.design.text.Times
import com.dhananjaytech.messages.design.theme.AppTheme
import com.dhananjaytech.messages.model.BackupError
import com.dhananjaytech.messages.model.BackupRepository
import com.dhananjaytech.messages.model.DriveCopy

/** The backups of every phone in the user's Drive: a tap restores one, the bin deletes it after a question. */
@Composable
internal fun DriveCopies(backup: BackupRepository, writes: SafeWrites, times: Times, now: Long, onPick: (DriveCopy) -> Unit, onSignIn: () -> Unit) {
    var copies by remember { mutableStateOf<List<DriveCopy>?>(null) }
    var gone by remember { mutableStateOf(emptySet<String>()) }
    var problem by remember { mutableStateOf<BackupError?>(null) }
    var asking by remember { mutableStateOf<DriveCopy?>(null) }
    var round by remember { mutableIntStateOf(0) }
    LaunchedEffect(round) {
        problem = null
        copies = backup.driveCopies()
        if (copies == null) problem = backup.state.value.error ?: BackupError.OTHER
    }
    val left = copies?.filter { it.id !in gone }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        problem?.let { error ->
            AppText(stringResource(error.words()), Modifier.padding(horizontal = 4.dp).semantics { liveRegion = LiveRegionMode.Assertive }, color = AppTheme.colors.error)
            if (error == BackupError.SIGN_IN_NEEDED) AppButton(stringResource(R.string.settings_choose_account), onSignIn, Modifier.fillMaxWidth(), ButtonKind.Soft)
            else if (copies == null) AppButton(stringResource(DesignR.string.common_try_again), { round++ }, Modifier.fillMaxWidth(), ButtonKind.Soft)
        }
        when {
            left == null -> if (problem == null) ProgressPill(stringResource(R.string.settings_reading_drive), 0, 0)
            left.isEmpty() -> EmptyState(stringResource(R.string.settings_error_no_drive_backup), LineIcons.Cloud.ref)
            else -> AppCard {
                copies.orEmpty().forEach { copy ->
                    key(copy.id) { Unfold(copy.id !in gone) { CopyRow(copy, times, now, copy.id != left.first().id, { onPick(copy) }) { asking = copy } } }
                }
            }
        }
    }
    asking?.let { copy ->
        AppDialog(
            stringResource(R.string.settings_delete_backup), { asking = null }, stringResource(DesignR.string.common_delete),
            {
                asking = null
                writes.write {
                    if (backup.deleteDriveCopies(setOf(copy.id))) { gone = gone + copy.id; problem = null }
                    else problem = backup.state.value.error ?: BackupError.OTHER
                }
            },
            text = "${copy.device}, ${times.nearTime(copy.madeAt, now)}", cancel = stringResource(DesignR.string.common_cancel), danger = true,
        )
    }
}

@Composable
private fun CopyRow(copy: DriveCopy, times: Times, now: Long, divider: Boolean, onPick: () -> Unit, onDelete: () -> Unit) {
    val size = Formatter.formatShortFileSize(LocalContext.current, copy.sizeBytes)
    val name = copy.device.ifEmpty { stringResource(R.string.settings_fact_phone) }
    Row(
        Modifier.fillMaxWidth().rowDivider(divider, 14.dp).tap(onClick = onPick).heightIn(min = 52.dp).padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            AppText(name, style = AppTheme.type.bodyMedium)
            AppText("${times.nearTime(copy.madeAt, now)}, $size", style = AppTheme.type.value, color = AppTheme.colors.inkSoft)
        }
        if (copy.locked) AppIcon(LineIcons.Lock, size = 18.dp, tint = AppTheme.colors.inkSoft, label = stringResource(DesignR.string.common_backup_has_password))
        RoundButton(LineIcons.Trash, stringResource(R.string.settings_delete_named, "$name, ${times.nearTime(copy.madeAt, now)}"), onDelete, filled = false)
    }
}
