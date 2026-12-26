package com.dhananjaytech.messages.design.component

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.dhananjaytech.messages.design.motion.AppMotion
import com.dhananjaytech.messages.design.motion.Springs
import com.dhananjaytech.messages.design.theme.AppTheme
import com.dhananjaytech.messages.design.theme.readableOn
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** What a swipe does. With [removes] the row slides away; otherwise it springs back. */
@Immutable
data class SwipeAction(val label: String, val icon: ImageVector, val color: Color, val removes: Boolean = false, val onTrigger: () -> Unit)

/**
 * A row that follows the finger. The action's colour shows only where the row has left, its icon grows at the trigger
 * point with one tick, and the action runs at the moment the finger lifts. [right] is for a swipe to the right.
 * [distance] is the trigger point: 56 dp short, 84 normal, 130 long; or give [share], a part of the row's width such as
 * `SwipeSettings.distance`. A quick flick alone never triggers.
 * TalkBack users get both as actions of the row.
 */
@Composable
fun SwipeRow(right: SwipeAction?, left: SwipeAction?, modifier: Modifier = Modifier, enabled: Boolean = true, distance: Dp = 84.dp, share: Float? = null, content: @Composable () -> Unit) {
    val motion = AppTheme.motion
    val haptics = AppTheme.haptics
    val scope = rememberCoroutineScope()
    val offset = remember { Animatable(0f) }
    var width by remember { mutableIntStateOf(0) }
    var armed by remember { mutableStateOf(false) }
    val fixed = with(LocalDensity.current) { distance.toPx() }
    val part by rememberUpdatedState(share)
    val rightNow by rememberUpdatedState(right)
    val leftNow by rememberUpdatedState(left)
    val side by remember { derivedStateOf { if (offset.value > 0.5f) 1 else if (offset.value < -0.5f) -1 else 0 } }

    Box(
        modifier
            .fillMaxWidth()
            .onSizeChanged { width = it.width }
            .semantics {
                customActions = listOfNotNull(right, left).map { action -> CustomAccessibilityAction(action.label) { action.onTrigger(); true } }
            }
            .draggable(
                state = rememberDraggableState { delta ->
                    val raw = offset.value + delta
                    val allowed = if (raw > 0) rightNow != null else leftNow != null
                    // Without an action on that side the row gives a little and no more.
                    val next = if (allowed) raw else offset.value + delta * 0.12f
                    scope.launch { offset.snapTo(next.coerceIn(-width.toFloat(), width.toFloat())) }
                    val trigger = part?.let { it.coerceIn(0.1f, 0.9f) * width } ?: fixed
                    val nowArmed = allowed && abs(next) >= trigger
                    if (nowArmed != armed) {
                        armed = nowArmed
                        haptics.tick()
                    }
                },
                orientation = Orientation.Horizontal,
                enabled = enabled && (right != null || left != null),
                startDragImmediately = offset.isRunning,
                onDragStopped = { velocity ->
                    val action = if (offset.value > 0) rightNow else leftNow
                    val fires = action != null && armed
                    armed = false
                    if (fires) action.onTrigger()
                    if (fires && action.removes) {
                        val end = if (offset.value > 0) width.toFloat() else -width.toFloat()
                        offset.animateTo(end, motion.tween(AppMotion.Quick), velocity)
                        // If the list kept the row after all, bring it back.
                        kotlinx.coroutines.delay(600)
                        offset.animateTo(0f, motion.spring(Springs.Settle))
                    } else {
                        offset.animateTo(0f, motion.spring(Springs.Flick), if (motion.full) velocity else 0f)
                    }
                },
            ),
    ) {
        val action = if (side > 0) right else if (side < 0) left else null
        if (action != null) SwipeBackground(action, side, { offset.value }, armed, Modifier.matchParentSize())
        Box(Modifier.offset { IntOffset(offset.value.roundToInt(), 0) }) { content() }
    }
}

@Composable
private fun SwipeBackground(action: SwipeAction, side: Int, offset: () -> Float, armed: Boolean, modifier: Modifier) {
    val motion = AppTheme.motion
    val ink = readableOn(action.color)
    val grow = animateFloatAsState(if (armed) 1f else 0f, motion.spring(Springs.Pop), label = "armed")
    Row(
        modifier
            .drawBehind {
                val x = offset()
                if (x > 0) drawRect(action.color, Offset.Zero, Size(x, size.height))
                else drawRect(action.color, Offset(size.width + x, 0f), Size(-x, size.height))
            }
            .padding(horizontal = 22.dp),
        if (side > 0) Arrangement.Absolute.Left else Arrangement.Absolute.Right,
        Alignment.CenterVertically,
    ) {
        Row(
            Modifier.graphicsLayer {
                val shown = (abs(offset()) / 56.dp.toPx()).coerceIn(0f, 1f)
                alpha = shown
                val s = 0.88f + 0.24f * grow.value
                scaleX = s
                scaleY = s
            },
            Arrangement.spacedBy(8.dp),
            Alignment.CenterVertically,
        ) {
            AppIcon(action.icon, size = 22.dp, tint = ink)
            if (armed) AppText(action.label, style = AppTheme.type.label, color = ink, maxLines = 1)
        }
    }
}
