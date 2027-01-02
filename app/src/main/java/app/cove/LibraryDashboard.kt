package app.cove

import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.FactCheck
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.format.TextStyle
import androidx.compose.ui.platform.LocalConfiguration

internal class LibraryStats(rows: List<LibraryEntry>, today: LocalDate) {
    val verified = rows.count { it.health == "Verified" }
    val issues = rows.count { it.damaged }
    val unchecked = rows.size - verified - issues
    val last = rows.maxOfOrNull { it.checked } ?: 0L
    private val unique = rows.distinctBy { it.uri }
    val bytes = unique.sumOf { it.size }
    val groups = duplicateGroups(rows)
    val duplicateBytes = groups.sumOf { it.extraBytes }
    val types = unique.groupBy {
        when (it.type.substringBefore('/')) {
            "image" -> "Photos"
            "audio" -> "Audio"
            "video" -> "Video"
            else -> "Other"
        }
    }.mapValues { (_, list) -> list.sumOf { it.size } }.toList().sortedByDescending { it.second }
    private val days = rows.groupingBy { it.date }.eachCount()
    val week = (6L downTo 0L).map { offset ->
        val date = today.minusDays(offset)
        date to (days[date.toString()] ?: 0)
    }
    val sources = rows.mapNotNull { it.host.takeIf(String::isNotBlank) }.groupingBy { it }.eachCount()
        .toList().sortedByDescending { it.second }.take(5)
}

@Composable
internal fun LibraryDashboard(app: CoveApp, rows: List<LibraryEntry>, close: () -> Unit,
    review: () -> Unit, duplicates: () -> Unit, search: (String) -> Unit, settings: () -> Unit, backup: () -> Unit) {
    BackHandler(onBack = close)
    var folder by rememberSaveable { mutableStateOf(false) }
    var report by rememberSaveable { mutableStateOf(false) }
    var verifyReport by rememberSaveable { mutableStateOf(false) }
    var archive by rememberSaveable { mutableStateOf(false) }
    var copies by rememberSaveable { mutableStateOf(false) }
    if (folder) FolderRecoveryDialog(app) { folder = false }
    if (report) ReportDialog(app, rows) { report = false }
    if (verifyReport) PortableReportDialog(app) { verifyReport = false }
    if (archive) ArchiveCheckDialog(app) { archive = false }
    val today = LocalDate.now()
    val stats = remember(rows, today) { LibraryStats(rows, today) }
    if (copies) DuplicateGroupsDialog(stats.groups, duplicates, search) { copies = false }
    val limit = app.preferences().getLong("libraryLimit", 0L)
    val free = remember(stats) { availableBytes(app.filesDir) }
    fun bytes(count: Long) = Formatter.formatShortFileSize(app, count)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        PageHeader("Library health", close)
        Column(Modifier.fillMaxWidth().clip(softCorners).background(colors.surfaceContainer).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("${rows.size} items", fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
            if (rows.isNotEmpty()) {
                Row(Modifier.fillMaxWidth().height(10.dp).clip(softCorners)) {
                    if (stats.verified > 0) Spacer(Modifier.fillMaxHeight().weight(stats.verified.toFloat()).background(colors.primary))
                    if (stats.unchecked > 0) Spacer(Modifier.fillMaxHeight().weight(stats.unchecked.toFloat()).background(colors.outlineVariant))
                    if (stats.issues > 0) Spacer(Modifier.fillMaxHeight().weight(stats.issues.toFloat()).background(colors.error))
                }
            }
            Text("${stats.verified} verified · ${stats.unchecked} awaiting verification")
            if (stats.issues > 0) FilledTonalButton(review) { Text("Review flagged files (${stats.issues})") }
            if (stats.last > 0) Text("Last file check · " + DateUtils.getRelativeTimeSpanString(stats.last),
                color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
        if (rows.any { it.health == "Missing" || it.health == "Unavailable" }) {
            OptionRow(Icons.Outlined.FolderOpen, "Find moved files", "Reconnect matching files by checksum") { folder = true }
        }
        SectionTitle("Storage")
        Text(bytes(stats.bytes) + (if (limit > 0) " of ${bytes(limit)}" else "") + " cataloged" +
            free?.let { " · ${bytes(it)} free on device" }.orEmpty(),
            color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        stats.types.forEach { (name, size) ->
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(name); Text(bytes(size), color = colors.onSurfaceVariant)
                }
                LinearProgressIndicator({ size.toFloat() / stats.bytes.coerceAtLeast(1) }, Modifier.fillMaxWidth())
            }
        }
        if (stats.groups.isNotEmpty()) TextButton({ copies = true }) {
            Text(if (stats.duplicateBytes > 0) "Review ${bytes(stats.duplicateBytes)} in duplicate copies"
                else "Review shared file references")
        }
        HorizontalDivider()
        SectionTitle("Added in the last 7 days")
        val high = stats.week.maxOf { it.second }.coerceAtLeast(1)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            stats.week.forEach { (date, count) ->
                Column(Modifier.weight(1f).semantics { contentDescription = "$date · $count files" },
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(count.toString(), style = MaterialTheme.typography.labelSmall)
                    Box(Modifier.height(64.dp).fillMaxWidth().clip(softCorners).background(colors.surfaceContainerHigh)) {
                        Spacer(Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(count.toFloat()/high)
                            .clip(softCorners).background(if (date == today) colors.primary else colors.secondary))
                    }
                    Text(date.dayOfWeek.getDisplayName(TextStyle.SHORT,LocalConfiguration.current.locales[0]),
                        style = MaterialTheme.typography.labelSmall)
                }
            }
        }
        if (stats.sources.isNotEmpty()) SectionTitle("Top sources")
        stats.sources.forEach { (name, count) ->
            Row(Modifier.fillMaxWidth().clickable { search(name) }.padding(vertical = 4.dp)) {
                Text(name,Modifier.weight(1f)); Text(count.toString(),color = colors.primary)
            }
        }
        HorizontalDivider()
        if (rows.isNotEmpty()) OptionRow(Icons.Outlined.Description, "Export file report",
            "CSV or JSON with checksums and verification results") { report = true }
        OptionRow(Icons.Outlined.Description, "Check a file report",
            "Match a Cove JSON report to files in another folder") { verifyReport = true }
        OptionRow(Icons.AutoMirrored.Outlined.FactCheck, "Verify archive folder",
            "Check media and metadata against SHA256SUMS") { archive = true }
        OptionRow(Icons.Outlined.Storage,"Storage and checks","Library limit and daily verification",settings)
        OptionRow(Icons.Outlined.Backup,"Backup and restore",
            app.backupPreferences.getString("outcome",null) ?: "Full ZIP or incremental snapshots", backup)
    }
}
