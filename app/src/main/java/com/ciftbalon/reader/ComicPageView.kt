package com.ciftbalon.reader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Sayfayı gösterir. Dokunma bölgeleri (sol %30 geri, sağ %30 ileri, orta menü),
 * iki parmakla / çift dokunarak yakınlaştırma, kaydırma ve
 * BASILI TUTUNCA balonun öbür dildeki halini gösterme.
 */
class ComicPageView(context: Context) : View(context) {

    interface Listener {
        fun onNextPage()
        fun onPrevPage()
        fun onToggleUi()
        fun onNoTranslation()
    }

    var listener: Listener? = null

    var fitWidth = false
        set(value) {
            field = value
            userMatrix.reset()
            computeBase()
            clamp()
            invalidate()
        }

    /** true ise tüm sayfa Türkçe gösterilir; basılı tutunca İngilizcesi görünür. */
    var showTurkish = false
        set(value) {
            field = value
            invalidate()
        }

    /** true: basılı tutunca TÜM sayfa öbür dilde görünür. false: sadece parmağın altındaki balon. */
    var revealWholePage = true

    private var page: PageData? = null
    private val baseMatrix = Matrix()
    private val userMatrix = Matrix()
    private val drawMatrix = Matrix()
    private val inverse = Matrix()
    private val pageMatrix = Matrix()
    private val maskMatrix = Matrix()
    private val layerRect = RectF()
    private val contentR = RectF()
    private val pts = FloatArray(2)
    private val values = FloatArray(9)
    private val lensPath = Path()
    private val density = resources.displayMetrics.density

