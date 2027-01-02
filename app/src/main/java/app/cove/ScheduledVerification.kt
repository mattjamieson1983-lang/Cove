package app.cove

import android.content.SharedPreferences
import java.io.InterruptedIOException

internal const val DAILY_MEDIA_ENABLED = "dailyMediaEnabled"
internal const val MEDIA_CURSOR = "verifiedMediaCursor"

internal data class BatchCheck(val count: Int, val position: Int, val total: Int) {
    fun message(): String {
        val checked = if (count == 1) "Checked 1 media ZIP." else "Checked $count media ZIPs."
        return when {
            total == 0 -> "No snapshot media to verify."
            position == total -> "$checked Reached the end of this snapshot."
            else -> "$checked Position $position of $total."
        }
    }
}

/** Cursor names are random Cove media IDs. Never persist file names, URLs or a passphrase here. */
internal fun SharedPreferences.checkBackupMedia(vault: IncrementalBackup, name: String,
    active: () -> Boolean): String {
    if (!active()) throw InterruptedIOException()
    val previous = getString(MEDIA_CURSOR,null)?.takeIf(blobName::matches)
    try {
        val result = VerificationHistory.track(this,CheckKind.BATCH,active,
            { start, batch: BatchCheck ->
                start.copy(result=CheckResult.PASSED,checked=batch.count,total=batch.total)
            }) {
            val batch = vault.verifyBatch(name,previous) { next ->
                if (!active()) throw InterruptedIOException()
                commitChecked {
                    if (next == null) remove(MEDIA_CURSOR) else putString(MEDIA_CURSOR,next)
                }
            }
            if (!active()) throw InterruptedIOException()
            batch
        }
        return result.message()
    } catch (cancelled: InterruptedIOException) {
        throw cancelled
    } catch (_: Exception) {
        if (!active()) throw InterruptedIOException()
        throw BackupIssue("The scheduled media check stopped. Check folder access and verify the snapshot. Retry to resume.")
    }
}
