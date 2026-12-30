package com.unanamorphic.app.util

import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns

/** Everything the player/exporters need to know about an imported file. */
data class MediaProbeInfo(
    val isVideo: Boolean,
    val mime: String,
    val storedWidth: Int,
    val storedHeight: Int,
    /** Rotation-corrected dimensions (what the viewer should see). */
    val displayWidth: Int,
    val displayHeight: Int,
    val rotation: Int,
    val durationMs: Long,
    val bitRateBps: Long,
    val frameRate: Float,
    val fileSizeBytes: Long,
    val displayName: String
) {
    val aspect: Float
        get() = if (displayHeight > 0) displayWidth.toFloat() / displayHeight else 16f / 9f
}

object MediaProbe {

    fun probe(context: Context, uri: Uri): MediaProbeInfo {
        val name = queryDisplayName(context, uri)
        val size = querySize(context, uri)
        val mime = context.contentResolver.getType(uri) ?: ""

        // ---- Video path: MediaExtractor gives track-accurate metadata. ----
        var extractorPfd: android.os.ParcelFileDescriptor? = null
        try {
            val extractor = MediaExtractor()
            if (uri.scheme == "file") {
                extractor.setDataSource(uri.path ?: "")
            } else {
                extractorPfd = context.contentResolver.openFileDescriptor(uri, "r")
                val fd = extractorPfd?.fileDescriptor
                    ?: throw IllegalStateException("Could not open media file descriptor.")
                extractor.setDataSource(fd)
            }
            var videoFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val m = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (m.startsWith("video/")) {
                    videoFormat = f
                    break
                }
            }
            if (videoFormat != null) {
                val storedW = videoFormat.getInteger(MediaFormat.KEY_WIDTH)
                val storedH = videoFormat.getInteger(MediaFormat.KEY_HEIGHT)
                val rotation = if (videoFormat.containsKey(MediaFormat.KEY_ROTATION)) {
                    ((videoFormat.getInteger(MediaFormat.KEY_ROTATION) % 360) + 360) % 360
                } else 0
                val swapped = rotation == 90 || rotation == 270
                val fps = if (videoFormat.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                    videoFormat.getInteger(MediaFormat.KEY_FRAME_RATE).toFloat()
                } else 0f
                val bitrate = if (videoFormat.containsKey(MediaFormat.KEY_BIT_RATE)) {
                    videoFormat.getInteger(MediaFormat.KEY_BIT_RATE).toLong()
                } else 0L
                extractor.release()
                extractorPfd?.close()
                return MediaProbeInfo(
                    isVideo = true,
                    mime = mime.ifBlank { videoFormat.getString(MediaFormat.KEY_MIME) ?: "video/*" },
                    storedWidth = storedW,
                    storedHeight = storedH,
                    displayWidth = if (swapped) storedH else storedW,
                    displayHeight = if (swapped) storedW else storedH,
                    rotation = rotation,
                    durationMs = durationViaRetriever(context, uri),
                    bitRateBps = if (bitrate > 0) bitrate else estimateBitrate(size, durationViaRetriever(context, uri)),
                    frameRate = if (fps > 0f) fps else 30f,
                    fileSizeBytes = size,
                    displayName = name
                )
            }
            extractor.release()
            extractorPfd?.close()
        } catch (t: Throwable) {
            extractorPfd?.close()
            // fall through to retriever / image probing
        }

        // ---- Retriever fallback (video) -------------------------------------
        try {
            val retriever = MediaMetadataRetriever()
            retriever.setDataSource(context, uri)
            val w = retriever.extractMetadata(METADATA_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val h = retriever.extractMetadata(METADATA_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            if (w > 0 && h > 0) {
                val rotRaw = retriever.extractMetadata(METADATA_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                val rotation = ((rotRaw % 360) + 360) % 360
                val swapped = rotation == 90 || rotation == 270
                val duration = retriever.extractMetadata(METADATA_DURATION)?.toLongOrNull() ?: 0L
                val bitrate = retriever.extractMetadata(METADATA_BITRATE)?.toLongOrNull() ?: 0L
                retriever.release()
                return MediaProbeInfo(
                    isVideo = true,
                    mime = mime.ifBlank { "video/mp4" },
                    storedWidth = w, storedHeight = h,
                    displayWidth = if (swapped) h else w,
                    displayHeight = if (swapped) w else h,
                    rotation = rotation,
                    durationMs = duration,
                    bitRateBps = if (bitrate > 0) bitrate else estimateBitrate(size, duration),
                    frameRate = 30f,
                    fileSizeBytes = size,
                    displayName = name
                )
            }
            retriever.release()
        } catch (t: Throwable) {
            // not a video — try image below
        }

        // ---- Image path ------------------------------------------------------
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { input ->
            BitmapFactory.decodeStream(input, null, bounds)
        }
        val w = bounds.outWidth.coerceAtLeast(0)
        val h = bounds.outHeight.coerceAtLeast(0)
        require(w > 0 && h > 0) { "Could not read this file as video or image." }
        return MediaProbeInfo(
            isVideo = false,
            mime = mime.ifBlank { bounds.outMimeType ?: "image/*" },
            storedWidth = w, storedHeight = h,
            displayWidth = w, displayHeight = h,
            rotation = 0,
            durationMs = 0,
            bitRateBps = 0,
            frameRate = 0f,
            fileSizeBytes = size,
            displayName = name
        )
    }

    private fun durationViaRetriever(context: Context, uri: Uri): Long = try {
        val r = MediaMetadataRetriever()
        r.setDataSource(context, uri)
        val d = r.extractMetadata(METADATA_DURATION)?.toLongOrNull() ?: 0L
        r.release()
        d
    } catch (t: Throwable) {
        0L
    }

    private fun estimateBitrate(sizeBytes: Long, durationMs: Long): Long {
        if (sizeBytes <= 0 || durationMs <= 0) return 0L
        return sizeBytes * 8 * 1000 / durationMs
    }

    fun queryDisplayName(context: Context, uri: Uri): String {
        if (uri.scheme == "file") return uri.lastPathSegment ?: "media"
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) {
                cursor.getString(idx)?.let { return it }
            }
        }
        return uri.lastPathSegment ?: "media"
    }

    fun querySize(context: Context, uri: Uri): Long {
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.SIZE)
            if (idx >= 0 && cursor.moveToFirst() && !cursor.isNull(idx)) {
                val v = cursor.getLong(idx)
                if (v > 0) return v
            }
        }
        return try {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length }
                ?: -1L
        } catch (t: Throwable) {
            -1L
        }
    }

    // MetadataRetriever keys (value mirrors MediaMetadataRetriever constants).
    private const val METADATA_VIDEO_WIDTH = "video_width"
    private const val METADATA_VIDEO_HEIGHT = "video_height"
    private const val METADATA_VIDEO_ROTATION = "rotation"
    private const val METADATA_DURATION = "duration"
    private const val METADATA_BITRATE = "bitrate"
}
