package com.ciftbalon.reader

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.LruCache
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.io.IOException
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max

class ReaderActivity : Activity(), ComicPageView.Listener {

    companion object {
        const val EXTRA_EN = "en"
        const val EXTRA_TR = "tr"
        const val EXTRA_NAME = "name"
    }

    private lateinit var pageView: ComicPageView
    private lateinit var bar: LinearLayout
    private lateinit var pageLabel: TextView
    private lateinit var seek: SeekBar
    private lateinit var trButton: Button
    private lateinit var holdButton: Button
    private lateinit var fitButton: Button
    private lateinit var panelButton: Button
    private lateinit var dirButton: Button
    private lateinit var animButton: Button
    private lateinit var nightButton: Button
    private lateinit var alignButton: Button
    private lateinit var offsetLabel: TextView
    private lateinit var nightOverlay: View

    // Çeviri / defter kartı
    private lateinit var card: LinearLayout
    private lateinit var cardEn: TextView
    private lateinit var cardTr: TextView
    private lateinit var cardTextButton: Button
    private var cardRegion: RectF? = null
    private var cardPage: PageData? = null
    private var cardEnText: String? = null
    private var cardTrText: String? = null
    private val hideCard = Runnable { closeCard() }

    private lateinit var prefs: SharedPreferences
    private lateinit var enUri: Uri
    private var trUri: Uri? = null
    private var comicName = ""

    private val io = Executors.newSingleThreadExecutor()
    private val alignExec = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var speaker: Speaker? = null

    @Volatile private var en: ComicSource? = null
    @Volatile private var tr: ComicSource? = null
    @Volatile private var offset = 0
    @Volatile private var map: IntArray? = null
    @Volatile private var destroyed = false
    private var aligning = false
    private var count = 0
    private var index = 0
    private var generation = 0
    private var pendingAtEnd = false
    private var animating = false
    private var animatePages = true
    private var showCardAfterPeek = false
    private lateinit var cardButton: Button
    private lateinit var cropButton: Button
    private var resumedAt = 0L
    private val seen = HashSet<Int>()
    private val cache = HashMap<Int, PageData>()
    private val loading = HashSet<Int>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        prefs = getSharedPreferences("reader", MODE_PRIVATE)
        enUri = Uri.parse(intent.getStringExtra(EXTRA_EN) ?: run { finish(); return })
        trUri = intent.getStringExtra(EXTRA_TR)?.let(Uri::parse)
        comicName = intent.getStringExtra(EXTRA_NAME) ?: ""
        index = prefs.getInt("page:$enUri", 0)
        offset = prefs.getInt("offset:$enUri", 0)
        animatePages = prefs.getBoolean("animate", true)
        showCardAfterPeek = prefs.getBoolean("showCard", false)
        buildUi()
        applyBrightness(prefs.getInt("brightness", 0))
        hideSystemUi()

