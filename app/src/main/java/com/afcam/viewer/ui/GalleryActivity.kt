package com.afcam.viewer.ui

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
import com.afcam.viewer.MediaStoreHelper
import com.afcam.viewer.R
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
        if (isFinishing) return
        list = page("Gallery")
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
        if (files.isEmpty()) { list.addView(emptyState(R.drawable.ic_image, "Nothing Saved", "Snapshots and recordings you save from a camera appear here.")); return }
        list.addView(note((if (files.size == 1) "1 item" else "${files.size} items") + " saved in AF Cam." + if (com.afcam.viewer.Prefs.copyToGallery) " New items are also copied to the phone's gallery." else ""))
        files.forEach { list.addView(row(it)) }
    }

    private fun isVideo(f: File) = f.extension.lowercase() in setOf("mp4", "mpg")
    private fun mime(f: File) = when (f.extension.lowercase()) { "mp4" -> "video/mp4"; "mpg" -> "video/mpeg"; else -> "image/jpeg" }

    private fun row(f: File): LinearLayout {
        val img = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(getColor(R.color.video_viewport)) }
        val info = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(8), 0, dp(8))
            addView(text(if (isVideo(f)) "Recording" else "Snapshot", R.style.Type_Label).apply { startIcon(if (isVideo(f)) R.drawable.ic_live else R.drawable.ic_image, getColor(R.color.ink_muted), 16) })
            addView(text(DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(f.lastModified())), R.style.Type_BodySm, R.color.ink_muted))
            addView(text(android.text.format.Formatter.formatShortFileSize(context, f.length()), R.style.Type_Caption, R.color.ink_muted))
        }
        lifecycleScope.launch {
            val bmp = withContext(Dispatchers.IO) { thumb(f) }
            bmp?.let { img.setImageBitmap(it) }
        }
        return card(0).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
            addView(img, LinearLayout.LayoutParams(dp(128), dp(80)))
            addView(info, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(iconButton(R.drawable.ic_more, "File Actions") { actions(f) })
            ripple(); setOnClickListener { open(f) }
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
        runCatching { startActivity(i) }.onFailure { toast("No App Can Open This File") }
    }

    private fun actions(f: File) = sheet(if (isVideo(f)) "Recording" else "Snapshot", listOf(
        Choice("Open", if (isVideo(f)) R.drawable.ic_play else R.drawable.ic_image) { open(f) },
        Choice("Share", R.drawable.ic_people) {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(mime(f))
                .putExtra(Intent.EXTRA_STREAM, uri(f)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share"))
        },
        Choice("Delete", R.drawable.ic_delete, danger = true) {
            confirm("Delete File?", "${f.name} is deleted from AF Cam. A copy in the phone's gallery stays. This cannot be undone.", "Delete", danger = true) { f.delete(); refresh() }
        },
    ))
}
