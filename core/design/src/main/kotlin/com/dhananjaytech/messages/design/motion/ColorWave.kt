package com.dhananjaytech.messages.design.motion

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.dp
import com.dhananjaytech.messages.design.theme.AppTheme
import com.dhananjaytech.messages.design.theme.Playfulness
import kotlin.math.hypot

/** Paints a new look over a sample, from the swatch that was tapped. See [rememberColorWave]. */
@Stable
class ColorWave internal constructor(internal val layer: GraphicsLayer, internal var motion: AppMotion) {
    internal var before by mutableStateOf<ImageBitmap?>(null)
    internal var centre = Offset.Zero
    internal var area = Rect.Zero
    internal var fades = false
    internal var reach = 1f
    internal val radius = Animatable(0f)

    /**
     * Runs [change], which sets the new look, and uncovers it from [from], the middle of the swatch in the root. A new
     * call takes over from a running one. Use it from `rememberCoroutineScope()`. Colours inside the sample should change
     * at once (a nested `AppTheme` with motion off), or the edge of the circle is hard to see. Calm fades the old look
     * out instead; Playful draws a bright ring on the edge.
     */
    suspend fun paint(from: Offset, change: () -> Unit) {
        val drawn = layer.size.width > 0 && layer.size.height > 0
        val old = if (motion.full && drawn) layer.toImageBitmap() else null
        if (old == null) return change()
        centre = from - area.topLeft
        radius.snapTo(0f)
        before = old
        change()
        val far = maxOf(centre.x, area.width - centre.x)
        val deep = maxOf(centre.y, area.height - centre.y)
        val calm = motion.play == Playfulness.Calm
        fades = calm
        try {
            if (calm) radius.animateTo(1f, motion.fade()) else {
                reach = hypot(far, deep)
                radius.animateTo(reach, motion.tween(if (motion.playful) 480 else 360, easing = Curves.Morph))
            }
        } finally {
            if (before === old) before = null
        }
    }
}

/** For the preview on the Look screen and in the first start, which show invented messages. Never for the real inbox. */
@Composable
fun rememberColorWave(): ColorWave {
    val layer = rememberGraphicsLayer()
    val motion = AppTheme.motion
    return remember(layer) { ColorWave(layer, motion) }.also { it.motion = motion }
}

/** Put this on the sample that the [wave] paints. */
fun Modifier.colorWave(wave: ColorWave): Modifier =
    onGloballyPositioned { wave.area = Rect(it.positionInRoot(), androidx.compose.ui.geometry.Size(it.size.width.toFloat(), it.size.height.toFloat())) }
        .drawWithContent {
            wave.layer.record { this@drawWithContent.drawContent() }
            drawLayer(wave.layer)
            val before = wave.before ?: return@drawWithContent
            if (wave.fades) return@drawWithContent drawImage(before, alpha = 1f - wave.radius.value)
            val r = wave.radius.value
            val circle = Path().apply { addOval(Rect(wave.centre, r)) }
            clipPath(circle, ClipOp.Difference) { drawImage(before) }
            if (!wave.motion.playful || r <= 0f) return@drawWithContent
            clipRect {
                val left = (1f - r / wave.reach).coerceIn(0f, 1f)
                drawCircle(Color.White.copy(alpha = 0.85f * left), r, wave.centre, style = Stroke((3f + 9f * left).dp.toPx()))
            }
        }
