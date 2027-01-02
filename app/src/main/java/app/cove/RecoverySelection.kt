package app.cove

/** Suggest one copy per missing content identity. Always preserve the user's explicit choices. */
internal data class RecoverySelection(
    val requested: Int, val noChecksum: Int, val absent: Int, val candidates: List<SnapshotChoice>
) {
    fun additions(selected: Collection<SnapshotChoice>): List<SnapshotChoice> {
        val chosen = selected.mapTo(hashSetOf()) { it.sha to it.size }
        return candidates.filterNot { (it.sha to it.size) in chosen }
    }
}

internal fun recoverySelection(rows: List<SnapshotChoice>, library: List<LibraryEntry>): RecoverySelection {
    val damaged = library.filter { it.health == "Missing" || it.health == "Changed" }
    return reportSelection(rows,damaged.map { ReportItem(it.name,it.size,it.sha256) })
}

internal fun reportSelection(rows: List<SnapshotChoice>, items: List<ReportItem>): RecoverySelection {
    val targets = items.filter { it.sha.isNotBlank() }.groupBy { it.sha to it.size }
    val names = targets.mapValues { (_, group) -> group.mapTo(hashSetOf()) { it.name } }
    val best = linkedMapOf<Pair<String,Long>,SnapshotChoice>()
    for (item in rows) {
        val key = item.sha to item.size
        val wanted = names[key] ?: continue
        val previous = best[key]
        if (previous == null || (item.name in wanted && previous.name !in wanted)) best[key] = item
    }
    val absent = targets.entries.sumOf { (key, group) -> if (key in best) 0 else group.size }
    return RecoverySelection(items.size,items.count { it.sha.isBlank() },absent,
        best.values.sortedBy { it.position })
}
