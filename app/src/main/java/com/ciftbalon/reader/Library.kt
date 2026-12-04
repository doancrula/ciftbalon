package com.ciftbalon.reader

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import java.util.Locale

object Library {
    data class Entry(val name: String, val uri: Uri)

    private val EXTS = setOf("cbz", "cbr", "zip", "rar")

    /** Seçilen klasörü (alt klasörlerle birlikte) tarar. */
    fun scan(ctx: Context, tree: Uri): List<Entry> {
        val out = ArrayList<Entry>()
        walk(ctx, tree, DocumentsContract.getTreeDocumentId(tree), out, 0)
        return out
    }

    private fun walk(ctx: Context, tree: Uri, docId: String, out: MutableList<Entry>, depth: Int) {
        if (depth > 6) return
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
        val dirs = ArrayList<String>()
        ctx.contentResolver.query(
            children,
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
            ),
            null, null, null,
        )?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                val name = c.getString(1) ?: continue
                val mime = c.getString(2)
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    dirs.add(id)
                } else if (name.substringAfterLast('.', "").lowercase() in EXTS) {
                    out.add(Entry(name, DocumentsContract.buildDocumentUriUsingTree(tree, id)))
                }
            }
        }
        dirs.forEach { walk(ctx, tree, it, out, depth + 1) }
    }
}

/**
 * Dosya adından Türkçe/İngilizce eşleştirme.
 *   "Batman 001.cbz"  ↔  "Batman 001 [TR].cbz", "Batman 001 - Türkçe.cbz", "TR_Batman 001.cbz" ...
 */
object Pairing {
    private val EXT = Regex("\\.(cbz|cbr|zip|rar)$", RegexOption.IGNORE_CASE)
    private val TR = Regex("(^|[\\s._\\-\\[(])(tr|türkçe|turkce|turkish)(?=[\\s._\\-\\])]|$)", RegexOption.IGNORE_CASE)
    private val EN = Regex("(^|[\\s._\\-\\[(])(en|eng|english|ingilizce|i̇ngilizce)(?=[\\s._\\-\\])]|$)", RegexOption.IGNORE_CASE)
    private val NON_ALNUM = Regex("[^\\p{L}\\p{N}]+")

    fun isTurkish(name: String) = TR.containsMatchIn(name.replace(EXT, ""))

    fun key(name: String): String = name.replace(EXT, "")
        .replace(TR, " ")
        .replace(EN, " ")
        .lowercase(Locale.ROOT)
        .replace(NON_ALNUM, " ")
        .trim()
}
