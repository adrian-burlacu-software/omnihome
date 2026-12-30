package com.phoshdroid.app

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class HomeFile(val uri: Uri, val title: String, val type: String)

/** A bounded, in-memory index of names under the single directory explicitly chosen in Android. */
internal suspend fun indexHomeFiles(resolver: ContentResolver, tree: Uri): List<HomeFile> {
    val result = mutableListOf<HomeFile>()
    val queue = ArrayDeque<String>()
    val seen = mutableSetOf<String>()
    queue.add(DocumentsContract.getTreeDocumentId(tree))
    val fields = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)
    while (queue.isNotEmpty() && seen.size < 64 && result.size < 1500) {
        currentCoroutineContext().ensureActive()
        val parent = queue.removeFirst()
        if (!seen.add(parent)) continue
        val path = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent)
        resolver.query(path, fields, null, null, null)?.use { cursor ->
            while (cursor.moveToNext() && result.size < 1500) {
                currentCoroutineContext().ensureActive()
                val id = cursor.getString(0) ?: continue
                val name = cursor.getString(1)?.take(180) ?: continue
                val type = cursor.getString(2) ?: continue
                if (name.startsWith('.') || name.any(Char::isISOControl)) continue
                if (type == Document.MIME_TYPE_DIR) {
                    if (queue.size < 64) queue.add(id)
                } else result.add(HomeFile(DocumentsContract.buildDocumentUriUsingTree(tree, id), name, type))
            }
        }
    }
    return result
}
