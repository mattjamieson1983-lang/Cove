package app.cove

import net.lingala.zip4j.io.inputstream.ZipInputStream
import net.lingala.zip4j.io.outputstream.ZipOutputStream
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.AesKeyStrength
import net.lingala.zip4j.model.enums.CompressionLevel
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.json.JSONObject
import java.io.*
import java.security.MessageDigest

internal class BackupIssue(message: String) : IOException(message)

internal data class BackupItem(
    val metadata: JSONObject,
    val size: Long,
    val sha256: String,
    val open: () -> InputStream
)

/**
 * One pass in each direction, with no staging ZIP. The on-disk format is a BagIt 1.0 bag.
 * Paths in the ZIP are generated from ordinals so encrypted archives don't expose file names.
 * Only a complete, authenticated (if encrypted), manifest-checked payload may be published.
 */
internal class BackupArchive(
    private val password: String,
    private val active: () -> Boolean = { true },
    private val progress: (Int, Int) -> Unit = { _, _ -> }
) {
    private val buffer = ByteArray(128 * 1024)
    private val bag = "BagIt-Version: 1.0\nTag-File-Character-Encoding: UTF-8\n".toByteArray()
    private val protected get() = password.isNotEmpty()

    private fun checkActive() {
        if (!active() || Thread.currentThread().isInterrupted) throw InterruptedIOException()
    }

    private fun mediaPath(index: Int, metadata: JSONObject): String {
        val ext = metadata.getString("name").substringAfterLast('.', "")
            .takeIf { it.matches(Regex("[a-zA-Z0-9]{1,12}")) } ?: "bin"
        return "data/media/$index.$ext"
    }

    private fun transfer(input: InputStream, output: OutputStream, maximum: Long): String {
        val sha = MessageDigest.getInstance("SHA-256")
        var copied = 0L
        while (true) {
            checkActive()
            val n = input.read(buffer)
            if (n < 0) break
            if (n.toLong() > maximum - copied) throw BackupIssue("An item exceeds its expected size.")
            sha.update(buffer, 0, n)
            output.write(buffer, 0, n)
            copied += n
        }
        if (copied != maximum) throw BackupIssue("The backup contains an incomplete item.")
        return sha.hexDigest()
    }

    fun write(output: OutputStream, items: List<BackupItem>, state: JSONObject? = null, index: JSONObject? = null) {
        if (items.isEmpty() && state == null && index == null) throw BackupIssue("No files selected for backup.")
        require(index == null || items.isEmpty())
        require(items.size <= FILE_LIMIT)
        require(!protected || password.length >= 12)
        require(state == null || protected)
        val payload = StringBuilder()
        val tags = StringBuilder()
        val key = password.toCharArray()
        try {
            ZipOutputStream(output.buffered(128 * 1024), key).use { zip ->
                fun start(path: String, size: Long) {
                    checkActive()
                    zip.putNextEntry(ZipParameters().apply {
                        fileNameInZip = path
                        entrySize = size
                        // Keep streaming DEFLATE for existing readers, using the lightest level in Zip4j 2.12.
                        compressionLevel = CompressionLevel.FASTEST
                        if (protected) {
                            isEncryptFiles = true
                            encryptionMethod = EncryptionMethod.AES
                            aesKeyStrength = AesKeyStrength.KEY_STRENGTH_256
                        }
                    })
                }
                fun document(path: String, value: ByteArray, manifest: StringBuilder?) {
                    require(value.size <= MAX_DOCUMENT)
                    start(path, value.size.toLong())
                    zip.write(value)
                    zip.closeEntry()
                    manifest?.append(line(path, value))
                }
                document("bagit.txt", bag, tags)
                val info = JSONObject().put("version", if (index == null) 1 else 2)
                    .put("files", items.size).put("state", state != null)
                document("data/cove.json", info.toString().toByteArray(), payload)
                if (index != null) document("data/index.json", index.toString().toByteArray(), payload)
                if (state != null) document("data/state.json", state.toString().toByteArray(), payload)
                var remaining = MAX_DOCUMENT
                items.forEachIndexed { index, item ->
                    progress(index + 1, items.size)
                    if (item.size < 0 || !SHA.matches(item.sha256))
                        throw BackupIssue("Verify the library before backing up unindexed files.")
                    val meta = item.metadata.put("size", item.size).put("sha256", item.sha256)
                    val path = mediaPath(index, meta)
                    val description = meta.put("path", path).toString().toByteArray()
                    remaining -= description.size
                    if (description.size > PER_ITEM || remaining < 0)
                        throw BackupIssue("Select fewer files for this archive.")
                    document("data/metadata/$index.json", description, payload)
                    start(path, item.size)
                    val actual = item.open().use { transfer(it, zip, item.size) }
                    if (actual != item.sha256) throw BackupIssue("A source file changed. Verify the library and retry.")
                    zip.closeEntry()
                    payload.append("$actual  $path\n")
                }
                document("manifest-sha256.txt", payload.toString().toByteArray(), tags)
                document("tagmanifest-sha256.txt", tags.toString().toByteArray(), null)
            }
        } finally {
            key.fill('\u0000')
        }
    }

    /** The caller stages all output until this returns and removes unfinished files on errors. */
    fun read(input: InputStream, onIndex: ((JSONObject) -> Unit)? = null,
        createPending: (JSONObject, Long, String) -> OutputStream): JSONObject? {
        val key = password.toCharArray()
        val payload = StringBuilder()
        val tags = StringBuilder()
        val source = CheckedTail(input.buffered(128 * 1024))
        try {
            ZipInputStream(source, key).use { zip ->
                fun next(path: String) {
                    checkActive()
                    val header = zip.nextEntry ?: throw BackupIssue("The backup is incomplete.")
                    require(header.fileName == path && !header.isDirectory && header.isEncrypted == protected)
                    if (protected) require(header.encryptionMethod == EncryptionMethod.AES &&
                        header.aesExtraDataRecord?.aesKeyStrength == AesKeyStrength.KEY_STRENGTH_256)
                }
                fun document(path: String, limit: Int, manifest: StringBuilder?): ByteArray {
                    next(path)
                    val bytes = ByteArrayOutputStream()
                    while (true) {
                        checkActive()
                        val n = zip.read(buffer)
                        if (n < 0) break
                        require(bytes.size() + n <= limit)
                        bytes.write(buffer, 0, n)
                    }
                    return bytes.toByteArray().also { manifest?.append(line(path, it)) }
                }
                require(document("bagit.txt", 1024, tags).contentEquals(bag))
                val info = JSONObject(document("data/cove.json", 4096, payload).toString(Charsets.UTF_8))
                val count = info.getInt("files")
                val version = info.getInt("version")
                require(version in 1..2 && count in 0..FILE_LIMIT)
                val index = if (version == 2) {
                    if (onIndex == null) throw BackupIssue("Select Incremental and open the snapshot in its backup folder.")
                    require(count == 0)
                    JSONObject(document("data/index.json", MAX_DOCUMENT, payload).toString(Charsets.UTF_8))
                } else null
                val state = if (info.getBoolean("state")) {
                    require(protected)
                    JSONObject(document("data/state.json", MAX_DOCUMENT, payload).toString(Charsets.UTF_8))
                } else null
                require(count > 0 || state != null || index != null)
                var remaining = MAX_DOCUMENT
                repeat(count) { index ->
                    progress(index + 1, count)
                    val bytes = document("data/metadata/$index.json", minOf(remaining, PER_ITEM), payload)
                    remaining -= bytes.size
                    val meta = JSONObject(bytes.toString(Charsets.UTF_8))
                    val path = mediaPath(index, meta)
                    val size = meta.getLong("size")
                    val sha = meta.getString("sha256")
                    require(size >= 0 && SHA.matches(sha) && meta.getString("path") == path)
                    next(path)
                    val actual = createPending(meta, size, sha).use { transfer(zip, it, size) }
                    if (actual != sha) throw BackupIssue("A file in the backup failed its SHA-256 check.")
                    payload.append("$actual  $path\n")
                }
                require(document("manifest-sha256.txt", MAX_DOCUMENT, tags)
                    .contentEquals(payload.toString().toByteArray()))
                require(document("tagmanifest-sha256.txt", 4096, null)
                    .contentEquals(tags.toString().toByteArray()))
                require(zip.nextEntry == null)
                // ZipInputStream stops at the directory. Detect truncated downloads there too.
                var trailing = 0L
                while (true) {
                    checkActive()
                    val n = source.read(buffer)
                    if (n < 0) break
                    trailing += n
                    require(trailing <= 32L * 1024 * 1024)
                }
                require(source.complete())
                if (index != null) onIndex!!(index)
                return state
            }
        } finally {
            key.fill('\u0000')
        }
    }

    private fun line(path: String, bytes: ByteArray): String {
        val sha = MessageDigest.getInstance("SHA-256")
        sha.update(bytes)
        return "${sha.hexDigest()}  $path\n"
    }

    private companion object {
        val SHA = Regex("[a-f0-9]{64}")
        const val FILE_LIMIT = 50_000
        const val MAX_DOCUMENT = 16 * 1024 * 1024
        const val PER_ITEM = 256 * 1024
    }
}

/** Cove writes no ZIP comment, so the last 22 bytes must be an end-of-directory record. */
private class CheckedTail(input: InputStream) : FilterInputStream(input) {
    private val end = ByteArray(22)
    override fun read(): Int {
        val byte = super.read()
        if (byte >= 0) {
            end.copyInto(end, 0, 1)
            end[end.lastIndex] = byte.toByte()
        }
        return byte
    }
    override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
        val count = super.read(bytes, offset, length)
        if (count > 0) {
            val n = minOf(count, end.size)
            end.copyInto(end, 0, n)
            bytes.copyInto(end, end.size - n, offset + count - n, offset + count)
        }
        return count
    }
    fun complete() = end[0] == 0x50.toByte() && end[1] == 0x4b.toByte() &&
        end[2] == 5.toByte() && end[3] == 6.toByte() && end[20] == 0.toByte() && end[21] == 0.toByte()
}

internal fun MessageDigest.hexDigest() = digest().joinToString("") {
    (it.toInt() and 255).toString(16).padStart(2, '0')
}
