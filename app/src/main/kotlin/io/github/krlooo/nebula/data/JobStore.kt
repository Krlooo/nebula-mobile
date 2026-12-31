package io.github.krlooo.nebula.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import io.github.krlooo.nebula.net.Provider
import io.github.krlooo.nebula.provider.SourceRef

enum class JobState { QUEUED, TRANSFERRING, AWAITING_RECEIPT, UNCERTAIN, PAUSED, FAILED, CANCELLED, RECEIVED }

/** Why a job is where it is. Holds every Failure and BlockReason name, plus the stops of the engine. */
enum class Reason {
    NETWORK, ENDPOINT_REJECTED, REDIRECT_REJECTED, RATE_LIMITED, CREDENTIAL_REJECTED, PROVIDER_ERROR, BAD_RESPONSE,
    RESPONSE_TOO_LARGE, UNSUPPORTED_SOURCE, SOURCE_FAILED, SOURCE_TIMEOUT, SIZE_CHANGED, TRUNCATED, OVERRUN,
    DESTINATION_REJECTED, RECEIPT_MISSING, RECEIPT_INVALID,
    NO_NETWORK, UNKNOWN_NETWORK, BATTERY_LOW, THERMAL,
    NETWORK_CHANGED, FOREGROUND_LEFT, USER_STOP, USER_CANCEL, PROCESS_DEATH, INTERNAL,
}

data class Job(
    val id: String,
    val provider: Provider,
    val name: String,
    val size: Long,
    val state: JobState,
    val reason: Reason?,
    val bytesDown: Long,
    val bytesUp: Long,
    val attempt: Int,
    /** True if a queued job waits for a tap instead of starting on its own. */
    val held: Boolean = false,
) {
    override fun toString() = "Job($state, $reason)"
}

/** Whether a QUEUED job may start without a tap. */
private const val AUTO = 0
private const val HELD_BY_STOP = 1
private const val NEEDS_REVIEW = 2

/**
 * The queue. Every change is one SQL statement conditioned on the state it replaces.
 * [target] and [receipt] only ever receive Vault ciphertext.
 */
class JobStore(context: Context, name: String) : SQLiteOpenHelper(context, name, null, 1) {
    override fun onCreate(db: SQLiteDatabase) = db.execSQL(
        """CREATE TABLE jobs (
            id TEXT PRIMARY KEY, source TEXT NOT NULL, name TEXT NOT NULL, size INTEGER NOT NULL,
            state TEXT NOT NULL, reason TEXT, bytes_down INTEGER NOT NULL DEFAULT 0, bytes_up INTEGER NOT NULL DEFAULT 0,
            attempt INTEGER NOT NULL DEFAULT 0, held INTEGER NOT NULL DEFAULT $AUTO, target TEXT, receipt TEXT,
            nebula TEXT NOT NULL DEFAULT 'NOT_REQUESTED')""",
    )

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    /** False if the id already exists. */
    fun insert(id: String, source: SourceRef, name: String, size: Long): Boolean {
        val values = ContentValues().apply {
            put("id", id)
            put("source", source.encode())
            put("name", name)
            put("size", size)
            put("state", JobState.QUEUED.name)
        }
        return writableDatabase.insertWithOnConflict("jobs", null, values, SQLiteDatabase.CONFLICT_IGNORE) != -1L
    }

    fun all(): List<Job> = query("1 ORDER BY rowid") { it.job() }

    fun find(id: String): Job? = query("id = ?", id) { it.job() }.singleOrNull()

    fun source(id: String): SourceRef? = text(id, "source")?.let(SourceRef::decode)

    fun target(id: String): String? = text(id, "target")

    fun receipt(id: String): String? = text(id, "receipt")

    /** Ids that may start on their own, oldest first. */
    fun waiting(): List<String> =
        query("state = ? AND held = $AUTO ORDER BY rowid", JobState.QUEUED.name) { it.getString(it.getColumnIndexOrThrow("id")) }

