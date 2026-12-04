package com.ciftbalon.reader

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.RectF
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/** Kelime defteri kartı: balonun İngilizcesi ve Türkçesi (resim ve/veya metin). */
class Card(
    val id: String,
    val comic: String,
    val page: Int,
    var enText: String?,
    var trText: String?,
    val hasTrImage: Boolean,
    var box: Int,
    var due: Long,
    val created: Long,
) {
    fun toJson() = JSONObject().apply {
        put("id", id); put("comic", comic); put("page", page)
        put("en", enText ?: JSONObject.NULL); put("tr", trText ?: JSONObject.NULL)
        put("trImg", hasTrImage); put("box", box); put("due", due); put("created", created)
    }

    companion object {
        fun fromJson(o: JSONObject) = Card(
            o.getString("id"), o.optString("comic"), o.optInt("page"),
            if (o.isNull("en")) null else o.optString("en"),
            if (o.isNull("tr")) null else o.optString("tr"),
            o.optBoolean("trImg"), o.optInt("box"), o.optLong("due"), o.optLong("created"),
        )
    }
}

/** Basit aralıklı tekrar (Leitner kutuları). */
object Notebook {
    private val INTERVAL_DAYS = intArrayOf(0, 1, 3, 7, 16, 35)
    private const val DAY = 86_400_000L

    private fun dir(ctx: Context) = File(ctx.filesDir, "notebook").apply { mkdirs() }
    private fun index(ctx: Context) = File(dir(ctx), "cards.json")
    fun enImage(ctx: Context, c: Card) = File(dir(ctx), "${c.id}_en.jpg")
    fun trImage(ctx: Context, c: Card) = File(dir(ctx), "${c.id}_tr.jpg")

    fun load(ctx: Context): MutableList<Card> = try {
        val arr = JSONArray(index(ctx).readText())
        MutableList(arr.length()) { Card.fromJson(arr.getJSONObject(it)) }
    } catch (e: Exception) {
        ArrayList()
    }

    fun save(ctx: Context, cards: List<Card>) {
        val arr = JSONArray()
        cards.forEach { arr.put(it.toJson()) }
        index(ctx).writeText(arr.toString())
    }

    fun dueCount(ctx: Context): Int {
        val now = System.currentTimeMillis()
        return load(ctx).count { it.due <= now }
    }

    /** Sayfanın [region] kısmını (İngilizce koordinatlarda) keser ve deftere ekler. */
    fun add(ctx: Context, p: PageData, region: RectF, comic: String, enText: String?, trText: String?): Card {
        val en = crop(p.en, region, 1f, 1f)
        val tr = p.tr?.let { crop(it, region, it.width / p.en.width.toFloat(), it.height / p.en.height.toFloat()) }
        val now = System.currentTimeMillis()
        val card = Card(now.toString(36), comic, p.index, enText, trText, tr != null, 0, now, now)
        write(en, enImage(ctx, card))
        tr?.let { write(it, trImage(ctx, card)) }
        val cards = load(ctx)
        cards.add(card)
        save(ctx, cards)
        return card
    }

    fun delete(ctx: Context, c: Card) {
        enImage(ctx, c).delete()
        trImage(ctx, c).delete()
        save(ctx, load(ctx).filter { it.id != c.id })
    }

    fun update(ctx: Context, c: Card) {
        save(ctx, load(ctx).map { if (it.id == c.id) c else it })
    }

    /** 0 = bilemedim, 1 = zordu, 2 = bildim */
    fun grade(ctx: Context, c: Card, result: Int) {
        val now = System.currentTimeMillis()
        when (result) {
            0 -> { c.box = 0; c.due = now + 10 * 60_000L }
            1 -> { c.due = now + max(1, INTERVAL_DAYS[c.box] / 2) * DAY }
            else -> { c.box = min(c.box + 1, INTERVAL_DAYS.size - 1); c.due = now + INTERVAL_DAYS[c.box] * DAY }
        }
        update(ctx, c)
    }

