package app.cove

import java.io.InterruptedIOException
import java.io.OutputStream
import java.time.Instant

internal enum class AuditResult(val label: String) {
    FAILED("Verification failed"),
    MISSING("Missing ZIP"),
    UNREADABLE("Couldn’t open ZIP"),
    SKIPPED("Skipped after connection failure"),
    VERIFIED("Verified")
}

internal data class AuditFile(val position: Int, val name: String, val zip: String, val size: Long,
    val sha: String, val result: AuditResult)

internal class SnapshotAudit(val snapshot: String, val completed: Long, val entries: List<AuditFile>,
    val unique: Int, val indexHash: String = "") {
    val issues = entries.filter { it.result != AuditResult.VERIFIED }
    val affected = issues.distinctBy { it.zip }.size
    val skipped = issues.count { it.result == AuditResult.SKIPPED }
    val summary get() = if (issues.isEmpty()) {
        if (unique == 1) "Snapshot verified · 1 unique media file" else "Snapshot verified · $unique unique media files"
    } else {
        val media = if (unique == 1) "media ZIP" else "media ZIPs"
        val detail = if (issues.size == 1) "1 entry needs attention" else "${issues.size} entries need attention"
        "Verified ${unique - affected} of $unique $media · $detail"
    }
}

/** Export only the verification data. Never include exception text, source URLs or credentials. */
internal fun writeAuditCsv(output: OutputStream, report: SnapshotAudit, active: () -> Boolean) {
    val writer = output.bufferedWriter(Charsets.UTF_8)
    val time = Instant.ofEpochMilli(report.completed).toString()
    writer.write("snapshot,completedUTC,position,name,mediaZip,expectedBytes,expectedSHA256,result\r\n")
    for (file in report.entries) {
        if (!active()) throw InterruptedIOException()
        writer.write(listOf(report.snapshot,time,(file.position+1).toString(),file.name,file.zip,
            file.size.toString(),file.sha,file.result.name).joinToString(",") { csvValue(it) })
        writer.write("\r\n")
    }
    writer.flush()
}
