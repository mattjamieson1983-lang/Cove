package app.cove

import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.nio.channels.Channels
import java.security.MessageDigest
import org.json.JSONObject

internal val SnapshotAudit.canRebuild get() = issues.isNotEmpty() && issues.all {
    it.result == AuditResult.MISSING || it.result == AuditResult.FAILED
}

/** Read only local library items with the recorded identity. Never look up a URI from the index.
 * Stage one file in private storage. Only send bytes already checked against the original. */
internal fun <T> withVerifiedCopy(expected: AuditFile, candidates: List<BackupItem>, cache: File,
    active: () -> Boolean, upload: (BackupItem) -> T): T {
    fun checkActive() { if (!active() || Thread.currentThread().isInterrupted) throw InterruptedIOException() }
    checkActive()
    val temp = File.createTempFile("cove-rebuild-",".tmp",cache)
    val handle = try {
        RandomAccessFile(temp,"rw")
    } catch (failure: Exception) {
        temp.delete()
        throw failure
    }
    handle.use { staged ->
        // Only the open descriptor can access the bytes. Android releases them even on process death.
        if (!temp.delete()) throw BackupIssue("Couldn’t prepare private temporary storage.")
        val buffer = ByteArray(128 * 1024)
        for (item in candidates) {
            checkActive()
            if (item.size != expected.size || item.sha256 != expected.sha) continue
            val sha = MessageDigest.getInstance("SHA-256")
            var length = 0L
            val valid = try {
                staged.setLength(0)
                staged.seek(0)
                item.open().use { input ->
                    while (true) {
                        checkActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (count > expected.size - length) throw IOException("Unexpected item size")
                        length += count
                        sha.update(buffer,0,count)
                        staged.write(buffer,0,count)
                    }
                }
                length == expected.size && sha.hexDigest() == expected.sha
            } catch (cancelled: InterruptedIOException) {
                throw cancelled
            } catch (_: IOException) {
                false
            } catch (_: SecurityException) {
                false
            } catch (_: IllegalStateException) {
                false
            }
            checkActive()
            if (valid) return upload(BackupItem(JSONObject().put("name","payload.bin"),length,expected.sha) {
                staged.seek(0)
                Channels.newInputStream(staged.channel)
            })
        }
        throw BackupIssue("No verified local copy for ${expected.name}. Check file access, free space and Library → Verify all.")
    }
}
