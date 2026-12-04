package com.ciftbalon.reader

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ListView
import android.widget.TextView
import java.util.concurrent.Executors

/** Kütüphane: klasördeki CBZ/CBR dosyalarını listeler, İngilizce–Türkçe eşleri bulur. */
class MainActivity : Activity() {

    private data class Row(val en: Library.Entry, val tr: Library.Entry?)

    private lateinit var prefs: SharedPreferences
    private lateinit var listView: ListView
    private lateinit var emptyView: TextView
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var files: List<Library.Entry> = emptyList()
    private var rows: List<Row> = emptyList()

    private val adapter = object : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(position: Int) = rows[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val v = convertView ?: layoutInflater.inflate(android.R.layout.simple_list_item_2, parent, false)
            val row = rows[position]
            v.findViewById<TextView>(android.R.id.text1).text = row.en.name
            val trPart = row.tr?.let { "🇹🇷 ${it.name}" } ?: "Türkçe eş yok · eşleştirmek için uzun bas"
            val page = prefs.getInt("page:${row.en.uri}", -1)
            v.findViewById<TextView>(android.R.id.text2).text =
                if (page >= 0) "$trPart · kaldığın sayfa ${page + 1}" else trPart
            return v
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "ÇiftBalon"
        prefs = getSharedPreferences("reader", MODE_PRIVATE)

        val root = FrameLayout(this)
        listView = ListView(this)
        emptyView = TextView(this).apply {
            gravity = Gravity.CENTER
            textSize = 16f
            val p = (24 * resources.displayMetrics.density).toInt()
            setPadding(p, p, p, p)
        }
        root.addView(listView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addView(emptyView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        setContentView(root)

        listView.emptyView = emptyView
        listView.adapter = adapter
        listView.setOnItemClickListener { _, _, pos, _ -> open(rows[pos]) }
        listView.setOnItemLongClickListener { _, _, pos, _ -> pairDialog(rows[pos]); true }
        refresh()
    }

    override fun onResume() {
        super.onResume()
        adapter.notifyDataSetChanged()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, 1, 0, "Klasör seç").setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        menu.add(0, 3, 1, "Dosya seç").setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        menu.add(0, 2, 2, "Yenile")
        menu.add(0, 4, 3, "Seçilen dosyaları temizle")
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
            } catch (e: Exception) { /* izin kalıcı olmasa da bu oturumda çalışır */ }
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
            emptyView.text = "Sağ üstten \"Klasör seç\" ile çizgi romanlarının olduğu klasörü,\n" +
                "ya da \"Dosya seç\" ile CBZ dosyalarını tek tek seç.\n\n" +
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
                        message = "Seçilen klasörde CBZ/CBR bulunamadı.\n" +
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
                val name = Library.displayName(this, u) ?: continue // erişim kaybolduysa atla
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
        val out = ArrayList<Row>()
        for (f in files) {
            if (Pairing.isTurkish(f.name)) continue
            val manual = prefs.getString("pair:${f.uri}", null)
            val tr = when (manual) {
                "none" -> null
                null -> trByKey[Pairing.key(f.name)]?.firstOrNull()
                else -> byUri[manual]
            }
            tr?.let { used.add(it.uri.toString()) }
            out.add(Row(f, tr))
        }
        // eşi olmayan Türkçe dosyalar da tek başına okunabilsin
        trFiles.filter { it.uri.toString() !in used }.forEach { out.add(Row(it, null)) }
        rows = out.sortedWith(compareBy(NaturalOrder) { it.en.name })
        adapter.notifyDataSetChanged()
    }

    private fun open(row: Row) {
        startActivity(Intent(this, ReaderActivity::class.java).apply {
            putExtra(ReaderActivity.EXTRA_EN, row.en.uri.toString())
            row.tr?.let { putExtra(ReaderActivity.EXTRA_TR, it.uri.toString()) }
        })
    }

    private fun pairDialog(row: Row) {
        AlertDialog.Builder(this)
            .setTitle(row.en.name)
            .setItems(arrayOf("Türkçe eşini seç", "Eşleştirmeyi kaldır")) { _, which ->
                if (which == 0) chooseTurkish(row) else {
                    prefs.edit().putString("pair:${row.en.uri}", "none").apply()
                    buildRows()
                }
            }
            .show()
    }

    private fun chooseTurkish(row: Row) {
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
