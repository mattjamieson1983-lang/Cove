package app.cove

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.provider.MediaStore
import org.robolectric.Robolectric

/** Simulate Android allocating a different document URI for each published file. */
internal class DownloadsProvider : ContentProvider() {
    private var nextId = 1
    val deleted = mutableListOf<Uri>()

    override fun onCreate() = true
    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri {
        check(uri == MediaStore.Downloads.EXTERNAL_CONTENT_URI)
        check(values?.getAsInteger(MediaStore.Downloads.IS_PENDING) == 1)
        return Uri.withAppendedPath(uri, (nextId++).toString())
    }

    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?): Int {
        check(values?.getAsInteger(MediaStore.Downloads.IS_PENDING) == 0)
        return 1
    }

    override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int {
        deleted.add(uri)
        return 1
    }
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
        args: Array<out String>?, sort: String?): Cursor? = null

    companion object {
        fun install(firstId: Int = 1, authority: String = MediaStore.AUTHORITY): DownloadsProvider =
            Robolectric.setupContentProvider(DownloadsProvider::class.java, authority).apply { nextId = firstId }
    }
}
