package com.dhananjaytech.messages.chat.talk

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.dhananjaytech.messages.design.component.MenuFinger
import com.dhananjaytech.messages.design.theme.AppTheme

/** So far the finger goes from where it held before it can choose in the menu: more than a finger that only trembles. */
private val Clear = 24.dp

/** Tap and hold for a bubble. The hold is seen before the links inside the text, so it works on a link too. */
@Composable
internal fun Modifier.touch(tapLabel: String, holdLabel: String, finger: MenuFinger, onTap: () -> Unit, onHold: () -> Unit): Modifier {
    val hold by rememberUpdatedState(onHold)
    val haptics = AppTheme.haptics
    val source = remember { MutableInteractionSource() }
    val place = remember { arrayOfNulls<LayoutCoordinates>(1) }
    fun held() {
        haptics.hold()
        hold()
    }
    return this
        .onPlaced { place[0] = it }
        .pointerInput(finger) {
            fun PointerInputChange.inRoot() = place[0]?.takeIf { it.isAttached }?.localToRoot(position) ?: Offset.Unspecified
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val stayed = try {
                    withTimeout(viewConfiguration.longPressTimeoutMillis) {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val finger = event.changes.firstOrNull { it.id == down.id }
                            if (finger == null || !finger.pressed || event.changes.size > 1) return@withTimeout false
                            if ((finger.position - down.position).getDistance() > viewConfiguration.touchSlop) return@withTimeout false
                        }
                        @Suppress("UNREACHABLE_CODE") false
                    }
                } catch (_: PointerEventTimeoutCancellationException) {
                    true
                }
                if (!stayed) return@awaitEachGesture
                held()
                finger.begin(down.inRoot())
                // The rest of this touch belongs to the menu, not to a link or the list.
                try {
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val own = event.changes.singleOrNull()?.takeIf { it.id == down.id && !it.isConsumed }
                        when {
                            // A touch that the system took away chooses nothing.
                            own == null -> finger.end()
                            own.pressed -> if (finger.move(own.inRoot(), Clear.toPx())) haptics.tick()
                            else -> finger.lift(own.inRoot())
                        }
                        event.changes.forEach { it.consume() }
                    } while (event.changes.any { it.pressed })
                } finally {
                    finger.end()
                }
            }
        }
        .clickable(source, indication = null, onClickLabel = tapLabel, onClick = onTap)
        .semantics { onLongClick(holdLabel) { held(); true } }
}

/** Two fingers change the text size; one finger still scrolls. */
internal fun Modifier.pinch(enabled: Boolean, onStart: () -> Unit, onZoom: (Float) -> Unit, onEnd: () -> Unit): Modifier =
    if (!enabled) this else pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            var started = false
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.changes.count { it.pressed } >= 2) {
                    if (!started) {
                        started = true
                        onStart()
                    }
                    onZoom(event.calculateZoom())
                }
                if (started) event.changes.forEach { it.consume() }
            } while (event.changes.any { it.pressed })
            if (started) onEnd()
        }
    }

/** At most this part of the row is used. */
internal fun Modifier.atMost(share: Float): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints.copy(minWidth = 0, maxWidth = (constraints.maxWidth * share).toInt()))
    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
}
