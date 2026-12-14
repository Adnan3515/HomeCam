package com.homecam.viewer.ui

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.ThumbnailUtils
import android.os.Bundle
import android.provider.MediaStore
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.homecam.viewer.MediaStoreHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date

/** Snapshots and recordings saved from the app. */
class GalleryActivity : SecureActivity() {
    private lateinit var list: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Gallery"
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        val scroll = ScrollView(this)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(10), dp(6), dp(10), dp(20)) }
        scroll.addView(list)
        setContentView(scroll)
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        list.removeAllViews()
        val files = (MediaStoreHelper.photoDir(this).listFiles().orEmpty().toList() + MediaStoreHelper.videoDir(this).listFiles().orEmpty().toList())
            .filter { it.isFile && it.length() > 0 }
            .sortedByDescending { it.lastModified() }
        list.addView(note(
            if (files.isEmpty()) "Nothing saved yet. Use Snapshot or Record while watching a camera."
            else "${files.size} items · also copied to your phone's Pictures/HomeCam and Movies/HomeCam"
        ))
        files.forEach { list.addView(row(it)) }
    }

    private fun isVideo(f: File) = f.extension.lowercase() in setOf("mp4", "mpg")
    private fun mime(f: File) = when (f.extension.lowercase()) { "mp4" -> "video/mp4"; "mpg" -> "video/mpeg"; else -> "image/jpeg" }

    private fun row(f: File): LinearLayout {
        val img = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(0xFF000000.toInt()) }
        val txt = TextView(this).apply {
            text = "${if (isVideo(f)) "🎬" else "📷"} ${f.nameWithoutExtension}\n" +
                DateFormat.getDateTimeInstance().format(Date(f.lastModified())) + " · ${f.length() / 1024} KB"
            setTextColor(0xFFFFFFFF.toInt())
            setPadding(dp(10), 0, 0, 0)
        }
        lifecycleScope.launch {
            val bmp = withContext(Dispatchers.IO) { thumb(f) }
            bmp?.let { img.setImageBitmap(it) }
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(6), 0, dp(6))
            addView(img, LinearLayout.LayoutParams(dp(128), dp(72)))
            addView(txt, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            setOnClickListener { open(f) }
            setOnLongClickListener { actions(f); true }
        }
    }

    @Suppress("DEPRECATION")
    private fun thumb(f: File): Bitmap? = runCatching {
        if (isVideo(f)) ThumbnailUtils.createVideoThumbnail(f.absolutePath, MediaStore.Images.Thumbnails.MINI_KIND)
        else BitmapFactory.decodeFile(f.absolutePath, BitmapFactory.Options().apply { inSampleSize = 8 })
    }.getOrNull()

    private fun uri(f: File) = FileProvider.getUriForFile(this, "$packageName.files", f)

    private fun open(f: File) {
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri(f), mime(f))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { startActivity(i) }.onFailure { toast("No app to open this file") }
    }

    private fun actions(f: File) {
        AlertDialog.Builder(this).setTitle(f.name)
            .setItems(arrayOf("Open", "Share", "Delete")) { _, i ->
                when (i) {
                    0 -> open(f)
                    1 -> startActivity(Intent.createChooser(
                        Intent(Intent.ACTION_SEND).setType(mime(f))
                            .putExtra(Intent.EXTRA_STREAM, uri(f)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share"))
                    2 -> AlertDialog.Builder(this).setMessage("Delete ${f.name} from the app? (The copy in your phone's gallery stays.)")
                        .setPositiveButton("Delete") { _, _ -> f.delete(); refresh() }
                        .setNegativeButton("Cancel", null).show()
                }
            }.show()
    }

    override fun onSupportNavigateUp(): Boolean { finish(); return true }
}
