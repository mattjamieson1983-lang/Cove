package app.cove

import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.text.format.Formatter
import androidx.core.net.toUri
import java.io.File

internal enum class StorageLocation(val label: String) {
    WORKING_STORAGE("temporary storage"), DESTINATION("the save folder"), SHARED("the storage volume")
}

internal data class SpaceShortage(val location: StorageLocation, val required: Long, val available: Long)

private const val RESERVE = 16L * 1024 * 1024
private const val MAX_ESTIMATE = Long.MAX_VALUE / 4

internal fun storageShortage(
    scratchAvailable: Long, destinationAvailable: Long?, sharedVolume: Boolean,
    incoming: Long, published: Long, mergeExtra: Long
): SpaceShortage? {
    val staging = incoming.coerceIn(0, MAX_ESTIMATE)
    val output = published.coerceIn(0, MAX_ESTIMATE)
    val merge = mergeExtra.coerceIn(0, MAX_ESTIMATE)
    val scratchPeak = staging + merge
    if (sharedVolume && destinationAvailable != null) {
        val required = maxOf(scratchPeak, staging + output) + RESERVE
        val available = minOf(scratchAvailable, destinationAvailable)
        return SpaceShortage(StorageLocation.SHARED, required, available).takeIf { required > available }
    }
    val required = if (scratchPeak > 0 || output == 0L) scratchPeak + RESERVE else 0L
    if (scratchAvailable < required) {
        return SpaceShortage(StorageLocation.WORKING_STORAGE, required, scratchAvailable)
    }
    if (output > 0 && destinationAvailable != null && destinationAvailable < output + RESERVE) {
        return SpaceShortage(StorageLocation.DESTINATION, output + RESERVE, destinationAvailable)
    }
    return null
}

// Free now, without counting other apps' evictable cache as usable space.
internal fun availableBytes(path: File): Long? =
    runCatching { StatFs(path.absolutePath).availableBytes }.getOrNull()

internal class TransferStorage(private val context: Context, private val scratch: File, destination: String) {
    private val manager = context.getSystemService(StorageManager::class.java)
    private val target by lazy { resolveVolume(destination) }
    private val shared by lazy {
        val path = target ?: return@lazy false
        val scratchId = runCatching { manager.getUuidForPath(scratch) }.getOrNull()
        val destinationId = runCatching { manager.getUuidForPath(path) }.getOrNull()
        if (scratchId != null && destinationId != null) scratchId == destinationId
        else path == Environment.getExternalStorageDirectory() && Environment.isExternalStorageEmulated(path) &&
            scratchId == StorageManager.UUID_DEFAULT
    }

    fun issue(incoming: Long, published: Long, mergeExtra: Long): String {
        val scratchAvailable = availableBytes(scratch) ?: return ""
        val shortage = storageShortage(scratchAvailable, target?.let(::availableBytes), shared,
            incoming, published, mergeExtra) ?: return ""
        val need = Formatter.formatShortFileSize(context, shortage.required)
        val remaining = Formatter.formatShortFileSize(context, shortage.available)
        return "Free up space in ${shortage.location.label}. Cove needs $need and $remaining is available."
    }

    private fun resolveVolume(destination: String): File? {
        if (destination.isEmpty()) return Environment.getExternalStorageDirectory()
        val tree = destination.toUri()
        if (tree.authority != "com.android.externalstorage.documents") return null
        val root = runCatching { DocumentsContract.getTreeDocumentId(tree).substringBefore(':') }.getOrNull()
            ?: return null
        if (root == "primary") return Environment.getExternalStorageDirectory()
        if (Build.VERSION.SDK_INT < 30) return null
        return manager.storageVolumes.firstOrNull { it.uuid.equals(root, ignoreCase = true) && !it.isPrimary }?.directory
    }
}
