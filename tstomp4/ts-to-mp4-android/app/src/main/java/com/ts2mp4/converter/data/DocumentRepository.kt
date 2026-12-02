package com.ts2mp4.converter.data

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import com.ts2mp4.converter.model.SegmentEncryption
import com.ts2mp4.converter.model.SourceItem
import com.ts2mp4.converter.util.M3u8Parser
import com.ts2mp4.converter.util.NaturalOrder
import com.ts2mp4.converter.util.OutputNames
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class FolderImport(
    val sources: List<SourceItem>,
    val playlistUri: String? = null,
    val outputName: String,
)

class DocumentRepository(private val context: Context) {
    private val resolver: ContentResolver = context.contentResolver

    fun persistReadPermission(uri: Uri) {
        runCatching {
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    fun persistTreePermission(uri: Uri, write: Boolean = false) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
            if (write) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0
        runCatching { resolver.takePersistableUriPermission(uri, flags) }
    }

    suspend fun sourceFromUri(uri: Uri, order: Int): SourceItem? = withContext(Dispatchers.IO) {
        val name = displayName(uri) ?: uri.lastPathSegment ?: "segment_$order.ts"
        if (!isTsName(name)) return@withContext null
        SourceItem(uri.toString(), name, size(uri), order)
    }

    suspend fun importFolder(treeUri: Uri): FolderImport = withContext(Dispatchers.IO) {
        val root = DocumentFile.fromTreeUri(context, treeUri) ?: error("Unable to open selected folder")
        val children = root.listFiles().filter { it.isFile }
        val playlists = children.filter { it.name?.endsWith(".m3u8", true) == true }
            .sortedWith { a, b -> NaturalOrder.compare(a.name.orEmpty(), b.name.orEmpty()) }
        if (playlists.isNotEmpty()) {
            parsePlaylist(root, playlists.first())
        } else {
            val sources = NaturalOrder.sort(children.mapIndexedNotNull { index, file ->
                val name = file.name ?: return@mapIndexedNotNull null
                if (!isTsName(name)) return@mapIndexedNotNull null
                SourceItem(file.uri.toString(), name, file.length(), index)
            })
            require(sources.isNotEmpty()) { "The selected folder has no .ts or .tsv files" }
            FolderImport(sources, outputName = OutputNames.fromSources(sources.map { it.name }))
        }
    }

    private fun parsePlaylist(root: DocumentFile, playlist: DocumentFile): FolderImport {
        val text = resolver.openInputStream(playlist.uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            ?: error("Unable to read ${playlist.name}")
        val parser = M3u8Parser { relative -> findRelative(root, Uri.decode(relative))?.uri?.toString() }
        val parsed = parser.parse(text)
        val sources = parsed.segments.mapIndexed { index, segment ->
            val uri = segment.uri.toUri()
            SourceItem(
                uri = segment.uri,
                name = displayName(uri) ?: segment.path.substringAfterLast('/'),
                size = size(uri),
                order = index,
                encryptionInfo = segment.keyUri?.let { SegmentEncryption(it, segment.ivHex.orEmpty()) },
                mediaSequence = segment.mediaSequence,
            )
        }
        return FolderImport(
            sources = sources,
            playlistUri = playlist.uri.toString(),
            outputName = OutputNames.fromPlaylist(playlist.name ?: "playlist.m3u8"),
        )
    }

    private fun findRelative(root: DocumentFile, relative: String): DocumentFile? {
        var current = root
        for (component in relative.replace('\\', '/').split('/').filter { it.isNotBlank() }) {
            current = current.findFile(component) ?: return null
        }
        return current
    }

    private fun displayName(uri: Uri): String? = query(uri, OpenableColumns.DISPLAY_NAME) { getString(0) }

    private fun size(uri: Uri): Long = query(uri, OpenableColumns.SIZE) { if (isNull(0)) 0L else getLong(0) } ?: 0L

    private fun <T> query(uri: Uri, column: String, read: Cursor.() -> T): T? = runCatching {
        resolver.query(uri, arrayOf(column), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.read() else null
        }
    }.getOrNull()

    private fun isTsName(name: String): Boolean = name.endsWith(".ts", true) || name.endsWith(".tsv", true)
}
