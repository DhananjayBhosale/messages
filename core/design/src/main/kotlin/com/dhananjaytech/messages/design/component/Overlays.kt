package com.dhananjaytech.messages.design.component

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.dhananjaytech.messages.design.R
import com.dhananjaytech.messages.design.motion.AppMotion
import com.dhananjaytech.messages.design.motion.Springs
import com.dhananjaytech.messages.design.theme.AppTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Shows [content] in a window of its own over the whole screen, with the app's text size and no system animation. */
@Composable
private fun OwnWindow(onBack: () -> Unit, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    val still = AppTheme.motion.off
    Dialog(onBack, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false, dismissOnClickOutside = false)) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect {
            window?.setDimAmount(0f)
            // No movement of the phone, only a short fade when the window is taken away while its card still stands.
            window?.setWindowAnimations(if (still) 0 else R.style.DesignWindow)
        }
        CompositionLocalProvider(LocalDensity provides density, content = content)
    }
}

/** Closes a sheet or dialog with its own movement and then runs `then`. */
fun interface Closer {
    fun close(then: () -> Unit)
}

/**
 * A bottom sheet with one short title. Show it by composing it; [onDismiss] is called when it has closed, after a tap
 * outside, Back or a drag down. A button inside may act at once and call `closer.close { }`, so the sheet leaves
 * while the action already runs.
 */
@Composable
fun AppSheet(onDismiss: () -> Unit, modifier: Modifier = Modifier, title: String? = null, scrolls: Boolean = true, content: @Composable ColumnScope.(Closer) -> Unit) {
    val colors = AppTheme.colors
    val motion = AppTheme.motion
    val scope = rememberCoroutineScope()
    val latestDismiss by rememberUpdatedState(onDismiss)
    // 0 is open, 1 is below the screen.
    val away = remember { Animatable(if (motion.full) 1f else 0f) }
    val fade = remember { Animatable(if (motion.off) 1f else 0f) }
    var height by remember { mutableIntStateOf(1) }
    var leaving by remember { mutableStateOf(false) }
    val closer = remember(motion) {
        Closer { then ->
            if (!leaving) {
                leaving = true
                scope.launch {
                    // One owner for `fade`: a second animation on it would cancel this one before onDismiss.
                    if (motion.full) {
                        launch { fade.animateTo(0f, motion.fade()) }
                        away.animateTo(1f, motion.tween(AppMotion.Quick))
                    } else fade.animateTo(0f, motion.fade())
                    latestDismiss()
                    then()
                }
            }
        }
    }
    val leave = { closer.close { } }
    OwnWindow(leave) {
        LaunchedEffect(Unit) {
            launch { fade.animateTo(1f, motion.fade()) }
            away.animateTo(0f, motion.spring(Springs.Sheet))
        }
        val speedLimit = with(LocalDensity.current) { 900.dp.toPx() }
        // A finger that touches the leaving sheet must not stop it: then onDismiss would never come.
        val settle: suspend (Float) -> Unit = { velocity ->
            if (leaving) Unit
            else if (away.value > 0.5f || (velocity > speedLimit && away.value > 0f)) leave()
            else away.animateTo(0f, motion.spring(Springs.Sheet), if (motion.full) velocity / height else 0f)
        }
        fun drag(delta: Float): Float {
            if (leaving) return 0f
            val before = away.value
            val next = (before + delta / height).coerceIn(0f, 1f)
            scope.launch { away.snapTo(next) }
            return (next - before) * height
        }
        // Pulling down a list that is already at its top pulls the sheet.
        val nested = remember(height) {
            object : NestedScrollConnection {
                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
                    if (available.y < 0 && away.value > 0f) Offset(0f, drag(available.y)) else Offset.Zero

                override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
                    if (available.y > 0 && source == NestedScrollSource.UserInput) Offset(0f, drag(available.y)) else Offset.Zero

                override suspend fun onPreFling(available: Velocity): Velocity {
                    if (away.value <= 0f) return Velocity.Zero
                    settle(available.y)
                    return available
                }
            }
        }
        Box(Modifier.fillMaxSize(), Alignment.BottomCenter) {
            Scrim({ fade.value * (1f - away.value.coerceIn(0f, 1f)) }, leave)
            Column(
                modifier
                    .statusBarsPadding().padding(top = 24.dp)
                    .widthIn(max = 640.dp)
                    .fillMaxWidth()
                    .onSizeChanged { height = it.height.coerceAtLeast(1) }
                    .graphicsLayer {
                        // The spring may pass its rest place; the sheet then stretches up instead of leaving a gap.
                        translationY = size.height * away.value.coerceAtLeast(0f)
                        alpha = if (motion.full) 1f else fade.value
                        val over = (-away.value).coerceAtLeast(0f)
                        scaleY = 1f + over * 0.5f
                        transformOrigin = TransformOrigin(0.5f, 1f)
                    }
                    .clip(AppTheme.shapes.sheet)
                    .drawBehind { drawRect(colors.surface) }
                    .nestedScroll(nested)
                    .draggable(rememberDraggableState { drag(it) }, Orientation.Vertical, onDragStopped = { settle(it) })
                    .semantics { paneTitle = title.orEmpty(); dismiss { leave(); true } }
                    .navigationBarsPadding().imePadding(),
            ) {
                SheetHandle()
                SheetBody(title, scrolls) { content(closer) }
            }
        }
    }
}

