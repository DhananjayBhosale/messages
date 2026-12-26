package com.dhananjaytech.messages.chat.common

import com.dhananjaytech.messages.model.AppGraph
import com.dhananjaytech.messages.model.Attachment
import com.dhananjaytech.messages.model.ConversationId
import com.dhananjaytech.messages.model.Draft
import com.dhananjaytech.messages.model.Message
import com.dhananjaytech.messages.model.unsigned
import kotlinx.coroutines.flow.first

/** The words and files of these messages, oldest first, as one draft. The user's own come without [signature]: the new message gets it again. */
internal fun List<Message>.forwarded(signature: String): Draft = Draft(
    sortedBy { it.at }.map { if (it.outgoing) it.body.unsigned(signature) else it.body }.filter { it.isNotBlank() }.joinToString("\n"),
    flatMap { it.parts }.filter { !it.mime.startsWith("text/plain") && !it.mime.contains("smil") }.map { Attachment(it.uri, it.mime, it.name, it.sizeBytes) },
)

/** Puts [added] under what is already written in a chat. Nothing is sent. */
internal suspend fun AppGraph.addToDraft(chat: ConversationId, added: Draft) {
    val old = composer.draft(chat).first()
    val body = listOfNotNull(old?.body, added.body).filter { it.isNotBlank() }.joinToString("\n")
    composer.saveDraft(chat, Draft(body, old?.attachments.orEmpty() + added.attachments, old?.simId))
}
