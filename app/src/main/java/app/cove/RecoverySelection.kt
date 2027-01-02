package app.cove

/** Suggest one copy per missing content identity. Always preserve the user's explicit choices. */
internal data class RecoverySelection(
    val damaged: Int, val noChecksum: Int, val absent: Int, val candidates: List<SnapshotChoice>
) {
    fun additions(selected: Collection<SnapshotChoice>): List<SnapshotChoice> {
        val chosen = selected.mapTo(hashSetOf()) { it.sha to it.size }
        return candidates.filterNot { (it.sha to it.size) in chosen }
    }
}

internal fun recoverySelection(rows: List<SnapshotChoice>, library: List<LibraryEntry>): RecoverySelection {
    val damaged = library.filter { it.health == "Missing" || it.health == "Changed" }
    val targets = damaged.filter { it.sha256.isNotBlank() }.groupBy { it.sha256 to it.size }
    val names = targets.mapValues { (_, group) -> group.mapTo(hashSetOf()) { it.name } }
    val best = linkedMapOf<Pair<String,Long>,SnapshotChoice>()
    for (item in rows) {
        val key = item.sha to item.size
        val wanted = names[key] ?: continue
        val previous = best[key]
        if (previous == null || (item.name in wanted && previous.name !in wanted)) best[key] = item
    }
    val absent = targets.entries.sumOf { (key, group) -> if (key in best) 0 else group.size }
    return RecoverySelection(damaged.size,damaged.count { it.sha256.isBlank() },absent,
        best.values.sortedBy { it.position })
}
