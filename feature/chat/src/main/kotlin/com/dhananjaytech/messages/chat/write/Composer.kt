package com.dhananjaytech.messages.chat.write

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.dhananjaytech.messages.model.AppGraph
import com.dhananjaytech.messages.model.Attachment
import com.dhananjaytech.messages.model.Draft
import com.dhananjaytech.messages.model.Sim
import com.dhananjaytech.messages.model.SimId

/** The message that is being written: text, files, SIM and a chosen time. */
@Stable
internal class Composer(text: String = "") {
    val box = TextFieldState(text)
    val files = mutableStateListOf<Attachment>()

    /** The SIM the user tapped. Null = the SIM of the user's rules. */
    var pickedSim by mutableStateOf<SimId?>(null)

    /** Null = send now. */
    var sendAt by mutableStateOf<Long?>(null)

    /** Grows with each send, for the arrow that flies off. */
    var sends by mutableIntStateOf(0)

    /** What did not fit on the phone at "send". */
    private var unsent by mutableStateOf<Pair<String, List<Attachment>>?>(null)

    /** True from a send that failed because the phone is full until the user changes the message or sends it. */
    val phoneFull: Boolean get() = unsent.let { it != null && box.text.contentEquals(it.first) && files.toList() == it.second }

    fun didNotFit() {
        unsent = text to files.toList()
    }

    val text: String get() = box.text.toString()
    val hasContent: Boolean get() = box.text.isNotBlank() || files.isNotEmpty()

    fun set(text: String) = box.setTextAndPlaceCursorAtEnd(text)

    /** Adds a ready reply or a returned message without losing what is already written. */
    fun put(added: String) = set(if (box.text.isBlank()) added else text.trimEnd() + " " + added)

    fun draft(): Draft? = if (!hasContent) null else Draft(text, files.toList(), pickedSim)

    /** Puts a draft that came from outside (Undo, Cancel) before anything typed since. */
    fun take(draft: Draft) {
        val typed = text
        set(if (typed.isBlank() || typed == draft.body) draft.body else draft.body + "\n" + typed)
        draft.attachments.forEach { if (it !in files) files += it }
        if (pickedSim == null) pickedSim = draft.simId
    }

    fun clear() {
        unsent = null
        set("")
        files.clear()
        sendAt = null
    }

    /** The SIM that Send will use, or null when the user must choose. */
    fun sim(rule: Sim?, sims: List<Sim>): Sim? =
        sims.firstOrNull { it.id == pickedSim } ?: rule?.let { r -> sims.firstOrNull { it.id == r.id } } ?: sims.singleOrNull()
}

/** Changes the app's rule for a message to several people. */
internal suspend fun AppGraph.swapGroupMms() = settings.update { it.copy(sending = it.sending.copy(groupAsMms = !it.sending.groupAsMms)) }
