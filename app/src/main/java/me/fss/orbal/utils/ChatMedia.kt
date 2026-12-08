package me.fss.orbal.utils

import me.fss.orbal.data.local.entities.MessageAttachment
import me.fss.orbal.data.repository.MessageWithAttachments
import java.io.File

/**
 * One place that knows how attachments split into stills, a video, and a video's
 * sampled frames. Every caller that used to iterate `attachments` directly goes
 * through here so video frames never leak into the image path (a frame is a JPEG,
 * but a video is not an image).
 */
object ChatMedia {

    /** Stills shown in the bubble and sent as `image_url` parts. */
    fun images(mwa: MessageWithAttachments): List<MessageAttachment> =
        mwa.attachments.filter { it.kind == MessageAttachment.KIND_IMAGE }

    /** The message's video, if it has one. */
    fun video(mwa: MessageWithAttachments): MessageAttachment? =
        mwa.attachments.firstOrNull { it.kind == MessageAttachment.KIND_VIDEO }

    /** Sampled frames of the message's video, in timeline order. */
    fun frames(mwa: MessageWithAttachments): List<MessageAttachment> =
        mwa.attachments.filter { it.kind == MessageAttachment.KIND_VIDEO_FRAME }
            .sortedBy { it.timestampMs }

    /** Attachments rendered in the bubble (frames are internal). */
    fun displayable(mwa: MessageWithAttachments): List<MessageAttachment> =
        mwa.attachments.filter { it.kind != MessageAttachment.KIND_VIDEO_FRAME }

    /** One line describing a video whose frames are being sent instead of the file. */
    fun frameNote(durationMs: Long, timestampsMs: List<Long>, historical: Boolean): String {
        val lead = if (historical) "video ${formatDuration(durationMs)} earlier in this chat"
        else "video ${formatDuration(durationMs)}"
        val list = timestampsMs.joinToString(", ") { formatTimestamp(it) }
        return "[$lead — frames at $list]"
    }

    fun formatDuration(ms: Long): String {
        val totalSeconds = (ms / 1000).coerceAtLeast(0)
        return "%d:%02d".format(totalSeconds / 60, totalSeconds % 60)
    }

    /**
     * Sub-minute offsets keep one decimal ("1.7s") so the model can tell neighbouring
     * frames apart; whole-minute video still uses m:ss. Truncating to m:ss made the
     * first frames of a short clip all read "0:00, 0:00, 0:01…" and the model mislabeled
     * which colour belonged to 1 s.
     */
    fun formatTimestamp(ms: Long): String {
        if (ms < 60_000L) {
            return "%.1fs".format(ms / 1000.0)
        }
        return formatDuration(ms)
    }

    /** Every on-disk file a row owns, for delete/cleanup paths. */
    fun filesOf(attachment: MessageAttachment): List<File> =
        listOfNotNull(attachment.localPath, attachment.posterPath)
            .filter { it.isNotBlank() }
            .map { File(it) }
}
