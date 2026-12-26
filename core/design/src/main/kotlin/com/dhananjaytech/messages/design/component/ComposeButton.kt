package com.dhananjaytech.messages.design.component

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.dhananjaytech.messages.design.icon.LineIcons
import com.dhananjaytech.messages.design.motion.Springs
import com.dhananjaytech.messages.design.theme.AppTheme

private val Big = 56.dp
private val EdgeGap = 18.dp
private val Slim = 26.dp

/**
 * The compose button. [expanded] is a 56 dp circle. Otherwise it is a slim tab at the screen's edge, narrower than the
 * empty edge of a row, so it never covers an amount, a code or an unread mark. Place it at the bottom end of the
 * screen with only a bottom padding: it brings its own 18 dp gap. Use [composeExpandsOn] for [expanded].
 */
@Deprecated("The button stands beside the bottom bar: give it to BottomDock, or to DockContent from a page.")
@Composable
fun ComposeButton(expanded: Boolean, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector = LineIcons.Pencil, visible: Boolean = true) {
    val colors = AppTheme.colors
    val motion = AppTheme.motion
    val open = animateFloatAsState(if (expanded) 1f else 0f, motion.spring(Springs.Flick), label = "compose")
    val shown = animateFloatAsState(if (visible) 1f else 0f, motion.spring(Springs.Settle), label = "composeVisible")
    val source = remember { MutableInteractionSource() }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val path = remember { Path() }
    Box(
        modifier
            .size(if (expanded) Big + EdgeGap else 44.dp, Big)
            .graphicsLayer {
                val s = shown.value
                alpha = s.coerceIn(0f, 1f)
                scaleX = 0.5f + 0.5f * s
                scaleY = 0.5f + 0.5f * s
                clip = false
            }
            .then(
                if (!visible) Modifier else Modifier
                    .pressScale(source, 0.94f)
                    .tap(source = source, ink = false, onClick = onClick)
                    .semantics { contentDescription = label },
            )
            .drawBehind {
                val p = open.value.coerceIn(-0.1f, 1.15f)
                val w = (Slim + (Big - Slim) * p).toPx()
                val h = (52.dp + 4.dp * p).toPx()
                val gap = (EdgeGap * p.coerceAtLeast(0f)).toPx()
                val left = if (rtl) gap else size.width - gap - w
                val top = (size.height - h) / 2
                val near = CornerRadius((14.dp + 14.dp * p).toPx())
                val edge = CornerRadius((28.dp * p.coerceIn(0f, 1f)).toPx())
                fun shape(dy: Float, grow: Float) = path.apply {
                    reset()
                    addRoundRect(
                        RoundRect(
                            left - grow, top + dy - grow, left + w + grow, top + dy + h + grow,
                            if (rtl) edge else near, if (rtl) near else edge, if (rtl) near else edge, if (rtl) edge else near,
                        ),
                    )
                }
                if (!colors.isBlack) for (i in 1..9) drawPath(shape(5.dp.toPx(), (i * 1.3f - 3f).dp.toPx()), colors.accentTone.copy(alpha = 0.028f))
                drawPath(shape(0f, 0f), colors.accent)
            },
    ) {
        AppIcon(
            icon,
            Modifier.align(Alignment.CenterEnd).graphicsLayer {
                val p = open.value
                val w = Slim + (Big - Slim) * p
                val gap = EdgeGap * p.coerceAtLeast(0f)
                // The icon stays in the middle of the shape while the shape changes.
                val x = (gap + w / 2 - 11.dp).toPx()
                translationX = if (rtl) x else -x
                val s = 0.78f + 0.22f * p
                scaleX = s
                scaleY = s
            },
            22.dp, colors.onAccent,
        )
    }
}

/** True at the top of the list and while the list moves back up; false once the user has scrolled down into it. */
@Composable
fun composeExpandsOn(list: LazyListState): State<Boolean> {
    val expanded = remember(list) { mutableStateOf(true) }
    LaunchedEffect(list) {
        var lastIndex = list.firstVisibleItemIndex
        var lastOffset = list.firstVisibleItemScrollOffset
        snapshotFlow { list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset }.collect { (index, offset) ->
            val moved = if (index == lastIndex) offset - lastOffset else (index - lastIndex) * 1000
            when {
                index == 0 && offset < 24 -> expanded.value = true
                moved > 6 -> expanded.value = false
                moved < -10 -> expanded.value = true
            }
            if (kotlin.math.abs(moved) > 5) {
                lastIndex = index
                lastOffset = offset
            }
        }
    }
    return expanded
}