        io.execute {
            try {
                val e = ComicSource.open(this, enUri)
                val t = trUri?.let { u -> try { ComicSource.open(this, u) } catch (x: Exception) { null } }
                main.post {
                    if (destroyed) { e.close(); t?.close(); return@post }
                    en = e; tr = t; count = e.pageCount
                    if (count == 0) { toast("Arşivde resim bulunamadı"); finish(); return@post }
                    if (trUri != null && t == null) toast("Türkçe dosya açılamadı")
                    prefs.edit().putInt("count:$enUri", count).apply()
                    index = index.coerceIn(0, count - 1)
                    seek.max = count - 1
                    updateButtons()
                    showIndex(false)
                    if (t != null) startAlign(force = false)
                }
            } catch (x: Exception) {
                main.post { toast("Açılamadı: ${x.message}"); finish() }
            }
        }
    }

    // ---------- Sayfa yükleme ----------

    private fun showIndex(atEnd: Boolean) {
        closeCard()
        updateLabel()
        prefs.edit().putInt("page:$enUri", index).apply()
        if (seen.add(index)) Stats.add(prefs, "pages", 1)
        val cached = cache[index]
        if (cached != null) {
            pageView.setPage(cached, atEnd)
        } else {
            pageView.setPage(null, false)
            pendingAtEnd = atEnd
            request(index)
        }
        request(index + 1)
        request(index - 1)
        cache.keys.filter { abs(it - index) > 2 }.forEach { cache.remove(it) }
    }

    private fun request(i: Int) {
        if (i !in 0 until count || cache.containsKey(i) || !loading.add(i)) return
        val gen = generation
        io.execute {
            val pd = try { buildPage(i) } catch (t: Throwable) { null }
            main.post {
                loading.remove(i)
                if (destroyed || gen != generation) return@post
                if (pd == null) {
                    if (i == index) toast("Sayfa ${i + 1} açılamadı")
                    return@post
                }
                cache[i] = pd
                if (i == index) pageView.setPage(pd, pendingAtEnd)
            }
        }
    }

    private fun trIndexFor(i: Int): Int {
        val m = map
        val b = if (m != null && i < m.size) m[i] else i
        return if (b < 0) -1 else b + offset
    }

    private fun buildPage(i: Int): PageData {
        val e = en ?: throw IOException()
        val enBmp = e.readBitmap(i, 2400) ?: throw IOException("çözülemedi")
        val t = tr
        val ti = trIndexFor(i)
        val trBmp = if (t != null && ti in 0 until t.pageCount) t.readBitmap(ti, 2400) else null
        return PageData.create(i, enBmp, trBmp)
    }

    private fun reload() {
        generation++
        cache.clear()
        loading.clear()
        updateButtons()
        showIndex(false)
    }

    private fun changeOffset(d: Int) {
        offset += d
        prefs.edit().putInt("offset:$enUri", offset).apply()
        reload()
    }

    private fun startAlign(force: Boolean) {
        val e = en ?: return
        val t = tr ?: return
        val key = "map:$enUri|$trUri"
        if (!force) {
            Aligner.decode(prefs.getString(key, null))?.let { if (it.size == e.pageCount) { map = it; reload(); return } }
        }
        if (aligning) return
        aligning = true
        updateButtons()
        alignExec.execute {
            val m = try { Aligner.align(e, t) { destroyed } } catch (x: Throwable) { null }
            main.post {
                aligning = false
                if (destroyed) return@post
                if (m == null) { updateButtons(); if (force) toast("Hizalama yapılamadı"); return@post }
                prefs.edit().putString(key, Aligner.encode(m)).apply()
                map = m
                val shifted = !Aligner.isIdentity(m)
                if (shifted || force) {
                    offset = 0
                    prefs.edit().putInt("offset:$enUri", 0).apply()
                    if (shifted) toast("Türkçe sayfalar otomatik hizalandı ✔") else toast("Sayfalar zaten hizalı ✔")
                    reload()
                } else updateButtons()
            }
        }
    }

    // ---------- Sayfa geçişi ----------

    private fun goTo(newIndex: Int, atEnd: Boolean, dir: Int) {
        if (animating) return
        if (!animatePages || pageView.width == 0) {
            index = newIndex
            showIndex(atEnd)
            return
        }
        animating = true
        val w = pageView.width * 0.35f
        val sign = if (pageView.rtl) -dir else dir
        pageView.animate().translationX(-sign * w).alpha(0f).setDuration(110).withEndAction {
            index = newIndex
            showIndex(atEnd)
            pageView.translationX = sign * w
            pageView.animate().translationX(0f).alpha(1f).setDuration(160).withEndAction { animating = false }.start()
        }.start()
    }

    override fun onNextPage() {
        if (count == 0) return
        if (index < count - 1) goTo(index + 1, false, 1) else finishedComic()
    }

    override fun onPrevPage() {
        if (index > 0) goTo(index - 1, true, -1) else toast("İlk sayfa")
    }

    private fun finishedComic() {
        val next = LibraryState.nextAfter(enUri.toString())
        val b = AlertDialog.Builder(this).setTitle("Bitti! 🎉")
        if (next != null) {
            b.setMessage("Sıradaki: ${next.en.name}")
                .setPositiveButton("Aç") { _, _ ->
                    startActivity(Intent(this, ReaderActivity::class.java).apply {
                        putExtra(EXTRA_EN, next.en.uri.toString())
                        putExtra(EXTRA_NAME, next.en.name)
                        next.tr?.let { putExtra(EXTRA_TR, it.uri.toString()) }
                    })
                    finish()
                }
        } else b.setMessage("Bu son sayfaydı.")
        b.setNegativeButton("Kütüphane") { _, _ -> finish() }
            .setNeutralButton("Burada kal", null)
            .show()
    }

    // ---------- ComicPageView.Listener ----------

    override fun onToggleUi() {
        if (bar.visibility == View.VISIBLE) {
            bar.visibility = View.GONE
            hideSystemUi()
        } else {
            seek.progress = index
            updateLabel()
            bar.visibility = View.VISIBLE
        }
    }

    override fun onPeek() {
        Stats.add(prefs, "peeks", 1)
        prefs.edit().putInt("peeks:$enUri", prefs.getInt("peeks:$enUri", 0) + 1).apply()
    }

    override fun onRegionPicked(region: RectF, hadTranslation: Boolean) {
        // Türkçe sayfası olan yerde kart isteğe bağlı; Türkçesi yoksa çeviri için kart her zaman açılır
        if (hadTranslation && !showCardAfterPeek) return
        val p = pageView.currentPage() ?: return
        main.removeCallbacks(hideCard)
        cardRegion = region
        cardPage = p
        cardEnText = null
        cardTrText = null
        pageView.highlight = region
        val lp = card.layoutParams as FrameLayout.LayoutParams
        lp.gravity = (if (region.centerY() > p.en.height / 2f) Gravity.TOP else Gravity.BOTTOM) or Gravity.CENTER_HORIZONTAL
        card.layoutParams = lp
        card.visibility = View.VISIBLE
        if (hadTranslation) {
            cardEn.visibility = View.GONE
            cardTr.visibility = View.GONE
            cardTextButton.visibility = View.VISIBLE
            main.postDelayed(hideCard, 6000)
        } else {
            cardTextButton.visibility = View.GONE
            showCardText()
        }
    }

    /** Balondaki yazıyı okur, gösterir ve Türkçeye çevirir. */
    private fun showCardText() {
        main.removeCallbacks(hideCard)
        cardTextButton.visibility = View.GONE
        cardEn.visibility = View.VISIBLE
        cardTr.visibility = View.VISIBLE
        cardEn.text = "Yazı okunuyor…"
        cardTr.text = ""
        withEnText { text ->
            if (text == null) {
                cardEn.text = "Yazı okunamadı 😕"
                return@withEnText
            }
            cardEn.text = text
            cardTr.text = "Çevriliyor…"
            TextTools.translate(text) { res, err ->
                cardTrText = res
                cardTr.text = res ?: err
            }
        }
    }

    private fun withEnText(cb: (String?) -> Unit) {
        cardEnText?.let { cb(it); return }
        val p = cardPage ?: return
        val r = cardRegion ?: return
        val crop = Notebook.crop(p.en, r, 1f, 1f)
        TextTools.ocr(crop) { text ->
            if (cardPage !== p || cardRegion !== r) return@ocr
            cardEnText = text
            cb(text)
        }
    }

    private fun speakCard() {
        main.removeCallbacks(hideCard)
        withEnText { text ->
            if (text == null) { toast("Yazı okunamadı"); return@withEnText }
            if (speaker == null) speaker = Speaker(this)
            speaker?.speak(text)
        }
    }

    private fun saveCard() {
        main.removeCallbacks(hideCard)
        val p = cardPage ?: return
        val r = cardRegion ?: return
        val c = Notebook.add(this, p, r, comicName, cardEnText, cardTrText)
        toast("Deftere eklendi 📒")
        // Metni sonradan doldur (sesli okuma ve çeviri için)
        if (c.enText == null) {
            TextTools.ocr(Notebook.crop(p.en, r, 1f, 1f)) { text ->
                if (text == null) return@ocr
                c.enText = text
                if (!c.hasTrImage) {
                    TextTools.translate(text) { res, _ -> c.trText = res; Notebook.update(this, c) }
                } else Notebook.update(this, c)
            }
        }
        closeCard()
    }

    private fun closeCard() {
        if (!::card.isInitialized) return
        main.removeCallbacks(hideCard)
        card.visibility = View.GONE
        pageView.highlight = null
        cardRegion = null
        cardPage = null
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_PAGE_DOWN -> { pageView.pageForward(); true }
        KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_PAGE_UP -> { pageView.pageBackward(); true }
        KeyEvent.KEYCODE_DPAD_RIGHT -> { if (pageView.rtl) pageView.pageBackward() else pageView.pageForward(); true }
        KeyEvent.KEYCODE_DPAD_LEFT -> { if (pageView.rtl) pageView.pageForward() else pageView.pageBackward(); true }
        else -> super.onKeyDown(keyCode, event)
    }

    // ---------- Sayfa ızgarası (CDisplay'deki küçük resimler) ----------

    private fun showPageGrid() {
        val e = en ?: return
        val thumbs = LruCache<Int, Bitmap>(90)
        val exec = Executors.newFixedThreadPool(2)
        val grid = GridView(this).apply {
            numColumns = 3
            verticalSpacing = dp(6)
            horizontalSpacing = dp(6)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            setBackgroundColor(0xFF111111.toInt())
        }
        val itemH = dp(170)
        grid.adapter = object : BaseAdapter() {
            override fun getCount(): Int = this@ReaderActivity.count
            override fun getItem(position: Int) = position
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val cell = (convertView as? FrameLayout) ?: FrameLayout(this@ReaderActivity).apply {
                    layoutParams = AbsListView.LayoutParams(MATCH_PARENT, itemH)
                    addView(ImageView(context).apply {
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        setBackgroundColor(0xFF2A2A2A.toInt())
                    }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                    addView(TextView(context).apply {
                        setTextColor(Color.WHITE)
                        setPadding(dp(6), dp(2), dp(6), dp(2))
                    }, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.END))
                }
                val image = cell.getChildAt(0) as ImageView
                val label = cell.getChildAt(1) as TextView
                label.text = "${position + 1}"
                label.setBackgroundColor(if (position == index) 0xFFFFB300.toInt() else 0x99000000.toInt())
                cell.tag = position
                val b = thumbs.get(position)
                if (b != null) image.setImageBitmap(b) else {
                    image.setImageDrawable(null)
                    exec.execute {
                        val bmp = try { e.readBitmap(position, 320) } catch (t: Throwable) { null }
                        if (bmp != null) main.post {
                            thumbs.put(position, bmp)
                            if (cell.tag == position) image.setImageBitmap(bmp)
                        }
                    }
                }
                return cell
            }
        }
        val dialog = AlertDialog.Builder(this)
            .setView(grid)
            .setOnDismissListener { exec.shutdownNow() }
            .create()
        grid.setOnItemClickListener { _, _, pos, _ ->
            dialog.dismiss()
            index = pos
            showIndex(false)
        }
        dialog.show()
        grid.setSelection(index)
    }

    // ---------- Arayüz ----------

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun smallButton(text: String = "", onClick: () -> Unit) = Button(this).apply {
        this.text = text
        isAllCaps = false
        textSize = 13f
        setOnClickListener { onClick() }
    }

    private fun buildUi() {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        pageView = ComicPageView(this).also {
            it.listener = this
            it.fit = try { ComicPageView.Fit.valueOf(prefs.getString("fitMode", "PAGE")!!) } catch (e: Exception) { ComicPageView.Fit.PAGE }
            it.revealWholePage = prefs.getBoolean("holdWholePage", true)
            it.panelMode = prefs.getBoolean("panelMode", false)
            it.rtl = prefs.getBoolean("rtl:$enUri", false)
            it.cropBorders = prefs.getBoolean("crop", false)
            it.setColorFilter(ColorAdjust.filter(
                prefs.getInt("cContrast", 100), prefs.getInt("cBright", 0), prefs.getInt("cSat", 100)))
        }
        root.addView(pageView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        nightOverlay = View(this).apply {
            setBackgroundColor(0x7A1A0A00)
            visibility = if (prefs.getBoolean("night", false)) View.VISIBLE else View.GONE
        }
        root.addView(nightOverlay, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        // --- Çeviri kartı ---
        card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(0xF0202024.toInt())
                cornerRadius = dp(16).toFloat()
            }
            setPadding(dp(14), dp(10), dp(14), dp(6))
            visibility = View.GONE
            isClickable = true
        }
        cardEn = TextView(this).apply { setTextColor(Color.WHITE); textSize = 17f; setTextIsSelectable(true) }
        cardTr = TextView(this).apply {
            setTextColor(0xFFFFC94D.toInt()); textSize = 16f
            setPadding(0, dp(6), 0, dp(4)); setTextIsSelectable(true)
        }
        val cardRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        cardTextButton = smallButton("Aa Yazı + çeviri") { showCardText() }
        cardRow.addView(smallButton("🔊 Dinle") { speakCard() })
        cardRow.addView(cardTextButton)
        cardRow.addView(smallButton("⭐ Deftere") { saveCard() })
        cardRow.addView(smallButton("✕") { closeCard() })
        card.addView(cardEn)
        card.addView(cardTr)
        card.addView(cardRow)
        root.addView(card, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            setMargins(dp(12), dp(24), dp(12), dp(24))
        })

        // --- Alt menü ---
        bar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xE6202020.toInt())
            setPadding(dp(12), dp(8), dp(12), dp(14))
            visibility = View.GONE
            isClickable = true
        }
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        pageLabel = TextView(this).apply { setTextColor(Color.WHITE); textSize = 14f }
        top.addView(pageLabel, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        top.addView(smallButton("▦ Sayfalar") { showPageGrid() })
        top.addView(smallButton("📒 Defter") { startActivity(Intent(this, NotebookActivity::class.java)) })

        seek = SeekBar(this).apply {
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                    if (fromUser) pageLabel.text = "${p + 1} / $count"
                }
                override fun onStartTrackingTouch(sb: SeekBar) {}
                override fun onStopTrackingTouch(sb: SeekBar) { index = sb.progress; showIndex(false) }
            })
        }

        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        trButton = smallButton { pageView.showTurkish = !pageView.showTurkish; updateButtons() }
        holdButton = smallButton {
            pageView.revealWholePage = !pageView.revealWholePage
            prefs.edit().putBoolean("holdWholePage", pageView.revealWholePage).apply(); updateButtons()
        }
        fitButton = smallButton {
            val all = ComicPageView.Fit.values()
            pageView.fit = all[(pageView.fit.ordinal + 1) % all.size]
            prefs.edit().putString("fitMode", pageView.fit.name).apply(); updateButtons()
        }
        panelButton = smallButton {
            pageView.panelMode = !pageView.panelMode
            prefs.edit().putBoolean("panelMode", pageView.panelMode).apply(); updateButtons()
        }
        dirButton = smallButton {
            pageView.rtl = !pageView.rtl
            prefs.edit().putBoolean("rtl:$enUri", pageView.rtl).apply(); updateButtons()
        }
        animButton = smallButton {
            animatePages = !animatePages
            prefs.edit().putBoolean("animate", animatePages).apply(); updateButtons()
        }
        nightButton = smallButton {
            val on = nightOverlay.visibility != View.VISIBLE
            nightOverlay.visibility = if (on) View.VISIBLE else View.GONE
            prefs.edit().putBoolean("night", on).apply(); updateButtons()
        }
        cardButton = smallButton {
            showCardAfterPeek = !showCardAfterPeek
            prefs.edit().putBoolean("showCard", showCardAfterPeek).apply(); updateButtons()
        }
        cropButton = smallButton {
            pageView.cropBorders = !pageView.cropBorders
            prefs.edit().putBoolean("crop", pageView.cropBorders).apply(); updateButtons()
        }
        val colorButton = smallButton("🎨 Renk") { showColorDialog() }
        buttons.addView(colorButton)
        buttons.addView(cropButton)
        listOf(trButton, holdButton, cardButton, fitButton, panelButton, dirButton, animButton, nightButton).forEach { buttons.addView(it) }
        val scroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(buttons) }

        val brightRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val brightLabel = TextView(this).apply { setTextColor(Color.WHITE); text = "☀" ; textSize = 18f; setPadding(0, 0, dp(8), 0) }
        val bright = SeekBar(this).apply {
            max = 100
            progress = prefs.getInt("brightness", 0)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) { if (fromUser) applyBrightness(p) }
                override fun onStartTrackingTouch(sb: SeekBar) {}
                override fun onStopTrackingTouch(sb: SeekBar) { prefs.edit().putInt("brightness", sb.progress).apply() }
            })
        }
        brightRow.addView(brightLabel)
        brightRow.addView(bright, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))

        val offRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        offsetLabel = TextView(this).apply { setTextColor(Color.WHITE); textSize = 13f }
        alignButton = smallButton { startAlign(force = true) }
        offRow.addView(smallButton("−") { changeOffset(-1) }, LinearLayout.LayoutParams(dp(52), WRAP_CONTENT))
        offRow.addView(offsetLabel, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { leftMargin = dp(6) })
        offRow.addView(smallButton("+") { changeOffset(+1) }, LinearLayout.LayoutParams(dp(52), WRAP_CONTENT))
        offRow.addView(alignButton)

        bar.addView(top)
        bar.addView(seek)
        bar.addView(scroll)
        bar.addView(brightRow)
        bar.addView(offRow)
        root.addView(bar, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
        setContentView(root)
        updateButtons()
    }

    /** Renk ayarı penceresi: hazır ayarlar + kontrast / parlaklık / doygunluk kaydırıcıları. */
    private fun showColorDialog() {
        var contrast = prefs.getInt("cContrast", 100)
        var bright = prefs.getInt("cBright", 0)
        var sat = prefs.getInt("cSat", 100)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(8))
        }
        fun applyColor() = pageView.setColorFilter(ColorAdjust.filter(contrast, bright, sat))

        val sliders = ArrayList<Pair<SeekBar, (Int) -> Unit>>()
        fun slider(label: String, min: Int, max: Int, value: Int, onChange: (Int) -> Unit): SeekBar {
            val t = TextView(this).apply { textSize = 14f }
            fun upd(v: Int) { t.text = "$label: $v" }
            upd(value)
            val sb = SeekBar(this).apply {
                this.max = max - min
                progress = value - min
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                        upd(p + min)
                        if (fromUser) { onChange(p + min); applyColor() }
                    }
                    override fun onStartTrackingTouch(s: SeekBar) {}
                    override fun onStopTrackingTouch(s: SeekBar) {}
                })
            }
            box.addView(t)
            box.addView(sb)
            sliders.add(sb to { v: Int -> sb.progress = v - min })
            return sb
        }

        val presetRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        box.addView(HorizontalScrollView(this).apply { addView(presetRow) })
        slider("Kontrast %", 50, 200, contrast) { contrast = it }
        slider("Parlaklık", -100, 100, bright) { bright = it }
        slider("Renk doygunluğu %", 0, 200, sat) { sat = it }
        for (pr in ColorAdjust.PRESETS) {
            presetRow.addView(smallButton(pr.name) {
                contrast = pr.contrast; bright = pr.bright; sat = pr.sat
                sliders[0].second(contrast); sliders[1].second(bright); sliders[2].second(sat)
                applyColor()
            })
        }
        AlertDialog.Builder(this)
            .setTitle("Renk ayarı")
            .setView(box)
            .setPositiveButton("Tamam", null)
            .setOnDismissListener {
                prefs.edit().putInt("cContrast", contrast).putInt("cBright", bright).putInt("cSat", sat).apply()
            }
            .show()
    }

    private fun applyBrightness(v: Int) {
        val lp = window.attributes
        lp.screenBrightness = if (v <= 0) WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE else max(0.02f, v / 100f)
        window.attributes = lp
    }

    private fun updateLabel() {
        pageLabel.text = "${index + 1} / $count"
    }

    private fun updateButtons() {
        val hasTr = trUri != null
        trButton.text = if (pageView.showTurkish) "Sayfa: Türkçe" else "Sayfa: İngilizce"
        trButton.isEnabled = hasTr
        holdButton.text = if (pageView.revealWholePage) "Basılı tut: Tüm sayfa" else "Basılı tut: Balon"
        cardButton.text = if (showCardAfterPeek) "Kart: Açık" else "Kart: Kapalı"
        cropButton.text = if (pageView.cropBorders) "Kenar kırp: Açık" else "Kenar kırp: Kapalı"
        fitButton.text = when (pageView.fit) {
            ComicPageView.Fit.PAGE -> "Sığdır: Sayfa"
            ComicPageView.Fit.WIDTH -> "Sığdır: Genişlik"
            ComicPageView.Fit.HEIGHT -> "Sığdır: Yükseklik"
        }
        panelButton.text = if (pageView.panelMode) "Panel modu: Açık" else "Panel modu: Kapalı"
        dirButton.text = if (pageView.rtl) "Yön: Sağdan sola" else "Yön: Soldan sağa"
        animButton.text = if (animatePages) "Geçiş: Kaydır" else "Geçiş: Yok"
        nightButton.text = if (nightOverlay.visibility == View.VISIBLE) "Gece: Açık" else "Gece: Kapalı"
        val sign = if (offset > 0) "+" else ""
        offsetLabel.text = when {
            !hasTr -> "Türkçe eş yok · basılı tutunca yazı tanıma + çeviri"
            aligning -> "Türkçe sayfalar hizalanıyor…"
            else -> "TR kayma: $sign$offset" + if (map != null && !Aligner.isIdentity(map!!)) " (oto ✔)" else ""
        }
        alignButton.text = "Oto-hizala"
        alignButton.isEnabled = hasTr && !aligning
    }

    @Suppress("DEPRECATION")
    private fun hideSystemUi() {
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            or View.SYSTEM_UI_FLAG_FULLSCREEN
            or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemUi()
    }

    override fun onResume() {
        super.onResume()
        resumedAt = SystemClock.elapsedRealtime()
    }

    override fun onPause() {
        super.onPause()
        val secs = (SystemClock.elapsedRealtime() - resumedAt) / 1000
        if (resumedAt > 0 && secs in 1..(6 * 3600)) Stats.add(prefs, "sec", secs)
        resumedAt = 0
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    override fun onDestroy() {
        destroyed = true
        generation++
        main.removeCallbacksAndMessages(null)
        speaker?.shutdown()
        val e = en
        val t = tr
        alignExec.shutdownNow()
        io.execute { try { e?.close(); t?.close() } catch (_: Exception) {} }
        io.shutdown()
        super.onDestroy()
    }
}
