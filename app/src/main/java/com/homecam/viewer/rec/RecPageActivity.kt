package com.homecam.viewer.rec

import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import com.google.android.material.tabs.TabLayout
import com.homecam.viewer.Connection
import com.homecam.viewer.LocalApi
import com.homecam.viewer.Route
import com.homecam.viewer.ui.SecureActivity
import com.homecam.viewer.ui.dp
import com.homecam.viewer.ui.note
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A drop-down above a page's content, e.g. which camera or which disk. */
class Sel(val key: String, val label: String, val options: () -> List<Pair<String, String>>)

class Tab(
    val title: String,
    val sels: List<Sel> = emptyList(),
    val build: RecPageActivity.(LinearLayout, Map<String, String>) -> Unit,
)

class Page(val title: String, val tabs: List<Tab>)
class Group(val title: String, val pages: List<Page>)

/** One recorder settings page (e.g. Network → Basic), with its tabs. */
class RecPageActivity : SecureActivity() {
    private lateinit var page: Page
    private lateinit var selBox: LinearLayout
    private lateinit var content: LinearLayout
    private var tab = 0
    private val sel = HashMap<String, String>()
    private var onPicked: ((android.net.Uri) -> Unit)? = null
    private val picker = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onPicked?.invoke(uri)
    }
    private var onCreated: ((android.net.Uri) -> Unit)? = null
    private val creator = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) onCreated?.invoke(uri)
    }

    /** Lets the user choose a file on the phone. */
    fun pickFile(then: (android.net.Uri) -> Unit) { onPicked = then; picker.launch(arrayOf("*/*")) }
    /** Lets the user choose where to save a new file. */
    fun createFile(name: String, then: (android.net.Uri) -> Unit) { onCreated = then; creator.launch(name) }

    /** Changes when the page is rebuilt, so late answers for an old view are dropped. */
    var pageToken = 0
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val g = intent.getIntExtra("g", 0)
        val p = intent.getIntExtra("p", 0)
        page = RecCatalog.groups[g].pages[p]
        title = page.title
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        if (page.tabs.size > 1) {
            val tabs = TabLayout(this).apply {
                tabMode = TabLayout.MODE_SCROLLABLE
                page.tabs.forEach { addTab(newTab().setText(it.title)) }
                addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
                    override fun onTabSelected(t: TabLayout.Tab) { tab = t.position; showTab() }
                    override fun onTabUnselected(t: TabLayout.Tab) {}
                    override fun onTabReselected(t: TabLayout.Tab) {}
                })
            }
            root.addView(tabs)
        }
        selBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, dp(12), 0) }
        root.addView(selBox)
        val scroll = ScrollView(this)
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(10), 0, dp(10), dp(60)) }
        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        if (Connection.route.value != Route.LOCAL) {
            content.addView(note("Connect to your home Wi-Fi to change the recorder's settings. They can't be changed through the EZVIZ cloud."))
            return
        }
        showTab()
    }

    private fun showTab() {
        val t = page.tabs[tab]
        selBox.removeAllViews()
        pageToken++
        content.removeAllViews()
        if (t.sels.isEmpty()) { build(); return }
        val token = pageToken
        content.addView(note("Loading…"))
        lifecycleScope.launch {
            val lists = withContext(Dispatchers.IO) { t.sels.map { it to runCatching { it.options() }.getOrDefault(emptyList()) } }
            if (token != pageToken) return@launch
            for ((s, opts) in lists) {
                if (opts.isEmpty()) { content.removeAllViews(); content.addView(note("Nothing to choose for “${s.label}” on this recorder.")); return@launch }
                if (sel[s.key] !in opts.map { it.first }) sel[s.key] = opts[0].first
                val sp = Spinner(this@RecPageActivity)
                sp.adapter = ArrayAdapter(this@RecPageActivity, android.R.layout.simple_spinner_dropdown_item, opts.map { it.second })
                sp.setSelection(opts.indexOfFirst { it.first == sel[s.key] }.coerceAtLeast(0))
                var first = true
                sp.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                    override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                        if (first) { first = false; return }
                        sel[s.key] = opts[pos].first; build()
                    }
                    override fun onNothingSelected(p: AdapterView<*>?) {}
                }
                selBox.addView(LinearLayout(this@RecPageActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    addView(TextView(this@RecPageActivity).apply {
                        text = s.label; setTypeface(typeface, Typeface.BOLD); setTextColor(0xFFFFFFFF.toInt())
                    }, LinearLayout.LayoutParams(dp(110), LinearLayout.LayoutParams.WRAP_CONTENT))
                    addView(sp, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                })
            }
            build()
        }
    }

    /** Rebuilds the current tab's content (e.g. after a change that affects the whole page). */
    fun build() {
        pageToken++
        content.removeAllViews()
        page.tabs[tab].build(this, content, HashMap(sel))
    }

    /** Cameras on the recorder as (ISAPI id, "D1 MAIN ROAD"). */
    fun recCameras(): List<Pair<Int, String>> = RecCatalog.cameras()
    fun currentCameraId(): Int? = sel["cam"]?.toIntOrNull()

    override fun onSupportNavigateUp(): Boolean { finish(); return true }

    companion object {
        fun open(from: android.content.Context, g: Int, p: Int) =
            from.startActivity(Intent(from, RecPageActivity::class.java).putExtra("g", g).putExtra("p", p))
    }
}

/** The recorder's menu, like the left side of its web page. */
class RecorderActivity : SecureActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Recorder settings"
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        val scroll = ScrollView(this)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(6), dp(14), dp(40)) }
        scroll.addView(box)
        setContentView(scroll)
        if (Connection.route.value != Route.LOCAL) {
            box.addView(note("Connect to your home Wi-Fi to open the recorder's settings."))
            return
        }
        val info = note("")
        box.addView(info)
        lifecycleScope.launch {
            val (d, _) = withContext(Dispatchers.IO) { Doc.load("/ISAPI/System/deviceInfo") }
            val r = (d as? XmlDoc)?.root
            info.text = if (r == null) LocalApi.lastError.ifEmpty { "Couldn't reach the recorder." }
                else "${r.text("deviceName") ?: ""}  ·  ${r.text("model") ?: ""}  ·  ${r.text("firmwareVersion") ?: ""}"
        }
        RecCatalog.groups.forEachIndexed { gi, g ->
            box.addView(TextView(this).apply {
                text = g.title
                textSize = 18f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(0xFFFFFFFF.toInt())
                setPadding(0, dp(18), 0, dp(4))
            })
            g.pages.forEachIndexed { pi, p ->
                box.addView(TextView(this).apply {
                    text = "   ${p.title}  ›"
                    textSize = 16f
                    setTextColor(0xFFDDDDDD.toInt())
                    setPadding(dp(6), dp(12), 0, dp(12))
                    setBackgroundResource(android.R.drawable.list_selector_background)
                    setOnClickListener { RecPageActivity.open(this@RecorderActivity, gi, pi) }
                })
            }
        }
    }

    override fun onSupportNavigateUp(): Boolean { finish(); return true }
}
