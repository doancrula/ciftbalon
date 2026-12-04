package com.ciftbalon.reader

import android.graphics.ColorFilter
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter

/** CDisplay'deki renk ayarları gibi: kontrast, parlaklık, doygunluk. */
object ColorAdjust {
    class Preset(val name: String, val contrast: Int, val bright: Int, val sat: Int)

    val PRESETS = listOf(
        Preset("Normal", 100, 0, 100),
        Preset("Koyu", 125, -15, 110),
        Preset("Daha koyu", 145, -30, 115),
        Preset("Canlı", 115, 0, 140),
        Preset("Soluk tarama", 135, -10, 125),
        Preset("Siyah-beyaz", 115, 0, 0),
    )

    /** contrast: 50..200 (%), bright: -100..100, sat: 0..200 (%) */
    fun filter(contrast: Int, bright: Int, sat: Int): ColorFilter? {
        if (contrast == 100 && bright == 0 && sat == 100) return null
        val m = ColorMatrix()
        m.setSaturation(sat / 100f)
        val c = contrast / 100f
        val t = (1f - c) * 128f + bright * 1.28f
        m.postConcat(
            ColorMatrix(
                floatArrayOf(
                    c, 0f, 0f, 0f, t,
                    0f, c, 0f, 0f, t,
                    0f, 0f, c, 0f, t,
                    0f, 0f, 0f, 1f, 0f,
                )
            )
        )
        return ColorMatrixColorFilter(m)
    }
}
