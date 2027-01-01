package com.dhananjaytech.messages.chat.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dhananjaytech.messages.chat.R
import com.dhananjaytech.messages.design.R as DesignR
import com.dhananjaytech.messages.design.component.AppSheet
import com.dhananjaytech.messages.design.component.AppText
import com.dhananjaytech.messages.design.component.Avatar
import com.dhananjaytech.messages.design.component.EmptyState
import com.dhananjaytech.messages.design.component.GroupTitle
import com.dhananjaytech.messages.design.component.IconTile
import com.dhananjaytech.messages.design.component.SearchField
import com.dhananjaytech.messages.design.component.cardSlice
import com.dhananjaytech.messages.design.component.ref
import com.dhananjaytech.messages.design.component.rowDivider
import com.dhananjaytech.messages.design.component.tap
import com.dhananjaytech.messages.design.icon.LineIcons
import com.dhananjaytech.messages.design.theme.AppTheme
import com.dhananjaytech.messages.design.theme.RowStyle
import com.dhananjaytech.messages.model.AppGraph
import com.dhananjaytech.messages.model.Conversation
import com.dhananjaytech.messages.model.ConversationFilter
import com.dhananjaytech.messages.model.ConversationId
import com.dhananjaytech.messages.model.ConversationKind
import com.dhananjaytech.messages.model.Participant
import com.dhananjaytech.messages.model.settings.LockScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf

/** What the "To" field offers for a text: [people] and [groups] that fit, or without a text the frequent ones and then [all] contacts. */
@Immutable
internal data class PeopleFound(val query: String, val people: List<Participant>, val groups: List<Conversation>, val number: String?, val all: List<Participant> = emptyList())

/** Digits that can receive an SMS: 3 to 15 of them, with spaces, dots, dashes and one plus sign allowed. */
internal fun typedNumber(text: String): String? {
    val clean = text.trim().replace(".", "")
    if (!Regex("""\+?[\d\s()-]+""").matches(clean)) return null
    return clean.takeIf { it.count(Char::isDigit) in 3..15 }
}

/** Somebody writes a number, whole or not. A search for it also finds people whose number only contains it, so it never stands for one of them. */
internal fun looksLikeNumber(text: String): Boolean = text.any(Char::isDigit) && text.none(Char::isLetter)

/** The same phone, with its country. The last ten digits are not enough: a number of another country can end the same. */
internal fun AppGraph.sameNumber(a: String, b: String): Boolean = a == b || endsAlike(a, b) && contacts.numberKey(dialled(a)) == contacts.numberKey(dialled(b))

/** False for two numbers that cannot be the same phone. Without it, each of thousands of contacts asks the engine. */
private fun endsAlike(a: String, b: String): Boolean {
    var i = a.length
    var j = b.length
    repeat(6) {
        do i-- while (i >= 0 && !a[i].isDigit())
        do j-- while (j >= 0 && !b[j].isDigit())
        if (i < 0 || j < 0) return true
        if (a[i].digitToInt() != b[j].digitToInt()) return false
    }
    return true
}

/** What the phone dials. A link can have a tab or another odd sign between the digits; the radio leaves those out. */
private fun dialled(address: String): String = if (address.none(Char::isLetter)) address.filter { it.isDigit() || it in "+*#" } else address

@OptIn(ExperimentalCoroutinesApi::class)
internal fun AppGraph.people(query: Flow<String>): Flow<PeopleFound> = query.flatMapLatest { raw ->
    val text = raw.trim()
    val people = if (text.isEmpty()) contacts.frequent(FREQUENT) else flow { emit(contacts.search(text)) }
    val everybody = if (text.isEmpty()) contacts.all() else flowOf(emptyList())
    val locks = combine(settings.settings, lock.unlocked(LockScope.WHOLE_APP), lock.unlocked(LockScope.CHOSEN_CHATS)) { _, _, _ -> }
    combine(people, everybody, conversations.top(ConversationFilter(), 200), locks) { found, all, chats, _ ->
        val groups = chats.filter { chat ->
            // A locked group does not tell its name here, and a group whose people nobody knows gets no message.
            chat.kind == ConversationKind.GROUP && chat.canReply && closedBy(chat.id) == null && (text.isEmpty() || chat.title.contains(text, ignoreCase = true) || chat.participants.any { it.name?.contains(text, ignoreCase = true) == true })
        }
        val number = typedNumber(text)?.takeIf { typed -> found.none { sameNumber(it.address, typed) } }
        PeopleFound(raw, found, groups.take(if (text.isEmpty()) 3 else 10), number, all)
    }
}

/** This group, if it still can be answered: it may have changed while the list was open. */
internal suspend fun AppGraph.answerable(group: ConversationId): ConversationId {
    check(conversations.conversation(group).first()?.canReply == true) { "nobody can be answered there" }
    return group
}

/** So many frequent people stand above all the others. */
private const val FREQUENT = 8

/** A list for each text: a new one begins at its top. */
@Composable
internal fun rememberPeopleList(found: PeopleFound?): LazyListState = rememberSaveable(found?.query.orEmpty(), saver = LazyListState.Saver) { LazyListState() }

