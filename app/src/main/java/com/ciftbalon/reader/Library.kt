package com.ciftbalon.reader

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import java.util.Locale

object Library {
    data class Entry(val name: String, val uri: Uri)

    private val EXTS = setOf("cbz", "cbr", "zip", "rar", "pdf")
    private val MIMES = setOf(
        "application/pdf",
        "application/vnd.comicbook+zip", "application/vnd.comicbook-rar", "application/x-cbz",
        "application/x-cbr", "application/zip", "application/x-zip-compressed",
        "application/vnd.rar", "application/x-rar-compressed",
    )

    fun isComic(name: String, mime: String?) =
        name.substringAfterLast('.', "").lowercase() in EXTS || (mime != null && mime in MIMES)

    /** Tarama sonucu: bulunanlar + bulunamazsa ne olduğunu anlamak için diğer dosyalar. */
    class ScanResult(val entries: List<Entry>, val others: List<String>, val folders: Int)

    /** Seçilen klasörü (alt klasörlerle birlikte) tarar. */
    fun scan(ctx: Context, tree: Uri): ScanResult {
        val out = ArrayList<Entry>()
        val others = ArrayList<String>()
        val folders = intArrayOf(0)
        walk(ctx, tree, DocumentsContract.getTreeDocumentId(tree), out, others, folders, 0)
        return ScanResult(out, others, folders[0])
    }

    /** "Dosya seç" ile tek tek seçilmiş bir dosyanın adını bulur. */
    fun displayName(ctx: Context, uri: Uri): String? = try {
        ctx.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
    } catch (e: Exception) {
        null
    }

    private fun walk(
        ctx: Context, tree: Uri, docId: String, out: MutableList<Entry>,
        others: MutableList<String>, folders: IntArray, depth: Int,
    ) {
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
                } else if (isComic(name, mime)) {
                    out.add(Entry(name, DocumentsContract.buildDocumentUriUsingTree(tree, id)))
                } else {
                    others.add(name)
                }
            }
        }
        folders[0] += dirs.size
        dirs.forEach { walk(ctx, tree, it, out, others, folders, depth + 1) }
    }
}

/**
 * Dosya adından Türkçe/İngilizce eşleştirme.
 *   "Batman 001.cbz"  ↔  "Batman 001 [TR].cbz", "Batman 001 - Türkçe.cbz", "TR_Batman 001.cbz" ...
 */
object Pairing {
    private val EXT = Regex("\\.(cbz|cbr|zip|rar|pdf)$", RegexOption.IGNORE_CASE)
    private val EN_TAG = Regex("\\s*[\\[(](en|eng|english)[\\])]", RegexOption.IGNORE_CASE)

    /** Ekranda gösterilecek ad: uzantı ve [EN] etiketi olmadan. */
    fun display(name: String) = name.replace(EXT, "").replace(EN_TAG, "").replace(EN, " ")
        .trim(' ', '-', '_', '.').replace(Regex("\\s+"), " ")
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
