package com.ciftbalon.reader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import com.github.junrar.Archive
import com.github.junrar.rarfile.FileHeader
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.Charset
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import kotlin.math.max

/** Bir çizgi roman arşivi: sıralı sayfa resimleri. */
abstract class ComicSource : Closeable {
    abstract val pageCount: Int
    abstract fun read(index: Int): ByteArray

    companion object {
        private val IMAGE_EXT = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "avif", "heic")

        fun isImage(name: String): Boolean {
            if (name.contains("__MACOSX") || name.substringAfterLast('/').startsWith(".")) return false
            return name.substringAfterLast('.', "").lowercase() in IMAGE_EXT
        }

        fun open(ctx: Context, uri: Uri): ComicSource {
            val file = LocalCache.get(ctx, uri)
            val magic = ByteArray(4)
            FileInputStream(file).use { it.read(magic) }
            return when {
                magic[0] == 'P'.code.toByte() && magic[1] == 'K'.code.toByte() -> ZipSource(file)
                magic[0] == 'R'.code.toByte() && magic[1] == 'a'.code.toByte() &&
                    magic[2] == 'r'.code.toByte() && magic[3] == '!'.code.toByte() -> RarSource(file)
                else -> throw IOException("Desteklenmeyen arşiv biçimi")
            }
        }
    }
}

class ZipSource(file: File) : ComicSource() {
    private val zip: ZipFile = try {
        ZipFile(file).also { z -> z.entries().toList() } // isimleri UTF-8 okumayı dene
    } catch (e: Exception) {
        ZipFile(file, Charset.forName("IBM857")) // eski Türkçe Windows arşivleri
    }
    private val entries: List<ZipEntry> = zip.entries().toList()
        .filter { !it.isDirectory && isImage(it.name) }
        .sortedWith(compareBy(NaturalOrder) { it.name })

    override val pageCount get() = entries.size

    @Synchronized
    override fun read(index: Int): ByteArray = zip.getInputStream(entries[index]).use { it.readBytes() }

    override fun close() = zip.close()
}

class RarSource(file: File) : ComicSource() {
    private val archive = Archive(file)
    private val headers: List<FileHeader> = archive.fileHeaders
        .filter { !it.isDirectory && isImage(it.fileName) }
        .sortedWith(compareBy(NaturalOrder) { it.fileName })

    override val pageCount get() = headers.size

    @Synchronized
    override fun read(index: Int): ByteArray {
        val out = ByteArrayOutputStream()
        archive.extractFile(headers[index], out)
        return out.toByteArray()
    }

    override fun close() = archive.close()
}

/** "sayfa2" < "sayfa10" olacak şekilde doğal sıralama. */
object NaturalOrder : Comparator<String> {
    private val parts = Regex("\\d+|\\D+")
    override fun compare(a: String, b: String): Int {
        val ta = parts.findAll(a.lowercase()).map { it.value }.toList()
        val tb = parts.findAll(b.lowercase()).map { it.value }.toList()
        for (i in 0 until minOf(ta.size, tb.size)) {
            val x = ta[i]
            val y = tb[i]
            val c = if (x[0].isDigit() && y[0].isDigit()) {
                val xs = x.trimStart('0')
                val ys = y.trimStart('0')
                if (xs.length != ys.length) xs.length - ys.length else xs.compareTo(ys)
            } else x.compareTo(y)
            if (c != 0) return c
        }
        return ta.size - tb.size
    }
}

/** ZipFile/RAR rastgele erişim istediği için arşivi önbelleğe kopyalar. */
object LocalCache {
    private const val KEEP = 10

    fun get(ctx: Context, uri: Uri): File {
        val dir = File(ctx.cacheDir, "comics").apply { mkdirs() }
        val key = MessageDigest.getInstance("SHA-1").digest(uri.toString().toByteArray())
            .joinToString("") { "%02x".format(it) }
        val file = File(dir, key)
        val size = querySize(ctx, uri)
        if (file.exists() && (size <= 0 || file.length() == size)) {
            file.setLastModified(System.currentTimeMillis())
            return file
        }
        val tmp = File(dir, "$key.part")
        ctx.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(tmp).use { input.copyTo(it, 1 shl 16) }
        } ?: throw IOException("Dosya açılamadı")
        tmp.renameTo(file)
        dir.listFiles()?.filter { !it.name.endsWith(".part") }
            ?.sortedByDescending { it.lastModified() }
            ?.drop(KEEP)?.forEach { it.delete() }
        return file
    }

    private fun querySize(ctx: Context, uri: Uri): Long = try {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
            if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else -1L
        } ?: -1L
    } catch (e: Exception) {
        -1L
    }
}

object Images {
    /** Belleği korumak için uzun kenarı en fazla [maxSide] olacak şekilde çözer. */
    fun decode(bytes: ByteArray, maxSide: Int = 2400): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / sample > maxSide) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }
}
