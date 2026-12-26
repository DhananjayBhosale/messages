package com.dhananjaytech.messages.inbox.home

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.dhananjaytech.messages.design.motion.Springs
import com.dhananjaytech.messages.design.theme.AppTheme
import kotlin.math.PI
import kotlin.math.sin

/** So far a row can stand beside its place on its way, with what its turn adds. */
internal val SORT_SWAY = 22.dp

private val shuffled = intArrayOf(2, 0, 1, 5, 3, 4, 7, 6)

/**
 * The first rows of the first visit start in the wrong order and slip past each other into their places: the app
 * sorts your messages. Only the layer moves, so words are there from the first frame.
 */
@Composable
internal fun Modifier.sortIn(index: Int, plays: Boolean): Modifier {
    val motion = AppTheme.motion
    // The place it had when it came: new messages can push the row down while it still moves.
    val from = remember { index }
    val runs = remember { plays && motion.full && from in shuffled.indices }
    if (!runs) return this
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(motion.millis(60 + from * 34).toLong())
        progress.animateTo(1f, motion.spring(Springs.Card))
    }
    return graphicsLayer {
        val p = progress.value
        if (p == 1f) return@graphicsLayer
        val away = (shuffled[from] - from).toFloat()
        translationY = away * size.height * (1f - p)
        translationX = (if (from % 2 == 0) 1 else -1) * 18.dp.toPx() * sin(PI * p).toFloat()
        rotationZ = (if (from % 2 == 0) 1.6f else -1.6f) * (1f - p)
        alpha = 0.45f + 0.55f * p.coerceIn(0f, 1f)
    }
}