@Composable
private fun Scrim(strength: () -> Float, onTap: () -> Unit) {
    val colors = AppTheme.colors
    Box(
        Modifier.fillMaxSize().drawBehind { drawRect(colors.scrim, alpha = strength().coerceIn(0f, 1f)) }
            .pointerInput(Unit) { detectTapGestures { onTap() } },
    )
}

@Composable
internal fun SheetHandle() {
    val colors = AppTheme.colors
    Box(Modifier.fillMaxWidth().heightIn(min = 24.dp), Alignment.Center) {
        Box(Modifier.size(36.dp, 4.dp).drawBehind { drawRoundRect(colors.line, cornerRadius = CornerRadius(size.height / 2)) })
    }
}

@Composable
internal fun SheetBody(title: String?, scrolls: Boolean, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        if (title != null) {
            AppText(
                title, Modifier.padding(start = 20.dp, end = 20.dp, top = 2.dp, bottom = 12.dp).semantics { heading() },
                AppTheme.type.sheetTitle.capped(1.5f),
            )
        }
        Column(
            Modifier.fillMaxWidth().then(if (scrolls) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                .padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
            content = content,
        )
    }
}

/**
 * A question in the middle of the screen. Prefer Undo in a toast over asking. Cancel, Back and a tap outside close it with
 * its own movement and then call [onDismiss]. [onConfirm] runs at the tap; take the dialog away in it, it fades by itself.
 */
@Composable
fun AppDialog(
    title: String,
    onDismiss: () -> Unit,
    confirm: String,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
    text: String? = null,
    cancel: String? = null,
    danger: Boolean = false,
    content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val motion = AppTheme.motion
    val scope = rememberCoroutineScope()
    val latestDismiss by rememberUpdatedState(onDismiss)
    // 0 is there, 1 is gone.
    val away = remember { Animatable(0f) }
    var leaving by remember { mutableStateOf(false) }
    val leave: () -> Unit = {
        if (!leaving) {
            leaving = true
            scope.launch {
                away.animateTo(1f, motion.fade(100))
                latestDismiss()
                // Still here: the caller wants to keep the question.
                leaving = false
                away.snapTo(0f)
            }
        }
    }
    OwnWindow(leave) {
        val enter = remember { Animatable(if (motion.full) 0f else 1f) }
        val fade = remember { Animatable(if (motion.off) 1f else 0.3f) }
        LaunchedEffect(Unit) {
            launch { fade.animateTo(1f, motion.fade(120)) }
            enter.animateTo(1f, motion.spring(Springs.Press))
        }
        Box(Modifier.fillMaxSize(), Alignment.Center) {
            Scrim({ fade.value * (1f - away.value) }, leave)
            DialogCard(
                title, text, confirm, cancel, danger, { if (!leaving) onConfirm() }, leave,
                modifier.systemBarsPadding().imePadding().graphicsLayer {
                    val p = (0.92f + 0.08f * enter.value) * if (motion.full) 1f - 0.04f * away.value else 1f
                    scaleX = p
                    scaleY = p
                    alpha = fade.value * (1f - away.value)
                },
                content,
            )
        }
    }
}

