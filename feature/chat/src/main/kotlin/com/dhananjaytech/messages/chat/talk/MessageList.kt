package com.dhananjaytech.messages.chat.talk

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.itemKey
import com.dhananjaytech.messages.chat.R
import com.dhananjaytech.messages.chat.common.LoadingBubbles
import com.dhananjaytech.messages.chat.common.isPayment
import com.dhananjaytech.messages.chat.common.payment
import com.dhananjaytech.messages.design.R as DesignR
import com.dhananjaytech.messages.design.component.AppButton
import com.dhananjaytech.messages.design.component.AppIcon
import com.dhananjaytech.messages.design.component.ButtonKind
import com.dhananjaytech.messages.design.component.EmptyState
import com.dhananjaytech.messages.design.component.cardSurface
import com.dhananjaytech.messages.design.component.ref
import com.dhananjaytech.messages.design.component.smallTap
import com.dhananjaytech.messages.design.icon.LineIcons
import com.dhananjaytech.messages.design.motion.RollingText
import com.dhananjaytech.messages.design.motion.SendLift
import com.dhananjaytech.messages.design.motion.Springs
import com.dhananjaytech.messages.design.motion.sendLanding
import com.dhananjaytech.messages.design.theme.AppTheme
import com.dhananjaytech.messages.model.AppGraph
import com.dhananjaytech.messages.model.ConversationKind
import com.dhananjaytech.messages.model.Message
import com.dhananjaytech.messages.model.MessageId
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Which message is new since the chat was opened. Plain fields: only the list reads them, while it lays out. */
@Stable
internal class Arrivals {
    private var newest: MessageId? = null
    private var newestAt = Long.MIN_VALUE

    /** The newest message that was deleted. It can come back with Undo. */
    private var gone: MessageId? = null
    private var started = false
    var fresh: MessageId? = null
        private set

    /** Messages that came while the user was reading further up. */
    var unseen by mutableIntStateOf(0)

    /** True when [message] is new at the end of the chat. The first message seen is not new. */
    fun see(message: Message?): Boolean {
        if (message == null) return false
        val older = message.at < newestAt
        val changed = started && !older && message.id != newest && message.id != gone
        if (older) gone = newest
        newest = message.id
        newestAt = message.at
        started = true
        if (changed) fresh = message.id
        return changed
    }
}

/** Loads pages until the message at [index] is there. False when it cannot be reached. */
internal suspend fun LazyPagingItems<Message>.reach(index: Int): Boolean {
    repeat(400) {
        if (index < itemCount) return true
        val append = loadState.append
        if (append is LoadState.Error || (append is LoadState.NotLoading && append.endOfPaginationReached)) return false
        val had = itemCount
        if (had > 0) get(had - 1)
        snapshotFlow { itemCount to loadState.append }.first { (count, load) -> count != had || load is LoadState.Error || (load is LoadState.NotLoading && load.endOfPaginationReached) }
    }
    return index < itemCount
}

