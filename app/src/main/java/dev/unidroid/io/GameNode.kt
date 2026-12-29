package dev.unidroid.io

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.util.zip.ZipFile

/** A file or folder in a game the user gave us, wherever it lives. */
interface GameNode {
    val name: String
    val isDirectory: Boolean
    val size: Long
    fun children(): List<GameNode>
    fun open(): InputStream

    fun child(name: String): GameNode? = children().firstOrNull { it.name.equals(name, ignoreCase = true) }

    /** Walks a relative path like "Managed/Assembly-CSharp.dll". */
    fun resolve(path: String): GameNode? {
        var node: GameNode = this
        for (part in path.split('/').filter { it.isNotEmpty() }) {
            node = node.child(part) ?: return null
        }
        return node
    }

    /** All files below this node as (relativePath, node). */
    fun walkFiles(prefix: String = ""): Sequence<Pair<String, GameNode>> = sequence {
        for (c in children()) {
            val rel = if (prefix.isEmpty()) c.name else "$prefix/${c.name}"
            if (c.isDirectory) yieldAll(c.walkFiles(rel)) else yield(rel to c)
        }
    }

    /** Reads up to [max] bytes from the start of the file. */
    fun head(max: Int): ByteArray = open().use { input ->
        val buf = ByteArray(max)
        var n = 0
        while (n < max) {
            val r = input.read(buf, n, max - n)
            if (r < 0) break
            n += r
        }
        buf.copyOf(n)
    }
}

class FileNode(val file: File) : GameNode {
    override val name: String get() = file.name
    override val isDirectory: Boolean get() = file.isDirectory
    override val size: Long get() = file.length()
    private val kids by lazy {
        (file.listFiles() ?: emptyArray()).sortedBy { it.name.lowercase() }.map { FileNode(it) }
    }
    override fun children(): List<GameNode> = kids
    override fun open(): InputStream = FileInputStream(file)
}

/** A folder picked through the Storage Access Framework (no special permission needed). */
class SafNode private constructor(
    private val resolver: ContentResolver,
    private val treeUri: Uri,
    private val documentId: String,
    override val name: String,
    override val isDirectory: Boolean,
    override val size: Long,
) : GameNode {

    private val kids by lazy { if (isDirectory) queryChildren() else emptyList() }

    override fun children(): List<GameNode> = kids

    override fun open(): InputStream {
        val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)
        return resolver.openInputStream(uri) ?: error("Cannot open $name")
    }

    private fun queryChildren(): List<GameNode> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, documentId)
        val out = ArrayList<GameNode>()
        resolver.query(uri, COLUMNS, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0)
                val n = c.getString(1) ?: continue
                val mime = c.getString(2)
                val sz = if (c.isNull(3)) 0L else c.getLong(3)
                out += SafNode(resolver, treeUri, id, n, mime == DocumentsContract.Document.MIME_TYPE_DIR, sz)
            }
        }
        out.sortBy { it.name.lowercase() }
        return out
    }

    companion object {
        private val COLUMNS = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
        )

        fun fromTree(resolver: ContentResolver, treeUri: Uri): SafNode {
            val id = DocumentsContract.getTreeDocumentId(treeUri)
            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
            var name = id.substringAfterLast('/').substringAfterLast(':')
            resolver.query(docUri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) name = it.getString(0) ?: name
            }
            return SafNode(resolver, treeUri, id, name, true, 0)
        }
    }
}

/** Read-only view of a zip as a tree (used to look into a downloaded game and to rebuild a packaged one). */
class ZipNode private constructor(
    private val zip: ZipFile,
    private val entryName: String?,
    override val name: String,
) : GameNode {
    private val dirs = LinkedHashMap<String, ZipNode>()
    private val files = LinkedHashMap<String, ZipNode>()

    override val isDirectory: Boolean get() = entryName == null
    override val size: Long get() = entryName?.let { zip.getEntry(it)?.size } ?: 0L
    override fun children(): List<GameNode> = dirs.values.toList() + files.values.toList()
    override fun open(): InputStream = zip.getInputStream(zip.getEntry(entryName ?: error("directory")))

    companion object {
        fun of(zip: ZipFile): ZipNode {
            val root = ZipNode(zip, null, "")
            for (e in zip.entries()) {
                if (e.isDirectory || e.name.endsWith("\\")) continue
                val parts = GameZip.parts(e.name) ?: continue
                var dir = root
                for (p in parts.dropLast(1)) dir = dir.dirs.getOrPut(p) { ZipNode(zip, null, p) }
                dir.files[parts.last()] = ZipNode(zip, e.name, parts.last())
            }
            return root
        }
    }
}
