package com.dhananjaytech.messages.chat.talk

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.dhananjaytech.messages.chat.R
import com.dhananjaytech.messages.design.component.MenuItem
import com.dhananjaytech.messages.design.component.MenuItems
import com.dhananjaytech.messages.design.component.cardSurface
import com.dhananjaytech.messages.design.motion.Springs
import com.dhananjaytech.messages.design.theme.AppTheme
import com.dhananjaytech.messages.model.Message
import kotlinx.coroutines.launch

/** A message that was held, and where it was. */
internal class Held(val message: Message, val place: Rect)

/** Blurs the page behind the menu on Android 12 and later; below that only the dark veil shows. */
internal fun Modifier.behindMenu(strength: State<Float>): Modifier = graphicsLayer {
    val radius = 9.dp.toPx() * strength.value
    renderEffect = if (radius > 0.5f && android.os.Build.VERSION.SDK_INT >= 31) BlurEffect(radius, radius, TileMode.Clamp) else null
}

/** The held message above its menu, over the blurred chat. */
@Composable
internal fun HoldMenu(held: Held, ui: ChatUi, items: List<MenuItem>, onDismiss: () -> Unit) {
    val colors = AppTheme.colors
    val motion = AppTheme.motion
    val scope = rememberCoroutineScope()
    val open = remember { Animatable(if (motion.off) 1f else 0f) }
    var leaving by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { open.animateTo(1f, if (motion.full) motion.spring(Springs.Press) else motion.fade()) }
    fun leave() {
        if (leaving) return
        leaving = true
        scope.launch {
            open.animateTo(0f, motion.fade(120))
            onDismiss()
        }
    }
    BackHandler { leave() }
    val low = LocalWindowInfo.current.containerDpSize.height < 480.dp
    val title = stringResource(R.string.chat_message_menu)
    Box(
        Modifier.fillMaxSize().drawBehind { drawRect(colors.scrim, alpha = open.value) }
            .pointerInput(Unit) { detectTapGestures { leave() } }
            .semantics { paneTitle = title; dismiss { leave(); true } }
            .safeDrawingPadding().padding(horizontal = 12.dp, vertical = 10.dp),
        Alignment.BottomCenter,
    ) {
        // As wide as in the chat, so the lines do not break anew.
        val wide = if (held.place == Rect.Zero) Modifier.atMost(0.86f) else Modifier.widthIn(max = with(LocalDensity.current) { held.place.width.toDp() })
        val bubble: @Composable (Modifier) -> Unit = { each ->
            var from by remember { mutableStateOf<Offset?>(null) }
            Box(each.fillMaxWidth(), if (held.message.outgoing) Alignment.BottomEnd else Alignment.BottomStart) {
                BubbleBox(
                    held.message,
                    wide.onGloballyPositioned { if (from == null) from = held.place.topLeft - it.positionInRoot() }
                        .graphicsLayer {
                            // Travels from its place in the chat to its place above the menu.
                            val left = if (motion.full && held.place != Rect.Zero) 1f - open.value else 0f
                            translationX = (from?.x ?: 0f) * left
                            translationY = (from?.y ?: 0f) * left
                            alpha = if (from == null && motion.full) 0f else if (motion.full) 1f else open.value
                        },
                ) { ink ->
                    Box(Modifier.verticalScroll(rememberScrollState())) { BubbleContent(held.message, held.message.parts.visible(), ink, ui, links = false) }
                }
            }
        }
        val menu: @Composable (Modifier) -> Unit = { each ->
            val shape = AppTheme.shapes.menu
            Column(
                each.graphicsLayer {
                    val p = open.value
                    alpha = p.coerceIn(0f, 1f)
                    if (motion.full) {
                        scaleX = 0.94f + 0.06f * p
                        scaleY = 0.94f + 0.06f * p
                        translationY = 16.dp.toPx() * (1f - p)
                    }
                    transformOrigin = TransformOrigin(if (held.message.outgoing) 1f else 0f, 0f)
                }.cardSurface(shape, colors.surface).clip(shape).verticalScroll(rememberScrollState()),
            ) { MenuItems(items) { leave() } }
        }
        if (low) {
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.Bottom) { bubble(Modifier.weight(1f)); menu(Modifier.width(280.dp)) }
        } else {
            Column(Modifier.widthIn(max = 560.dp).fillMaxWidth(), Arrangement.spacedBy(9.dp)) { bubble(Modifier.weight(1f, fill = false)); menu(Modifier.fillMaxWidth()) }
        }
    }
}
