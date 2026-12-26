package com.dhananjaytech.messages.telephony.send

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import com.dhananjaytech.messages.model.ConversationId
import com.dhananjaytech.messages.model.SendError
import com.dhananjaytech.messages.telephony.Store
import com.dhananjaytech.messages.telephony.StoredRef
import com.dhananjaytech.messages.telephony.db.TelephonyDb
import com.dhananjaytech.messages.telephony.db.atomic
import com.dhananjaytech.messages.telephony.db.change
import com.dhananjaytech.messages.telephony.db.flag
import com.dhananjaytech.messages.telephony.db.int
import com.dhananjaytech.messages.telephony.db.long
import com.dhananjaytech.messages.telephony.db.longOrNull
import com.dhananjaytech.messages.telephony.db.rows
import com.dhananjaytech.messages.telephony.db.text

/** The outbox on disk. Every step that decides "send or not" is one atomic change here. */
class OutboxTable(private val helper: TelephonyDb, private val now: () -> Long, private val bootCount: () -> Int) {
    private val db get() = helper.writableDatabase

    /** The new item, or the item that this operation already made. [targets] = one entry for each separate message. */
    fun add(message: Outgoing, phase: Phase, sendAt: Long?, targets: List<String>, file: String?): Pair<OutboxItem, Boolean> = db.atomic {
        message.operation?.let { operation ->
            rows("SELECT id FROM outbox WHERE operation=?", operation) { it.getLong(0) }.firstOrNull()?.let { return@atomic item(it)!! to false }
        }
        val createdAt = freeTime()
        change(
            """INSERT INTO outbox(operation, conversation, phase, kind, recipients, body, sub, scheduled, send_at, created_at, report, file)
            VALUES(?,?,?,?,?,?,?,?,?,?,?,?)""",
            message.operation, message.conversationId?.value, phase, if (message.asMms) Store.MMS else Store.SMS, message.recipients.joinToString("\n"),
            message.body, message.sub, phase == Phase.SCHEDULED, sendAt, createdAt, message.report, file,
        )
        val id = rows("SELECT last_insert_rowid()") { it.getLong(0) }.first()
        targets.forEachIndexed { i, address ->
            change("INSERT INTO target(outbox, position, address, state, due_at) VALUES(?,?,?,'PENDING',?)", id, i, address, sendAt ?: now())
        }
        if (message.draft != null && message.conversationId != null) note(Drafts.SENT + id, Drafts.write(message.conversationId, message.draft))
        item(id)!! to true
    }

    fun item(id: Long): OutboxItem? = items("id=?", id).firstOrNull()

    fun item(ref: StoredRef): OutboxItem? =
        if (ref.store == Store.OUTBOX) item(ref.id) else items("kind=? AND store_id=? ORDER BY id DESC LIMIT 1", ref.store, ref.id).firstOrNull()

    fun waiting(): List<OutboxItem> = items("phase IN ('HELD','SCHEDULED') ORDER BY send_at")

    /** Items that never reached Android's store: waiting, and refused before that. */
    fun unsent(): List<OutboxItem> = items("store_id IS NULL ORDER BY COALESCE(send_at, created_at)")

    fun active(): List<OutboxItem> = items("phase='ACTIVE' ORDER BY id")

    /** Every message has a recipient. One without was deleted between the two reads. */
    private fun items(where: String, vararg args: Any): List<OutboxItem> = read(where, *args).filter { it.targets.isNotEmpty() }

    private fun read(where: String, vararg args: Any): List<OutboxItem> = db.rows("SELECT * FROM outbox WHERE $where", *args) { row ->
        val id = row.long("id")
        OutboxItem(
            id = id,
            conversationId = row.text("conversation")?.let(::ConversationId),
            phase = Phase.valueOf(row.text("phase")!!),
            kind = Store.valueOf(row.text("kind")!!),
            recipients = row.text("recipients")!!.split('\n'),
            body = row.text("body")!!,
            sub = row.int("sub"),
            scheduled = row.flag("scheduled"),
            sendAt = row.longOrNull("send_at"),
            createdAt = row.long("created_at"),
            report = row.flag("report"),
            storeId = row.longOrNull("store_id"),
            thread = row.longOrNull("thread"),
            file = row.text("file"),
            targets = db.rows("SELECT * FROM target WHERE outbox=? ORDER BY position", id) { it.target() },
        )
    }

