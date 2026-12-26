package com.dhananjaytech.messages.plan.common

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import com.dhananjaytech.messages.design.component.composeExpandsOn
import com.dhananjaytech.messages.design.glass.DockButton
import com.dhananjaytech.messages.design.glass.DockContent
import com.dhananjaytech.messages.design.motion.AppMotion
import com.dhananjaytech.messages.design.theme.AppTheme
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

/**
 * Joins a page's [list] to the dock: its round [button] (null: the app's own) makes room while the list goes down, a
 * tap on the open tab runs [toTop], and [onScrolled] hears which way the list goes.
 */
@Composable
internal fun DockLink(list: LazyListState, onScrolled: (down: Boolean) -> Unit, button: DockButton? = null, toTop: suspend (AppMotion) -> Unit = list::toTop) {
    val scope = rememberCoroutineScope()
    val motion = AppTheme.motion
    val near = composeExpandsOn(list)
    DockContent(button, tucked = { !near.value }, onReselect = { scope.launch { toTop(motion) } })
    val tell by rememberUpdatedState(onScrolled)
    LaunchedEffect(list) {
        snapshotFlow {
            when {
                !list.canScrollBackward -> false
                list.lastScrolledForward -> true
                list.lastScrolledBackward -> false
                else -> null
            }
        }.filterNotNull().distinctUntilChanged().collect { tell(it) }
    }
}

/** Glides over the last few rows only, so a long list does not race past. */
internal suspend fun LazyListState.toTop(motion: AppMotion) {
    if (!motion.full) return scrollToItem(0)
    if (firstVisibleItemIndex > 10) scrollToItem(10)
    animateScrollToItem(0)
}
