package com.homecam.viewer

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Snapshots and recordings are kept in the app's own folder (shown in the in-app gallery)
 * and also copied to the phone's Pictures/HomeCam and Movies/HomeCam folders.
 */
object MediaStoreHelper {
    private val stamp get() = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

    fun photoDir(ctx: Context) = File(ctx.getExternalFilesDir(Environment.DIRECTORY_PICTURES), "").apply { mkdirs() }
    fun videoDir(ctx: Context) = File(ctx.getExternalFilesDir(Environment.DIRECTORY_MOVIES), "").apply { mkdirs() }

    fun newVideoFile(ctx: Context, camName: String) = File(videoDir(ctx), "${safe(camName)}_$stamp.mp4")

    private fun safe(s: String) = s.replace(Regex("[^A-Za-z0-9_-]+"), "_").take(30)

    fun saveSnapshot(ctx: Context, bmp: Bitmap, camName: String): File {
        val f = File(photoDir(ctx), "${safe(camName)}_$stamp.jpg")
        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        publish(ctx, f, isVideo = false)
        return f
    }

    /** Copies a finished file into the shared gallery. */
    fun publish(ctx: Context, file: File, isVideo: Boolean) {
        if (!Prefs.copyToGallery) return
        runCatching {
            if (Build.VERSION.SDK_INT >= 29) {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
                    put(MediaStore.MediaColumns.MIME_TYPE, if (!isVideo) "image/jpeg" else if (file.extension == "mpg") "video/mpeg" else "video/mp4")
                    put(
                        MediaStore.MediaColumns.RELATIVE_PATH,
                        (if (isVideo) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES) + "/HomeCam"
                    )
                }
                val col = if (isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                val uri = ctx.contentResolver.insert(col, values) ?: return
                ctx.contentResolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } }
            } else {
                @Suppress("DEPRECATION")
                val dir = File(
                    Environment.getExternalStoragePublicDirectory(
                        if (isVideo) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES
                    ), "HomeCam"
                ).apply { mkdirs() }
                file.copyTo(File(dir, file.name), overwrite = true)
            }
        }
    }
}