    private fun Cursor.target() = Target(
        position = int("position"), address = text("address")!!, state = TargetState.valueOf(text("state")!!), dueAt = long("due_at"),
        attempt = int("attempt"), retries = int("retries"), claimedAt = long("claimed_at"), boot = int("boot"), handed = flag("handed"),
        sent = text("sent")!!, delivered = text("delivered")!!, error = text("error")?.let(SendError::valueOf),
    )

    /** Ends the waiting. Only one caller can win: the timer, "send now", or [cancel]. */
    fun activate(id: Long): Boolean = db.atomic {
        // The chat shows when it was sent, not when it was written.
        val won = change("UPDATE outbox SET phase='ACTIVE', created_at=? WHERE id=? AND phase IN ('HELD','SCHEDULED')", freeTime(), id) == 1
        if (won) change("UPDATE target SET due_at=MIN(due_at, ?) WHERE outbox=? AND state='PENDING'", now(), id)
        won
    }

    /** A time that no other message of ours has: with it a stored row is found again after a crash. */
    private fun freeTime(): Long {
        var at = now()
        while (db.rows("SELECT 1 FROM outbox WHERE created_at=?", at) { true }.isNotEmpty()) at++
        return at
    }

    /** False = too late, it is already being sent. [back] = its text for the draft, see [Drafts]; it is on disk when the message is gone. */
    fun cancel(id: Long, back: String? = null): Boolean = db.atomic {
        val won = change("DELETE FROM outbox WHERE id=? AND phase IN ('HELD','SCHEDULED')", id) == 1
        if (won && back != null) note(Drafts.BACK + id, back)
        won
    }

    private fun SQLiteDatabase.note(name: String, value: String) = change("INSERT INTO note(name, value) VALUES(?, ?)", name, value)

    fun reschedule(id: Long, sendAt: Long): Boolean = db.atomic {
        val moved = change("UPDATE outbox SET send_at=?, phase='SCHEDULED', scheduled=1 WHERE id=? AND phase IN ('HELD','SCHEDULED')", sendAt, id) == 1
        if (moved) change("UPDATE target SET due_at=? WHERE outbox=?", sendAt, id)
        moved
    }

    fun setStored(id: Long, storeId: Long, thread: Long) = db.change("UPDATE outbox SET store_id=?, thread=? WHERE id=?", storeId, thread, id)

    /**
     * The one step that allows a hand-over to Android. It is on disk before the hand-over, so after a crash the
     * message is never sent again by itself.
     */
    fun claim(id: Long, position: Int, parts: Int): Int? = db.atomic {
        val won = change(
            """UPDATE target SET state='SENDING', attempt=attempt+1, claimed_at=?, boot=?, handed=0, sent=?, delivered=?, error=NULL
            WHERE outbox=? AND position=? AND state='PENDING' AND (SELECT phase FROM outbox WHERE id=?)='ACTIVE'""",
            now(), bootCount(), ".".repeat(parts), ".".repeat(parts), id, position, id,
        ) == 1
        if (won) rows("SELECT attempt FROM target WHERE outbox=? AND position=?", id, position) { it.getInt(0) }.first() else null
    }

    fun restartWaiting(id: Long, position: Int) = db.change("UPDATE target SET claimed_at=? WHERE outbox=? AND position=? AND state='SENDING'", now(), id, position)

    fun handed(id: Long, position: Int) = db.change("UPDATE target SET handed=1 WHERE outbox=? AND position=?", id, position)

    fun fail(id: Long, position: Int, error: SendError) =
        db.change("UPDATE target SET state='FAILED', error=? WHERE outbox=? AND position=? AND state<>'SENT'", error, id, position)

    fun failOpen(id: Long, error: SendError) = db.change("UPDATE target SET state='FAILED', error=? WHERE outbox=? AND state='PENDING'", error, id)

