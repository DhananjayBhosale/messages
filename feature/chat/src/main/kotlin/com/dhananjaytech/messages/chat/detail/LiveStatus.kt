package com.dhananjaytech.messages.chat.detail

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.dhananjaytech.messages.chat.R
import com.dhananjaytech.messages.chat.talk.SmsSheet
import com.dhananjaytech.messages.chat.text.LocalTimeText
import com.dhananjaytech.messages.chat.text.webPage
import com.dhananjaytech.messages.design.component.AppButton
import com.dhananjaytech.messages.design.component.AppText
import com.dhananjaytech.messages.design.component.ButtonKind
import com.dhananjaytech.messages.design.component.ref
import com.dhananjaytech.messages.design.icon.LineIcons
import com.dhananjaytech.messages.design.theme.AppTheme
import com.dhananjaytech.messages.intel.Detail
import com.dhananjaytech.messages.model.AppGraph
import com.dhananjaytech.messages.model.Asked
import com.dhananjaytech.messages.model.DeliveryState
import com.dhananjaytech.messages.model.Rail
import com.dhananjaytech.messages.model.SendRequest
import com.dhananjaytech.messages.model.SimId

/** The railway's own page for a PNR. It asks for the number and for a picture's letters, so the number goes only into the clipboard. */
internal val PnrPage = webPage("https://www.indianrail.gov.in/enquiry/PNR/PnrEnquiry.html?locale=en")

/** Where a train is now. Nothing about the ticket is put in the address. */
internal val TrainPage = webPage("https://enquiry.indianrail.gov.in/mntes/")

private const val DAY = 24 * 3_600_000L
/** Trains are booked at most this long before they leave. */
private const val BOOKABLE = 120 * DAY

/** Off or over: there is nothing to ask about any more. [came] = when the message came. */
internal fun Detail.Trip.isPast(now: Long, came: Long): Boolean = now > (arrivesAt ?: departsAt?.plus(DAY) ?: (came + BOOKABLE))

internal suspend fun AppGraph.askRail(pnr: String, sim: SimId) {
    composer.send(SendRequest(conversations.findOrCreate(listOf(Rail.NUMBER)), Rail.question(pnr), sim, fromDraft = false, unsigned = true, only = Rail.NUMBER))
}

/** Shows exactly what goes to whom, before the user sends it. The other way is the railway's page. */
@Composable
internal fun AskSheet(ui: DetailUi, pnr: String, onSend: (SimId) -> Unit, onDismiss: () -> Unit) {
    val colors = AppTheme.colors
    SmsSheet(ui.graph, stringResource(R.string.chat_live_status), ui.message.simId, true, onSend, onDismiss, below = { closer ->
        AppButton(PnrPage.host!!, { closer.close { ui.copy(pnr, false); ui.show(DetailOver.Link(PnrPage, false)) } }, Modifier.fillMaxWidth().padding(top = 10.dp), ButtonKind.Quiet, LineIcons.OpenExternal)
    }) {
        AppText(stringResource(R.string.chat_sms_to, Rail.NUMBER), style = AppTheme.type.value, color = colors.inkSoft)
        AppText(Rail.question(pnr), Modifier.padding(top = 2.dp), AppTheme.type.figureSmall)
        AppText(stringResource(R.string.chat_sms_may_cost), Modifier.padding(top = 10.dp), AppTheme.type.bodyMedium, colors.warn)
    }
}

/** What became of the question. Null when the ticket itself shows the answer: its status is not older ([known]). */
@Composable
internal fun askedFact(ui: DetailUi, asked: Asked, known: Long): Fact? {
    val time = LocalTimeText.current
    val question = asked.question
    val answer = asked.answer
    fun at(at: Long) = time.nearTime(at, time.date(ui.today))
    return when {
        answer != null && known >= answer.at -> null
        // It could not be read with certainty: the message says it better.
        answer != null -> Fact(LineIcons.Message.ref, ui.tint, stringResource(R.string.chat_answer_came), at(answer.at)) { ui.nav.openChat(answer.conversationId, answer.id) }
        question.state == DeliveryState.FAILED -> Fact(LineIcons.Alert.ref, AppTheme.colors.error, stringResource(R.string.chat_not_sent)) { ui.nav.openChat(question.conversationId, question.id) }
        else -> Fact(LineIcons.Clock.ref, ui.tint, stringResource(R.string.chat_asked), at(question.at)) { ui.nav.openChat(question.conversationId, question.id) }
    }
}
