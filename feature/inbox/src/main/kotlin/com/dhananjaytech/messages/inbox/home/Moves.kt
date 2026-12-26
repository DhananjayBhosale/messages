package com.dhananjaytech.messages.inbox.home

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.dhananjaytech.messages.design.component.AppText
import com.dhananjaytech.messages.design.component.SwipeAction
import com.dhananjaytech.messages.design.motion.Springs
import com.dhananjaytech.messages.design.theme.AppTheme
import com.dhananjaytech.messages.design.theme.readableOn
import com.dhananjaytech.messages.inbox.row.RowUi
import com.dhananjaytech.messages.model.MessageId
import kotlinx.coroutines.delay

/* Small movements of single rows of Home. Each one plays once and only when something has happened. */

/** Notices a message that has just come in on top of a list that stands at its start. History that loads is not new. */
internal class Doorbell {
    private var last: Pair<MessageId, Long>? = null
    private var rang = 0L

    /** The id of the message when it has just landed, otherwise null. Of several within a second only the first rings. */
    fun ring(top: RowUi?, now: Long, listens: Boolean, uptime: Long = android.os.SystemClock.uptimeMillis()): MessageId? {
        val id = top?.messageId ?: return null
        val before = last
        last = id to top.at
        if (!listens || before == null || before.first == id || top.at <= before.second || now - top.at > FRESH || uptime - rang < 1_000) return null
        rang = uptime
        return id
    }

    private companion object {
        const val FRESH = 60_000L
    }
}

/** A row whose message has just come falls the last 12 dp into its place. [landed] is told when it is there. */
@Composable
internal fun Modifier.landing(plays: Boolean, id: MessageId?, onLand: () -> Unit): Modifier {
    val motion = AppTheme.motion
    // The row can have its new message one frame before the list says that it lands.
    val runs = remember(id) { booleanArrayOf(false) }
    if (plays) runs[0] = true
    if (!runs[0]) return this
    val fall = remember(id) { Animatable(if (motion.full) 0f else 1f) }
    val land by rememberUpdatedState(onLand)
    LaunchedEffect(id) {
        if (motion.full) fall.animateTo(1f, motion.tween(180))
        land()
    }
    // On its way up it passes over the other rows, not behind them.
    return zIndex(1f).graphicsLayer {
        val p = fall.value
        if (p >= 1f) return@graphicsLayer
        translationY = -12.dp.toPx() * (1f - p)
        alpha = 0.7f + 0.3f * p
    }
}

/** After an undo the row comes back from the [side] it was swiped to: 1 right, -1 left, 0 it is just there. */
@Composable
internal fun Modifier.returning(side: Int): Modifier {
    val motion = AppTheme.motion
    if (side == 0 || !motion.full) return this
    val haptics = AppTheme.haptics
    val away = remember { Animatable(side.toFloat()) }
    LaunchedEffect(Unit) {
        haptics.tick()
        away.animateTo(0f, motion.spring(Springs.Flick))
    }
    return graphicsLayer { translationX = size.width * away.value }
}

/**
 * Once in the life of the app the first row moves aside and shows what a swipe does. The action does not run, and
 * nothing waits: a touch works at any time.
 */
@Composable
internal fun Nudge(action: SwipeAction?, toLeft: Boolean, plays: Boolean, onPlayed: () -> Unit, content: @Composable () -> Unit) {
    val motion = AppTheme.motion
    var running by remember { mutableStateOf(false) }
    val aside = remember { Animatable(0f) }
    val played by rememberUpdatedState(onPlayed)
    // Playing takes the reason to play away, and that must not stop it.
    LaunchedEffect((plays || running) && action != null && motion.lively) {
        if (!plays || action == null || !motion.lively) return@LaunchedEffect
        // First the page comes to rest.
        delay(NUDGE_AFTER)
        running = true
        played()
        try {
            aside.animateTo(1f, motion.tween())
            delay(900)
            aside.animateTo(0f, motion.spring(Springs.Flick))
        } finally {
            running = false
        }
    }
    Box {
        if (running && action != null) {
            Row(
                Modifier.matchParentSize().clearAndSetSemantics { }.drawBehind {
                    val w = NudgeRoom.toPx() * aside.value.coerceAtLeast(0f)
                    drawRect(action.color, Offset(if (toLeft) size.width - w else 0f, 0f), Size(w, size.height))
                }.drawWithContent { if (aside.value > 0.4f) drawContent() },
                if (toLeft) Arrangement.Absolute.Right else Arrangement.Absolute.Left, Alignment.CenterVertically,
            ) { AppText(action.label, Modifier.padding(horizontal = 12.dp), AppTheme.type.label, readableOn(action.color), maxLines = 1) }
        }
        Box(Modifier.fillMaxWidth().graphicsLayer { translationX = (if (toLeft) -1 else 1) * NudgeRoom.toPx() * aside.value }) { content() }
    }
}

/** The word "Archive" fits here with a little room on both sides. */
private val NudgeRoom = 76.dp
private const val NUDGE_AFTER = 1_600L