    fun postpone(id: Long, position: Int, dueAt: Long, countRetry: Boolean) = db.change(
        "UPDATE target SET state='PENDING', due_at=?, retries=retries+?, error=NULL WHERE outbox=? AND position=? AND state<>'SENT'",
        dueAt, if (countRetry) 1 else 0, id, position,
    )

    /**
     * Notes the result of one part. Returns the target when this was the last open part, else null.
     * A result of an earlier attempt is dropped.
     */
    fun partSent(id: Long, position: Int, part: Int, attempt: Int, verdict: Verdict): Target? = db.atomic {
        val target = target(id, position)?.takeIf { it.attempt == attempt && it.state != TargetState.SENT && part in it.sent.indices } ?: return@atomic null
        val sent = target.sent.replaceRange(part, part + 1, if (verdict.ok) "S" else if (verdict.safeToRepeat) "R" else "F")
        val finished = '.' !in sent
        if (sent.all { it == 'S' }) {
            change("UPDATE target SET sent=?, state='SENT', error=NULL WHERE outbox=? AND position=?", sent, id, position)
            // Closed as "not sent" long ago: Android's store must still hear the good news.
            change("UPDATE outbox SET phase='ACTIVE' WHERE id=? AND phase='CLOSED'", id)
        } else change("UPDATE target SET sent=?, error=COALESCE(error, ?) WHERE outbox=? AND position=?", sent, verdict.error, id, position)
        if (finished) target(id, position) else null
    }

    /** True when something changed that Android's store must hear about. */
    fun partDelivered(id: Long, position: Int, part: Int, attempt: Int, status: ReportStatus): Boolean = db.atomic {
        if (status == ReportStatus.WAITING) return@atomic false
        val target = target(id, position)?.takeIf { it.attempt == attempt && part in it.delivered.indices } ?: return@atomic false
        val mark = if (status == ReportStatus.DELIVERED) 'S' else 'F'
        if (target.delivered[part] == mark) return@atomic false
        val delivered = target.delivered.replaceRange(part, part + 1, mark.toString())
        change("UPDATE target SET delivered=? WHERE outbox=? AND position=?", delivered, id, position)
        // It is on the other phone, so it was sent, whatever we believed before.
        if (delivered.all { it == 'S' }) change("UPDATE target SET state='SENT', error=NULL WHERE outbox=? AND position=?", id, position)
        change("UPDATE outbox SET phase='ACTIVE' WHERE id=? AND phase='CLOSED'", id)
        true
    }

    private fun target(id: Long, position: Int): Target? = db.rows("SELECT * FROM target WHERE outbox=? AND position=?", id, position) { it.target() }.firstOrNull()

    fun close(id: Long) = db.change("UPDATE outbox SET phase='CLOSED' WHERE id=? AND phase='ACTIVE'", id)

    /** Failed recipients only. The user asked for it, so the quick tries start again. */
    fun reopen(id: Long): Boolean = db.atomic {
        val failed = change("UPDATE target SET state='PENDING', due_at=?, retries=0, error=NULL WHERE outbox=? AND state='FAILED'", now(), id)
        if (failed > 0) change("UPDATE outbox SET phase='ACTIVE', scheduled=0 WHERE id=?", id)
        failed > 0
    }

    /** SMS parts handed to Android since [since]. */
    fun partsSince(since: Long): Int =
        db.rows("SELECT COALESCE(SUM(LENGTH(sent)), 0) FROM target WHERE claimed_at>?", since) { it.getInt(0) }.first()

    fun remove(id: Long) = db.change("DELETE FROM outbox WHERE id=?", id)

    /** Finished messages stay for the delivery report, failed ones longer for a retry. Returns the files still in use. */
    fun purge(): Set<String> = db.atomic {
        change(
            """DELETE FROM outbox WHERE phase='CLOSED' AND created_at<? AND (created_at<? OR
            NOT EXISTS (SELECT 1 FROM target WHERE outbox=outbox.id AND state='FAILED'))""",
            now() - KEEP_SENT, now() - KEEP_FAILED,
        )
        rows("SELECT file FROM outbox WHERE file IS NOT NULL") { it.getString(0) }.toSet()
    }

    private companion object {
        const val KEEP_SENT = 4L * 86_400_000
        const val KEEP_FAILED = 60L * 86_400_000
    }
}
