package app.cove

import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import kotlin.random.Random
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupArchiveTest {
    private val media = Random(241).nextBytes(325_139)
    private val key = "example guard-phrase"
    private val item get() = BackupItem(JSONObject().put("name", "Private file.jpg").put("type", "image/jpeg"),
        media.size.toLong(), MessageDigest.getInstance("SHA-256").apply { update(media) }.hexDigest()) {
        media.inputStream()
    }

    private fun archive(password: String = ""): ByteArray {
        val output = ByteArrayOutputStream()
        BackupArchive(password).write(output, listOf(item),
            if (password.isEmpty()) null else JSONObject().put("saved", "sensitive state"))
        return output.toByteArray()
    }

    @Test fun standardZipContainsPortableBag() {
        val data = archive()
        val files = mutableMapOf<String, ByteArray>()
        ZipInputStream(data.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                files[entry.name] = zip.readBytes()
            }
        }
        assertArrayEquals(media, files["data/media/0.jpg"])
        assertTrue(files.getValue("bagit.txt").decodeToString().contains("BagIt-Version: 1.0"))
        val manifest = files.getValue("manifest-sha256.txt").decodeToString()
        assertTrue(manifest.contains("${item.sha256}  data/media/0.jpg\n"))
        val out = ByteArrayOutputStream()
        assertNull(BackupArchive("").read(data.inputStream()) { _, _, _ -> out })
        assertArrayEquals(media, out.toByteArray())
    }

    @Test fun encryptedBackupPreservesMetadataAndAuthenticates() {
        val data = archive(key)
        assertFalse(data.decodeToString().contains("Private file"))
        assertFalse(data.decodeToString().contains("sensitive state"))
        val out = ByteArrayOutputStream()
        val state = BackupArchive(key).read(data.inputStream()) { metadata, size, sha ->
            assertEquals("Private file.jpg", metadata.getString("name"))
            assertEquals(media.size.toLong(), size)
            assertEquals(item.sha256, sha)
            out
        }
        assertEquals("sensitive state", state?.getString("saved"))
        assertArrayEquals(media, out.toByteArray())
        assertThrows(Exception::class.java) {
            BackupArchive("different passphrase").read(data.inputStream()) { _, _, _ -> out }
        }
        data[120_000] = (data[120_000].toInt() xor 1).toByte()
        assertThrows(Exception::class.java) {
            BackupArchive(key).read(data.inputStream()) { _, _, _ -> out }
        }
    }

    @Test fun invalidSnapshotsNeverSucceed() {
        val data = archive()
        val out = ByteArrayOutputStream()
        assertThrows(Exception::class.java) {
            BackupArchive("").read(data.copyOf(data.size - 1).inputStream()) { _, _, _ -> out }
        }
        assertThrows(Exception::class.java) {
            BackupArchive("").write(out, listOf(item), JSONObject())
        }
        assertThrows(BackupIssue::class.java) {
            BackupArchive("").write(out, listOf(item.copy(sha256 = "0".repeat(64))))
        }
        assertThrows(java.io.InterruptedIOException::class.java) {
            BackupArchive("", active = { false }).write(out, listOf(item))
        }
    }
}
