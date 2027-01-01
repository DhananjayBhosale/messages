package com.dhananjaytech.messages.design.icon

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import com.dhananjaytech.messages.design.R
import com.dhananjaytech.messages.model.settings.NotificationButton

@Composable
fun NotificationButton.label(): String = stringResource(
    when (this) {
        NotificationButton.COPY_CODE -> R.string.common_copy_code
        NotificationButton.MARK_READ -> R.string.common_button_read
        NotificationButton.REPLY -> R.string.common_button_reply
        NotificationButton.DELETE -> R.string.common_delete
        NotificationButton.PAID -> R.string.common_button_paid
        NotificationButton.ARCHIVE -> R.string.common_archive
        NotificationButton.CALL -> R.string.common_call
        NotificationButton.REMIND -> R.string.common_remind_me
    },
)

fun NotificationButton.icon(): ImageVector = when (this) {
    NotificationButton.COPY_CODE -> LineIcons.Copy
    NotificationButton.MARK_READ -> LineIcons.MailOpen
    NotificationButton.REPLY -> LineIcons.Reply
    NotificationButton.DELETE -> LineIcons.Trash
    NotificationButton.PAID -> LineIcons.Check
    NotificationButton.ARCHIVE -> LineIcons.Archive
    NotificationButton.CALL -> LineIcons.Phone
    NotificationButton.REMIND -> LineIcons.Bell
}
