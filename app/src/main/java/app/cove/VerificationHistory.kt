package app.cove

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

internal enum class CheckKind(val label: String) {
    ZIP("Full ZIP"), SNAPSHOT("Snapshot"), BATCH("Scheduled media check")
}
internal enum class CheckResult(val label: String) {
    UNFINISHED("No completion recorded"), PASSED("Verified"), ISSUES("Needs attention"),
    STOPPED("Stopped"), FAILED("Couldn’t finish")
}
internal data class CheckRecord(val time: Long, val kind: CheckKind, val result: CheckResult,
    val checked: Int = 0, val total: Int = 0)

/** Only counts, timestamps and fixed codes. Diagnostic storage errors must not affect verification. */
internal object VerificationHistory {
    private const val KEY = "backupVerificationHistory"
    private const val LIMIT = 30

    @Synchronized fun read(prefs: SharedPreferences): List<CheckRecord> = try {
        val array = JSONArray(prefs.getString(KEY,null) ?: "[]")
        List(minOf(array.length(),LIMIT)) { i ->
            val item = array.getJSONObject(i)
            CheckRecord(item.getLong("time"),CheckKind.valueOf(item.getString("kind")),
                CheckResult.valueOf(item.getString("result")),item.getInt("checked"),item.getInt("total"))
        }
    } catch (_: Exception) {
        emptyList()
    }

    @Synchronized fun clear(prefs: SharedPreferences): Boolean =
        runCatching { prefs.commitChecked { remove(KEY) } }.isSuccess

    @Synchronized private fun save(prefs: SharedPreferences, record: CheckRecord, replace: Boolean) {
        try {
            val previous = read(prefs)
            if (replace && previous.firstOrNull() != record.copy(result=CheckResult.UNFINISHED,checked=0,total=0)) return
            val next = listOf(record) + if (replace) previous.drop(1) else previous.take(LIMIT-1)
            val array = JSONArray()
            next.forEach {
                array.put(JSONObject().put("time",it.time).put("kind",it.kind.name)
                    .put("result",it.result.name).put("checked",it.checked).put("total",it.total))
            }
            prefs.commitChecked { putString(KEY,array.toString()) }
        } catch (_: Exception) {
            // Do not replace the actual check result with a history error.
        }
    }

    /** BackupJobs serializes these tasks. Keep a start record if Android stops the process. */
    fun <T> track(prefs: SharedPreferences, kind: CheckKind, active: () -> Boolean,
        summarize: (CheckRecord,T) -> CheckRecord, verify: () -> T): T {
        val start = CheckRecord(System.currentTimeMillis(),kind,CheckResult.UNFINISHED)
        save(prefs,start,false)
        try {
            val result = verify()
            save(prefs,summarize(start,result),true)
            return result
        } catch (failure: Exception) {
            save(prefs,start.copy(result=if (active()) CheckResult.FAILED else CheckResult.STOPPED),true)
            throw failure
        }
    }
}
