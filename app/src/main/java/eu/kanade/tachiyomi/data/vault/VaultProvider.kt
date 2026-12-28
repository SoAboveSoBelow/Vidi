// AM (ENCRYPTED_DOWNLOADS) -->
package eu.kanade.tachiyomi.data.vault

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import mihon.app.di.appGraph

/**
 * Opens the addresses [VaultFiles] gives out. Not exported: they are for this app's
 * own player and readers, and mean nothing once it has closed.
 */
class VaultProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
        requireNotNull(context).appGraph.vaultFiles.open(uri)

    /** ffmpeg asks what a file is called before it opens it. */
    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor = MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply { addRow(arrayOf("video.mkv")) }

    override fun getType(uri: Uri): String =
        if (uri.pathSegments.firstOrNull() == VaultFiles.Part.Audio.name) "audio/*" else "video/*"

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
}
// <-- AM (ENCRYPTED_DOWNLOADS)
