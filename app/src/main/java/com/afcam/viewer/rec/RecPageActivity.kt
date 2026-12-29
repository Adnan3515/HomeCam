package com.afcam.viewer.rec

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.lifecycle.lifecycleScope
import com.google.android.material.tabs.TabLayout
import com.afcam.viewer.Connection
import com.afcam.viewer.LocalApi
import com.afcam.viewer.R
import com.afcam.viewer.Route
import com.afcam.viewer.ui.Look
import com.afcam.viewer.ui.SecureActivity
import com.afcam.viewer.ui.Tone
import com.afcam.viewer.ui.alertBox
import com.afcam.viewer.ui.button
import com.afcam.viewer.ui.card
import com.afcam.viewer.ui.confirm
import com.afcam.viewer.ui.dp
import com.afcam.viewer.ui.emptyState
import com.afcam.viewer.ui.group
import com.afcam.viewer.ui.heading
import com.afcam.viewer.ui.inform
import com.afcam.viewer.ui.listRow
import com.afcam.viewer.ui.page
import com.afcam.viewer.ui.skeleton
import com.afcam.viewer.ui.startIcon
import com.afcam.viewer.ui.text
import com.afcam.viewer.ui.toast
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

class Page(val title: String, val icon: Int, val tabs: List<Tab>)
class Group(val title: String, val pages: List<Page>)

/** Settings on the page that can be changed. The bar at the bottom saves every one that [dirty] reports. */
class Edit(val name: String, val warn: String?, val dirty: () -> Boolean, val save: suspend () -> LocalApi.IsapiResult)

/** One recorder settings page (e.g. Network, Basic), with its tabs. */
class RecPageActivity : SecureActivity() {
    private lateinit var page: Page
    private lateinit var selBox: LinearLayout
    private lateinit var content: LinearLayout
    private lateinit var saveBar: LinearLayout
    private lateinit var saveButton: View
    private var tabs: TabLayout? = null
    private var tab = 0
    private val sel = HashMap<String, String>()
    private val edits = ArrayList<Edit>()
    private val leaveGuard = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = unlessUnsaved { finish() }
    }
    private var onPicked: ((android.net.Uri) -> Unit)? = null
    private val chooser = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onPicked?.invoke(uri)
    }
    private var onCreated: ((android.net.Uri) -> Unit)? = null
    private val creator = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) onCreated?.invoke(uri)
    }

    /** Lets the user choose a file on the phone. */
    fun pickFile(then: (android.net.Uri) -> Unit) { onPicked = then; chooser.launch(arrayOf("*/*")) }
    /** Lets the user choose where to save a new file. */
    fun createFile(name: String, then: (android.net.Uri) -> Unit) { onCreated = then; creator.launch(name) }

    /** Changes when the page is rebuilt, so late answers for an old view are dropped. */
    var pageToken = 0
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (isFinishing) return
        page = RecCatalog.groups[intent.getIntExtra("g", 0)].pages[intent.getIntExtra("p", 0)]
        tab = intent.getIntExtra("t", 0).coerceIn(page.tabs.indices)
        title = page.title
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        if (Connection.route.value != Route.LOCAL) { setContentView(homeNetworkNeeded()); return }

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        if (page.tabs.size > 1) tabs = TabLayout(this).apply {
            tabMode = TabLayout.MODE_SCROLLABLE
            page.tabs.forEachIndexed { i, t -> addTab(newTab().setText(t.title), i == tab) }
            addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
                override fun onTabSelected(t: TabLayout.Tab) {
                    if (t.position == tab) return
                    unlessUnsaved(stay = { selectTab(getTabAt(tab)) }) { tab = t.position; showTab() }
                }
                override fun onTabUnselected(t: TabLayout.Tab) {}
                override fun onTabReselected(t: TabLayout.Tab) {}
            })
            root.addView(this)
            post { getTabAt(tab)?.view?.let { scrollTo(it.left, 0) } }
        }
        selBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), 0, dp(16), 0) }
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), 0, dp(16), dp(40)) }
        root.addView(ScrollView(this).apply {
            addView(LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; addView(selBox); addView(content) })
        }, LinearLayout.LayoutParams(-1, 0, 1f))

        saveButton = button("Save", Look.PRIMARY) { save() }
        saveBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.canvas_soft))
            addView(View(context).apply { setBackgroundColor(getColor(R.color.hairline)) }, LinearLayout.LayoutParams(-1, dp(1)))
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(8), dp(16), dp(8))
                addView(text("Unsaved Changes", R.style.Type_Label, R.color.warning).apply { startIcon(R.drawable.ic_warning) }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(button("Discard", Look.QUIET) { build() })
                addView(saveButton, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
            })
            visibility = View.GONE
        }
        root.addView(saveBar)
        setContentView(root)
        onBackPressedDispatcher.addCallback(this, leaveGuard)
        showTab()
    }

    private fun showTab() {
        val t = page.tabs[tab]
        selBox.removeAllViews()
        clear()
        if (t.sels.isEmpty()) { build(); return }
        val token = pageToken
        content.addView(skeleton())
        lifecycleScope.launch {
            val lists = withContext(Dispatchers.IO) { t.sels.map { it to runCatching { it.options() }.getOrDefault(emptyList()) } }
            if (token != pageToken) return@launch
            for ((s, opts) in lists) {
                if (opts.isEmpty()) {
                    content.removeAllViews()
                    content.addView(emptyState(page.icon, "${t.title} Unavailable", "The recorder reports nothing to choose for ${s.label}.", "Retry") { showTab() })
                    return@launch
                }
                if (sel[s.key] !in opts.map { it.first }) sel[s.key] = opts[0].first
                addPicker(s, opts)
            }
            build()
        }
    }

    private fun addPicker(s: Sel, opts: List<Pair<String, String>>, at: Int = -1) {
        selBox.addView(picker(s.label, opts.map { it.second }, opts.indexOfFirst { it.first == sel[s.key] }) { i ->
            val here = selBox.indexOfChild(selBox.findViewWithTag(s.label))
            fun redraw() { selBox.removeViewAt(here); addPicker(s, opts, here) }
            unlessUnsaved(stay = { redraw() }) { sel[s.key] = opts[i].first; build() }
        }, at)
    }

    private fun clear() {
        pageToken++
        content.removeAllViews()
        edits.clear()
        changed()
    }

    /** Rebuilds the current tab's content (e.g. after a change that affects the whole page). */
    fun build() {
        clear()
        page.tabs[tab].build(this, content, HashMap(sel))
    }

    // ---- Unsaved changes ----

    fun edit(e: Edit) { edits += e }

    /** Shows or hides the bar with Save. Can be called from any thread. */
    fun changed() = runOnUiThread {
        val any = edits.any { it.dirty() }
        saveBar.visibility = if (any) View.VISIBLE else View.GONE
        leaveGuard.isEnabled = any
    }

    private fun unlessUnsaved(stay: () -> Unit = {}, go: () -> Unit) {
        if (edits.none { it.dirty() }) { go(); return }
        confirm("Discard Changes?", "Your changes on this page haven't been saved to the recorder.", "Discard", danger = true, cancel = "Keep Editing", onCancel = stay) {
            edits.clear(); changed(); go()
        }
    }

    private fun save() {
        val all = edits.filter { it.dirty() }
        val warn = all.mapNotNull { it.warn }.distinct().joinToString("\n\n")
        if (warn.isEmpty()) send(all) else confirm("Save Changes?", warn, "Save") { send(all) }
    }

    private fun send(all: List<Edit>) {
        saveButton.isEnabled = false
        lifecycleScope.launch {
            val results = all.map { it to withContext(Dispatchers.IO) { it.save() } }
            saveButton.isEnabled = true
            changed()
            val bad = results.filter { !it.second.ok }
            when {
                bad.isNotEmpty() -> inform("Changes Not Saved", bad.joinToString("\n\n") { (e, r) -> if (results.size > 1) "${e.name}: ${reasonOf(r.message)}" else reasonOf(r.message) })
                results.any { it.second.rebootNeeded } -> confirmReboot("Changes Saved", "The recorder must reboot before this change takes effect. Live View and Playback will be interrupted.", "Later")
                else -> toast("Changes Saved")
            }
        }
    }

    /** Cameras on the recorder as (ISAPI id, name). */
    fun recCameras(): List<Pair<Int, String>> = RecCatalog.cameras()
    fun currentCameraId(): Int? = sel["cam"]?.toIntOrNull()

    override fun onSupportNavigateUp(): Boolean { onBackPressedDispatcher.onBackPressed(); return true }

    companion object {
        fun open(from: Context, g: Int, p: Int) =
            from.startActivity(Intent(from, RecPageActivity::class.java).putExtra("g", g).putExtra("p", p))

        /** Opens a page by its names, e.g. ("System", "Security", "Camera Activation"). */
        fun open(from: Context, group: String, page: String, tab: String) {
            val g = RecCatalog.groups.indexOfFirst { it.title == group }
            val p = RecCatalog.groups[g].pages.indexOfFirst { it.title == page }
            val t = RecCatalog.groups[g].pages[p].tabs.indexOfFirst { it.title == tab }
            from.startActivity(Intent(from, RecPageActivity::class.java).putExtra("g", g).putExtra("p", p).putExtra("t", t))
        }
    }
}

