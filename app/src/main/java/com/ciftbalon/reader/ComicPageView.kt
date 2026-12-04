package com.ciftbalon.reader

import android.animation.ValueAnimator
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
import android.view.animation.DecelerateInterpolator
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Sayfa görüntüleyici (CDisplay tarzı):
 * - Dokunma bölgeleri: kenarlar sayfa çevirir, orta menüyü açar (sağdan sola modda ters).
 * - Sığdırma: sayfa / genişlik / yükseklik; genişlikte önce aşağı kaydırır sonra çevirir.
 * - Panel modu: her dokunuşta sıradaki panele yakınlaşır.
 * - Basılı tut: Türkçe sayfa ya da sadece balonun Türkçesi.
 */
class ComicPageView(context: Context) : View(context) {

    enum class Fit { PAGE, WIDTH, HEIGHT }

    interface Listener {
        fun onNextPage()
        fun onPrevPage()
        fun onToggleUi()
        /** Türkçe sayfa gösterilmeye başladı (istatistik için). */
        fun onPeek()
        /** Basılı tutma bitti: seçilen balonun alanı (İngilizce koordinatlarda). */
        fun onRegionPicked(region: RectF, hadTranslation: Boolean)
    }

    var listener: Listener? = null

    var fit = Fit.PAGE
        set(value) { field = value; relayout() }

    var showTurkish = false
        set(value) { field = value; invalidate() }

    /** true: basılı tutunca TÜM sayfa öbür dilde. false: sadece balon. */
    var revealWholePage = true

    /** Manga: sağdan sola okuma. */
    var rtl = false
        set(value) { field = value; panelIndex = 0; relayout() }

    var panelMode = false
        set(value) { field = value; panelIndex = 0; relayout() }

    /** Sayfa kenarlarındaki düz beyaz/siyah boşluğu kırp. */
    var cropBorders = false
        set(value) { field = value; relayout() }

    /** Renk ayarı (kontrast/parlaklık/doygunluk). */
    fun setColorFilter(f: android.graphics.ColorFilter?) {
        bitmapPaint.colorFilter = f
        invalidate()
    }

    /** Defter/çeviri kartı açıkken balonu çerçeveyle göster. */
    var highlight: RectF? = null
        set(value) { field = value; invalidate() }

    private var page: PageData? = null
    private var panelIndex = 0
    private val baseMatrix = Matrix()
    private val userMatrix = Matrix()
    private val drawMatrix = Matrix()
    private val inverse = Matrix()
    private val pageMatrix = Matrix()
    private val maskMatrix = Matrix()
    private val tmpMatrix = Matrix()
    private val layerRect = RectF()
    private val contentR = RectF()
    private val clipRect = RectF()
    private val pts = FloatArray(2)
    private val values = FloatArray(9)
    private val lensPath = Path()
    private val density = resources.displayMetrics.density

    private var reveal: Reveal? = null
    private var revealing = false
    private var lastDetectX = 0f
    private var lastDetectY = 0f
    private var scaling = false
    private var anim: ValueAnimator? = null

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

    fun currentPage() = page

    fun setPage(p: PageData?, startAtEnd: Boolean) {
        anim?.cancel()
        page = p
        reveal = null
        revealing = false
        highlight = null
        panelIndex = if (startAtEnd) Int.MAX_VALUE else 0
        relayout(startAtEnd)
    }

    private fun relayout(atEnd: Boolean = false) {
        anim?.cancel()
        userMatrix.reset()
        computeBase()
        val pn = panels()
        if (pn.isNotEmpty()) {
            panelIndex = panelIndex.coerceIn(0, pn.size - 1)
            zoomToPanel(false)
        } else {
            alignStart(atEnd)
        }
        invalidate()
    }

    private fun panels(): List<RectF> {
        val p = page ?: return emptyList()
        if (!panelMode) return emptyList()
        return p.panels(rtl)
    }

    // ---------- Sayfa çevirme ----------

    fun pageForward() {
        val pn = panels()
        if (pn.isNotEmpty()) {
            if (panelIndex < pn.size - 1) { panelIndex++; zoomToPanel(true) } else listener?.onNextPage()
            return
        }
        val r = contentRect(userMatrix)
        when {
            r.bottom > height + 2 -> animateBy(0f, -min(height * 0.85f, r.bottom - height))
            !rtl && r.right > width + 2 -> animateBy(-min(width * 0.85f, r.right - width), -r.top)
            rtl && r.left < -2 -> animateBy(min(width * 0.85f, -r.left), -r.top)
            else -> listener?.onNextPage()
        }
    }

