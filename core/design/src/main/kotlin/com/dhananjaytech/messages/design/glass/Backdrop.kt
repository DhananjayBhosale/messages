package com.dhananjaytech.messages.design.glass

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.dhananjaytech.messages.design.theme.AppTheme

/**
 * What lies behind the glass. The page draws itself into one GPU layer and the glass draws that layer again, blurred.
 * It stays on the GPU: no picture of the messages is ever made, saved or read back.
 */
@Stable
class GlassBackdrop internal constructor(internal val layer: GraphicsLayer) {
    internal var origin by mutableStateOf(Offset.Zero)
}

/** Null below Android 12, where there is no blur, and when the user has turned glass off. Then the bar is solid. */
@Composable
fun rememberGlassBackdrop(): GlassBackdrop? {
    val on = Build.VERSION.SDK_INT >= 31 && AppTheme.spec.glass > 0.05f && !LocalInspectionMode.current
    val layer = rememberGraphicsLayer()
    return remember(layer, on) { if (on) GlassBackdrop(layer) else null }
}

/** Put this on the pages that pass under the bar. */
fun Modifier.glassBackdrop(backdrop: GlassBackdrop?): Modifier =
    if (backdrop == null) this
    else onGloballyPositioned { backdrop.origin = it.positionInRoot() }.drawWithContent {
        backdrop.layer.record(size = IntSize(size.width.toInt().coerceAtLeast(1), size.height.toInt().coerceAtLeast(1))) {
            this@drawWithContent.drawContent()
        }
        drawLayer(backdrop.layer)
    }

/** Paints [shape] as frosted glass over the [backdrop], or as [solid] without one. */
@Composable
internal fun Modifier.frosted(backdrop: GlassBackdrop?, shape: Shape, tint: () -> Color, solid: () -> Color, blur: Dp = 10.dp): Modifier {
    if (backdrop == null) return drawWithCache {
        val outline = shape.createOutline(size, layoutDirection, this)
        onDrawBehind { drawOutline(outline, solid()) }
    }
    val blurred = rememberGraphicsLayer()
    var place by remember { mutableStateOf(Offset.Zero) }
    return onGloballyPositioned { place = it.positionInRoot() }.drawWithCache {
        val path = Path().apply { addOutline(shape.createOutline(size, layoutDirection, this@drawWithCache)) }
        blurred.renderEffect = BlurEffect(blur.toPx(), blur.toPx(), TileMode.Clamp)
        onDrawBehind {
            blurred.record(size = IntSize(size.width.toInt().coerceAtLeast(1), size.height.toInt().coerceAtLeast(1))) {
                translate(backdrop.origin.x - place.x, backdrop.origin.y - place.y) { drawLayer(backdrop.layer) }
            }
            clipPath(path) {
                drawLayer(blurred)
                drawRect(tint())
            }
        }
    }
}
