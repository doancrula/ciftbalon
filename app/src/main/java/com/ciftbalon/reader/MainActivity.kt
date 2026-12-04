package com.ciftbalon.reader

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.LruCache
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import java.util.concurrent.Executors

/** Kütüphanedeki bir satır: İngilizce (ya da tek) dosya + varsa Türkçe eşi. */
data class LibRow(val en: Library.Entry, val tr: Library.Entry?)

/** Okuyucunun "sıradaki sayı"yı bulabilmesi için kütüphane sırası. */
object LibraryState {
    var order: List<LibRow> = emptyList()
    fun nextAfter(enUri: String): LibRow? {
        val i = order.indexOfFirst { it.en.uri.toString() == enUri }
        return if (i >= 0 && i + 1 < order.size) order[i + 1] else null
    }
}

/** Kütüphane: kapaklarla ızgara görünüm, İngilizce–Türkçe eşleri bulur. */
class MainActivity : Activity() {

    private lateinit var prefs: SharedPreferences
    private lateinit var grid: GridView
    private lateinit var emptyView: TextView
    private val io = Executors.newSingleThreadExecutor()
    private val coverExec = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())
    private val covers = LruCache<String, Bitmap>(120)
    private val coverLoading = HashSet<String>()
    private val noCover = HashSet<String>()
    private var files: List<Library.Entry> = emptyList()
    private var rows: List<LibRow> = emptyList()

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private val adapter = object : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(position: Int) = rows[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val cw = if (grid.columnWidth > 0) grid.columnWidth else dp(112)
            val cell = (convertView as? LinearLayout) ?: makeCell()
            val row = rows[position]
            val cover = cell.getChildAt(0) as FrameLayout
            cover.layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, (cw * 1.5f).toInt())
            val image = cover.getChildAt(0) as ImageView
            val placeholder = cover.getChildAt(1) as TextView
            val badge = cover.getChildAt(2) as TextView
            val progress = cover.getChildAt(3) as ProgressBar
            val name = cell.getChildAt(1) as TextView
            val langs = cell.getChildAt(2) as TextView

            val key = row.en.uri.toString()
            cell.tag = key
            name.text = Pairing.display(row.en.name)
            placeholder.text = Pairing.display(row.en.name)

            // Dil durumu: iki sürüm de varsa yeşil tik, sadece biri varsa gri
            val isTrOnly = row.tr == null && Pairing.isTurkish(row.en.name)
            when {
                row.tr != null -> { langs.text = "✓ EN  ✓ TR"; langs.setTextColor(0xFF7CE38B.toInt()) }
                isTrOnly -> { langs.text = "✓ TR  · EN yok"; langs.setTextColor(0xFF9A9A9A.toInt()) }
                else -> { langs.text = "✓ EN  · TR yok"; langs.setTextColor(0xFF9A9A9A.toInt()) }
            }

            val page = prefs.getInt("page:$key", -1)
            val total = prefs.getInt("count:$key", 0)
            badge.text = "Bitti ✓"
            badge.visibility = if (page >= 0 && total > 0 && page + 1 >= total) View.VISIBLE else View.GONE
            if (page >= 0 && total > 0) {
                progress.visibility = View.VISIBLE
                progress.max = total
                progress.progress = page + 1
            } else {
                progress.visibility = View.INVISIBLE
            }

            val b = covers.get(key)
            image.setImageBitmap(b)
            placeholder.visibility = if (b == null) View.VISIBLE else View.GONE
            if (b == null && key !in noCover && coverLoading.add(key)) {
                coverExec.execute {
                    val bmp = Covers.get(this@MainActivity, row.en.uri)
                    main.post {
                        coverLoading.remove(key)
                        if (bmp == null) { noCover.add(key); return@post }
                        covers.put(key, bmp)
                        // görünürdeyse güncelle
                        for (k in 0 until grid.childCount) {
                            val v = grid.getChildAt(k) as? LinearLayout ?: continue
                            if (v.tag == key) {
                                val f = v.getChildAt(0) as FrameLayout
                                (f.getChildAt(0) as ImageView).setImageBitmap(bmp)
                                f.getChildAt(1).visibility = View.GONE
                            }
                        }
                    }
                }
            }
            return cell
        }
    }

    /** Hücre: üstte kapak (rozet + ilerleme çubuğu), altında ad ve dil işaretleri. */
    private fun makeCell(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = AbsListView.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
        val cover = FrameLayout(context).apply { setBackgroundColor(0xFF2B2B2B.toInt()) }
        cover.addView(ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP },
            FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        cover.addView(TextView(context).apply {
            setTextColor(0xFFBBBBBB.toInt()); gravity = Gravity.CENTER; textSize = 13f
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        cover.addView(TextView(context).apply {
            setTextColor(Color.WHITE); textSize = 11f
            setPadding(dp(6), dp(2), dp(6), dp(2))
            background = GradientDrawable().apply { setColor(0xE02E7D32.toInt()); cornerRadius = dp(6).toFloat() }
        }, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.START).apply { setMargins(dp(4), dp(4), 0, 0) })
        cover.addView(ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = false
        }, FrameLayout.LayoutParams(MATCH_PARENT, dp(4), Gravity.BOTTOM))
        addView(cover, LinearLayout.LayoutParams(MATCH_PARENT, dp(168)))
        addView(TextView(context).apply {
            setTextColor(Color.WHITE); textSize = 12f; maxLines = 2; minLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(2), dp(4), dp(2), 0)
        })
        addView(TextView(context).apply {
            textSize = 11f
            setPadding(dp(2), dp(1), dp(2), dp(4))
        })
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "ÇiftBalon"
        prefs = getSharedPreferences("reader", MODE_PRIVATE)

        val root = FrameLayout(this)
        grid = GridView(this).apply {
            numColumns = GridView.AUTO_FIT
            columnWidth = dp(112)
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            horizontalSpacing = dp(8)
            verticalSpacing = dp(8)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            clipToPadding = false
        }
        emptyView = TextView(this).apply {
            gravity = Gravity.CENTER
            textSize = 16f
            setPadding(dp(24), dp(24), dp(24), dp(24))
        }
        root.addView(grid, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addView(emptyView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        setContentView(root)

        grid.emptyView = emptyView
        grid.adapter = adapter
        grid.setOnItemClickListener { _, _, pos, _ -> open(rows[pos]) }
        grid.setOnItemLongClickListener { _, _, pos, _ -> itemDialog(rows[pos]); true }
        refresh()
    }

    override fun onResume() {
        super.onResume()
        adapter.notifyDataSetChanged()
        invalidateOptionsMenu()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        val due = Notebook.dueCount(this)
        menu.add(0, 5, 0, if (due > 0) "📒 $due" else "📒").setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        menu.add(0, 6, 1, "📊").setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        menu.add(0, 1, 2, "Klasör seç")
        menu.add(0, 3, 3, "Dosya seç")
        menu.add(0, 2, 4, "Yenile")
        menu.add(0, 4, 5, "Seçilen dosyaları temizle")
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            1 -> startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), 42)
            3 -> startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            }, 43)
            4 -> { prefs.edit().remove("picked").apply(); refresh() }
            2 -> refresh()
            5 -> startActivity(Intent(this, NotebookActivity::class.java))
            6 -> AlertDialog.Builder(this).setTitle("İstatistik").setMessage(Stats.summary(this, prefs))
                .setPositiveButton("Tamam", null).show()
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    @Deprecated("Basitlik için klasik API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data == null) return
        if (requestCode == 42) {
            val uri = data.data ?: return
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (e: Exception) { }
            prefs.edit().putString("tree", uri.toString()).apply()
            refresh()
        } else if (requestCode == 43) {
            val uris = ArrayList<Uri>()
            data.clipData?.let { c -> for (i in 0 until c.itemCount) uris.add(c.getItemAt(i).uri) }
            data.data?.let { if (it !in uris) uris.add(it) }
            val picked = HashSet(prefs.getStringSet("picked", emptySet()) ?: emptySet())
            for (u in uris) {
                try {
                    contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (e: Exception) { }
                picked.add(u.toString())
            }
            prefs.edit().putStringSet("picked", picked).apply()
            refresh()
        }
    }

    private fun refresh() {
        val tree = prefs.getString("tree", null)
        val picked = prefs.getStringSet("picked", emptySet())?.toList() ?: emptyList()
        if (tree == null && picked.isEmpty()) {
            emptyView.text = "Sağ üstteki ⋮ menüsünden \"Klasör seç\" ile çizgi romanlarının olduğu klasörü,\n" +
                "ya da \"Dosya seç\" ile dosyaları tek tek seç.\n\n" +
                "İngilizce ve Türkçe dosyalar aynı adda olsun:\n" +
                "Batman 001 [EN].cbz\nBatman 001 [TR].cbz"
            return
        }
        emptyView.text = "Taranıyor…"
        io.execute {
            val found = ArrayList<Library.Entry>()
            var message = ""
            if (tree != null) {
                try {
                    val r = Library.scan(this, Uri.parse(tree))
                    found.addAll(r.entries)
                    if (r.entries.isEmpty()) {
                        message = "Seçilen klasörde CBZ/CBR/PDF bulunamadı.\n" +
                            "(${r.folders} alt klasör, ${r.others.size} başka dosya görüldü" +
                            (if (r.others.isNotEmpty()) ": " + r.others.take(5).joinToString(", ") else "") + ")\n\n" +
                            "\"Dosya seç\" ile dosyaları doğrudan seçmeyi dene."
                    }
                } catch (e: Exception) {
                    message = "Klasör okunamadı: ${e.javaClass.simpleName} ${e.message ?: ""}\n\n" +
                        "Klasörü tekrar seç ya da \"Dosya seç\"i kullan."
                }
            }
            for (s in picked) {
                val u = Uri.parse(s)
                val name = Library.displayName(this, u) ?: continue
                if (found.none { it.uri == u }) found.add(Library.Entry(name, u))
            }
            main.post {
                files = found
                buildRows()
                if (files.isEmpty()) emptyView.text = message.ifEmpty { "Hiç çizgi roman bulunamadı." }
            }
        }
    }

    private fun buildRows() {
        val trFiles = files.filter { Pairing.isTurkish(it.name) }
        val trByKey = trFiles.groupBy { Pairing.key(it.name) }
        val byUri = files.associateBy { it.uri.toString() }
        val used = HashSet<String>()
        val out = ArrayList<LibRow>()
        for (f in files) {
            if (Pairing.isTurkish(f.name)) continue
            val manual = prefs.getString("pair:${f.uri}", null)
            val tr = when (manual) {
                "none" -> null
                null -> trByKey[Pairing.key(f.name)]?.firstOrNull()
                else -> byUri[manual]
            }
            tr?.let { used.add(it.uri.toString()) }
            out.add(LibRow(f, tr))
        }
        trFiles.filter { it.uri.toString() !in used }.forEach { out.add(LibRow(it, null)) }
        rows = out.sortedWith(compareBy(NaturalOrder) { it.en.name })
        LibraryState.order = rows
        adapter.notifyDataSetChanged()
    }

    private fun open(row: LibRow) {
        LibraryState.order = rows
        startActivity(Intent(this, ReaderActivity::class.java).apply {
            putExtra(ReaderActivity.EXTRA_EN, row.en.uri.toString())
            putExtra(ReaderActivity.EXTRA_NAME, Pairing.display(row.en.name))
            row.tr?.let { putExtra(ReaderActivity.EXTRA_TR, it.uri.toString()) }
        })
    }

    private fun itemDialog(row: LibRow) {
        val key = row.en.uri.toString()
        val peeks = prefs.getInt("peeks:$key", 0)
        val pages = prefs.getInt("count:$key", 0)
        val info = row.en.name + "\n" + (row.tr?.let { "🇹🇷 ${it.name}" } ?: "Türkçe eş yok") +
            (if (pages > 0) "\n$pages sayfa · ${peeks} kez Türkçeye bakıldı" else "")
        AlertDialog.Builder(this)
            .setTitle(info)
            .setItems(arrayOf("Türkçe eşini seç", "Eşleştirmeyi kaldır", "İlerlemeyi sıfırla")) { _, which ->
                when (which) {
                    0 -> chooseTurkish(row)
                    1 -> { prefs.edit().putString("pair:$key", "none").apply(); buildRows() }
                    2 -> { prefs.edit().remove("page:$key").apply(); adapter.notifyDataSetChanged() }
                }
            }
            .show()
    }

    private fun chooseTurkish(row: LibRow) {
        val candidates = files.filter { it.uri != row.en.uri }
            .sortedWith(compareBy<Library.Entry> { !Pairing.isTurkish(it.name) }.thenBy(NaturalOrder) { it.name })
        AlertDialog.Builder(this)
            .setTitle("Türkçe dosyayı seç")
            .setItems(candidates.map { it.name }.toTypedArray()) { _, which ->
                prefs.edit().putString("pair:${row.en.uri}", candidates[which].uri.toString()).apply()
                buildRows()
            }
            .show()
    }
}
