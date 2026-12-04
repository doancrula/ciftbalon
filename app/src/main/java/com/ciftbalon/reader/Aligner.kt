package com.ciftbalon.reader

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * İngilizce ve Türkçe sayfaları resimlerine bakarak eşleştirir.
 * Türkçe sürümde fazladan kapak/çevirmen sayfası, eksik reklam sayfası vb. varsa
 * her İngilizce sayfanın hangi Türkçe sayfaya karşılık geldiğini bulur (-1 = karşılığı yok).
 */
object Aligner {
    private const val TW = 16
    private const val TH = 24
    private const val GAP = 0.6f
    private const val MAX_MATCH = 1.1f

    private fun signature(src: ComicSource, i: Int): FloatArray? = try {
        val b = src.readBitmap(i, 160)
        if (b == null) null else {
            val s = Bitmap.createScaledBitmap(b, TW, TH, true)
            val px = IntArray(TW * TH)
            s.getPixels(px, 0, TW, 0, 0, TW, TH)
            val v = FloatArray(px.size) {
                val c = px[it]
                ((c shr 16 and 0xff) * 0.299f + (c shr 8 and 0xff) * 0.587f + (c and 0xff) * 0.114f)
            }
            val mean = v.average().toFloat()
            var sd = 0f
            for (x in v) sd += (x - mean) * (x - mean)
            sd = sqrt(sd / v.size).coerceAtLeast(1f)
            for (k in v.indices) v[k] = (v[k] - mean) / sd
            v
        }
    } catch (e: Throwable) {
        null
    }

    private fun cost(a: FloatArray?, b: FloatArray?): Float {
        if (a == null || b == null) return 1.2f
        var d = 0f
        for (k in a.indices) d += abs(a[k] - b[k])
        return d / a.size
    }

    fun align(en: ComicSource, tr: ComicSource, cancelled: () -> Boolean): IntArray? {
        val n = en.pageCount
        val m = tr.pageCount
        if (n == 0 || m == 0 || n > 400 || m > 400) return null
        val a = arrayOfNulls<FloatArray>(n)
        val b = arrayOfNulls<FloatArray>(m)
        for (i in 0 until n) { if (cancelled()) return null; a[i] = signature(en, i) }
        for (j in 0 until m) { if (cancelled()) return null; b[j] = signature(tr, j) }

        val dp = Array(n + 1) { FloatArray(m + 1) }
        val step = Array(n + 1) { ByteArray(m + 1) } // 0 eşleş, 1 EN atla, 2 TR atla
        for (i in 1..n) { dp[i][0] = i * GAP; step[i][0] = 1 }
        for (j in 1..m) { dp[0][j] = j * GAP; step[0][j] = 2 }
        for (i in 1..n) for (j in 1..m) {
            val match = dp[i - 1][j - 1] + cost(a[i - 1], b[j - 1])
            val skipEn = dp[i - 1][j] + GAP
            val skipTr = dp[i][j - 1] + GAP
            if (match <= skipEn && match <= skipTr) { dp[i][j] = match; step[i][j] = 0 }
            else if (skipEn <= skipTr) { dp[i][j] = skipEn; step[i][j] = 1 }
            else { dp[i][j] = skipTr; step[i][j] = 2 }
        }
        val map = IntArray(n) { -1 }
        var i = n
        var j = m
        while (i > 0 || j > 0) {
            when (step[i][j].toInt()) {
                0 -> {
                    if (cost(a[i - 1], b[j - 1]) <= MAX_MATCH) map[i - 1] = j - 1
                    i--; j--
                }
                1 -> i--
                else -> j--
            }
        }
        return map
    }

    fun encode(map: IntArray) = map.joinToString(",")
    fun decode(s: String?): IntArray? = try {
        s?.split(',')?.map { it.toInt() }?.toIntArray()
    } catch (e: Exception) {
        null
    }

    fun isIdentity(map: IntArray) = map.withIndex().all { (i, v) -> v == i }
}
