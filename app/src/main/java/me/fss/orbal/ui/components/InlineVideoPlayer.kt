package me.fss.orbal.ui.components

import android.view.LayoutInflater
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import me.fss.orbal.R
import java.io.File

/**
 * Inline playback for an attached video.
 *
 * Uses ExoPlayer with a TextureView-backed PlayerView (see view_inline_video.xml):
 * a SurfaceView does not composite reliably inside a scrolling Compose list and
 * renders black/offset, and PlayerView's `fit` resize mode letterboxes the clip at
 * its own aspect ratio instead of stretching it to the bubble.
 *
 * Playback stops when the bubble leaves composition (scrolled away, message deleted,
 * conversation switched) and pauses when the app goes to the background.
 */
@Composable
fun InlineVideoPlayer(
    file: File,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val uri = remember(file.path) {
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    }

    val player = remember(uri) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(uri))
            prepare()
            playWhenReady = true
        }
    }

    DisposableEffect(player) {
        onDispose { player.release() }
    }

    DisposableEffect(lifecycleOwner, player) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) player.pause()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            (LayoutInflater.from(ctx).inflate(R.layout.view_inline_video, null) as PlayerView).apply {
                this.player = player
                setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
            }
        },
        update = { view ->
            if (view.player !== player) view.player = player
        },
    )
}
