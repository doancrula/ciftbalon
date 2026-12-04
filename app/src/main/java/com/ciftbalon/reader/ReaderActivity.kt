package com.ciftbalon.reader

import android.app.Activity
import android.content.SharedPreferences
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.io.IOException
import java.util.concurrent.Executors
import kotlin.math.abs

class ReaderActivity : Activity(), ComicPageView.Listener {

    companion object {
        const val EXTRA_EN = "en"
        const val EXTRA_TR = "tr"
    }

    private lateinit var pageView: ComicPageView
    private lateinit var bar: LinearLayout
    private lateinit var pageLabel: TextView
    private lateinit var seek: SeekBar
    private lateinit var trButton: Button
    private lateinit var fitButton: Button
    private lateinit var holdButton: Button
    private lateinit var offsetLabel: TextView
    private lateinit var prefs: SharedPreferences
    private lateinit var enUri: Uri
    private var trUri: Uri? = null

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    @Volatile private var en: ComicSource? = null
    @Volatile private var tr: ComicSource? = null
    @Volatile private var offset = 0
    private var count = 0
    private var index = 0
    private var generation = 0
    private var pendingAtEnd = false
    private var destroyed = false
    private val cache = HashMap<Int, PageData>()
    private val loading = HashSet<Int>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        prefs = getSharedPreferences("reader", MODE_PRIVATE)
        enUri = Uri.parse(intent.getStringExtra(EXTRA_EN) ?: run { finish(); return })
        trUri = intent.getStringExtra(EXTRA_TR)?.let(Uri::parse)
        index = prefs.getInt("page:$enUri", 0)
        offset = prefs.getInt("offset:$enUri", 0)
        buildUi()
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
                    if (t != null && t.pageCount != count) {
                        toast("Sayfa sayıları farklı (EN ${count}, TR ${t.pageCount}). Gerekirse menüden kaymayı ayarla.")
                    }
                    index = index.coerceIn(0, count - 1)
                    seek.max = count - 1
                    updateButtons()
                    showIndex(false)
                }
            } catch (x: Exception) {
                main.post { toast("Açılamadı: ${x.message}"); finish() }
            }
        }
    }

    // ---------- Sayfa yükleme ----------

    private fun showIndex(atEnd: Boolean) {
        updateLabel()
        prefs.edit().putInt("page:$enUri", index).apply()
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

    private fun buildPage(i: Int): PageData {
        val e = en ?: throw IOException()
        val enBmp = Images.decode(e.read(i)) ?: throw IOException("çözülemedi")
        val t = tr
        val ti = i + offset
        val trBmp = if (t != null && ti in 0 until t.pageCount) Images.decode(t.read(ti)) else null
        return PageData.create(i, enBmp, trBmp)
    }

    private fun changeOffset(d: Int) {
        offset += d
        prefs.edit().putInt("offset:$enUri", offset).apply()
        generation++
        cache.clear()
        loading.clear()
        updateButtons()
        showIndex(false)
    }

    // ---------- ComicPageView.Listener ----------

    override fun onNextPage() {
        if (count == 0) return
        if (index < count - 1) { index++; showIndex(false) } else toast("Son sayfa")
    }

    override fun onPrevPage() {
        if (index > 0) { index--; showIndex(true) } else toast("İlk sayfa")
    }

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

    override fun onNoTranslation() {
        toast(if (tr == null) "Bu çizgi romanın Türkçe eşi yok. Kütüphanede uzun basıp seçebilirsin."
              else "Bu sayfanın Türkçe karşılığı yok (sayfa kaymasını kontrol et).")
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_VOLUME_DOWN -> { pageView.pageForward(); true }
        KeyEvent.KEYCODE_VOLUME_UP -> { pageView.pageBackward(); true }
        else -> super.onKeyDown(keyCode, event)
    }

    // ---------- Arayüz ----------

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun buildUi() {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        pageView = ComicPageView(this).also {
            it.listener = this
            it.fitWidth = prefs.getBoolean("fitWidth", false)
            it.revealWholePage = prefs.getBoolean("holdWholePage", true)
        }
        root.addView(pageView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        bar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xE0202020.toInt())
            setPadding(dp(12), dp(8), dp(12), dp(16))
            visibility = View.GONE
        }
        pageLabel = TextView(this).apply { setTextColor(Color.WHITE); textSize = 14f }
        seek = SeekBar(this).apply {
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                    if (fromUser) pageLabel.text = "${p + 1} / $count"
                }
                override fun onStartTrackingTouch(sb: SeekBar) {}
                override fun onStopTrackingTouch(sb: SeekBar) {
                    index = sb.progress
                    showIndex(false)
                }
            })
        }

        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        trButton = Button(this).apply {
            setOnClickListener {
                pageView.showTurkish = !pageView.showTurkish
                updateButtons()
            }
        }
        fitButton = Button(this).apply {
            setOnClickListener {
                pageView.fitWidth = !pageView.fitWidth
                prefs.edit().putBoolean("fitWidth", pageView.fitWidth).apply()
                updateButtons()
            }
        }
        row1.addView(trButton, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        row1.addView(fitButton, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))

        holdButton = Button(this).apply {
            setOnClickListener {
                pageView.revealWholePage = !pageView.revealWholePage
                prefs.edit().putBoolean("holdWholePage", pageView.revealWholePage).apply()
                updateButtons()
            }
        }

        val row2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val minus = Button(this).apply { text = "−"; setOnClickListener { changeOffset(-1) } }
        val plus = Button(this).apply { text = "+"; setOnClickListener { changeOffset(+1) } }
        offsetLabel = TextView(this).apply {
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }
        row2.addView(minus, LinearLayout.LayoutParams(dp(56), WRAP_CONTENT))
        row2.addView(offsetLabel, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        row2.addView(plus, LinearLayout.LayoutParams(dp(56), WRAP_CONTENT))

        bar.addView(pageLabel)
        bar.addView(seek)
        bar.addView(row1)
        bar.addView(holdButton, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        bar.addView(row2)
        root.addView(bar, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
        setContentView(root)
        updateButtons()
    }

    private fun updateLabel() {
        pageLabel.text = "${index + 1} / $count"
    }

    private fun updateButtons() {
        trButton.text = if (pageView.showTurkish) "Sayfa: Türkçe" else "Sayfa: İngilizce"
        trButton.isEnabled = trUri != null
        fitButton.text = if (pageView.fitWidth) "Sığdır: Genişlik" else "Sığdır: Sayfa"
        holdButton.text = if (pageView.revealWholePage) "Basılı tut: Tüm sayfa" else "Basılı tut: Sadece balon"
        val sign = if (offset > 0) "+" else ""
        offsetLabel.text = "Türkçe sayfa kayması: $sign$offset"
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

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    override fun onDestroy() {
        destroyed = true
        generation++
        val e = en
        val t = tr
        io.execute { try { e?.close(); t?.close() } catch (_: Exception) {} }
        io.shutdown()
        super.onDestroy()
    }
}