    /** The only way into TRANSFERRING: never while another job is active. */
    fun claim(id: String): Boolean = writableDatabase.compileStatement(
        """UPDATE jobs SET state = 'TRANSFERRING', attempt = attempt + 1, reason = NULL, bytes_down = 0, bytes_up = 0,
            held = $AUTO, target = NULL, receipt = NULL
            WHERE id = ? AND state IN ('QUEUED', 'PAUSED', 'FAILED')
            AND NOT EXISTS (SELECT 1 FROM jobs WHERE state IN ('TRANSFERRING', 'AWAITING_RECEIPT'))""",
    ).use {
        it.bindString(1, id)
        it.executeUpdateDelete() == 1
    }

    /** Compare-and-set; a null [reason], [down], [up], [target] or [receipt] keeps the stored value. */
    fun move(
        id: String,
        from: JobState,
        to: JobState,
        reason: Reason? = null,
        down: Long? = null,
        up: Long? = null,
        target: String? = null,
        receipt: String? = null,
    ): Boolean = update(id, listOf(from), ContentValues().apply {
        put("state", to.name)
        reason?.let { put("reason", it.name) }
        down?.let { put("bytes_down", it) }
        up?.let { put("bytes_up", it) }
        target?.let { put("target", it) }
        receipt?.let { put("receipt", it) }
        if (to == JobState.RECEIVED) putNull("reason")
    })

    /** UNCERTAIN back to QUEUED, forgetting the old upload. It waits for a new review. */
    fun requeue(id: String): Boolean = update(id, listOf(JobState.UNCERTAIN), ContentValues().apply {
        put("state", JobState.QUEUED.name)
        put("held", NEEDS_REVIEW)
        put("bytes_down", 0)
        put("bytes_up", 0)
        putNull("reason")
        putNull("target")
    })

    /** A user stop holds everything queued; the next confirmation releases it. */
    fun hold(held: Boolean) {
        val (from, to) = if (held) AUTO to HELD_BY_STOP else HELD_BY_STOP to AUTO
        writableDatabase.execSQL("UPDATE jobs SET held = $to WHERE held = $from AND state = 'QUEUED'")
    }

    /** Deletes a finished job with its encrypted fields. */
    fun delete(id: String): Boolean = writableDatabase.delete(
        "jobs",
        "id = ? AND state IN ('RECEIVED', 'FAILED', 'CANCELLED')",
        arrayOf(id),
    ) == 1

    /** For a new process: nothing can still be running. */
    fun recover() {
        val reason = Reason.PROCESS_DEATH
        for (job in all()) {
            when (job.state) {
                JobState.TRANSFERRING -> move(job.id, job.state, JobState.PAUSED, reason)
                JobState.AWAITING_RECEIPT -> move(job.id, job.state, JobState.UNCERTAIN, reason)
                else -> Unit
            }
        }
    }

    /** Compare-and-set from any of [from]. */
    private fun update(id: String, from: List<JobState>, values: ContentValues): Boolean = writableDatabase.update(
        "jobs",
        values,
        "id = ? AND state IN (${from.joinToString { "'${it.name}'" }})",
        arrayOf(id),
    ) == 1

    /** QUEUED or PAUSED to CANCELLED. */
    fun cancelIdle(id: String): Boolean = update(id, listOf(JobState.QUEUED, JobState.PAUSED), ContentValues().apply {
        put("state", JobState.CANCELLED.name)
        put("reason", Reason.USER_CANCEL.name)
    })

    private fun text(id: String, column: String): String? =
        query("id = ?", id) { it.getString(it.getColumnIndexOrThrow(column)) }.singleOrNull()

    private fun <T> query(where: String, vararg args: String, row: (Cursor) -> T): List<T> =
        readableDatabase.rawQuery("SELECT * FROM jobs WHERE $where", args).use { cursor ->
            buildList { while (cursor.moveToNext()) add(row(cursor)) }
        }

    private fun Cursor.job(): Job {
        fun text(column: String) = getString(getColumnIndexOrThrow(column))
        fun long(column: String) = getLong(getColumnIndexOrThrow(column))
        return Job(
            id = text("id"),
            provider = checkNotNull(SourceRef.decode(text("source"))).provider,
            name = text("name"),
            size = long("size"),
            state = JobState.valueOf(text("state")),
            reason = text("reason")?.let(Reason::valueOf),
            bytesDown = long("bytes_down"),
            bytesUp = long("bytes_up"),
            attempt = long("attempt").toInt(),
            held = long("held") != AUTO.toLong(),
        )
    }
}
