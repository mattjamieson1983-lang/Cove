package app.cove

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase

internal data class FileCheck(
    val result: String, val first: Long, val latest: Long, val count: Long,
    val observedSize: Long?, val observedSha: String?
)

internal const val CHECK_HISTORY_LIMIT = 20

internal fun SQLiteDatabase.createCheckHistory() {
    execSQL("""CREATE TABLE file_checks(
        id INTEGER PRIMARY KEY,
        entry INTEGER NOT NULL REFERENCES library(id) ON DELETE CASCADE,
        result TEXT NOT NULL, first_time INTEGER NOT NULL, last_time INTEGER NOT NULL,
        repeats INTEGER NOT NULL DEFAULT 1, observed_size INTEGER, observed_sha TEXT)""")
    execSQL("CREATE INDEX checks_for_entry ON file_checks(entry,id DESC)")
    // Older versions only stored the latest result. Preserve its date without inventing observations.
    execSQL("""INSERT INTO file_checks(entry,result,first_time,last_time)
        SELECT id,health,checked,checked FROM library
        WHERE checked>0 AND health IN ('Verified','Changed','Missing','Unavailable')""")
}

internal fun SQLiteDatabase.checkHistory(entry: Long): List<FileCheck> =
    rawQuery("""SELECT result,first_time,last_time,repeats,observed_size,observed_sha
        FROM file_checks WHERE entry=? ORDER BY id DESC LIMIT $CHECK_HISTORY_LIMIT""",
        arrayOf(entry.toString())).use { cursor ->
        buildList {
            while (cursor.moveToNext()) add(FileCheck(cursor.getString(0), cursor.getLong(1),
                cursor.getLong(2), cursor.getLong(3), if (cursor.isNull(4)) null else cursor.getLong(4),
                cursor.getString(5)))
        }
    }

/** Record checks in the same transaction as the library update. Consecutive identical
 * observations share a row. Store the observed digest only for changed contents. */
internal fun SQLiteDatabase.recordCheck(entry: Long, result: String, time: Long,
    observed: Pair<String, Long>? = null) {
    check(inTransaction())
    val diff = if (result == "Changed") observed else null
    val previous = rawQuery("""SELECT id,result,observed_size,observed_sha FROM file_checks
        WHERE entry=? ORDER BY id DESC LIMIT 1""", arrayOf(entry.toString())).use { cursor ->
        if (cursor.moveToFirst() && result == cursor.getString(1) &&
            (if (cursor.isNull(3)) null else cursor.getString(3)) == diff?.first &&
            (if (cursor.isNull(2)) null else cursor.getLong(2)) == diff?.second) cursor.getLong(0)
        else null
    }
    if (previous != null) {
        execSQL("UPDATE file_checks SET last_time=?,repeats=repeats+1 WHERE id=?",arrayOf(time,previous))
        return
    }
    insertOrThrow("file_checks",null,ContentValues().apply {
        put("entry",entry)
        put("result",result)
        put("first_time",time)
        put("last_time",time)
        diff?.let {
            put("observed_sha",it.first)
            put("observed_size",it.second)
        }
    })
    execSQL("""DELETE FROM file_checks WHERE entry=? AND id <=
        (SELECT id FROM file_checks WHERE entry=? ORDER BY id DESC LIMIT 1 OFFSET $CHECK_HISTORY_LIMIT)""",
        arrayOf(entry,entry))
}
