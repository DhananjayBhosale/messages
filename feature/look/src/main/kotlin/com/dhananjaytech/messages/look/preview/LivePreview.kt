package com.dhananjaytech.messages.look.preview

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.dhananjaytech.messages.design.component.sky
import com.dhananjaytech.messages.design.motion.ColorWave
import com.dhananjaytech.messages.design.motion.Curves
import com.dhananjaytech.messages.design.motion.LocalMotion
import com.dhananjaytech.messages.design.motion.colorWave
import com.dhananjaytech.messages.design.motion.rememberColorWave
import com.dhananjaytech.messages.design.theme.AppTheme
import com.dhananjaytech.messages.design.theme.DesignSpec
import com.dhananjaytech.messages.design.theme.MotionLevel

/**
 * Shows [DesignSpec] changes in a preview. Most changes appear at once. After [spread] the next change of the look
 * grows out of the tapped colour. A second tap takes over from the first.
 */
@Stable
internal class PreviewPaint(internal val wave: ColorWave) {
    internal var from by mutableStateOf<Offset?>(null)
    internal var taps by mutableIntStateOf(0)
    internal var running by mutableStateOf(false)
    internal var shown: DesignSpec? = null

    /** Call it together with the change of the setting. [middle] is the middle of the dot in the root. */
    fun spread(middle: Offset) {
        from = middle
        taps++
    }
}

@Composable
internal fun rememberPreviewPaint(): PreviewPaint {
    val wave = rememberColorWave()
    return remember(wave) { PreviewPaint(wave) }
}

/** The edge of a phone. What comes after it in the chain is the screen. */
@Composable
internal fun Modifier.phoneFrame(): Modifier =
    // White around a dark screen would shine more than the screen.
    border(5.dp, AppTheme.colors.let { if (it.isDark) it.inkSoft.copy(alpha = 0.4f) else it.ink }, RoundedCornerShape(30.dp)).padding(5.dp).clip(RoundedCornerShape(25.dp))

/** A phone with its own look inside the page. */
@Composable
internal fun PreviewFrame(spec: DesignSpec, paint: PreviewPaint, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val outer = AppTheme.spec
    val waiting = paint.from != null
    // Our own text size is already on the page around the preview; only the difference is added.
    val wanted = spec.copy(textScale = spec.textScale / outer.textScale)
    val now = if (waiting) paint.shown ?: wanted else wanted
    SideEffect { if (paint.from == null) paint.shown = wanted }
    LaunchedEffect(paint.taps) {
        val from = paint.from ?: return@LaunchedEffect
        paint.running = true
        try {
            paint.wave.paint(from) { paint.from = null }
        } finally {
            paint.running = false
        }
    }
    Box(modifier.phoneFrame().colorWave(paint.wave)) {
        // While the wave runs, the colours under it must be the new ones at once.
        val snap = waiting || paint.running
        val motion = LocalMotion.current
        AppTheme(if (snap) now.copy(motion = MotionLevel.Off) else now) {
            val inner = LocalMotion.current
            CompositionLocalProvider(LocalMotion provides if (snap) motion else inner) {
                Box(Modifier.fillMaxSize().background(AppTheme.colors.background).sky()) { content() }
            }
        }
    }
}

/** Plays the short sideways arrival of a new sample. [key] is the sample; nothing plays the first time. */
@Composable
internal fun Arrive(key: Any?, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val motion = AppTheme.motion
    val place = remember { Animatable(1f) }
    val first = remember { booleanArrayOf(true) }
    LaunchedEffect(key) {
        if (first[0]) {
            first[0] = false
            return@LaunchedEffect
        }
        if (motion.off) return@LaunchedEffect
        place.snapTo(0f)
        place.animateTo(1f, if (motion.full) motion.tween(180, easing = Curves.House) else motion.fade(100))
    }
    Box(
        modifier.graphicsLayer {
            alpha = place.value
            if (motion.full) translationX = 12.dp.toPx() * (1f - place.value)
        },
    ) { content() }
}

/** Back closes an opened sample first. */
@Composable
internal fun CloseSampleOnBack(open: Boolean, onClose: () -> Unit) = BackHandler(open, onClose)
