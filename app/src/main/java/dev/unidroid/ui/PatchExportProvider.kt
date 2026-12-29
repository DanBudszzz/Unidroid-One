package dev.unidroid.ui

import android.content.ContentProvider
import android.content.ContentValues
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File

/** Grants a chosen sharing app read access to one exported ZIP, never to the game's files. */
class PatchExportProvider : ContentProvider() {
    override fun onCreate() = true
    override fun getType(uri: Uri) = "application/zip"

    private fun file(uri: Uri): File {
        val root = File(context!!.cacheDir, "patch-exports").canonicalFile
        require(uri.pathSegments.size == 1) { "Invalid patch URI" }
        val name = uri.lastPathSegment ?: error("Missing patch filename")
        require(name.endsWith(".zip") && '/' !in name && '\\' !in name) { "Invalid patch filename" }
        val file = File(root, name).canonicalFile
        require(file.parentFile == root && file.isFile) { "No such patch export" }
        return file
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        require(mode == "r") { "Patch exports are read-only" }
        return ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, selectionArgs: Array<String>?, sortOrder: String?): MatrixCursor {
        val file = file(uri)
        val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(columns).apply {
            addRow(columns.map { column ->
                when (column) { OpenableColumns.DISPLAY_NAME -> file.name; OpenableColumns.SIZE -> file.length(); else -> null }
            }.toTypedArray())
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?) = 0
}
