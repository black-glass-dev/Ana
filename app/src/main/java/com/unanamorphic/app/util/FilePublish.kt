package com.unanamorphic.app.util

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * Import-copy and export-publish helpers.
 *
 * Import: the picked file is byte-copied into app cache (the user's original
 * is never touched). Export: finished files are published to the public
 * Movies/Unanamorphic or Pictures/Unanamorphic collections via MediaStore on
 * API 29+ (no permission needed), or to the app-specific folder on API 26–28.
 */
object FilePublish {

    /** Directory exports are published into (visible to gallery apps). */
    const val EXPORT_DIR = "Unanamorphic"

    fun copyUriToFile(context: Context, uri: Uri, dest: File): Long {
        dest.parentFile?.mkdirs()
        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(dest).use { output ->
                val copied = input.copyTo(output, 64 * 1024)
                output.flush()
                return copied
            }
        }
        throw IllegalStateException("Could not open the selected file.")
    }

    fun publish(context: Context, tempFile: File, displayName: String, isVideo: Boolean): Uri {
        val mime = when {
            isVideo -> "video/mp4"
            displayName.endsWith(".png", ignoreCase = true) -> "image/png"
            else -> "image/jpeg"
        }
        return if (Build.VERSION.SDK_INT >= 29) {
            publishViaMediaStore(context, tempFile, displayName, isVideo, mime)
        } else {
            publishToAppFiles(context, tempFile, displayName, isVideo)
        }
    }

    private fun publishViaMediaStore(
        context: Context, tempFile: File, displayName: String, isVideo: Boolean, mime: String
    ): Uri {
        val collection = if (isVideo) {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        }
        val relativePath = if (isVideo) {
            Environment.DIRECTORY_MOVIES + "/" + EXPORT_DIR
        } else {
            Environment.DIRECTORY_PICTURES + "/" + EXPORT_DIR
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = context.contentResolver.insert(collection, values)
            ?: throw IllegalStateException("MediaStore refused the export location.")
        try {
            context.contentResolver.openOutputStream(uri)?.use { out ->
                FileInputStream(tempFile).use { input -> input.copyTo(out, 64 * 1024) }
            } ?: throw IllegalStateException("Could not write the exported file.")
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            context.contentResolver.update(uri, values, null, null)
        } catch (t: Throwable) {
            runCatching { context.contentResolver.delete(uri, null, null) }
            throw t
        }
        return uri
    }

    private fun publishToAppFiles(
        context: Context, tempFile: File, displayName: String, isVideo: Boolean
    ): Uri {
        val kindDir = if (isVideo) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES
        val base = context.getExternalFilesDir(kindDir) ?: context.filesDir
        val dir = File(base, EXPORT_DIR).apply { mkdirs() }
        val dest = File(dir, displayName)
        FileInputStream(tempFile).use { input ->
            FileOutputStream(dest).use { output -> input.copyTo(output, 64 * 1024) }
        }
        runCatching {
            MediaScannerConnection.scanFile(context, arrayOf(dest.path), null, null)
        }
        return Uri.fromFile(dest)
    }

    /** Unique, user-friendly export name: Unanamorphic_YYYYMMDD_HHmmss.mp4 */
    fun exportFileName(extension: String): String {
        val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US)
            .format(java.util.Date())
        val ext = extension.trim().trimStart('.').lowercase()
        return "Unanamorphic_$stamp.$ext"
    }
}
