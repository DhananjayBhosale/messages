@file:OptIn(ExperimentalSharedTransitionApi::class)

package com.dhananjaytech.messages.design.motion

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import com.dhananjaytech.messages.design.theme.AppTheme
import com.dhananjaytech.messages.design.theme.MotionPart

private val LocalSharedScope = staticCompositionLocalOf<SharedTransitionScope?> { null }
private val LocalScreenScope = staticCompositionLocalOf<AnimatedVisibilityScope?> { null }

/** Put this once around the navigation host. */
@Composable
fun SharedStage(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    SharedTransitionLayout(modifier) { CompositionLocalProvider(LocalSharedScope provides this, content = content) }
}

/** Put this around the content of each destination, with that destination's own scope. */
@Composable
fun SharedScreen(scope: AnimatedVisibilityScope, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalScreenScope provides scope, content = content)
}

/**
 * Grows from its place on one screen to its place on the next. Use the same [key] on both, for example
 * `"avatar-$threadId"`. Without a [SharedStage], or when motion is not Full, it does nothing.
 */
@Composable
fun Modifier.shared(key: Any, sameContent: Boolean = true): Modifier {
    val stage = LocalSharedScope.current
    val screen = LocalScreenScope.current
    val motion = AppTheme.motion.of(MotionPart.Opening)
    if (stage == null || screen == null || !motion.full) return this
    return with(stage) {
        val state = rememberSharedContentState(key)
        if (sameContent) {
            sharedElement(state, screen, boundsTransform = { _, _ -> motion.tween(AppMotion.Slow, easing = Curves.Morph) })
        } else {
            sharedBounds(
                state, screen,
                enter = androidx.compose.animation.fadeIn(motion.fade()), exit = androidx.compose.animation.fadeOut(motion.fade()),
                boundsTransform = { _, _ -> motion.tween(AppMotion.Slow, easing = Curves.Morph) },
            )
        }
    }
}
