package me.fss.orbal.utils

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlin.math.roundToInt

/** One sampled frame of a video, kept on disk for history replays. */
data class PreparedFrame(val file: File, val timestampMs: Long)

/**
 * A video that has been copied into app storage, with a poster and a bounded set
 * of sampled frames. Both picked and recorded clips go through the same path.
 */
data class PreparedVideo(
    val file: File,
    val posterFile: File,
    val frames: List<PreparedFrame>,
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val sizeBytes: Long,
    val mimeType: String,
)

/**
 * Turns a gallery pick or a camera recording into something Orbal can persist and
 * send: the original container, a poster for the bubble/chip, and [FRAME_COUNT]
 * evenly spaced JPEGs. The frames are what later turns send instead of re-uploading
 * the video, and what the fallback path uses when a server cannot read video.
 */
object VideoIngest {

    const val MAX_VIDEO_BYTES = 100L * 1024 * 1024
    const val MAX_DURATION_MS = 10L * 60 * 1000
    const val FRAME_COUNT = 8
    const val FRAME_MAX_SIDE = 512
    const val JPEG_QUALITY = 75
    private const val TAG = "VideoIngest"

    suspend fun prepare(context: Context, uri: Uri): PreparedVideo = withContext(Dispatchers.IO) {
        val announcedSize = querySize(context, uri)
        if (announcedSize != null && announcedSize > MAX_VIDEO_BYTES) {
            throw IllegalArgumentException("Video is ${announcedSize / 1024 / 1024} MB — max ${MAX_VIDEO_BYTES / 1024 / 1024} MB")
        }

        val mimeType = context.contentResolver.getType(uri)
            ?.takeIf { it.startsWith("video/") }
            ?: "video/mp4"
        val dir = File(context.filesDir, "videos").apply { mkdirs() }
        val dest = File(dir, "${UUID.randomUUID()}.${extensionFor(mimeType)}")

        try {
            copyInto(context, uri, dest)
            if (dest.length() <= 0L) throw IllegalArgumentException("The video is empty")
            if (dest.length() > MAX_VIDEO_BYTES) {
                throw IllegalArgumentException("Video is ${dest.length() / 1024 / 1024} MB — max ${MAX_VIDEO_BYTES / 1024 / 1024} MB")
            }

            val info = probeFile(dest)
            if (info.durationMs > MAX_DURATION_MS) {
                throw IllegalArgumentException("Video is ${ChatMedia.formatDuration(info.durationMs)} long — max 10:00")
            }

            val poster = writePoster(dest, info, dir)
            val frames = writeFrames(dest, info, dir)
            PreparedVideo(
                file = dest,
                posterFile = poster,
                frames = frames,
                durationMs = info.durationMs,
                width = info.width,
                height = info.height,
                sizeBytes = dest.length(),
                mimeType = mimeType,
            )
        } catch (e: Exception) {
            dest.delete()
            throw e
        }
    }

    /** Removes every file a pending (never-sent) or discarded video owns. */
    fun discard(prepared: PreparedVideo) {
        runCatching { prepared.file.delete() }
        runCatching { prepared.posterFile.delete() }
        prepared.frames.forEach { runCatching { it.file.delete() } }
    }

    // --- internals ---

    private data class RawInfo(val durationMs: Long, val width: Int, val height: Int)

