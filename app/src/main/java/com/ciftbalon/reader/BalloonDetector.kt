package com.ciftbalon.reader

import android.graphics.Bitmap
import android.graphics.RectF
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Ekranda gösterilen sayfa: İngilizce resim, (varsa) Türkçe resim ve balon tespiti için küçük gri kopya. */
class PageData(
    val index: Int,
    val en: Bitmap,
    val tr: Bitmap?,
    val luma: ByteArray,
    val ww: Int,
    val wh: Int,
) {
    private var cropCache: RectF? = null

    /** Sayfanın kenarlarındaki düz beyaz/siyah boşluk kırpıldıktan sonra kalan alan. */
    fun cropRect(): RectF {
        cropCache?.let { return it }
        val lum = luma
        fun l(x: Int, y: Int) = lum[y * ww + x].toInt() and 0xff
        val border = ArrayList<Int>()
        for (x in 0 until ww step 2) { border.add(l(x, 0)); border.add(l(x, wh - 1)) }
        for (y in 0 until wh step 2) { border.add(l(0, y)); border.add(l(ww - 1, y)) }
        border.sort()
        val bg = border[border.size / 2]
        fun rowPlain(y: Int, x0: Int, x1: Int): Boolean {
            var ok = 0
            for (x in x0 until x1) if (kotlin.math.abs(l(x, y) - bg) <= 28) ok++
            return ok >= (x1 - x0) * 0.985f
        }
        fun colPlain(x: Int, y0: Int, y1: Int): Boolean {
            var ok = 0
            for (y in y0 until y1) if (kotlin.math.abs(l(x, y) - bg) <= 28) ok++
            return ok >= (y1 - y0) * 0.985f
        }
        val maxX = (ww * 0.25f).toInt()
        val maxY = (wh * 0.25f).toInt()
        var top = 0; while (top < maxY && rowPlain(top, 0, ww)) top++
        var bottom = wh - 1; while (wh - 1 - bottom < maxY && rowPlain(bottom, 0, ww)) bottom--
        var left = 0; while (left < maxX && colPlain(left, top, bottom + 1)) left++
        var right = ww - 1; while (ww - 1 - right < maxX && colPlain(right, top, bottom + 1)) right--
        val sx = en.width / ww.toFloat()
        val sy = en.height / wh.toFloat()
        val m = 1 // bir piksel pay
        val r = RectF(
            max(0, left - m) * sx, max(0, top - m) * sy,
            min(ww, right + 1 + m) * sx, min(wh, bottom + 1 + m) * sy,
        )
        cropCache = r
        return r
    }

    private var panelCache: List<RectF>? = null
    private var panelCacheRtl = false

    /** Sayfadaki paneller, okuma sırasıyla (İngilizce bitmap koordinatlarında). */
    fun panels(rtl: Boolean): List<RectF> {
        panelCache?.let { if (panelCacheRtl == rtl) return it }
        val sx = en.width / ww.toFloat()
        val sy = en.height / wh.toFloat()
        val list = PanelDetector.detect(luma, ww, wh, rtl).map {
            RectF(it.left * sx, it.top * sy, it.right * sx, it.bottom * sy)
        }
        panelCache = list
        panelCacheRtl = rtl
        return list
    }

    companion object {
        private const val WORK_SIDE = 1000f

        fun create(index: Int, en: Bitmap, tr: Bitmap?): PageData {
            val s = min(1f, WORK_SIDE / max(en.width, en.height))
            val ww = max(1, (en.width * s).roundToInt())
            val wh = max(1, (en.height * s).roundToInt())
            val small = if (s < 1f) Bitmap.createScaledBitmap(en, ww, wh, true) else en
            val px = IntArray(ww * wh)
            small.getPixels(px, 0, ww, 0, 0, ww, wh)
            if (small !== en) small.recycle()
            val luma = ByteArray(ww * wh) { i ->
                val c = px[i]
                (((c shr 16 and 0xff) * 299 + (c shr 8 and 0xff) * 587 + (c and 0xff) * 114) / 1000).toByte()
            }
            return PageData(index, en, tr, luma, ww, wh)
        }
    }
}

/** Basılı tutulduğunda Türkçesi gösterilecek alan. Koordinatlar İngilizce bitmap pikselleri cinsindendir. */
sealed class Reveal {
    /** Balonun şekli: [mask] çalışma (küçük) ölçeğinde, ([left],[top]) ofsetiyle. */
    class Balloon(val mask: Bitmap, val left: Int, val top: Int) : Reveal() {
        fun contains(p: PageData, xEn: Float, yEn: Float): Boolean {
            val x = (xEn * p.ww / p.en.width).toInt() - left
            val y = (yEn * p.wh / p.en.height).toInt() - top
            if (x < 0 || y < 0 || x >= mask.width || y >= mask.height) return false
            return (mask.getPixel(x, y) ushr 24) > 0
        }

        override fun bounds(p: PageData): RectF {
            val sx = p.en.width / p.ww.toFloat()
            val sy = p.en.height / p.wh.toFloat()
            return RectF(left * sx, top * sy, (left + mask.width) * sx, (top + mask.height) * sy)
        }
    }

    /** Balon bulunamazsa parmağın etrafında yuvarlak bir "büyüteç". */
    class Lens(val x: Float, val y: Float, val radius: Float) : Reveal() {
        override fun bounds(p: PageData) = RectF(
            max(0f, x - radius), max(0f, y - radius),
            min(p.en.width.toFloat(), x + radius), min(p.en.height.toFloat(), y + radius),
        )
    }