    fun pageBackward() {
        val pn = panels()
        if (pn.isNotEmpty()) {
            if (panelIndex > 0) { panelIndex--; zoomToPanel(true) } else listener?.onPrevPage()
            return
        }
        val r = contentRect(userMatrix)
        when {
            r.top < -2 -> animateBy(0f, min(height * 0.85f, -r.top))
            !rtl && r.left < -2 -> animateBy(min(width * 0.85f, -r.left), height - r.bottom)
            rtl && r.right > width + 2 -> animateBy(-min(width * 0.85f, r.right - width), height - r.bottom)
            else -> listener?.onPrevPage()
        }
    }

    /** Yeni sayfada başlangıç konumu: üst + (soldan sağa ise sol, sağdan sola ise sağ) kenar. */
    private fun alignStart(atEnd: Boolean) {
        clampMatrix(userMatrix)
        val r = contentRect(userMatrix)
        var dx = 0f
        var dy = 0f
        if (r.height() > height) dy = if (atEnd) height - r.bottom else -r.top
        if (r.width() > width) {
            val wantLeft = (!rtl && !atEnd) || (rtl && atEnd)
            dx = if (wantLeft) -r.left else width - r.right
        }
        userMatrix.postTranslate(dx, dy)
        clampMatrix(userMatrix)
    }

    private fun zoomToPanel(animate: Boolean) {
        val pn = panels()
        if (pn.isEmpty() || width == 0) return
        val panel = pn[panelIndex.coerceIn(0, pn.size - 1)]
        layerRect.set(panel)
        baseMatrix.mapRect(layerRect)
        val s = (min(width / layerRect.width(), height / layerRect.height()) * 0.98f).coerceIn(1f, 8f)
        val target = Matrix()
        target.setScale(s, s)
        target.postTranslate(width / 2f - layerRect.centerX() * s, height / 2f - layerRect.centerY() * s)
        clampMatrix(target)
        if (animate) animateUserTo(target) else { userMatrix.set(target); invalidate() }
    }

    private fun animateBy(dx: Float, dy: Float) {
        val target = Matrix(userMatrix)
        target.postTranslate(dx, dy)
        clampMatrix(target)
        animateUserTo(target)
    }