    fun crop(src: Bitmap, r: RectF, sx: Float, sy: Float): Bitmap {
        val padX = r.width() * 0.08f
        val padY = r.height() * 0.08f
        val x0 = ((r.left - padX) * sx).toInt().coerceIn(0, src.width - 1)
        val y0 = ((r.top - padY) * sy).toInt().coerceIn(0, src.height - 1)
        val x1 = ((r.right + padX) * sx).toInt().coerceIn(x0 + 1, src.width)
        val y1 = ((r.bottom + padY) * sy).toInt().coerceIn(y0 + 1, src.height)
        val c = Bitmap.createBitmap(src, x0, y0, x1 - x0, y1 - y0)
        return Covers.scaleDown(c, 900)
    }

    private fun write(b: Bitmap, f: File) = FileOutputStream(f).use { b.compress(Bitmap.CompressFormat.JPEG, 88, it) }

    fun loadImage(f: File): Bitmap? = if (f.exists()) BitmapFactory.decodeFile(f.path) else null
}

/** Okuma istatistikleri: süre, sayfa, Türkçeye bakış; günlük ve toplam. */
object Stats {
    private val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    fun day(daysAgo: Int = 0): String = fmt.format(Date(System.currentTimeMillis() - daysAgo * 86_400_000L))

    fun add(prefs: SharedPreferences, key: String, v: Long) {
        val d = "stat:$key:${day()}"
        val t = "stat:$key:total"
        prefs.edit().putLong(d, prefs.getLong(d, 0) + v).putLong(t, prefs.getLong(t, 0) + v).apply()
    }

    private fun get(p: SharedPreferences, key: String, daysAgo: Int) = p.getLong("stat:$key:${day(daysAgo)}", 0)
    private fun sum(p: SharedPreferences, key: String, from: Int, to: Int) = (from until to).sumOf { get(p, key, it) }

    fun streak(p: SharedPreferences): Int {
        var d = if (get(p, "sec", 0) >= 60) 0 else 1
        var n = 0
        while (get(p, "sec", d) >= 60) { n++; d++ }
        return n
    }

    fun summary(ctx: Context, p: SharedPreferences): String {
        val cards = Notebook.load(ctx)
        val due = cards.count { it.due <= System.currentTimeMillis() }
        val todayMin = get(p, "sec", 0) / 60
        val thisPages = sum(p, "pages", 0, 7)
        val thisPeeks = sum(p, "peeks", 0, 7)
        val lastPages = sum(p, "pages", 7, 14)
        val lastPeeks = sum(p, "peeks", 7, 14)
        val sb = StringBuilder()
        sb.append("📅 Bugün: $todayMin dk · ${get(p, "pages", 0)} sayfa · ${get(p, "peeks", 0)} kez Türkçeye baktın\n")
        sb.append("🔥 Seri: ${streak(p)} gün (her gün en az 1 dk okuyunca artar)\n\n")
        sb.append("Son 7 gün: ${sum(p, "sec", 0, 7) / 60} dk · $thisPages sayfa\n")
        if (thisPages > 0) {
            val r = thisPeeks.toFloat() / thisPages
            sb.append("👁 Sayfa başına Türkçeye bakma: %.2f".format(Locale.US, r))
            if (lastPages > 0) {
                val r0 = lastPeeks.toFloat() / lastPages
                if (r0 > 0 && r < r0) sb.append("  (geçen haftadan %%%d az, harika! 👏)".format((100 * (r0 - r) / r0).toInt()))
                else if (r > r0) sb.append("  (geçen hafta %.2f idi)".format(Locale.US, r0))
            }
            sb.append("\n")
        }
        sb.append("\nToplam: ${p.getLong("stat:sec:total", 0) / 3600} sa ${(p.getLong("stat:sec:total", 0) / 60) % 60} dk · ")
        sb.append("${p.getLong("stat:pages:total", 0)} sayfa\n")
        sb.append("📒 Defter: ${cards.size} kart · bugün tekrar edilecek $due")
        return sb.toString()
    }
}