private fun SecureActivity.homeNetworkNeeded() = emptyState(R.drawable.ic_wifi, "Home Network Required",
    "Recorder Settings need a direct connection to the recorder. They can't be changed through the Cloud Connection.", "Retry") {
    Connection.refresh()
    window.decorView.postDelayed({ if (!isFinishing) recreate() }, 2000)
}

/** The recorder's settings menu. */
class RecorderActivity : SecureActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (isFinishing) return
        val box = page("Recorder Settings")
        if (Connection.route.value != Route.LOCAL) { box.addView(homeNetworkNeeded()); return }
        val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val name: TextView = text("Recorder", R.style.Type_Title)
        val detail = text("Checking", R.style.Type_BodySm, R.color.ink_muted)
        info.addView(name); info.addView(detail)
        box.addView(card().apply { addView(info) })
        lifecycleScope.launch {
            val (d, _) = withContext(Dispatchers.IO) { Doc.load("/ISAPI/System/deviceInfo") }
            val r = (d as? XmlDoc)?.root
            if (r == null) {
                info.removeAllViews()
                info.addView(alertBox(LocalApi.lastError.ifEmpty { "Recorder Unavailable. Check the Home Network connection." }, Tone.DANGER, "Retry") { recreate() })
                return@launch
            }
            name.text = r.text("deviceName")?.ifEmpty { null } ?: "Recorder"
            detail.text = listOf("Model" to r.text("model"), "Firmware Version" to r.text("firmwareVersion")).filter { !it.second.isNullOrEmpty() }
                .joinToString("\n") { "${it.first}: ${it.second}" }
        }
        RecCatalog.groups.forEachIndexed { gi, g ->
            box.addView(heading(g.title))
            box.addView(group(*g.pages.mapIndexed { pi, p ->
                listRow(p.icon, p.title, if (p.tabs.size > 1) p.tabs.joinToString(", ") { it.title } else null) { RecPageActivity.open(this, gi, pi) }
            }.toTypedArray()))
        }
    }
}
