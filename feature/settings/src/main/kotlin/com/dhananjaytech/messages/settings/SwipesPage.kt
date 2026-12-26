package com.dhananjaytech.messages.settings

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dhananjaytech.messages.design.component.AppCard
import com.dhananjaytech.messages.design.component.AppIcon
import com.dhananjaytech.messages.design.component.AppSheet
import com.dhananjaytech.messages.design.component.Avatar
import com.dhananjaytech.messages.design.component.MessageRow
import com.dhananjaytech.messages.design.component.RadioRow
import com.dhananjaytech.messages.design.component.SwipeAction as RowSwipe
import com.dhananjaytech.messages.design.component.SwipeRow
import com.dhananjaytech.messages.design.component.ref
import com.dhananjaytech.messages.design.text.rememberTimes
import com.dhananjaytech.messages.design.theme.AppTheme
import com.dhananjaytech.messages.design.theme.readableOn
import com.dhananjaytech.messages.model.AppGraph
import com.dhananjaytech.messages.model.ConversationFilter
import com.dhananjaytech.messages.model.settings.SwipeAction
import com.dhananjaytech.messages.model.settings.SwipeSettings
import kotlin.math.abs
import kotlinx.coroutines.flow.map

@Composable
internal fun SwipesPage(graph: AppGraph, back: () -> Unit, modifier: Modifier) {
    val page = rememberPageState(graph)
    val settings = graph.settingsNow()
    val now = settings.swipes
    var asking by remember { mutableStateOf<Boolean?>(null) } // true = the swipe to the right
    var chosen by remember { mutableStateOf<Chosen?>(null) }
    fun change(edit: (SwipeSettings) -> SwipeSettings) = page.change { it.copy(swipes = edit(it.swipes)) }

    SettingsPage(stringResource(R.string.settings_swipes), back, modifier, page.toast) {
        AppCard { TryRow(now, chosen) { SampleRow(graph, settings.language.use24Hour) } }
        AppCard {
            listOf(true, false).forEach { right ->
                val look = (if (right) now.toRight else now.toLeft).look()
                LinkRow(
                    look.icon.ref, stringResource(if (right) R.string.settings_swipe_right else R.string.settings_swipe_left),
                    { asking = right }, stringResource(look.name), look.color, first = right,
                )
            }
        }
    }
    asking?.let { right ->
        ActionSheet(right, if (right) now.toRight else now.toLeft, { pick -> change { if (right) it.copy(toRight = pick) else it.copy(toLeft = pick) }; chosen = Chosen(right) }) { asking = null }
    }
}

@Composable
private fun ActionSheet(right: Boolean, chosen: SwipeAction, onPick: (SwipeAction) -> Unit, onDismiss: () -> Unit) {
    AppSheet(onDismiss, title = stringResource(if (right) R.string.settings_swipe_right else R.string.settings_swipe_left)) { closer ->
        AppCard {
            (SwipeAction.entries - SwipeAction.NONE + SwipeAction.NONE).forEachIndexed { i, action ->
                val look = action.look()
                RadioRow(
                    stringResource(look.name), action == chosen, { onPick(action); closer.close { } },
                    leading = { RowTile(look.icon.ref, look.color) }, divider = i > 0,
                )
            }
        }
    }
}

/** The newest chat of the inbox, so the try-out looks like the real list. An invented one when there is none. */
@Composable
private fun SampleRow(graph: AppGraph, use24Hour: Boolean?) {
    val chat by remember(graph) { graph.conversations.top(ConversationFilter(), 1).map { it.firstOrNull() } }.collectAsStateWithLifecycle(null)
    val times = rememberTimes(graph.clock, use24Hour)
    val name = chat?.title ?: stringResource(R.string.settings_sample_name)
    MessageRow(
        name, AnnotatedString(chat?.last?.body ?: stringResource(R.string.settings_sample_message)),
        times.time(chat?.last?.at ?: graph.clock.now()), leading = { Avatar(name, size = AppTheme.sizes.avatar) }, onClick = {},
        unread = chat?.unreadCount ?: 1,
    )
}

/** The side that has just got a new action. A new object each time, so the same choice plays again. */
internal class Chosen(val right: Boolean)

/** A row to swipe that shows the chosen actions and changes nothing. After a choice it shows the new swipe once by itself. */
@Composable
internal fun TryRow(settings: SwipeSettings, chosen: Chosen? = null, onTry: (SwipeAction) -> Unit = {}, content: @Composable () -> Unit) {
    val motion = AppTheme.motion
    // A part of the width; above 0 the row is on its way to the right.
    val slide = remember { Animatable(0f) }
    LaunchedEffect(chosen) {
        if (chosen == null || !motion.full) return@LaunchedEffect
        if ((if (chosen.right) settings.toRight else settings.toLeft) == SwipeAction.NONE) return@LaunchedEffect
        slide.animateTo(if (chosen.right) settings.distance else -settings.distance, motion.tween(300, delay = 200))
        slide.animateTo(0f, motion.tween(300, delay = 260))
    }
    val shows by remember { derivedStateOf { slide.value.let { if (it > 0f) 1 else if (it < 0f) -1 else 0 } } }

    @Composable
    fun row(action: SwipeAction) = action.takeIf { it != SwipeAction.NONE }?.look()?.let { look ->
        RowSwipe(stringResource(look.name), look.icon, look.color, look.removes) { onTry(action) }
    }
    Box(Modifier.clipToBounds(), propagateMinConstraints = true) {
        if (shows != 0) {
            val look = (if (shows > 0) settings.toRight else settings.toLeft).look()
            Box(
                Modifier.matchParentSize().drawBehind {
                    val width = size.width * abs(slide.value)
                    drawRect(look.color, Offset(if (shows > 0) 0f else size.width - width, 0f), Size(width, size.height))
                }.padding(horizontal = 24.dp),
                if (shows > 0) AbsoluteAlignment.CenterLeft else AbsoluteAlignment.CenterRight,
            ) { AppIcon(look.icon, tint = readableOn(look.color)) }
        }
        SwipeRow(row(settings.toRight), row(settings.toLeft), Modifier.testTag("try").graphicsLayer { translationX = size.width * slide.value }, share = settings.distance, content = content)
    }
}