@Composable
internal fun DialogCard(
    title: String, text: String?, confirm: String, cancel: String?, danger: Boolean, onConfirm: () -> Unit, onDismiss: () -> Unit,
    modifier: Modifier = Modifier, content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val colors = AppTheme.colors
    val shape = AppTheme.shapes.dialog
    Column(
        modifier.padding(horizontal = 24.dp).widthIn(max = 420.dp).fillMaxWidth()
            .cardSurface(shape, colors.surface).clip(shape).semantics { paneTitle = title }
            .padding(start = 20.dp, end = 20.dp, top = 22.dp, bottom = 16.dp),
        Arrangement.spacedBy(10.dp),
    ) {
        AppText(title, Modifier.semantics { heading() }, AppTheme.type.sheetTitle.capped(1.5f))
        if (text != null) AppText(text, color = colors.inkSoft)
        content?.invoke(this)
        val buttons: @Composable (Modifier) -> Unit = { each ->
            if (cancel != null) AppButton(cancel, onDismiss, each, ButtonKind.Quiet)
            AppButton(confirm, onConfirm, each, if (danger) ButtonKind.LastDanger else ButtonKind.Primary)
        }
        if (AppTheme.bigText) {
            Column(Modifier.padding(top = 8.dp), Arrangement.spacedBy(10.dp)) { buttons(Modifier.fillMaxWidth()) }
        } else {
            Row(Modifier.padding(top = 8.dp), Arrangement.spacedBy(10.dp)) { buttons(Modifier.weight(1f)) }
        }
    }
}

data class MenuItem(val text: String, val icon: ImageVector? = null, val danger: Boolean = false, val onClick: () -> Unit)

/**
 * A menu that opens from the control it is placed in. Put it in the same Box as its button, and leave it there while it
 * is not [open]: then it closes with its own movement. What was tapped runs at once.
 */
@Composable
fun AppMenu(open: Boolean, onDismiss: () -> Unit, items: List<MenuItem>, modifier: Modifier = Modifier) {
    var present by remember { mutableStateOf(open) }
    if (open) present = true
    if (present) OpenMenu(open, onDismiss, items, modifier) { present = false }
}

@Composable
private fun OpenMenu(open: Boolean, onDismiss: () -> Unit, items: List<MenuItem>, modifier: Modifier, onGone: () -> Unit) {
    val density = LocalDensity.current
    val motion = AppTheme.motion
    var above by remember { mutableStateOf(false) }
    val gap = with(density) { 6.dp.roundToPx() }
    val place = remember(gap) { MenuPlace(gap) { above = it } }
    // While it closes the page behind it has the touches again.
    val dismiss = { if (open) onDismiss() }
    Popup(place, dismiss, PopupProperties(focusable = open)) {
        CompositionLocalProvider(LocalDensity provides density) {
            val enter = remember { Animatable(if (motion.full) 0f else 1f) }
            // 0 is there, 1 is gone.
            val away = remember { Animatable(0f) }
            LaunchedEffect(open) {
                if (open) {
                    launch { away.animateTo(0f, motion.fade(90)) }
                    enter.animateTo(1f, motion.spring(Springs.Press))
                } else {
                    away.animateTo(1f, motion.fade(90))
                    onGone()
                }
            }
            val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
            MenuCard(
                if (open) items else items.map { it.copy(onClick = {}) }, dismiss,
                modifier.graphicsLayer {
                    val p = enter.value
                    val s = (0.7f + 0.3f * p) * if (motion.full) 1f - 0.1f * away.value else 1f
                    scaleX = s
                    scaleY = s
                    alpha = (p * 2f).coerceIn(0f, 1f) * (1f - away.value)
                    transformOrigin = TransformOrigin(if (rtl) 0.1f else 0.9f, if (above) 1f else 0f)
                },
            )
        }
    }
}

@Composable
internal fun MenuCard(items: List<MenuItem>, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    val colors = AppTheme.colors
    val shape = AppTheme.shapes.menu
    Column(
        Modifier.padding(horizontal = 12.dp).then(modifier)
            .dropShadow(shape, Shadow(24.dp, Color.Black.copy(alpha = if (colors.isDark) 0.5f else 0.18f), offset = DpOffset(0.dp, 8.dp)))
            .cardSurface(shape, colors.surface).clip(shape)
            .width(IntrinsicSize.Max).widthIn(max = 300.dp)
            .verticalScroll(rememberScrollState()),
    ) { MenuItems(items, onDismiss) }
}

/** Below the button and lined up with its end; above it when there is no room below. */
private class MenuPlace(private val gap: Int, private val onSide: (above: Boolean) -> Unit) : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        val x = if (layoutDirection == LayoutDirection.Ltr) anchorBounds.right - popupContentSize.width else anchorBounds.left
        val below = anchorBounds.bottom + gap
        val above = below + popupContentSize.height > windowSize.height && anchorBounds.top - gap - popupContentSize.height > 0
        onSide(above)
        return IntOffset(
            x.coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0)),
            if (above) anchorBounds.top - gap - popupContentSize.height else below,
        )
    }
}

