package com.dhananjaytech.messages.design.motion

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.dhananjaytech.messages.design.component.AppIcon
import com.dhananjaytech.messages.design.component.AppText
import com.dhananjaytech.messages.design.theme.AppTheme

/**
 * A number, amount or clock whose changed digits roll. It rolls up when [value] grows and down when it shrinks. The
 * first value is simply there. TalkBack hears the whole text, never single digits.
 */
@Composable
fun RollingText(text: String, value: Double, modifier: Modifier = Modifier, style: TextStyle = AppTheme.type.amount, color: Color = Color.Unspecified) {
    val motion = AppTheme.motion
    val spoken = Modifier.clearAndSetSemantics { this.text = AnnotatedString(text) }
    if (!motion.full) {
        AppText(text, modifier.then(spoken), style, color, maxLines = 1)
        return
    }
    val last = remember { doubleArrayOf(value) }
    val up = value >= last[0]
    last[0] = value
    Row(modifier.then(spoken), verticalAlignment = Alignment.CenterVertically) {
        text.forEachIndexed { index, char ->
            // Count from the end, so the units stay in place when the number gets longer.
            key(text.length - index) {
                if (!char.isDigit()) AppText(char.toString(), style = style, color = color, maxLines = 1) else AnimatedContent(
                    targetState = char,
                    transitionSpec = {
                        val slide = motion.tween<IntOffset>(AppMotion.Standard)
                        (slideInVertically(slide) { if (up) it / 2 else -it / 2 } + fadeIn(motion.fade())) togetherWith
                            (slideOutVertically(slide) { if (up) -it / 2 else it / 2 } + fadeOut(motion.fade(120))) using null
                    },
                    label = "digit",
                ) { AppText(it.toString(), style = style, color = color, maxLines = 1) }
            }
        }
    }
}

/** Text that changes in place, such as Copy to Copied: the old word slips up and the new one follows. */
@Composable
fun SwapText(text: String, modifier: Modifier = Modifier, style: TextStyle = AppTheme.type.body, color: Color = Color.Unspecified) {
    val motion = AppTheme.motion
    AnimatedContent(
        targetState = text,
        modifier = modifier,
        transitionSpec = {
            val slide = motion.tween<IntOffset>(AppMotion.Quick)
            (slideInVertically(slide) { it / 2 } + fadeIn(motion.fade(120))) togetherWith
                (slideOutVertically(slide) { -it / 2 } + fadeOut(motion.fade(90))) using null
        },
        contentAlignment = Alignment.Center,
        label = "swap",
    ) { AppText(it, style = style, color = color, maxLines = 1) }
}

/** An icon that turns into the next one: a quarter turn, one shrinks while the other grows. A change during the turn goes on from the present pose. */
@Composable
fun SwapIcon(icon: ImageVector, modifier: Modifier = Modifier, size: Dp = 22.dp, tint: () -> Color) {
    val motion = AppTheme.motion
    if (!motion.full) return Box(modifier) { AppIcon(icon, tint, size = size) }
    val turn = remember { Animatable(1f) }
    val side = remember { mutableFloatStateOf(1f) }
    val shown = remember { mutableStateOf(icon) }
    val before = remember { mutableStateOf(icon) }
    LaunchedEffect(icon) {
        if (icon == shown.value) return@LaunchedEffect
        // The icon that was coming now goes, at the size and the angle it has.
        val left = (1f - turn.value).coerceAtLeast(0f)
        side.floatValue = if (left > 0f) -side.floatValue else 1f
        before.value = shown.value
        turn.snapTo(left)
        shown.value = icon
        turn.animateTo(1f, motion.spring(Springs.Flick))
    }
    Box(modifier) {
        AppIcon(
            shown.value, tint,
            Modifier.graphicsLayer {
                val p = turn.value
                scaleX = p.coerceAtLeast(0f)
                scaleY = scaleX
                alpha = p.coerceIn(0f, 1f)
                rotationZ = -90f * (1f - p) * side.floatValue
            },
            size,
        )
        if (before.value != shown.value) AppIcon(
            before.value, tint,
            Modifier.graphicsLayer {
                val p = turn.value.coerceIn(0f, 1f)
                scaleX = 1f - p
                scaleY = scaleX
                alpha = 1f - p
                rotationZ = 90f * p * side.floatValue
            },
            size,
        )
    }
}
