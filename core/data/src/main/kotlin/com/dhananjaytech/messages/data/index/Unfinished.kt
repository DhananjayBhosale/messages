package com.dhananjaytech.messages.data.index

import com.dhananjaytech.messages.data.db.MetaRow
import com.dhananjaytech.messages.data.db.UserDao

/**
 * Whole chats that the user deleted or read while a part of their messages was still missing. The same is done with the
 * rest when it is here, see `RealConversations.finish`. It stands in the database, so the end of the process changes nothing.
 */
class Unfinished(private val user: UserDao) {
    /** The rest = what came into the index after the row [after] and is not newer than [until]. Not [delete] = it is only read. */
    data class Chat(val id: String, val delete: Boolean, val until: Long, val after: Long)

    suspend fun all(): List<Chat> = user.meta(KEY)?.lines().orEmpty().map { line -> line.split(' ', limit = 4).let { (what, until, after, id) -> Chat(id, what == DELETE, until.toLong(), after.toLong()) } }

    /** Call inside [Indexer.change]. */
    suspend fun add(chats: List<Chat>) = write(all().filterNot { old -> chats.any { it.id == old.id && it.delete == old.delete } } + chats)

    /** Call inside [Indexer.change]. */
    suspend fun drop(which: (Chat) -> Boolean) { val old = all(); if (old.any(which)) write(old.filterNot(which)) }

    private suspend fun write(chats: List<Chat>) {
        if (chats.isEmpty()) user.removeMeta(KEY) else user.put(MetaRow(KEY, chats.joinToString("\n") { "${if (it.delete) DELETE else "read"} ${it.until} ${it.after} ${it.id}" }))
    }

    companion object {
        const val KEY = "unfinished"
        private const val DELETE = "delete"
    }
}
