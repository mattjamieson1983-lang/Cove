package app.cove

import java.io.*
import java.security.DigestInputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal interface BackupFolder {
    fun put(name: String, write: (OutputStream) -> Unit)
    fun read(name: String, consume: (InputStream) -> Unit)
    /** Null means missing. Providers which cannot supply a size return -1. */
    fun size(name: String): Long?
    fun snapshots(): List<String>
    fun syncBatches(): List<String>
    /** A fresh, complete listing with -1 for unknown sizes. */
    fun inventory(): Map<String, Long>
}

internal val snapshotName = Regex("""cove-snapshot-\d{8}-\d{6}-[0-9a-f]{8}\.zip""")
internal val syncBatchName = Regex("""cove-sync-[0-9a-f]{32}\.zip""")
internal val blobName = Regex("""cove-media-[0-9a-f]{32}\.zip""")
private val shaPattern = Regex("[0-9a-f]{64}")
internal data class SnapshotResult(val name: String, val uploaded: Int, val reused: Int)
private data class Blob(val name: String, val bytes: Long, val zipSha256: String?)
internal data class SnapshotChoice(
    val position: Int, val name: String, val title: String, val creator: String,
    val collection: String, val size: Long, val sha: String
) {
    fun matches(query: String) = listOf(name, title, creator, collection).any { it.contains(query, ignoreCase = true) }
}

private data class SnapshotFile(val meta: JSONObject, val sha: String, val size: Long, val blob: Blob) {
    fun choice(position: Int) = SnapshotChoice(position, meta.getString("name"), meta.optString("title"),
        meta.optString("creator"), meta.optString("collection"), size, sha)
}

/** Each index describes a complete point in time. An object belongs to a folder and can
 * be referenced by multiple snapshots. There are no paths or credentials in object IDs. */
