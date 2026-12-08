package com.elainalisten.comic.source

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.graphics.BitmapFactory
import android.provider.DocumentsContract as Documents
import android.provider.DocumentsContract.Document
import com.elainalisten.comic.data.ComicPage
import com.elainalisten.comic.data.ComicWork
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

internal class LocalComicSource(private val resolver: ContentResolver) : ComicSource {
    override fun identify(reference: String): String? {
        val uri = Uri.parse(reference)
        if (uri.scheme != ContentResolver.SCHEME_CONTENT || !Documents.isTreeUri(uri)) return null
        return "${uri.authority}/${Documents.getTreeDocumentId(uri)}"
    }

    override suspend fun read(reference: String): ComicImport = withContext(Dispatchers.IO) {
        val id = identify(reference) ?: throw ComicSourceException("请选择图片目录")
        val tree = Uri.parse(reference)
        val documentId = Documents.getTreeDocumentId(tree)
        val document = Documents.buildDocumentUriUsingTree(tree, documentId)
        try {
            val name = resolver.query(document, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
                ?: throw ComicSourceException("目录不可读，请重新授权")
            val children = Documents.buildChildDocumentsUriUsingTree(tree, documentId)
            val files = resolver.query(children, arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
                Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE), null, null, null)?.use { cursor ->
                buildList<Picture> {
                    while (cursor.moveToNext()) {
                        coroutineContext.ensureActive()
                        if (cursor.getString(2)?.startsWith("image/") == true) {
                            val child = cursor.getString(0) ?: continue
                            add(Picture(child, cursor.getString(1) ?: child,
                                if (cursor.isNull(3)) null else cursor.getLong(3)))
                        }
                    }
                }
            } ?: throw ComicSourceException("目录不可读，请重新授权")
            val pages = files.sortedWith(compareBy<Picture, String>(naturalOrder) { it.name }.thenBy { it.id })
                .mapIndexed { index, file ->
                    coroutineContext.ensureActive()
                    val uri = Documents.buildDocumentUriUsingTree(tree, file.id)
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    try {
                        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                    } catch (_: java.io.FileNotFoundException) {
                        // Keep the page in the sequence so the reader can offer a retry.
                    }
                    ComicPage("local:$id", "main", index, uri.toString(),
                        bounds.outWidth.takeIf { it > 0 }, bounds.outHeight.takeIf { it > 0 }, file.bytes)
                }
            val imported = singleChapter(ComicWork("local:$id", "local", id, name, null, reference,
                pages.firstOrNull()?.reference, 0, System.currentTimeMillis()), pages)
            resolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            imported
        } catch (_: SecurityException) {
            throw ComicSourceException("目录授权已失效，请重新选择原目录")
        }
    }

    private data class Picture(val id: String, val name: String, val bytes: Long?)

    companion object {
        private val chunks = Regex("[0-9]+|[^0-9]+")
        private val naturalOrder = Comparator<String> { a, b ->
            val left = chunks.findAll(a).map { it.value }.iterator()
            val right = chunks.findAll(b).map { it.value }.iterator()
            while (left.hasNext() && right.hasNext()) {
                val x = left.next()
                val y = right.next()
                val result = if (x[0] in '0'..'9' && y[0] in '0'..'9') {
                    val xn = x.trimStart('0')
                    val yn = y.trimStart('0')
                    xn.length.compareTo(yn.length).takeIf { it != 0 } ?: xn.compareTo(yn)
                } else x.compareTo(y, ignoreCase = true)
                if (result != 0) return@Comparator result
            }
            left.hasNext().compareTo(right.hasNext()).takeIf { it != 0 } ?: a.compareTo(b)
        }
    }
}
