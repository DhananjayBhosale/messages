package com.dhananjaytech.messages.chat.talk

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import com.dhananjaytech.messages.design.motion.Curves
import com.dhananjaytech.messages.design.theme.AppTheme

/** A ready reply on its way from its chip into the text box. */
@Immutable
internal class ReplyFlight(val text: String, val from: Rect, val fromText: Offset, val to: Offset, val onLanded: () -> Unit)

/** Only this layer draws while the words move. Sending has its own flight: `SendLift` of the design module. */
@Composable
internal fun ReplyFlightLayer(flight: ReplyFlight) {
    val colors = AppTheme.colors
    val motion = AppTheme.motion
    val style = AppTheme.type.bubble
    val measurer = rememberTextMeasurer()
    val go = remember(flight) { Animatable(0f) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    LaunchedEffect(flight) {
        go.animateTo(1f, motion.tween(180, easing = Curves.House))
        flight.onLanded()
    }
    val words = remember(flight, style) { measurer.measure(flight.text, style) }
    Spacer(
        Modifier.fillMaxSize().clearAndSetSemantics { }.onGloballyPositioned { origin = it.positionInRoot() }.drawBehind {
            val at = lerp(flight.from.topLeft, flight.to, go.value) - origin
            drawRoundRect(colors.card, at, flight.from.size, CornerRadius(minOf(20.dp.toPx(), flight.from.height / 2)))
            drawText(words, colors.ink, lerp(flight.fromText, flight.to, go.value) - origin)
        },
    )
}
