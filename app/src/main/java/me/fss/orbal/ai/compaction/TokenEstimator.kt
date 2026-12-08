package me.fss.orbal.ai.compaction

import me.fss.orbal.data.repository.MessageWithAttachments
import me.fss.orbal.utils.ChatMedia
import kotlin.math.ceil

object TokenEstimator {
    const val CHARS_PER_TOKEN = 4
    const val TOKENS_PER_MESSAGE_OVERHEAD = 8 // role + formatting
    const val TOKENS_PER_IMAGE = 512 // avg for 1024px vision via gemma mmproj
    /**
     * Measured on the Qwen4 mmproj (2026-12-08): a 30 s / 60-frame clip at 2 fps
     * produced 9,293 prompt tokens, i.e. ~153 per video frame. Rounded up for
     * headroom. Still images are larger (~576 at mmproj 768px).
     */
    const val TOKENS_PER_VIDEO_FRAME = 160
    /** Frames actually replayed for a video in history (never the whole clip). */
    const val HISTORY_FRAMES_PER_VIDEO = 4

    fun estimateText(text: String): Int {
        if (text.isEmpty()) return 0
        return (text.length / CHARS_PER_TOKEN).coerceAtLeast(1)
    }

    fun estimateMessage(role: String, content: String, imageCount: Int = 0, videoTokens: Int = 0): Int {
        return estimateText(content) + TOKENS_PER_MESSAGE_OVERHEAD +
            (imageCount * TOKENS_PER_IMAGE) + videoTokens
    }

    /** Prompt cost of sending a whole clip to a server that samples at [fps]. */
    fun estimateVideoTokens(durationMs: Long, fps: Float): Int {
        if (durationMs <= 0L || fps <= 0f) return 0
        val frames = ceil(durationMs / 1000.0 * fps).toInt().coerceAtLeast(1)
        return frames * TOKENS_PER_VIDEO_FRAME
    }

    fun estimateHistory(
        systemPrompt: String,
        history: List<Pair<String, String>>,
        historyImages: List<List<String>> = emptyList()
    ): Int {
        var total = estimateText(systemPrompt) + TOKENS_PER_MESSAGE_OVERHEAD
        for ((idx, pair) in history.withIndex()) {
            val (role, content) = pair
            val imgs = historyImages.getOrNull(idx)?.size ?: 0
            total += estimateMessage(role, content, imgs)
        }
        return total
    }

    fun estimateHistoryWithAttachments(
        systemPrompt: String,
        history: List<MessageWithAttachments>,
        query: String = "",
        queryImages: Int = 0
    ): Int {
        var total = estimateText(systemPrompt) + TOKENS_PER_MESSAGE_OVERHEAD
        for (mwa in history) {
            // History never re-uploads a video: it sends at most
            // HISTORY_FRAMES_PER_VIDEO stored frames, at video-frame cost.
            val images = ChatMedia.images(mwa).size
            val frames = ChatMedia.frames(mwa)
            val videoFrames = when {
                ChatMedia.video(mwa) == null -> 0
                frames.isEmpty() -> HISTORY_FRAMES_PER_VIDEO
                else -> minOf(frames.size, HISTORY_FRAMES_PER_VIDEO)
            }
            total += estimateMessage(
                mwa.message.role,
                mwa.message.content,
                images,
                videoTokens = videoFrames * TOKENS_PER_VIDEO_FRAME,
            )
        }
        if (query.isNotEmpty() || queryImages > 0) {
            total += estimateMessage("user", query, queryImages)
        }
        return total
    }
}