    private var reveal: Reveal? = null
    private var revealing = false
    private var lastDetectX = 0f
    private var lastDetectY = 0f
    private var scaling = false

    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val maskPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f * density
        color = 0xCCFFB300.toInt()
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.GRAY
        textSize = 16f * resources.displayMetrics.scaledDensity
        textAlign = Paint.Align.CENTER
    }

    fun setPage(p: PageData?, startAtEnd: Boolean) {
        page = p
        reveal = null
        revealing = false
        userMatrix.reset()
        computeBase()
        if (startAtEnd && p != null) {
            val r = contentRect()
            if (r.bottom > height) userMatrix.postTranslate(0f, height - r.bottom)
        }
        clamp()
        invalidate()
    }

    // ---------- Sayfa çevirme (CDisplay gibi: genişliğe sığdırmada önce aşağı kaydırır) ----------

    fun pageForward() {
        val r = contentRect()
        if (r.bottom > height + 2) {
            userMatrix.postTranslate(0f, -min(height * 0.85f, r.bottom - height))
            clamp(); invalidate()
        } else listener?.onNextPage()
    }

    fun pageBackward() {
        val r = contentRect()
        if (r.top < -2) {
            userMatrix.postTranslate(0f, min(height * 0.85f, -r.top))
            clamp(); invalidate()
        } else listener?.onPrevPage()
    }

    // ---------- Dokunma ----------

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true

        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            val f = e.x / width
            when {
                f < 0.3f -> pageBackward()
                f > 0.7f -> pageForward()
                else -> listener?.onToggleUi()
            }
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (currentScale() > 1.05f) userMatrix.reset() else userMatrix.postScale(2.5f, 2.5f, e.x, e.y)
            clamp(); invalidate()
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (scaling) return true
            userMatrix.postTranslate(-dx, -dy)
            clamp(); invalidate()
            return true
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            if (scaling) return false
            val canPanX = contentRect().width() > width + 1
            if (!canPanX && abs(vx) > 1.5f * abs(vy) && abs(vx) > 600) {
                if (vx < 0) listener?.onNextPage() else listener?.onPrevPage()
            }
            return true
        }

        override fun onLongPress(e: MotionEvent) = startReveal(e.x, e.y)
    })

    private val scaler = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(d: ScaleGestureDetector): Boolean {
            scaling = true
            return true
        }

        override fun onScale(d: ScaleGestureDetector): Boolean {
            val cur = currentScale()
            val target = (cur * d.scaleFactor).coerceIn(1f, 6f)
            val f = target / cur
            userMatrix.postScale(f, f, d.focusX, d.focusY)
            clamp(); invalidate()
            return true
        }

        override fun onScaleEnd(d: ScaleGestureDetector) {
            scaling = false
        }
    })

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (revealing) {
            when (e.actionMasked) {
                MotionEvent.ACTION_MOVE -> moveReveal(e.x, e.y)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> endReveal()
            }
            return true
        }
        scaler.onTouchEvent(e)
        gestures.onTouchEvent(e)
        return true
    }

    // ---------- Basılı tutunca çeviri ----------

    private fun startReveal(x: Float, y: Float) {
        val p = page ?: return
        if (p.tr == null) {
            listener?.onNoTranslation()
            return
        }
        revealing = true
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        parent?.requestDisallowInterceptTouchEvent(true)
        if (revealWholePage) invalidate() else detectAt(p, x, y)
    }

    private fun moveReveal(x: Float, y: Float) {
        if (revealWholePage) return
        val p = page ?: return
        val cur = reveal
        toBitmap(x, y)
        if (cur is Reveal.Balloon && cur.contains(p, pts[0], pts[1])) return
        if (hypot(x - lastDetectX, y - lastDetectY) < 10 * density) {
            // Mercek parmağı takip etsin ama tespiti her pikselde tekrar yapmayalım
            if (cur is Reveal.Lens) {
                reveal = Reveal.Lens(pts[0], pts[1], cur.radius)
                invalidate()
            }
            return
        }
        detectAt(p, x, y)
    }

    private fun detectAt(p: PageData, x: Float, y: Float) {
        lastDetectX = x
        lastDetectY = y
        toBitmap(x, y)
        reveal = BalloonDetector.detect(p, pts[0], pts[1])
        invalidate()
    }

    private fun endReveal() {
        revealing = false
        reveal = null
        invalidate()
    }

    /** Ekran noktasını İngilizce bitmap koordinatına çevirir (sonuç [pts] içinde). */
    private fun toBitmap(x: Float, y: Float) {
        updateDraw()
        drawMatrix.invert(inverse)
        pts[0] = x; pts[1] = y
        inverse.mapPoints(pts)
    }

    // ---------- Çizim ----------

    override fun onDraw(c: Canvas) {
        val p = page
        if (p == null) {
            c.drawText("Yükleniyor…", width / 2f, height / 2f, textPaint)
            return
        }
        updateDraw()
        // Basılı tutarken tüm sayfa modunda: sadece diğer dili çiz
        val swapWhole = revealing && revealWholePage && p.tr != null
        val showTr = if (swapWhole) !showTurkish else showTurkish
        val base = if (showTr && p.tr != null) p.tr else p.en
        drawPage(c, p, base)
        if (swapWhole) return

        val rv = reveal ?: return
        if (!revealing) return
        val over = (if (showTurkish) p.en else p.tr) ?: return

        when (rv) {
            is Reveal.Lens -> {
                pts[0] = rv.x; pts[1] = rv.y
                drawMatrix.mapPoints(pts)
                val r = drawMatrix.mapRadius(rv.radius)
                lensPath.reset()
                lensPath.addCircle(pts[0], pts[1], r, Path.Direction.CW)
                c.save()
                c.clipPath(lensPath)
                c.drawColor(Color.WHITE)
                drawPage(c, p, over)
                c.restore()
                c.drawCircle(pts[0], pts[1], r, ringPaint)
            }
            is Reveal.Balloon -> {
                // maske (küçük ölçek) → İngilizce bitmap → ekran
                maskMatrix.setScale(p.en.width / p.ww.toFloat(), p.en.height / p.wh.toFloat())
                maskMatrix.preTranslate(rv.left.toFloat(), rv.top.toFloat())
                maskMatrix.postConcat(drawMatrix)
                layerRect.set(0f, 0f, rv.mask.width.toFloat(), rv.mask.height.toFloat())
                maskMatrix.mapRect(layerRect)
                val save = c.saveLayer(layerRect, null)
                c.clipRect(layerRect)
                c.drawColor(Color.WHITE)
                drawPage(c, p, over)
                c.drawBitmap(rv.mask, maskMatrix, maskPaint)
                c.restoreToCount(save)
            }
        }
    }

    /** Türkçe sayfa farklı çözünürlükte olsa bile İngilizce sayfanın üstüne birebir oturtulur. */
    private fun drawPage(c: Canvas, p: PageData, bmp: Bitmap) {
        pageMatrix.setScale(p.en.width / bmp.width.toFloat(), p.en.height / bmp.height.toFloat())
        pageMatrix.postConcat(drawMatrix)
        c.drawBitmap(bmp, pageMatrix, bitmapPaint)
    }

    // ---------- Matris yardımcıları ----------

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        computeBase()
        clamp()
    }

    private fun computeBase() {
        val p = page ?: return
        if (width == 0 || height == 0) return
        val bw = p.en.width.toFloat()
        val bh = p.en.height.toFloat()
        val s = if (fitWidth) width / bw else min(width / bw, height / bh)
        baseMatrix.setScale(s, s)
        baseMatrix.postTranslate((width - bw * s) / 2f, max(0f, (height - bh * s) / 2f))
    }

    private fun updateDraw() {
        drawMatrix.set(baseMatrix)
        drawMatrix.postConcat(userMatrix)
    }

    private fun contentRect(): RectF {
        val p = page ?: return contentR.apply { setEmpty() }
        updateDraw()
        contentR.set(0f, 0f, p.en.width.toFloat(), p.en.height.toFloat())
        drawMatrix.mapRect(contentR)
        return contentR
    }

    private fun currentScale(): Float {
        userMatrix.getValues(values)
        return values[Matrix.MSCALE_X]
    }

    private fun clamp() {
        if (page == null || width == 0) return
        val r = contentRect()
        val dx = when {
            r.width() <= width -> (width - r.width()) / 2f - r.left
            r.left > 0 -> -r.left
            r.right < width -> width - r.right
            else -> 0f
        }
        val dy = when {
            r.height() <= height -> (height - r.height()) / 2f - r.top
            r.top > 0 -> -r.top
            r.bottom < height -> height - r.bottom
            else -> 0f
        }
        userMatrix.postTranslate(dx, dy)
        updateDraw()
    }
}
