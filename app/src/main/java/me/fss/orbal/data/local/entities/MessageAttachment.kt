package me.fss.orbal.data.local.entities

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import java.util.UUID

/**
 * A file attached to a message.
 *
 * [kind] distinguishes what the file is:
 *  - [KIND_IMAGE]: a still image (camera, gallery, or a compressed vision image)
 *  - [KIND_VIDEO]: an uploaded/recorded video; [posterPath] is its thumbnail and
 *    [durationMs] its length
 *  - [KIND_VIDEO_FRAME]: one sampled frame of a video, stored so a conversation can
 *    replay a bounded frame set instead of re-uploading the whole file. [parentId]
 *    points at the video row and [timestampMs] is the offset inside the video.
 */
@Entity(
    tableName = "message_attachments",
    foreignKeys = [
        ForeignKey(
            entity = Message::class,
            parentColumns = ["id"],
            childColumns = ["messageId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["messageId"])]
)
data class MessageAttachment(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val messageId: String,
    val localPath: String,
    val mimeType: String = "image/jpeg",
    val width: Int = 0,
    val height: Int = 0,
    val sizeBytes: Long = 0L,
    val createdAt: Long = System.currentTimeMillis(),
    val kind: String = KIND_IMAGE,
    val durationMs: Long = 0L,
    val parentId: String? = null,
    val timestampMs: Long = 0L,
    val posterPath: String? = null,
) {
    val isVideo: Boolean get() = kind == KIND_VIDEO
    val isVideoFrame: Boolean get() = kind == KIND_VIDEO_FRAME

    companion object {
        const val KIND_IMAGE = "image"
        const val KIND_VIDEO = "video"
        const val KIND_VIDEO_FRAME = "video_frame"
    }
}