    private fun animateUserTo(target: Matrix) {
        anim?.cancel()
        val from = FloatArray(9).also { userMatrix.getValues(it) }
        val to = FloatArray(9).also { target.getValues(it) }
        val cur = FloatArray(9)
        anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 230
            interpolator = DecelerateInterpolator()
            addUpdateListener { a ->
                val t = a.animatedValue as Float
                for (k in 0..8) cur[k] = from[k] + (to[k] - from[k]) * t
                userMatrix.setValues(cur)
                invalidate()
            }
            start()
        }
    }

    // ---------- Dokunma ----------

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            anim?.cancel()
            return true
        }

        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            val f = e.x / width
            val leftZone = f < 0.3f
            val rightZone = f > 0.7f
            when {
                leftZone -> if (rtl) pageForward() else pageBackward()
                rightZone -> if (rtl) pageBackward() else pageForward()
                else -> listener?.onToggleUi()
            }
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (currentScale() > 1.05f) {
                val t = Matrix()
                clampMatrix(t)
                animateUserTo(t)
            } else {
                val t = Matrix(userMatrix)
                t.postScale(2.5f, 2.5f, e.x, e.y)
                clampMatrix(t)
                animateUserTo(t)
            }
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (scaling) return true
            userMatrix.postTranslate(-dx, -dy)
            clampMatrix(userMatrix)
            invalidate()
            return true
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            if (scaling) return false
            if (abs(vx) < 1.5f * abs(vy) || abs(vx) < 600) return true
            val swipeLeft = vx < 0
            val forward = swipeLeft != rtl
            // Panel modunda: kaydırma bir sonraki/önceki panele (son panelden sonra sayfaya) geçer
            if (panels().isNotEmpty()) {
                if (forward) pageForward() else pageBackward()
                return true
            }
            val r = contentRect(userMatrix)
            val canPanX = r.width() > width + 1
            // Yakınlaştırılmışken de kenara dayandıysan sayfa çevir
            val atEdge = if (swipeLeft) r.right <= width + 2 else r.left >= -2
            if (!canPanX || atEdge) {
                if (forward) listener?.onNextPage() else listener?.onPrevPage()
            }
            return true
        }

        override fun onLongPress(e: MotionEvent) = startReveal(e.x, e.y)
    })

    private val scaler = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(d: ScaleGestureDetector): Boolean {
            scaling = true
            anim?.cancel()
            return true
        }

        override fun onScale(d: ScaleGestureDetector): Boolean {
            val cur = currentScale()
            val target = (cur * d.scaleFactor).coerceIn(1f, 6f)
            val f = target / cur
            userMatrix.postScale(f, f, d.focusX, d.focusY)
            clampMatrix(userMatrix)
            invalidate()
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
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        detectAt(p, x, y)
        if (p.tr == null) {
            // Türkçe sayfa yok: balonu işaretle, yazı tanıma + çeviri için bildir
            val r = reveal?.bounds(p)
            reveal = null
            if (r != null) listener?.onRegionPicked(r, false)
            return
        }
        revealing = true
        parent?.requestDisallowInterceptTouchEvent(true)
        listener?.onPeek()
        invalidate()
    }

    private fun moveReveal(x: Float, y: Float) {
        val p = page ?: return
        val cur = reveal
        toBitmap(x, y)
        if (cur is Reveal.Balloon && cur.contains(p, pts[0], pts[1])) return
        if (hypot(x - lastDetectX, y - lastDetectY) < 10 * density) {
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
        val p = page
        val r = if (p != null) reveal?.bounds(p) else null
        revealing = false
        reveal = null
        invalidate()
        if (r != null) listener?.onRegionPicked(r, true)
    }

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
        // Panel modunda sadece paneli, kırpma açıksa sadece sayfanın dolu kısmını göster
        val pn = panels()
        val clip = when {
            pn.isNotEmpty() -> pn[panelIndex.coerceIn(0, pn.size - 1)]
            cropBorders -> p.cropRect()
            else -> null
        }
        val clipSave = c.save()
        if (clip != null) {
            clipRect.set(clip)
            drawMatrix.mapRect(clipRect)
            c.clipRect(clipRect)
        }
        val swapWhole = revealing && revealWholePage && p.tr != null
        val showTr = if (swapWhole) !showTurkish else showTurkish
        val base = if (showTr && p.tr != null) p.tr else p.en
        drawPage(c, p, base)
        c.restoreToCount(clipSave)

        highlight?.let {
            layerRect.set(it)
            drawMatrix.mapRect(layerRect)
            c.drawRoundRect(layerRect, 12 * density, 12 * density, ringPaint)
        }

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

    private fun drawPage(c: Canvas, p: PageData, bmp: Bitmap) {
        pageMatrix.setScale(p.en.width / bmp.width.toFloat(), p.en.height / bmp.height.toFloat())
        pageMatrix.postConcat(drawMatrix)
        c.drawBitmap(bmp, pageMatrix, bitmapPaint)
    }

    // ---------- Matris yardımcıları ----------

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        relayout()
    }

    private fun computeBase() {
        val p = page ?: return
        if (width == 0 || height == 0) return
        val b = bounds(p)
        val bw = b.width()
        val bh = b.height()
        val s = when (fit) {
            Fit.PAGE -> min(width / bw, height / bh)
            Fit.WIDTH -> width / bw
            Fit.HEIGHT -> height / bh
        }
        baseMatrix.setScale(s, s)
        baseMatrix.postTranslate((width - bw * s) / 2f - b.left * s, (height - bh * s) / 2f - b.top * s)
    }

    /** Ekrana sığdırılan alan: kırpma açıksa kenarsız kısım, değilse tüm sayfa. */
    private fun bounds(p: PageData): RectF =
        if (cropBorders) p.cropRect() else RectF(0f, 0f, p.en.width.toFloat(), p.en.height.toFloat())

    private fun updateDraw() {
        drawMatrix.set(baseMatrix)
        drawMatrix.postConcat(userMatrix)
    }

    private fun contentRect(user: Matrix): RectF {
        val p = page ?: return contentR.apply { setEmpty() }
        tmpMatrix.set(baseMatrix)
        tmpMatrix.postConcat(user)
        contentR.set(bounds(p))
        tmpMatrix.mapRect(contentR)
        return contentR
    }

    private fun currentScale(): Float {
        userMatrix.getValues(values)
        return values[Matrix.MSCALE_X]
    }

    /** Sayfanın ekranda boşluk bırakmamasını / ortalanmasını sağlar. */
    private fun clampMatrix(m: Matrix) {
        if (page == null || width == 0) return
        val r = contentRect(m)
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
        m.postTranslate(dx, dy)
    }
}
