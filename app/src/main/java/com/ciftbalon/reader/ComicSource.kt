package com.ciftbalon.reader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.github.junrar.Archive
import com.github.junrar.rarfile.FileHeader
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.Charset
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import kotlin.math.max

/** Bir çizgi roman: sıralı sayfa resimleri (CBZ/ZIP, CBR/RAR4, PDF). */
abstract class ComicSource : Closeable {
    abstract val pageCount: Int
    abstract fun read(index: Int): ByteArray
    open fun readBitmap(index: Int, maxSide: Int): Bitmap? = Images.decode(read(index), maxSide)

    companion object {
        private val IMAGE_EXT = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "avif", "heic", "jfif")

        fun isImage(name: String): Boolean {
            if (name.contains("__MACOSX") || name.substringAfterLast('/').startsWith(".")) return false
            return name.substringAfterLast('.', "").lowercase() in IMAGE_EXT
        }

        private fun magic(ctx: Context, uri: Uri): ByteArray {
            val m = ByteArray(5)
            ctx.contentResolver.openInputStream(uri)?.use { it.read(m) } ?: throw IOException("Dosya açılamadı")
            return m
        }

        /**
         * Önce dosyayı kopyalamadan açmayı dener (hızlı). Olmazsa önbelleğe kopyalar
         * ([allowCopy] false ise kopyalamaz, hata verir).
         */
        fun open(ctx: Context, uri: Uri, allowCopy: Boolean = true): ComicSource {
            val m = magic(ctx, uri)
            val isZip = m[0] == 'P'.code.toByte() && m[1] == 'K'.code.toByte()
            val isRar = String(m, 0, 4, Charsets.ISO_8859_1) == "Rar!"
            val isPdf = String(m, 0, 4, Charsets.ISO_8859_1) == "%PDF"
            if (!isZip && !isRar && !isPdf) throw IOException("Desteklenmeyen dosya biçimi")

            if (isPdf) {
                try {
                    val pfd = ctx.contentResolver.openFileDescriptor(uri, "r") ?: throw IOException()
                    return try { PdfSource(pfd) } catch (e: Exception) { pfd.close(); throw e }
                } catch (e: Exception) {
                    if (!allowCopy) throw e
                    val f = LocalCache.get(ctx, uri)
                    return PdfSource(ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY))
                }
            }

            // Kopyalamadan: dosya tanımlayıcısının /proc yolu üzerinden aç
            var pfd: ParcelFileDescriptor? = null
            try {
                pfd = ctx.contentResolver.openFileDescriptor(uri, "r") ?: throw IOException()
                val direct = File("/proc/self/fd/${pfd.fd}")
                return if (isZip) ZipSource(direct, pfd) else RarSource(direct, pfd)
            } catch (e: Throwable) {
                pfd?.close()
                if (!allowCopy) throw IOException(e)
            }
            val f = LocalCache.get(ctx, uri)
            return if (isZip) ZipSource(f, null) else RarSource(f, null)
        }
    }
}

class ZipSource(file: File, private val holder: Closeable?) : ComicSource() {
    private val zip: ZipFile = try {
        ZipFile(file).also { z -> z.entries().toList().forEach { it.name } }
    } catch (e: IllegalArgumentException) {
        ZipFile(file, Charset.forName("IBM857")) // eski Türkçe Windows arşivleri
    }
    private val entries: List<ZipEntry> = zip.entries().toList()
        .filter { !it.isDirectory && isImage(it.name) }
        .sortedWith(compareBy(NaturalOrder) { it.name })

    override val pageCount get() = entries.size

    @Synchronized
    override fun read(index: Int): ByteArray = zip.getInputStream(entries[index]).use { it.readBytes() }

    override fun close() {
        zip.close()
        holder?.close()
    }
}

class RarSource(file: File, private val holder: Closeable?) : ComicSource() {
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

    override fun close() {
        archive.close()
        holder?.close()
    }
}

class PdfSource(private val pfd: ParcelFileDescriptor) : ComicSource() {
    private val renderer = PdfRenderer(pfd)

    override val pageCount get() = renderer.pageCount

    override fun read(index: Int): ByteArray {
        val b = readBitmap(index, 2000) ?: throw IOException()
        return ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 88, it) }.toByteArray()
    }

    @Synchronized
    override fun readBitmap(index: Int, maxSide: Int): Bitmap? {
        val page = renderer.openPage(index)
        try {
            val s = maxSide.toFloat() / max(page.width, page.height)
            val w = max(1, (page.width * s).toInt())
            val h = max(1, (page.height * s).toInt())
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.WHITE)
            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            return bmp
        } finally {
            page.close()
        }
    }

    @Synchronized
    override fun close() {
        renderer.close()
        pfd.close()
    }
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

fun sha1(s: String): String =
    MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

/** Doğrudan açılamayan arşivleri önbelleğe kopyalar. */
object LocalCache {
    private const val KEEP = 6

    fun get(ctx: Context, uri: Uri): File {
        val dir = File(ctx.cacheDir, "comics").apply { mkdirs() }
        val key = sha1(uri.toString())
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

/** Kütüphanedeki kapak resimleri (bir kez üretilip saklanır). */
object Covers {
    fun file(ctx: Context, uri: Uri) = File(File(ctx.filesDir, "covers").apply { mkdirs() }, sha1(uri.toString()) + ".jpg")

    fun get(ctx: Context, uri: Uri): Bitmap? {
        val f = file(ctx, uri)
        if (f.exists()) BitmapFactory.decodeFile(f.path)?.let { return it }
        val bmp = try {
            ComicSource.open(ctx, uri, allowCopy = false).use { s ->
                if (s.pageCount > 0) s.readBitmap(0, 420) else null
            }
        } catch (e: Throwable) {
            null
        } ?: streamZipCover(ctx, uri) ?: return null
        val small = scaleDown(bmp, 420)
        try {
            FileOutputStream(f).use { small.compress(Bitmap.CompressFormat.JPEG, 82, it) }
        } catch (e: Exception) { }
        return small
    }

    /** Doğrudan açılamayan ZIP'lerde: arşivi akış olarak okuyup ilk sayfayı bul. */
    private fun streamZipCover(ctx: Context, uri: Uri): Bitmap? = try {
        var bestName: String? = null
        var bestBytes: ByteArray? = null
        ctx.contentResolver.openInputStream(uri)?.use { raw ->
            ZipInputStream(raw.buffered()).use { zis ->
                while (true) {
                    val e = zis.nextEntry ?: break
                    if (!e.isDirectory && ComicSource.isImage(e.name) &&
                        (bestName == null || NaturalOrder.compare(e.name, bestName!!) < 0)
                    ) {
                        bestName = e.name
                        bestBytes = zis.readBytes()
                    }
                }
            }
        }
        bestBytes?.let { Images.decode(it, 420) }
    } catch (e: Throwable) {
        null
    }

    fun scaleDown(b: Bitmap, maxSide: Int): Bitmap {
        val s = maxSide.toFloat() / max(b.width, b.height)
        if (s >= 1f) return b
        return Bitmap.createScaledBitmap(b, max(1, (b.width * s).toInt()), max(1, (b.height * s).toInt()), true)
    }
}

object Images {
    /** Belleği korumak için uzun kenarı yaklaşık [maxSide] olacak şekilde çözer. */
    fun decode(bytes: ByteArray, maxSide: Int = 2400): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }
}
