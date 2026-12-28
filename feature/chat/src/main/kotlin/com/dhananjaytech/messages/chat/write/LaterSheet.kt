package com.dhananjaytech.messages.chat.write

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import com.dhananjaytech.messages.chat.R
import com.dhananjaytech.messages.chat.text.LocalTimeText
import com.dhananjaytech.messages.chat.text.soon
import com.dhananjaytech.messages.design.component.WhenSheet
import com.dhananjaytech.messages.model.AppClock

/** The time for the message in [composer]. When the time chosen before has passed, the sheet says so. [sends]: the button sends at once. */
@Composable
internal fun LaterSheet(composer: Composer, clock: AppClock, sends: Boolean, onPick: (Long) -> Unit, onDismiss: () -> Unit) {
    val time = LocalTimeText.current
    // Asked once: the words stay as they are while the sheet leaves.
    val passed = remember { composer.timePassed(clock.now()) }
    val from = remember { composer.sendAt?.takeUnless { passed } ?: time.soon(clock.now()) }
    WhenSheet(
        stringResource(if (passed) R.string.chat_time_passed else R.string.chat_send_later), from, clock::now,
        { if (sends) stringResource(R.string.chat_send_when, it) else stringResource(R.string.chat_use_time) }, onPick, onDismiss, time.zone, time.is24Hour,
    )
}