    /** Alanın İngilizce bitmap üzerindeki dikdörtgeni (deftere kaydetmek / yazı tanımak için). */
    abstract fun bounds(p: PageData): RectF
}

object BalloonDetector {

    fun detect(p: PageData, xEn: Float, yEn: Float): Reveal {
        val ww = p.ww
        val wh = p.wh
        val lens = Reveal.Lens(xEn, yEn, min(p.en.width, p.en.height) * 0.15f)
        val sx = (xEn * ww / p.en.width).toInt()
        val sy = (yEn * wh / p.en.height).toInt()
        if (sx !in 0 until ww || sy !in 0 until wh) return lens

        val lum = p.luma
        fun l(i: Int) = lum[i].toInt() and 0xff

        // 1) Parmak çoğu zaman yazının (koyu) üstündedir: en yakın açık renkli pikseli bul.
        val r = max(6, (ww * 0.02f).toInt())
        var seed = -1
        var best = Int.MAX_VALUE
        for (dy in -r..r) {
            val y = sy + dy
            if (y !in 0 until wh) continue
            for (dx in -r..r) {
                val x = sx + dx
                if (x !in 0 until ww) continue
                val d = dx * dx + dy * dy
                if (d < best && l(y * ww + x) >= 190) {
                    best = d
                    seed = y * ww + x
                }
            }
        }
        if (seed < 0) return lens
        val threshold = max(150, l(seed) - 50)

        // 2) Açık renkli bölgeyi doldur (balonun içi).
        val n = ww * wh
        val maxCount = (n * 0.22f).toInt()
        val region = BooleanArray(n)
        val stack = IntArray(n)
        var sp = 0
        stack[sp++] = seed
        region[seed] = true
        var count = 0
        var minX = ww; var minY = wh; var maxX = 0; var maxY = 0
        while (sp > 0) {
            val i = stack[--sp]
            if (++count > maxCount) return lens // sayfa arka planına taştı → balon değil
            val x = i % ww
            val y = i / ww
            if (x < minX) minX = x
            if (x > maxX) maxX = x
            if (y < minY) minY = y
            if (y > maxY) maxY = y
            if (x > 0) { val j = i - 1; if (!region[j] && l(j) >= threshold) { region[j] = true; stack[sp++] = j } }
            if (x < ww - 1) { val j = i + 1; if (!region[j] && l(j) >= threshold) { region[j] = true; stack[sp++] = j } }
            if (y > 0) { val j = i - ww; if (!region[j] && l(j) >= threshold) { region[j] = true; stack[sp++] = j } }
            if (y < wh - 1) { val j = i + ww; if (!region[j] && l(j) >= threshold) { region[j] = true; stack[sp++] = j } }
        }
        if (count < n * 0.0012f) return lens // çok küçük, muhtemelen harfin içi

        // 3) Yerel kutu (kenar boşluklu).
        val pad = 4
        val bx0 = max(0, minX - pad)
        val by0 = max(0, minY - pad)
        val bx1 = min(ww - 1, maxX + pad)
        val by1 = min(wh - 1, maxY + pad)
        val bw = bx1 - bx0 + 1
        val bh = by1 - by0 + 1
        var local = BooleanArray(bw * bh)
        for (y in 0 until bh) {
            val src = (by0 + y) * ww + bx0
            for (x in 0 until bw) local[y * bw + x] = region[src + x]
        }

        // 4) Delikleri (harfleri) doldur: dışarıdan ulaşılamayan her şey balonun içidir.
        val outside = BooleanArray(bw * bh)
        val st = IntArray(bw * bh)
        var p2 = 0
        fun seedOutside(i: Int) {
            if (!local[i] && !outside[i]) { outside[i] = true; st[p2++] = i }
        }
        for (x in 0 until bw) { seedOutside(x); seedOutside((bh - 1) * bw + x) }
        for (y in 0 until bh) { seedOutside(y * bw); seedOutside(y * bw + bw - 1) }
        while (p2 > 0) {
            val i = st[--p2]
            val x = i % bw
            val y = i / bw
            if (x > 0) seedOutside(i - 1)
            if (x < bw - 1) seedOutside(i + 1)
            if (y > 0) seedOutside(i - bw)
            if (y < bh - 1) seedOutside(i + bw)
        }
        for (i in local.indices) if (!local[i] && !outside[i]) local[i] = true

        // 5) Balonun çizgisini de kapsayacak kadar genişlet.
        local = dilate(local, bw, bh, 2)

        val px = IntArray(bw * bh) { if (local[it]) -0x1000000 else 0 }
        val mask = Bitmap.createBitmap(px, bw, bh, Bitmap.Config.ARGB_8888)
        return Reveal.Balloon(mask, bx0, by0)
    }

    private fun dilate(src: BooleanArray, w: Int, h: Int, r: Int): BooleanArray {
        val tmp = BooleanArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            var v = false
            var xx = max(0, x - r)
            val e = min(w - 1, x + r)
            while (xx <= e && !v) { v = src[y * w + xx]; xx++ }
            tmp[y * w + x] = v
        }
        val out = BooleanArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            var v = false
            var yy = max(0, y - r)
            val e = min(h - 1, y + r)
            while (yy <= e && !v) { v = tmp[yy * w + x]; yy++ }
            out[y * w + x] = v
        }
        return out
    }
}