    private fun copyInto(context: Context, uri: Uri, dest: File) {
        // A recording lives in cacheDir/videos on the same filesystem: rename is instant.
        val source = uri.path?.let { File(it) }
        if (uri.scheme == "file" && source != null && source.exists() &&
            source.canonicalPath.startsWith(context.cacheDir.canonicalPath) &&
            source.renameTo(dest)
        ) {
            return
        }
        val resolver = context.contentResolver
        val input = resolver.openInputStream(uri)
            ?: throw IllegalArgumentException("Cannot read the video")
        input.use { ins ->
            FileOutputStream(dest).use { out ->
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val read = ins.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > MAX_VIDEO_BYTES) {
                        throw IllegalArgumentException("Video is larger than ${MAX_VIDEO_BYTES / 1024 / 1024} MB")
                    }
                    out.write(buffer, 0, read)
                }
                out.flush()
            }
        }
    }

    private fun probeFile(file: File): RawInfo {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
            if (duration <= 0L) throw IllegalArgumentException("Could not read the video (unsupported format?)")
            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                ?.toIntOrNull() ?: 0
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.toIntOrNull() ?: 0
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                ?.toIntOrNull() ?: 0
            val (w, h) = if (rotation == 90 || rotation == 270) height to width else width to height
            return RawInfo(duration, w, h)
        } catch (e: IllegalArgumentException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "probe failed: ${e.message}")
            throw IllegalArgumentException("Could not read the video (unsupported format?)")
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun writePoster(file: File, info: RawInfo, dir: File): File {
        val bitmap = frameAt(file, minOf(1_000L, info.durationMs / 2), info)
            ?: throw IllegalArgumentException("Could not decode a frame from the video")
        val poster = File(dir, "${file.nameWithoutExtension}_poster.jpg")
        writeJpeg(bitmap, poster)
        bitmap.recycle()
        return poster
    }

    private fun writeFrames(file: File, info: RawInfo, dir: File): List<PreparedFrame> {
        val times = if (FRAME_COUNT <= 1 || info.durationMs <= 1L) {
            listOf(0L)
        } else {
            (0 until FRAME_COUNT)
                .map { i -> i * (info.durationMs - 1) / (FRAME_COUNT - 1) }
                .distinct()
        }
        val out = mutableListOf<PreparedFrame>()
        times.forEachIndexed { index, timestamp ->
            val bitmap = try {
                frameAt(file, timestamp, info)
            } catch (e: Exception) {
                Log.w(TAG, "frame $index at ${timestamp}ms failed: ${e.message}")
                null
            }
            if (bitmap != null) {
                val frame = File(dir, "${file.nameWithoutExtension}_f$index.jpg")
                writeJpeg(bitmap, frame)
                bitmap.recycle()
                out.add(PreparedFrame(frame, timestamp))
            }
        }
        if (out.isEmpty()) throw IllegalArgumentException("Could not extract frames from the video")
        return out
    }

    /** A downscaled frame at [timestampMs], or null when the codec refuses that spot. */
    private fun frameAt(file: File, timestampMs: Long, info: RawInfo): Bitmap? {
        val (targetW, targetH) = targetSize(info.width, info.height)
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            val us = timestampMs * 1_000
            // OPTION_CLOSEST, not CLOSEST_SYNC: sync-frame snapping returned a much
            // later keyframe on short clips, so the saved frame and its label disagreed
            // (a 2.5 s still labeled 2.5 s showed the 4 s colour).
            val scaled = runCatching {
                retriever.getScaledFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST, targetW, targetH)
            }.getOrNull()
            val bitmap = scaled ?: runCatching {
                retriever.getFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST)
            }.getOrNull() ?: return null
            return scaleDown(bitmap)
        } catch (e: Exception) {
            Log.w(TAG, "frame decode failed at ${timestampMs}ms: ${e.message}")
            return null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun targetSize(width: Int, height: Int): Pair<Int, Int> {
        if (width <= 0 || height <= 0) return FRAME_MAX_SIDE to FRAME_MAX_SIDE
        val longest = maxOf(width, height).toFloat()
        if (longest <= FRAME_MAX_SIDE) return width to height
        val scale = FRAME_MAX_SIDE / longest
        return (width * scale).roundToInt().coerceAtLeast(1) to
            (height * scale).roundToInt().coerceAtLeast(1)
    }

    private fun scaleDown(bitmap: Bitmap): Bitmap {
        val longest = maxOf(bitmap.width, bitmap.height)
        if (longest <= FRAME_MAX_SIDE) return bitmap
        val scale = FRAME_MAX_SIDE.toFloat() / longest
        val scaled = Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * scale).roundToInt().coerceAtLeast(1),
            (bitmap.height * scale).roundToInt().coerceAtLeast(1),
            true,
        )
        if (scaled != bitmap) bitmap.recycle()
        return scaled
    }

    private fun writeJpeg(bitmap: Bitmap, file: File) {
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
        }
        if (file.length() <= 0L) throw IllegalArgumentException("Could not write ${file.name}")
    }

    private fun querySize(context: Context, uri: Uri): Long? = try {
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val index = cursor.getColumnIndex(android.provider.OpenableColumns.SIZE)
            if (index >= 0 && cursor.moveToFirst() && !cursor.isNull(index)) cursor.getLong(index) else null
        }
    } catch (_: Exception) {
        null
    }

    private fun extensionFor(mimeType: String): String = when (mimeType.lowercase()) {
        "video/webm" -> "webm"
        "video/quicktime" -> "mov"
        "video/3gpp" -> "3gp"
        "video/x-matroska" -> "mkv"
        else -> "mp4"
    }
}