internal class IncrementalBackup(
    private val folder: BackupFolder, private val password: String, private val active: () -> Boolean,
    private val status: (String) -> Unit
) {
    private val bag = BackupArchive(password, active)
    private fun checkActive() { if (!active()) throw InterruptedIOException() }

    private fun put(name: String, write: (OutputStream) -> Unit): Blob {
        checkActive()
        val digest = MessageDigest.getInstance("SHA-256")
        folder.put(name) { write(DigestOutputStream(it, digest)) }
        checkActive()
        var bytes = -1L
        val expected = digest.hexDigest()
        folder.read(name) {
            val (actual, count) = fingerprint(it) { !active() }
            if (expected != actual) throw BackupIssue("The uploaded copy failed verification. The previous snapshot is unchanged.")
            bytes = count
        }
        check(bytes > 0)
        return Blob(name, bytes, expected)
    }

    private fun index(name: String, digest: MessageDigest? = null): Pair<List<SnapshotFile>, JSONObject?> {
        val sync = syncBatchName.matches(name)
        if (sync) require(password.length >= 12)
        else if (!snapshotName.matches(name)) throw BackupIssue("Choose a Cove snapshot ZIP from this backup folder.")
        var index: JSONObject? = null
        var state: JSONObject? = null
        checkActive()
        folder.read(name) { stream ->
            val source = if (digest == null) stream else DigestInputStream(stream,digest)
            state = bag.read(source, onIndex = { index = it }) { _, _, _ -> throw BackupIssue("Expected a snapshot index.") }
        }
        if (sync) require(state == null && index?.optInt("sync") == 1)
        val rows = checkNotNull(index).getJSONArray("files")
        require(rows.length() <= 50_000)
        return List(rows.length()) { i ->
            val meta = rows.getJSONObject(i)
            // Snapshots created before 2.6 carry just the media digest and object size.
            val zipSha = if (meta.has("objectSha256")) meta.getString("objectSha256") else null
            require(zipSha == null || shaPattern.matches(zipSha))
            val blob = Blob(meta.getString("object"), meta.getLong("objectBytes"), zipSha)
            val sha = meta.getString("sha256")
            val size = meta.getLong("size")
            require(blobName.matches(blob.name) && blob.bytes > 0 && shaPattern.matches(sha) && size >= 0)
            SnapshotFile(meta, sha, size, blob)
        } to state
    }

    fun save(items: List<BackupItem>, state: JSONObject?, previous: String?, sync: Boolean = false): SnapshotResult {
        if (sync) require(items.isNotEmpty() && password.length >= 12 && state == null && previous == null)
        require(items.size <= 50_000 && (state == null || password.length >= 12))
        require(items.all { shaPattern.matches(it.sha256) && it.size >= 0 })
        val old = if (previous.isNullOrEmpty()) emptyMap() else index(previous).first.associateBy { it.sha }
        val objects = mutableMapOf<String, Blob>()
        val rows = JSONArray()
        var uploads = 0
        items.forEachIndexed { i, item ->
            checkActive()
            status("Checking file ${i+1} of ${items.size}")
            val blob = objects.getOrPut(item.sha256) {
                val last = old[item.sha256]
                val length = last?.let { folder.size(it.blob.name) }
                if (last != null && last.size == item.size && (length == last.blob.bytes || length == -1L)) {
                    last.blob
                } else {
                    val name = "cove-media-" + UUID.randomUUID().toString().replace("-", "") + ".zip"
                    val data = item.copy(metadata = JSONObject().put("name", "payload.bin"))
                    val uploaded = put(name) { bag.write(it, listOf(data)) }
                    uploads++
                    uploaded
                }
            }
            rows.put(JSONObject(item.metadata.toString()).put("sha256", item.sha256).put("size", item.size)
                .put("object", blob.name).put("objectBytes", blob.bytes).put("objectSha256", blob.zipSha256))
        }
        checkActive()
        val name = if (sync) "cove-sync-" + UUID.randomUUID().toString().replace("-", "") + ".zip"
            else backupName().replaceFirst("cove-", "cove-snapshot-")
        val index = JSONObject().put("files", rows)
        if (sync) index.put("sync", 1)
        status("Saving index · $uploads new files")
        put(name) { bag.write(it, emptyList(), state, index) }
        return SnapshotResult(name, uploads, items.size - uploads)
    }

    /** Daily checks use directory sizes. Manual verification reads each referenced object once. */
    fun available(name: String): Boolean {
        if (folder.size(name) == null) return false
        return index(name).first.distinctBy { it.blob }.all { row ->
            checkActive()
            val size = folder.size(row.blob.name)
            size == row.blob.bytes || size == -1L
        }
    }

    /** Check each unique media ZIP in stable order, one short batch per scheduled run.
     * Checkpoint only after a complete read. A retry starts at the first unfinished object. */
    fun verifyBatch(name: String, resume: String?, maxObjects: Int = 16, targetBytes: Long = 256L * 1024 * 1024,
        checkpoint: (String?) -> Unit): BatchCheck {
        require(snapshotName.matches(name) && maxObjects > 0 && targetBytes > 0)
        val unique = sortedMapOf<String,SnapshotFile>()
        for (file in index(name).first) {
            checkActive()
            val earlier = unique.put(file.blob.name,file)
            if (earlier != null && (earlier.blob != file.blob || earlier.sha != file.sha || earlier.size != file.size))
                throw BackupIssue("Inconsistent backup records. Check another snapshot.")
        }
        checkActive()
        if (unique.isEmpty()) {
            checkpoint(null)
            return BatchCheck(0,0,0)
        }
        val objects = unique.values.toList()
        val start = if (resume == null) 0 else objects.indexOfFirst { it.blob.name > resume }.coerceAtLeast(0)
        var count = 0
        var bytes = 0L
        for (position in start until objects.size) {
            checkActive()
            val file = objects[position]
            if (count >= maxObjects || (count > 0 && file.blob.bytes > targetBytes - bytes)) break
            readObjects(listOf(file)) { _, _, _ -> VerificationSink }
            checkActive()
            count++
            bytes += file.blob.bytes
            checkpoint(if (position == objects.lastIndex) null else file.blob.name)
        }
        return BatchCheck(count,start + count,objects.size)
    }

    /** Read every distinct object once. Keep a result for every file name sharing that copy. */
    fun audit(name: String): SnapshotAudit {
        require(snapshotName.matches(name))
        val digest = MessageDigest.getInstance("SHA-256")
        val files = index(name,digest).first
        val unique = linkedMapOf<String,SnapshotFile>()
        for (file in files) {
            checkActive()
            val previous = unique.put(file.blob.name,file)
            if (previous != null && (previous.blob != file.blob || previous.sha != file.sha || previous.size != file.size))
                throw BackupIssue("Inconsistent backup records. Check another snapshot.")
        }
        val results = mutableMapOf<String,AuditResult>()
        var offline = false
        unique.values.forEachIndexed { position, file ->
            checkActive()
            val id = file.blob.name
            if (offline) results[id] = AuditResult.SKIPPED else {
                status("Checking media ZIP ${position + 1} of ${unique.size}")
                var opened = false
                val result = try {
                    readObject(file,{ _,_,_ -> VerificationSink }) { opened = true }
                    AuditResult.VERIFIED
                } catch (failure: Exception) {
                    checkActive()
                    when (failure) {
                        is java.util.concurrent.CancellationException -> throw failure
                        is java.net.SocketTimeoutException, is java.net.UnknownHostException, is java.net.ConnectException,
                        is java.net.NoRouteToHostException, is javax.net.ssl.SSLException -> {
                            offline = true
                            if (opened) AuditResult.FAILED else AuditResult.UNREADABLE
                        }
                        is InterruptedIOException -> throw failure
                        else -> when {
                            opened -> AuditResult.FAILED
                            runCatching { folder.size(id) == null }.getOrDefault(false) -> AuditResult.MISSING
                            else -> AuditResult.UNREADABLE
                        }
                    }
                }
                results[id] = result
            }
        }
        val rows = files.mapIndexed { position, file ->
            checkActive()
            val id = file.blob.name
            AuditFile(position,file.meta.getString("name"),id,file.size,file.sha,results.getValue(id))
        }
        checkActive()
        return SnapshotAudit(name, System.currentTimeMillis(),rows,unique.size,digest.hexDigest())
    }

    /** Rebuild only a reviewed, trusted snapshot. Never overwrite indexes, blobs or the library. */
    fun rebuild(review: SnapshotAudit, originals: List<BackupItem>, cache: File): SnapshotResult {
        checkActive()
        require(review.canRebuild && snapshotName.matches(review.snapshot) && shaPattern.matches(review.indexHash))
        fun ensureSame(same: Boolean) {
            if (!same) throw BackupIssue("The backup changed. Verify the snapshot again before rebuilding.")
        }
        status("Rechecking backup media…")
        val current = audit(review.snapshot)
        ensureSame(current.indexHash == review.indexHash && current.entries == review.entries)
        val digest = MessageDigest.getInstance("SHA-256")
        val (files,state) = index(review.snapshot,digest)
        ensureSame(digest.hexDigest() == review.indexHash)
        val sources = originals.groupBy { it.sha256 to it.size }
        val needed = current.issues.distinctBy { it.sha to it.size }
        if (needed.any { (it.sha to it.size) !in sources })
            throw BackupIssue("Some affected files have no matching library entry. Locate the originals and verify the library.")
        val replacements = mutableMapOf<Pair<String,Long>,Blob>()
        needed.forEachIndexed { i, file ->
            checkActive()
            status("Rebuilding media ${i + 1} of ${needed.size}")
            val key = file.sha to file.size
            val available = availableBytes(cache)
            if (available != null && file.size > available - 16L * 1024 * 1024)
                throw BackupIssue("Free space for a temporary copy of ${file.name}, then try again.")
            val blob = withVerifiedCopy(file,sources.getValue(key),cache,active) { verified ->
                val target = "cove-media-" + UUID.randomUUID().toString().replace("-","") + ".zip"
                put(target) { bag.write(it,listOf(verified)) }
            }
            replacements[key] = blob
        }
        val rows = JSONArray()
        files.forEachIndexed { position, file ->
            checkActive()
            val meta = file.meta
            if (current.entries[position].result != AuditResult.VERIFIED) {
                val blob = replacements.getValue(file.sha to file.size)
                meta.put("object",blob.name).put("objectBytes",blob.bytes).put("objectSha256",blob.zipSha256)
            }
            rows.put(meta)
        }
        checkActive()
        status("Checking the original index…")
        folder.read(review.snapshot) { ensureSame(fingerprint(it) { !active() }.first == review.indexHash) }
        val name = backupName().replaceFirst("cove-","cove-snapshot-")
        status("Saving rebuilt snapshot…")
        put(name) { bag.write(it,emptyList(),state,JSONObject().put("files",rows)) }
        checkActive()
        return SnapshotResult(name,replacements.size,files.size - replacements.size)
    }

    fun verify(name: String): Int {
        val items = index(name).first
        val distinct = items.distinctBy { Triple(it.blob, it.size, it.sha) }
        readObjects(distinct) { _, _, _ -> VerificationSink }
        return distinct.size
    }

    fun browse(name: String): List<SnapshotChoice> = index(name).first.mapIndexed { i, row ->
        checkActive()
        row.choice(i)
    }

    /** Compare recorded identities and storage metadata only. Never open library files or backup media. */
    fun coverage(name: String, library: List<LibraryEntry>): SnapshotCoverage {
        checkActive()
        if (!snapshotName.matches(name)) throw BackupIssue("Choose a Cove snapshot to compare.")
        status("Checking backup folder…")
        val before = folder.inventory()
        if (name !in before) throw BackupIssue("The selected snapshot is missing. Browse snapshots again.")
        status("Comparing library records…")
        val files = index(name).first
        val copies = mutableMapOf<Pair<String,Long>,CopyState>()
        val descriptors = mutableMapOf<String,Triple<String,Long,Blob>>()
        for (file in files) {
            checkActive()
            val key = file.sha to file.size
            val blob = file.blob
            val descriptor = Triple(file.sha,file.size,blob)
            val previous = descriptors.put(blob.name,descriptor)
            if (previous != null && previous != descriptor)
                throw BackupIssue("The snapshot contains conflicting media records. Check another snapshot.")
            val state = when (before[blob.name]) {
                null -> CopyState.MISSING
                -1L -> CopyState.UNKNOWN_SIZE
                blob.bytes -> CopyState.LISTED
                else -> CopyState.WRONG_SIZE
            }
            val earlier = copies.put(key,state)
            if (earlier != null && earlier != state)
                throw BackupIssue("Copies of the same file have different storage status. Verify this snapshot.")
        }
        val report = snapshotCoverage(name,library,copies,active)
        checkActive()
        if (folder.inventory() != before) throw BackupIssue("The folder changed during review. Try again.")
        checkActive()
        return report
    }

    /** Read all indexes, including sync batches. An unreadable index could still
     * reference any object, so never return a partial result. No media is opened. */
    fun reviewStorage(): StorageReview {
        checkActive()
        status("Listing backup folder…")
        val before = folder.inventory()
        val snapshots = before.keys.filter(snapshotName::matches)
        val batches = before.keys.filter(syncBatchName::matches)
        val indexes = snapshots + batches
        if (indexes.isEmpty()) throw BackupIssue("No snapshot or sync records found. Check the folder.")
        if (indexes.size > 5_000) throw BackupIssue("Too many records to review at once.")
        val referenced = mutableMapOf<String, StoredMediaInfo>()
        val digests = mutableMapOf<String, String>()
        var references = 0L
        indexes.forEachIndexed { i, name ->
            checkActive()
            status("Reading record ${i + 1} of ${indexes.size}")
            val rows = try { index(name).first } catch (failure: Exception) {
                checkActive()
                throw BackupIssue("Couldn’t read every record. Check the folder and use the same passphrase for all its backups and sync records.")
            }
            for (row in rows) {
                checkActive()
                val descriptor = StoredMediaInfo(row.blob.bytes,row.size,row.sha)
                val previous = referenced.put(row.blob.name,descriptor)
                val digest = row.blob.zipSha256
                val known = digest?.let { digests.put(row.blob.name,it) }
                if ((previous != null && previous != descriptor) || (known != null && known != digest))
                    throw BackupIssue("Records disagree about a media file. Verify the affected backups.")
                references++
                if (referenced.size > 100_000) throw BackupIssue("Too many files to review at once.")
            }
        }
        checkActive()
        status("Checking for changes…")
        if (folder.inventory() != before) throw BackupIssue("The folder changed during review. Wait for transfers to finish and try again.")
        checkActive()
        return storageReview(before.filterKeys(blobName::matches),referenced,references,snapshots.size,batches.size)
    }

    /** Identify selected rows by position AND content. Different metadata can share the same bytes.
     * Never restore app data implicitly when the user chooses a subset of the files. */
    fun restoreSelected(name: String, selection: List<SnapshotChoice>,
        create: (JSONObject, Long, String) -> OutputStream) {
        require(selection.isNotEmpty() && selection.distinctBy { it.position }.size == selection.size)
        val files = index(name).first
        val chosen = selection.map { choice ->
            val row = files.getOrNull(choice.position)
            if (row == null || row.choice(choice.position) != choice)
                throw BackupIssue("The snapshot changed. Choose the files again.")
            row
        }
        readObjects(chosen, create)
    }

    /** Restore reads and authenticates the index before resolving any object in its own folder.
     * Filtered recovery fetches only requested hashes. The caller stages every file until success. */
    fun restore(name: String, wanted: Set<String>?,
        create: (JSONObject, Long, String) -> OutputStream): JSONObject? {
        val (items, state) = index(name)
        val needed = if (wanted == null) items else items.filter { it.sha in wanted }.distinctBy { it.sha }
        readObjects(needed, create)
        return state
    }

    private fun readObjects(needed: List<SnapshotFile>, create: (JSONObject, Long, String) -> OutputStream) {
        needed.forEachIndexed { i, item ->
            checkActive()
            status("Reading object ${i+1} of ${needed.size}")
            readObject(item,create)
        }
    }

    private fun readObject(item: SnapshotFile, create: (JSONObject, Long, String) -> OutputStream,
        onOpen: () -> Unit = {}) {
        var found = false
        folder.read(item.blob.name) { input ->
            onOpen()
            // Include ZIP headers and directory bytes in the same pass as the payload check.
            val digest = item.blob.zipSha256?.let { MessageDigest.getInstance("SHA-256") }
            val source = if (digest == null) input else DigestInputStream(input, digest)
            val unexpected = bag.read(source) { _, length, sha ->
                require(!found && sha == item.sha && length == item.size)
                found = true
                create(item.meta, length, sha)
            }
            require(found && unexpected == null)
            if (digest != null && digest.hexDigest() != item.blob.zipSha256)
                throw BackupIssue("A media ZIP changed after upload. Check another backup copy.")
        }
    }
}
