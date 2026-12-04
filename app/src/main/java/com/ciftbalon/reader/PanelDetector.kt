package com.ciftbalon.reader

import android.graphics.Rect
import kotlin.math.abs
import kotlin.math.max

/**
 * Panel bulucu: panellerin arasındaki boşlukları (beyaz/siyah oluklar) bularak
 * sayfayı önce satırlara, sonra sütunlara böler (XY-kesimi). Okuma sırasıyla döndürür.
 */
object PanelDetector {

    fun detect(luma: ByteArray, ww: Int, wh: Int, rtl: Boolean): List<Rect> {
        if (ww < 50 || wh < 50) return emptyList()
        // Arka plan rengi: kenar piksellerinin ortancası
        val border = ArrayList<Int>()
        for (x in 0 until ww step 3) { border.add(l(luma, x)); border.add(l(luma, (wh - 1) * ww + x)) }
        for (y in 0 until wh step 3) { border.add(l(luma, y * ww)); border.add(l(luma, y * ww + ww - 1)) }
        border.sort()
        val bg = border[border.size / 2]
        val ctx = Ctx(luma, ww, wh, bg, rtl)
        cut(ctx, Rect(0, 0, ww, wh), 0)
        val minArea = ww * wh * 0.02f
        val panels = ctx.out.filter { it.width() * it.height() >= minArea }
        return if (panels.size >= 2) panels.map { expand(it, 3, ww, wh) } else emptyList()
    }

    private class Ctx(val luma: ByteArray, val ww: Int, val wh: Int, val bg: Int, val rtl: Boolean) {
        val out = ArrayList<Rect>()
        fun gutter(i: Int) = abs(l(luma, i) - bg) <= 30
    }

    private fun l(luma: ByteArray, i: Int) = luma[i].toInt() and 0xff

    private fun cut(c: Ctx, r0: Rect, depth: Int) {
        val r = trim(c, r0) ?: return
        if (depth > 7) { c.out.add(r); return }
        val rows = segments(c, r, alongY = true)
        if (rows.size >= 2) { rows.forEach { cut(c, it, depth + 1) }; return }
        val cols = segments(c, r, alongY = false)
        if (cols.size >= 2) { (if (c.rtl) cols.reversed() else cols).forEach { cut(c, it, depth + 1) }; return }
        c.out.add(r)
    }

    private fun lineIsGutter(c: Ctx, r: Rect, alongY: Boolean, k: Int): Boolean {
        var g = 0
        val n: Int
        if (alongY) {
            val row = (r.top + k) * c.ww
            n = r.width()
            for (x in r.left until r.right) if (c.gutter(row + x)) g++
        } else {
            val x = r.left + k
            n = r.height()
            for (y in r.top until r.bottom) if (c.gutter(y * c.ww + x)) g++
        }
        return g >= n * 0.97f
    }

    private fun trim(c: Ctx, r: Rect): Rect? {
        var top = 0
        var bottom = r.height() - 1
        while (top <= bottom && lineIsGutter(c, r, true, top)) top++
        while (bottom >= top && lineIsGutter(c, r, true, bottom)) bottom--
        if (top > bottom) return null
        val r2 = Rect(r.left, r.top + top, r.right, r.top + bottom + 1)
        var left = 0
        var right = r2.width() - 1
        while (left <= right && lineIsGutter(c, r2, false, left)) left++
        while (right >= left && lineIsGutter(c, r2, false, right)) right--
        if (left > right) return null
        return Rect(r2.left + left, r2.top, r2.left + right + 1, r2.bottom)
    }

    private fun segments(c: Ctx, r: Rect, alongY: Boolean): List<Rect> {
        val len = if (alongY) r.height() else r.width()
        val dim = if (alongY) c.wh else c.ww
        val minGap = max(2, (dim * 0.005f).toInt())
        val minThick = dim * 0.06f
        val out = ArrayList<Rect>()
        var start = -1
        var last = -1
        var gap = 0
        fun close() {
            if (start < 0) return
            val thick = last - start + 1
            if (thick >= minThick) {
                out.add(
                    if (alongY) Rect(r.left, r.top + start, r.right, r.top + last + 1)
                    else Rect(r.left + start, r.top, r.left + last + 1, r.bottom)
                )
            }
        }
        for (k in 0 until len) {
            if (!lineIsGutter(c, r, alongY, k)) {
                if (start < 0) start = k
                else if (gap >= minGap) { close(); start = k }
                gap = 0
                last = k
            } else if (start >= 0) gap++
        }
        close()
        return out
    }

    private fun expand(r: Rect, m: Int, ww: Int, wh: Int) =
        Rect(max(0, r.left - m), max(0, r.top - m), minOf(ww, r.right + m), minOf(wh, r.bottom + m))
}
