package dev.nox.local

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

internal object TaskRecoveryPolicy {
    fun interruptedState(pendingMutation: Boolean) = if (pendingMutation) "uncertain" else "interrupted"

    fun canVerifySavedLaunch(state: String, pendingMutation: Boolean, packageName: String?): Boolean =
        state == "interrupted" && !pendingMutation && !packageName.isNullOrBlank()

    fun canResume(state: String, pendingMutation: Boolean, observedMutation: Boolean,
                  calculatorPrefix: Int? = null): Boolean =
        state == "interrupted" && !pendingMutation &&
            (!observedMutation || calculatorPrefix != null && calculatorPrefix in 2..25)
}

/** App-private recovery evidence. No screen text, coordinates, grants or retryable actions are stored. */
internal class TaskJournal(context: Context) : SQLiteOpenHelper(context, "nox_tasks.db", null, 2) {
    data class Entry(
        val id: Long,
        val title: String,
        val detail: String,
        val state: String,
        val pendingMutation: Boolean,
        val observedMutation: Boolean,
        val observedLaunch: String?,
        val calculatorPrefix: Int?
    )
    data class Resume(val request: String, val forceAgent: Boolean, val preferCloud: Boolean,
                      val calculatorPrefix: Int?)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE tasks (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                chat_id TEXT NOT NULL,
                request TEXT NOT NULL,
                force_agent INTEGER NOT NULL,
                prefer_cloud INTEGER NOT NULL,
                title TEXT NOT NULL,
                detail TEXT NOT NULL,
                state TEXT NOT NULL,
                pending_mutation INTEGER NOT NULL DEFAULT 0,
                observed_mutation INTEGER NOT NULL DEFAULT 0,
                observed_launch TEXT,
                calculator_prefix INTEGER
            )""".trimIndent()
        )
        db.execSQL("CREATE INDEX task_chat ON tasks(chat_id, id)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        check(oldVersion == 1 && newVersion == 2) { "Unsupported task journal migration" }
        db.execSQL("ALTER TABLE tasks ADD COLUMN calculator_prefix INTEGER")
    }

    fun start(chatId: String, request: String, forceAgent: Boolean, preferCloud: Boolean): Long {
        require(chatId.isNotBlank())
        require(request.isNotBlank() && request.length <= 2000)
        val db = writableDatabase
        db.beginTransaction()
        try {
            val id = db.insertOrThrow("tasks", null, ContentValues().apply {
                put("chat_id", chatId)
                put("request", request)
                put("force_agent", if (forceAgent) 1 else 0)
                put("prefer_cloud", if (preferCloud) 1 else 0)
                put("title", request.take(120))
                put("detail", "")
                put("state", "running")
            })
            db.execSQL(
                "DELETE FROM tasks WHERE state != 'running' AND id NOT IN (SELECT id FROM tasks ORDER BY id DESC LIMIT 80)"
            )
            db.setTransactionSuccessful()
            return id
        } finally {
            db.endTransaction()
        }
    }

    fun beforeMutation(id: Long) {
        val written = writableDatabase.update(
            "tasks", ContentValues().apply {
                put("pending_mutation", 1)
                putNull("observed_launch")
            }, "id=? AND state='running' AND pending_mutation=0", arrayOf(id.toString())
        )
        if (written != 1)
            throw AgentDenied("Результат предыдущего действия не подтверждён. Проверь экран.")
    }

    fun resolveMutation(id: Long, observedEffect: Boolean, observedLaunch: String? = null,
                        calculatorPrefix: Int? = null) {
        check(updateRunning(id, ContentValues().apply {
            put("pending_mutation", 0)
            if (observedEffect) put("observed_mutation", 1)
            put("observed_launch", observedLaunch)
            if (observedEffect) put("calculator_prefix", calculatorPrefix)
        })) { "Task is no longer active" }
    }

    fun finish(id: Long, detail: String, state: String) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val pending = db.rawQuery("SELECT pending_mutation FROM tasks WHERE id=? AND state='running'",
                arrayOf(id.toString())).use { if (it.moveToFirst()) it.getInt(0) != 0 else return }
            updateRunning(id, ContentValues().apply {
                put("detail", if (pending) "Действие могло выполниться. Проверь экран перед новым запросом."
                    else detail.take(400))
                put("state", if (pending) "uncertain" else state)
            })
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun updateRunning(id: Long, values: ContentValues): Boolean =
        writableDatabase.update("tasks", values, "id=? AND state='running'", arrayOf(id.toString())) == 1

    fun restore() {
        writableDatabase.execSQL(
            """UPDATE tasks SET
                state=CASE pending_mutation WHEN 0 THEN '${TaskRecoveryPolicy.interruptedState(false)}'
                    ELSE '${TaskRecoveryPolicy.interruptedState(true)}' END,
                detail=CASE pending_mutation WHEN 0 THEN 'Сеанс задачи завершился. Проверь результат на экране.'
                    ELSE 'Действие могло выполниться. Проверь экран перед новым запросом.' END
                WHERE state='running'""".trimIndent()
        )
    }

    fun entries(chatId: String): List<Entry> = readableDatabase.rawQuery(
        """SELECT id,title,detail,state,pending_mutation,observed_mutation,observed_launch,calculator_prefix
            FROM tasks WHERE chat_id=? ORDER BY id DESC LIMIT 30""".trimIndent(),
        arrayOf(chatId)
    ).use { rows ->
        buildList {
            while (rows.moveToNext())
                add(Entry(rows.getLong(0), rows.getString(1), rows.getString(2), rows.getString(3),
                    rows.getInt(4) != 0, rows.getInt(5) != 0, rows.getString(6),
                    if (rows.isNull(7)) null else rows.getInt(7)))
        }.asReversed()
    }

    fun verifyRecoveredLaunch(id: Long, pkg: String): Boolean = writableDatabase.update(
        "tasks", ContentValues().apply {
            put("state", "verified")
            put("detail", "После восстановления приложение подтверждено свежим наблюдением.")
            putNull("observed_launch")
        }, "id=? AND state='interrupted' AND pending_mutation=0 AND observed_launch=?",
        arrayOf(id.toString(), pkg)
    ) == 1

    fun reopen(id: Long, chatId: String): Resume? {
        val db = writableDatabase
        val scope = "id=? AND chat_id=? AND state='interrupted' AND pending_mutation=0 AND " +
            "(observed_mutation=0 OR calculator_prefix BETWEEN 2 AND 25)"
        val args = arrayOf(id.toString(), chatId)
        db.beginTransaction()
        try {
            val resume = db.rawQuery("SELECT request,force_agent,prefer_cloud,calculator_prefix FROM tasks WHERE $scope", args)
                .use { if (it.moveToFirst()) Resume(it.getString(0), it.getInt(1) != 0, it.getInt(2) != 0,
                    if (it.isNull(3)) null else it.getInt(3)) else return null }
            if (db.update("tasks", ContentValues().apply {
                put("state", "running")
                put("detail", "")
            }, scope, args) != 1) return null
            db.setTransactionSuccessful()
            return resume
        } finally {
            db.endTransaction()
        }
    }

    fun clear(chatId: String) {
        writableDatabase.delete("tasks", "chat_id=?", arrayOf(chatId))
    }
}