/** The rows of [found], as one card or two. Only those on the screen are made. */
internal fun LazyListScope.people(found: PeopleFound, onPerson: (Participant) -> Unit, onGroup: (Conversation) -> Unit, onNumber: (String) -> Unit) {
    val (query, people, groups, number, all) = found
    if (people.isEmpty() && groups.isEmpty() && all.isEmpty() && number == null) {
        if (query.isNotBlank()) item("none") { EmptyState(stringResource(R.string.chat_no_contact), LineIcons.User.ref) }
        return
    }
    val total = (if (number != null) 1 else 0) + people.size + groups.size
    val titles = total > 0 && all.isNotEmpty()
    if (titles) item("frequent") { GroupTitle(stringResource(R.string.chat_frequent)) }
    items(total, contentType = { "person" }) { n ->
        val slice = Modifier.cardSlice(n == 0, n == total - 1, style = RowStyle.OneCard)
        val i = if (number == null) n else n - 1
        when {
            i < 0 -> NumberRow(number!!, { onNumber(number) }, slice)
            i < people.size -> PersonRow(people[i], { onPerson(people[i]) }, slice, divider = n > 0)
            else -> groups[i - people.size].let { chat -> GroupRow(chat, { onGroup(chat) }, slice, divider = n > 0) }
        }
    }
    if (titles) item("all") { GroupTitle(stringResource(R.string.chat_all_contacts)) }
    items(all.size, contentType = { "person" }) { n ->
        PersonRow(all[n], { onPerson(all[n]) }, Modifier.cardSlice(n == 0, n == all.lastIndex, style = RowStyle.OneCard), divider = n > 0)
    }
}

@Composable
internal fun PersonRow(person: Participant, onClick: () -> Unit, modifier: Modifier = Modifier, divider: Boolean = false) =
    PickRow(person.name ?: person.address, person.address.takeIf { person.name != null }, onClick, modifier, divider) { PersonAvatar(person, size = 36.dp) }

@Composable
internal fun GroupRow(chat: Conversation, onClick: () -> Unit, modifier: Modifier = Modifier, divider: Boolean = false) =
    PickRow(chat.title, pluralStringResource(R.plurals.chat_people, chat.participants.size, chat.participants.size), onClick, modifier, divider) {
        Avatar(chat.title, size = 36.dp, group = true)
    }

@Composable
internal fun NumberRow(number: String, onClick: () -> Unit, modifier: Modifier = Modifier, divider: Boolean = false) =
    PickRow(stringResource(R.string.chat_send_to, number), null, onClick, modifier, divider) { IconTile(LineIcons.Send.ref, size = 36.dp) }

@Composable
private fun PickRow(title: String, end: String?, onClick: () -> Unit, modifier: Modifier, divider: Boolean, picture: @Composable () -> Unit) {
    val colors = AppTheme.colors
    Row(
        modifier.fillMaxWidth().rowDivider(divider, 62.dp).tap(onClick = onClick).semantics(mergeDescendants = true) { }
            .heightIn(min = 52.dp).padding(horizontal = 14.dp, vertical = 6.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        picture()
        if (AppTheme.bigText && end != null) {
            androidx.compose.foundation.layout.Column(Modifier.weight(1f)) {
                AppText(title, style = AppTheme.type.name, maxLines = 2)
                AppText(end, style = AppTheme.type.value, color = colors.inkSoft, maxLines = 1)
            }
        } else {
            AppText(title, Modifier.weight(1f), AppTheme.type.name, maxLines = 2)
            if (end != null) AppText(end, Modifier.widthIn(max = 170.dp), AppTheme.type.value, colors.inkSoft, maxLines = 1)
        }
    }
}

/** Picks one person, number or group: for Forward and for sending a contact. */
@Composable
internal fun PeopleSheet(
    graph: AppGraph, title: String, onDismiss: () -> Unit, onPerson: (Participant) -> Unit,
    onGroup: ((Conversation) -> Unit)? = null, onNumber: ((String) -> Unit)? = null,
) {
    var query by remember { mutableStateOf("") }
    val found by remember(graph) { graph.people(snapshotFlow { query }) }.collectAsStateWithLifecycle(null)
    AppSheet(onDismiss, title = title, scrolls = false) { closer ->
        SearchField(query, { query = it }, stringResource(if (onNumber == null) R.string.chat_find_contact else DesignR.string.common_name_or_number))
        ContactsNotice(graph, Modifier.padding(top = 10.dp))
        val now = found?.let { it.copy(groups = if (onGroup == null) emptyList() else it.groups, number = it.number.takeIf { onNumber != null }) } ?: return@AppSheet
        LazyColumn(Modifier.weight(1f, fill = false).padding(top = 12.dp), rememberPeopleList(now)) {
            people(now, { person -> closer.act { onPerson(person) } }, { chat -> closer.act { onGroup?.invoke(chat) } }, { number -> closer.act { onNumber?.invoke(number) } })
        }
    }
}
