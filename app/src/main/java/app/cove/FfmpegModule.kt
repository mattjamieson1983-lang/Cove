package app.cove

import android.os.Build
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import java.util.zip.ZipFile

private const val MODULE_PACKAGE = "app.cove.ffmpeg"
private const val APK_MIME = "application/vnd.android.package-archive"
private const val APK_SIZE_LIMIT = 64L * 1024 * 1024

data class FfmpegInstallation(val version: String, val executable: File, val isModule: Boolean)

@Suppress("DEPRECATION")
class FfmpegModule(private val context: Context) {
    private val pm = context.packageManager
    private val settings = context.getSharedPreferences("options", Context.MODE_PRIVATE)
    private val staged = File(context.cacheDir, "ffmpeg-updates/module.apk")

    var useModule: Boolean
        get() = settings.getBoolean("useFfmpegModule", true)
        set(value) { settings.edit().putBoolean("useFfmpegModule", value).apply() }

    private fun executable(directory: String?): File? {
        val path = directory?.let { File(it, "libffmpeg.so") } ?: return null
        return path.takeIf { it.canExecute() && File(it.parentFile, "libffprobe.so").canExecute() }
    }

    fun installed(): FfmpegInstallation? {
        val info = installedInfo() ?: return null
        if (info.longVersionCode < BuildConfig.FFMPEG_VERSION_CODE) return null
        if (pm.checkSignatures(context.packageName, MODULE_PACKAGE) != PackageManager.SIGNATURE_MATCH) return null
        val path = executable(info.applicationInfo?.nativeLibraryDir) ?: return null
        return FfmpegInstallation(info.versionName.orEmpty(), path, true)
    }

    fun active(): FfmpegInstallation? {
        if (useModule) installed()?.let { return it }
        val path = executable(context.applicationInfo.nativeLibraryDir) ?: return null
        return FfmpegInstallation(BuildConfig.FFMPEG_VERSION, path, false)
    }

    private fun installedInfo(): PackageInfo? = try {
        pm.getPackageInfo(MODULE_PACKAGE, 0)
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    /** Read and verify only the APK the user chose. Android installs it after a separate confirmation. */
    fun stage(uri: Uri) {
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IllegalArgumentException("Couldn’t open the selected document.")
        try {
            staged.parentFile?.mkdirs()
            input.use { source ->
                staged.outputStream().use { dest ->
                    val buffer = ByteArray(65536)
                    var total = 0L
                    while (true) {
                        val count = source.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= APK_SIZE_LIMIT) { "The FFmpeg package is too large." }
                        dest.write(buffer, 0, count)
                    }
                }
            }
            val flags = PackageManager.GET_SIGNING_CERTIFICATES
            val archive = pm.getPackageArchiveInfo(staged.absolutePath, flags)
                ?: throw IllegalArgumentException("Choose a valid Cove FFmpeg Module APK.")
            require(archive.packageName == MODULE_PACKAGE) { "Choose a Cove FFmpeg Module APK." }
            val key = pm.getPackageInfo(context.packageName, flags).signingInfo?.apkContentsSigners?.toSet()
            val signer = archive.signingInfo?.apkContentsSigners?.toSet()
            require(!key.isNullOrEmpty() && key == signer) { "The APK was signed by a different publisher." }
            require(archive.longVersionCode >= BuildConfig.FFMPEG_VERSION_CODE) {
                "This module is older than Cove’s bundled FFmpeg."
            }
            require(archive.longVersionCode > (installedInfo()?.longVersionCode ?: 0)) {
                "This version is already installed or a newer version is available on this device."
            }
            ZipFile(staged).use { zip ->
                require(Build.SUPPORTED_ABIS.any { abi ->
                    zip.getEntry("lib/$abi/libffmpeg.so") != null && zip.getEntry("lib/$abi/libffprobe.so") != null
                }) { "This module does not include FFmpeg for your device." }
            }
        } catch (e: Exception) {
            staged.delete()
            throw e
        }
    }

    fun installer(): Intent {
        check(staged.isFile) { "Choose the module APK again." }
        val uri = FileProvider.getUriForFile(context, context.packageName + ".ffmpeg-updates", staged)
        return Intent(Intent.ACTION_VIEW).setDataAndType(uri, APK_MIME)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}
