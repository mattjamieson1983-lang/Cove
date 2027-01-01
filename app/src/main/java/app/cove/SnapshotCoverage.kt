package app.cove

import java.io.InterruptedIOException

internal enum class CopyState {
    LISTED, UNKNOWN_SIZE, MISSING, WRONG_SIZE
}

internal enum class CoverageStatus(val label: String, val advice: String) {
    MISSING("Backup file missing", "Choose another snapshot or create a new backup."),
    WRONG_SIZE("Backup size changed", "Verify this snapshot before relying on it."),
    ABSENT("No match", "Look in another snapshot or back up this file."),
    NO_HASH("No checksum", "Use Verify all in Library to record a checksum."),
    UNKNOWN_SIZE("Size unknown", "The provider lists the copy. Verify the snapshot to check it."),
    REPAIR("Repair candidate", "Use Repair from snapshot to recover the recorded version."),
    ACCESS("Check access", "Reconnect the original folder or restore a separate copy."),
    MATCH("Match listed", "The backup file has the expected size.")
}

internal data class CoverageRow(val entry: LibraryEntry, val status: CoverageStatus)
internal class SnapshotCoverage(val snapshot: String, val rows: List<CoverageRow>, val onlyInSnapshot: Int) {
    val matches = rows.count {
        it.status == CoverageStatus.MATCH || it.status == CoverageStatus.REPAIR || it.status == CoverageStatus.ACCESS
    }
    val candidates = rows.count { it.status == CoverageStatus.REPAIR }
    val attention = rows.count { it.status != CoverageStatus.MATCH }
    val gaps = rows.size - matches
}

internal fun snapshotCoverage(name: String, library: List<LibraryEntry>,
    copies: Map<Pair<String,Long>,CopyState>, active: () -> Boolean): SnapshotCoverage {
    val unmatched = copies.keys.toMutableSet()
    val rows = library.map { entry ->
        if (!active()) throw InterruptedIOException()
        val key = entry.sha256 to entry.size
        unmatched.remove(key)
        val status = when (copies[key]) {
            null -> if (entry.sha256.isBlank()) CoverageStatus.NO_HASH else CoverageStatus.ABSENT
            CopyState.MISSING -> CoverageStatus.MISSING
            CopyState.WRONG_SIZE -> CoverageStatus.WRONG_SIZE
            CopyState.UNKNOWN_SIZE -> CoverageStatus.UNKNOWN_SIZE
            CopyState.LISTED -> when (entry.health) {
                "Missing", "Changed" -> CoverageStatus.REPAIR
                "Unavailable" -> CoverageStatus.ACCESS
                else -> CoverageStatus.MATCH
            }
        }
        CoverageRow(entry,status)
    }
    return SnapshotCoverage(name, rows.sortedBy { it.status },unmatched.size)
}
