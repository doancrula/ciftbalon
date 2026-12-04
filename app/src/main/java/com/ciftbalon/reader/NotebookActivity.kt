package com.ciftbalon.reader

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView

/**
 * Kelime defteri: okurken kaydettiğin balonlar. "Çalış" modunda kart gibi:
 * önce İngilizcesini gör, anlamaya çalış, sonra Türkçesine bak ve kendini değerlendir.
 * Bildiklerin daha seyrek, bilemediklerin daha sık karşına çıkar.
 */
class NotebookActivity : Activity() {

    private var speaker: Speaker? = null
    private var cards: MutableList<Card> = ArrayList()
    private var queue: MutableList<Card> = ArrayList()
    private var listMode = false
    private lateinit var root: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Kelime Defteri"
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        setContentView(root)
        startStudy(onlyDue = true)
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, 1, 0, "Çalış").setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        menu.add(0, 2, 1, "Tümü").setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            1 -> startStudy(onlyDue = true)
            2 -> showList()
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun speak(text: String?) {
        if (text.isNullOrBlank()) return
        if (speaker == null) speaker = Speaker(this)
        speaker?.speak(text)
    }

    // ---------- Çalışma (kartlar) ----------

    private fun startStudy(onlyDue: Boolean) {
        listMode = false
        cards = Notebook.load(this)
        val now = System.currentTimeMillis()
        queue = (if (onlyDue) cards.filter { it.due <= now } else cards).sortedBy { it.due }.toMutableList()
        showNext()
    }

    private fun showNext() {
        root.removeAllViews()
        if (cards.isEmpty()) {
            message("Defterin boş.\n\nOkurken bir balona basılı tut, sonra çıkan kartta ⭐ Deftere'ye dokun. " +
                "Kaydettiğin balonlar burada kart olarak tekrar karşına çıkar.")
            return
        }
        val c = queue.firstOrNull()
        if (c == null) {
            message("Bugünlük tekrar bitti! 🎉\n\nDefterde ${cards.size} kart var.")
            root.addView(Button(this).apply {
                text = "Yine de hepsini çalış"
                setOnClickListener { startStudy(onlyDue = false) }
            }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { gravity = Gravity.CENTER_HORIZONTAL })
            return
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(16))
        }
        val scroll = ScrollView(this).apply { addView(content) }
        root.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))

        content.addView(TextView(this).apply {
            text = "Kalan: ${queue.size} · ${c.comic} · s. ${c.page + 1}"
            setTextColor(Color.GRAY)
        })
        content.addView(image(Notebook.loadImage(Notebook.enImage(this, c))))
        c.enText?.let { t ->
            content.addView(TextView(this).apply { text = t; textSize = 18f; setPadding(0, dp(8), 0, 0); setTextIsSelectable(true) })
        }

        val answer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        if (c.hasTrImage) answer.addView(image(Notebook.loadImage(Notebook.trImage(this, c))))
        c.trText?.let { t ->
            answer.addView(TextView(this).apply { text = t; textSize = 17f; setTextColor(0xFFFFB300.toInt()); setPadding(0, dp(8), 0, 0) })
        }
        content.addView(answer)

        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(8), dp(4), dp(8), dp(8)) }
        root.addView(actions)

        fun gradeButtons() {
            actions.removeAllViews()
            listOf("Bilemedim" to 0, "Zordu" to 1, "Bildim" to 2).forEach { (label, g) ->
                actions.addView(Button(this).apply {
                    text = label
                    isAllCaps = false
                    setOnClickListener {
                        Notebook.grade(this@NotebookActivity, c, g)
                        queue.removeAt(0)
                        if (g == 0) queue.add(c) // bilemediğini oturum sonunda tekrar sor
                        showNext()
                    }
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            }
        }

        actions.addView(Button(this).apply {
            text = "🔊"
            setOnClickListener { speak(c.enText) }
            isEnabled = c.enText != null
        }, LinearLayout.LayoutParams(dp(64), WRAP_CONTENT))
        actions.addView(Button(this).apply {
            text = "Türkçesini göster"
            isAllCaps = false
            setOnClickListener {
                answer.visibility = View.VISIBLE
                gradeButtons()
            }
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
    }

    private fun image(b: android.graphics.Bitmap?) = ImageView(this).apply {
        adjustViewBounds = true
        scaleType = ImageView.ScaleType.FIT_CENTER
        setImageBitmap(b)
        setPadding(0, dp(8), 0, 0)
    }

    private fun message(t: String) {
        root.addView(TextView(this).apply {
            text = t
            textSize = 16f
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(48), dp(24), dp(24))
        })
    }

    // ---------- Liste ----------

    private fun showList() {
        listMode = true
        root.removeAllViews()
        cards = Notebook.load(this).sortedByDescending { it.created }.toMutableList()
        if (cards.isEmpty()) { message("Defterin boş."); return }
        val list = ListView(this)
        list.adapter = object : BaseAdapter() {
            override fun getCount() = cards.size
            override fun getItem(p: Int) = cards[p]
            override fun getItemId(p: Int) = p.toLong()
            override fun getView(p: Int, cv: View?, parent: ViewGroup): View {
                val c = cards[p]
                val row = LinearLayout(this@NotebookActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(8), dp(6), dp(8), dp(6))
                }
                row.addView(ImageView(this@NotebookActivity).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    setImageBitmap(Notebook.loadImage(Notebook.enImage(this@NotebookActivity, c)))
                }, LinearLayout.LayoutParams(dp(110), dp(80)))
                row.addView(TextView(this@NotebookActivity).apply {
                    text = (c.enText ?: "(yazı yok)") + "\n" + (c.trText ?: "") + "\n${c.comic} · s. ${c.page + 1} · kutu ${c.box}"
                    textSize = 13f
                    setPadding(dp(10), 0, 0, 0)
                    maxLines = 5
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                return row
            }
        }
        list.setOnItemClickListener { _, _, p, _ -> speak(cards[p].enText) }
        list.setOnItemLongClickListener { _, _, p, _ ->
            val c = cards[p]
            AlertDialog.Builder(this).setMessage("Bu kart silinsin mi?")
                .setPositiveButton("Sil") { _, _ -> Notebook.delete(this, c); showList() }
                .setNegativeButton("Vazgeç", null).show()
            true
        }
        root.addView(TextView(this).apply {
            text = "Dokun: sesli oku · Uzun bas: sil"
            setTextColor(Color.GRAY)
            setPadding(dp(12), dp(8), dp(12), dp(4))
        })
        root.addView(list, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
    }

    override fun onDestroy() {
        speaker?.shutdown()
        super.onDestroy()
    }
}
