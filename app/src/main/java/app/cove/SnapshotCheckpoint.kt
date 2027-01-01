package app.cove

import android.content.SharedPreferences

/** Only a full-library save may advance the default used for unattended repair.
 * Keep the last manual selection visible when returning to the browser. */
internal fun SharedPreferences.recordSnapshot(key: String, result: SnapshotResult, wholeLibrary: Boolean) {
    commitChecked {
        if (wholeLibrary) putString(key,result.name)
        putString("$key-latest",result.name)
        putString("lastSummary","${result.uploaded} uploaded · ${result.reused} reused")
    }
}

internal fun SharedPreferences.latestSnapshot(key: String): String =
    getString("$key-latest",null) ?: getString(key,null).orEmpty()

internal const val SCHEDULED_SNAPSHOT = "dailySnapshot"

internal fun SharedPreferences.dailySnapshotUnchanged(signature: String, previous: String?): Boolean =
    previous != null && getString(SCHEDULED_SNAPSHOT,null) == previous && getString("signature",null) == signature
