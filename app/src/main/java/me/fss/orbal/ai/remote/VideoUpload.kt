package me.fss.orbal.ai.remote

import java.io.File

/**
 * A video to upload inline as a base64 data URL.
 *
 * The request JSON is built with [MARKER] where the base64 payload belongs, and
 * [LmStudioClient] streams the encoded file into that slot. This keeps the whole
 * video out of a single Kotlin String (a 100 MB clip would otherwise need a ~130 MB
 * base64 string plus its JSON copy) while still giving the request an exact
 * Content-Length, which llama.cpp's HTTP server requires.
 */
data class VideoUpload(
    val file: File,
    val mimeType: String,
) {
    val dataUrlPrefix: String get() = "data:$mimeType;base64,$MARKER"

    companion object {
        const val MARKER = "__ORBAL_VIDEO_B64__"
    }
}