/** The rows of a menu, also for the menu over a held message. */
@Composable
fun MenuItems(items: List<MenuItem>, onDismiss: () -> Unit) {
    val colors = AppTheme.colors
    items.forEachIndexed { index, item ->
        Row(
            Modifier.fillMaxWidth().widthIn(min = 200.dp).rowDivider(index > 0, 18.dp, 18.dp)
                .tap { onDismiss(); item.onClick() }
                .heightIn(min = 48.dp).padding(horizontal = 18.dp, vertical = 8.dp),
            Arrangement.spacedBy(14.dp),
            Alignment.CenterVertically,
        ) {
            val ink = if (item.danger) colors.error else colors.ink
            if (item.icon != null) AppIcon(item.icon, size = 20.dp, tint = ink)
            AppText(item.text, style = AppTheme.type.bodyMedium, color = ink)
        }
    }
}

// ---------- toast ----------

/** Shows one short message at a time. A new one replaces the old one at once. */
@Stable
class ToastState {
    internal var current by mutableStateOf<ToastData?>(null)
    private var next = 0

    /** [seconds] is how long Undo stays; TalkBack users get longer when their settings ask for it. */
    fun show(text: String, action: String? = null, seconds: Int = if (action == null) 3 else 5, onAction: () -> Unit = {}) {
        current = ToastData(next++, text, action, seconds, onAction)
    }

    fun hide() {
        current = null
    }
}

internal data class ToastData(val id: Int, val text: String, val action: String?, val seconds: Int, val onAction: () -> Unit)

@Composable
fun rememberToastState(): ToastState = remember { ToastState() }

/** Place once per screen, above the bottom bar: `Modifier.align(BottomCenter).padding(bottom = glassBarTop() + 12.dp)`. */
@Composable
fun ToastHost(state: ToastState, modifier: Modifier = Modifier) {
    val motion = AppTheme.motion
    val now = state.current
    var shown by remember { mutableStateOf(now) }
    val place = remember { Animatable(0f) }
    val fade = remember { Animatable(0f) }
    val drag = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val accessibility = LocalAccessibilityManager.current
    val far = with(LocalDensity.current) { 24.dp.toPx() }
    LaunchedEffect(now?.id) {
        if (now != null) {
            shown = now
            drag.snapTo(0f)
            launch { fade.animateTo(1f, motion.fade()) }
            place.snapTo(0f)
            launch { place.animateTo(1f, motion.spring(Springs.Sheet)) }
            val base = now.seconds * 1000L
            delay(accessibility?.calculateRecommendedTimeoutMillis(base, containsIcons = false, containsText = true, containsControls = now.action != null) ?: base)
            if (state.current?.id == now.id) state.hide()
        } else if (shown != null) {
            launch { place.animateTo(0f, motion.tween(AppMotion.Quick)) }
            fade.animateTo(0f, motion.fade(140))
            shown = null
        }
    }
    val data = shown ?: return
    ToastCard(
        data.text, data.action,
        { data.onAction(); state.hide() },
        modifier
            .graphicsLayer {
                translationY = 24.dp.toPx() * (1f - place.value) + drag.value
                alpha = fade.value * (1f - drag.value / 80.dp.toPx()).coerceIn(0f, 1f)
            }
            .draggable(
                rememberDraggableState { delta -> scope.launch { drag.snapTo((drag.value + delta).coerceAtLeast(0f)) } },
                Orientation.Vertical,
                onDragStopped = { velocity ->
                    if (drag.value > far || velocity > far * 30) state.hide() else drag.animateTo(0f, motion.spring(Springs.Flick))
                },
            ),
    )
}

@Composable
internal fun ToastCard(text: String, action: String?, onAction: () -> Unit, modifier: Modifier = Modifier) {
    val colors = AppTheme.colors
    Row(
        modifier.padding(horizontal = 16.dp).widthIn(max = 480.dp).fillMaxWidth()
            .dropShadow(RoundedCornerShape(16.dp), Shadow(24.dp, Color.Black.copy(alpha = 0.26f), offset = DpOffset(0.dp, 8.dp)))
            .drawBehind { drawRoundRect(colors.toast, cornerRadius = CornerRadius(16.dp.toPx())) }
            .heightIn(min = 48.dp)
            .padding(start = 18.dp, end = if (action == null) 18.dp else 4.dp, top = 3.dp, bottom = 3.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        Arrangement.spacedBy(10.dp),
        Alignment.CenterVertically,
    ) {
        AppText(text, Modifier.weight(1f).padding(vertical = 8.dp), AppTheme.type.value, colors.onToast, maxLines = 3)
        if (action != null) TextAction(action, onAction, style = AppTheme.type.button, color = colors.toastAction)
    }
}