@Composable
internal fun MessageList(
    items: LazyPagingItems<Message>, state: LazyListState, ui: ChatUi, graph: AppGraph, model: ChatModel, lift: SendLift, sent: Sent?, flash: MessageId?,
    modifier: Modifier = Modifier,
) {
    val motion = AppTheme.motion
    val scope = rememberCoroutineScope()
    val arrivals = remember { Arrivals() }
    val newest = if (items.itemCount > 0) items.peek(0) else null
    SideEffect {
        val atEnd = state.firstVisibleItemIndex == 0 && state.firstVisibleItemScrollOffset < 200
        if (arrivals.see(newest)) {
            // The list would keep the older message in place and leave the new one below the edge.
            if (atEnd || newest?.outgoing == true) state.requestScrollToItem(0) else arrivals.unseen++
        }
    }
    LaunchedEffect(state) { snapshotFlow { state.firstVisibleItemIndex == 0 }.distinctUntilChanged().collect { if (it) arrivals.unseen = 0 } }
    val owner = LocalLifecycleOwner.current
    val closed = ui.moneyClosed
    LaunchedEffect(items, owner, closed) {
        owner.repeatOnLifecycle(Lifecycle.State.RESUMED) { snapshotFlow { items.itemSnapshotList.items }.collect { model.read(it, closed) } }
    }
    val loaded = items.itemSnapshotList.items
    val first = rememberFirstChoice(remember(loaded, closed) { if (closed) loaded.filterNot { it.isPayment } else loaded }, ui.scamWarnings, ui.clock)
    val company = ui.chat.kind == ConversationKind.COMPANY
    val around = rememberAround(graph, model, items, state, company, closed)
    val far by remember { derivedStateOf { state.firstVisibleItemIndex > 5 } }
    Box(modifier) {
        LazyColumn(
            Modifier.fillMaxSize(), state, PaddingValues(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 10.dp), reverseLayout = true,
        ) {
            items(items.itemCount, items.itemKey { it.id.value }, { if (items.peek(it)?.outgoing == true) 1 else 0 }) { index ->
                val message = items[index]
                val moves = Modifier.animateItem(fadeInSpec = null, placementSpec = motion.spring(Springs.Settle), fadeOutSpec = motion.fade(140))
                val place = if (message?.isPayment == true) moves.payment(graph) else moves
                if (message == null) {
                    // Not loaded yet, because of a far jump.
                    Box(Modifier.fillMaxWidth().heightIn(min = 56.dp))
                    return@items
                }
                val older = if (index + 1 < items.itemCount) items.peek(index + 1) else null
                if (closed && message.isPayment) {
                    LockedMessage(message, older, ui, moves)
                    return@items
                }
                val newer = if (index > 0) items.peek(index - 1) else null
                val known = around.value
                val reminder = known.reminder(message)
                if (company && !message.outgoing) {
                    val detail = remember(message, known) { known.detail(message) }
                    Pickable(message, ui, place) { CompanyItem(message, older, ui, detail, reminder, firstCode = first.code == message.id, flash = flash == message.id) }
                } else {
                    val lifts = sent != null && index == 0 && sent.isIn(message)
                    Pickable(message, ui, place) {
                        MessageItem(
                            message, older, newer, ui, arrives = !lifts && index == 0 && arrivals.fresh == message.id, reminder = reminder, offersReminder = first.remind == message.id,
                            flash = flash == message.id, landing = if (lifts) Modifier.sendLanding(lift, sent) else Modifier,
                        )
                    }
                }
            }
            when (items.loadState.append) {
                is LoadState.Error -> item("retry") {
                    Box(Modifier.fillMaxWidth().padding(12.dp), Alignment.Center) { AppButton(stringResource(DesignR.string.common_try_again), items::retry, kind = ButtonKind.Soft) }
                }
                else -> Unit
            }
        }
        // Over the list, which would take the tap on "Try again".
        val refresh = items.loadState.refresh
        when {
            items.itemCount == 0 && refresh is LoadState.Loading -> LoadingBubbles(Modifier.align(Alignment.BottomCenter))
            items.itemCount == 0 && refresh is LoadState.Error ->
                EmptyState(stringResource(R.string.chat_cannot_read), LineIcons.Alert.ref, Modifier.align(Alignment.Center), action = stringResource(DesignR.string.common_try_again), onAction = items::retry)
            items.itemCount == 0 -> EmptyState(stringResource(DesignR.string.common_no_messages_yet), LineIcons.Message.ref, Modifier.align(Alignment.Center))
        }
        AnimatedVisibility(
            far || arrivals.unseen > 0, Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp),
            enter = if (motion.full) scaleIn(motion.spring(Springs.Flick), 0.6f) + fadeIn(motion.spring(Springs.Flick)) else fadeIn(motion.fade()), exit = fadeOut(motion.fade(120)),
        ) {
            JumpDown(arrivals.unseen, leaves = transition.targetState == EnterExitState.PostExit) {
                scope.launch {
                    // A long way is a jump; the last part is a scroll the eye can follow.
                    if (state.firstVisibleItemIndex > 12) state.scrollToItem(12)
                    if (motion.full) state.animateScrollToItem(0) else state.scrollToItem(0)
                }
            }
        }
    }
}

@Composable
private fun JumpDown(now: Int, leaves: Boolean, onClick: () -> Unit) {
    val colors = AppTheme.colors
    // It keeps its words while it goes.
    val last = remember { intArrayOf(now) }
    if (!leaves) last[0] = now
    val count = last[0]
    val label = if (count > 0) pluralStringResource(R.plurals.chat_new_messages, count, count) else stringResource(R.string.chat_to_newest)
    Box(Modifier.smallTap(press = 0.95f, onClick = onClick).semantics { contentDescription = label; liveRegion = LiveRegionMode.Polite }, Alignment.Center) {
        Row(
            (if (count > 0) Modifier.drawBehind { drawRoundRect(colors.accent, cornerRadius = CornerRadius(size.height / 2)) } else Modifier.cardSurface(CircleShape, colors.card))
                .heightIn(min = 40.dp).padding(horizontal = if (count > 0) 16.dp else 11.dp),
            Arrangement.spacedBy(7.dp), Alignment.CenterVertically,
        ) {
            if (count > 0) RollingText(label, count.toDouble(), style = AppTheme.type.label, color = colors.onAccent)
            AppIcon(LineIcons.Dn1, size = 18.dp, tint = if (count > 0) colors.onAccent else colors.ink)
        }
    }
}
