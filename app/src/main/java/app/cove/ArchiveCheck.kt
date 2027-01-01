package app.cove

import android.content.Context
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.InterruptedIOException

internal data class ArchiveFinding(val path: String, val result: String)
internal data class ArchiveCheck(val verified: Int, val bytes: Long, val issues: List<ArchiveFinding>,
    val archive: VerifiedArchive? = null) {
    val extras = issues.count { it.result == "Unlisted" }
    val failed = issues.size - extras
}

private val digestFormat = Regex("[0-9a-fA-F]{64}")
private val manifestNames = setOf("SHA256SUMS", "SHA256SUMS.bin")
private const val MAX_MANIFEST = 4 * 1024 * 1024

internal fun safeArchivePart(name: String): Boolean = name.isNotBlank() && name != "." && name != ".." &&
    name.none { it == '/' || it == '\\' || it == ':' || it.isISOControl() }

private fun ensureRunning(active: () -> Boolean) {
    if (!active()) throw InterruptedIOException()
}

internal fun readChecksums(input: InputStream, active: () -> Boolean): Map<String,String> {
    val output = ByteArrayOutputStream()
    val chunk = ByteArray(16384)
    while (true) {
        ensureRunning(active)
        val n = input.read(chunk)
        if (n < 0) break
        if (output.size() + n > MAX_MANIFEST) throw BackupIssue("The checksum list exceeds 4 MiB.")
        output.write(chunk,0,n)
    }
    val results = linkedMapOf<String,String>()
    val text = output.toByteArray().decodeToString(throwOnInvalidSequence = true)
    for ((index, line) in text.lineSequence().withIndex()) {
        ensureRunning(active)
        if (line.isEmpty()) continue
        fun invalid(): Nothing = throw BackupIssue("Invalid SHA256SUMS entry on line " + (index+1) + ".")
        if (line.length !in 67..4162 || line[64] != ' ' || line[65] !in " *") invalid()
        val path = line.substring(66)
        if (path in manifestNames || !path.split('/').all(::safeArchivePart)) invalid()
        val sha = line.substring(0,64)
        if (!digestFormat.matches(sha)) invalid()
        if (results.put(path,sha.lowercase()) != null) throw BackupIssue("The checksum list includes a file twice.")
        if (results.size > 50_000) throw BackupIssue("The checksum list exceeds 50,000 files.")
    }
    if (results.isEmpty()) throw BackupIssue("No checksums found in SHA256SUMS.")
    return results
}

/** Manifest text never becomes a URI. Only open Android document IDs from the tree listing. */
internal fun Context.checkArchiveFolder(files: Sequence<FolderFile>, active: () -> Boolean,
    progress: (Int,Int) -> Unit): ArchiveCheck {
    val listed = mutableMapOf<String,FolderFile>()
    for (file in files) {
        ensureRunning(active)
        if (listed.put(file.path,file) != null) throw BackupIssue("Multiple files share the same path in this folder.")
    }
    val manifests = manifestNames.mapNotNull { listed.remove(it) }
    if (manifests.size != 1) throw BackupIssue("Choose one archive folder containing a single SHA256SUMS file.")
    val expected = openBackup(manifests.single().uri).use { readChecksums(it,active) }
    val verifiedFiles = mutableMapOf<String,VerifiedArchiveFile>()
    var bytes = 0L
    var good = 0
    val issues = mutableListOf<ArchiveFinding>()
    for ((i, pair) in expected.entries.withIndex()) {
        ensureRunning(active)
        progress(i+1,expected.size)
        ensureRunning(active)
        val (path, hash) = pair
        val file = listed.remove(path)
        if (file == null) {
            issues.add(ArchiveFinding(path,"Missing"))
            continue
        }
        val actual = try {
            openBackup(file.uri).use { fingerprint(it) { !active() } }
        } catch (_: Exception) {
            ensureRunning(active)
            issues.add(ArchiveFinding(path,"Unreadable"))
            continue
        }
        if (actual.first == hash) {
            good++
            bytes = Math.addExact(bytes,actual.second)
            if ("metadata.json" in expected) verifiedFiles[path] = VerifiedArchiveFile(file,hash,actual.second)
        } else issues.add(ArchiveFinding(path,"Changed"))
    }
    ensureRunning(active)
    listed.keys.forEach { issues.add(ArchiveFinding(it,"Unlisted")) }
    val archive = if (good == expected.size && "metadata.json" in verifiedFiles)
        VerifiedArchive(manifests.single(),verifiedFiles) else null
    return ArchiveCheck(good,bytes,issues,archive)
}
