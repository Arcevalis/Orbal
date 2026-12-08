package me.fss.orbal.ui.screens

import android.app.Application
import me.fss.orbal.di.LocalAppContainer
import me.fss.orbal.di.AppContainer
import androidx.lifecycle.viewmodel.compose.viewModel
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberDrawerState
import androidx.compose.ui.graphics.Color
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import me.fss.orbal.ai.ModelManager
import me.fss.orbal.data.local.entities.Conversation
import me.fss.orbal.data.local.entities.Message
import me.fss.orbal.data.local.entities.MessageAttachment
import me.fss.orbal.data.repository.MessageWithAttachments
import me.fss.orbal.ui.components.InputBar
import me.fss.orbal.ui.components.LoadingIndicator
import me.fss.orbal.ui.components.MessageBubble
import me.fss.orbal.ui.components.StreamingMessage
import me.fss.orbal.utils.ChatMedia
import me.fss.orbal.utils.PreparedFrame
import me.fss.orbal.utils.PreparedVideo
import me.fss.orbal.utils.VideoIngest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private val SensitiveDataKey = SemanticsPropertyKey<Boolean>("SensitiveData")
private var SemanticsPropertyReceiver.sensitiveData by SensitiveDataKey

// A prepared clip survives rotation/process recreation: losing it after the user
// already recorded/copied it (and leaving its files behind) was worse than a few
// hundred bytes of saved state.
private fun encodePreparedVideo(video: PreparedVideo): String = buildString {
    append(video.file.path).append('|')
    append(video.posterFile.path).append('|')
    append(video.durationMs).append('|')
    append(video.width).append('|')
    append(video.height).append('|')
    append(video.sizeBytes).append('|')
    append(video.mimeType).append('|')
    append(video.frames.joinToString(",") { "${it.file.path}:${it.timestampMs}" })
}

private fun decodePreparedVideo(encoded: String): PreparedVideo? {
    if (encoded.isBlank()) return null
    val parts = encoded.split('|')
    if (parts.size < 8) return null
    return try {
        val frames = if (parts[7].isBlank()) {
            emptyList()
        } else {
            parts[7].split(',').map { entry ->
                val separator = entry.lastIndexOf(':')
                PreparedFrame(File(entry.substring(0, separator)), entry.substring(separator + 1).toLong())
            }
        }
        PreparedVideo(
            file = File(parts[0]),
            posterFile = File(parts[1]),
            frames = frames,
            durationMs = parts[2].toLong(),
            width = parts[3].toInt(),
            height = parts[4].toInt(),
            sizeBytes = parts[5].toLong(),
            mimeType = parts[6],
        )
    } catch (_: Exception) {
        null
    }
}

private val preparedVideoSaver = Saver<PreparedVideo?, String>(
    save = { video -> video?.let(::encodePreparedVideo) ?: "" },
    restore = { encoded -> decodePreparedVideo(encoded) },
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    onNavigateToSettings: () -> Unit,
    viewModel: ChatViewModel = viewModel(factory = AppContainer.Factory(LocalAppContainer.current, LocalContext.current.applicationContext as Application)),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val sensitiveDataModifier = if (
        uiState.sensitiveDataAccessibilityEnabled &&
        Build.VERSION.SDK_INT >= 36 // Android 16+
    ) {
        Modifier.semantics { sensitiveData = true }
    } else {
        Modifier
    }
    var inputText by rememberSaveable { mutableStateOf("") }
    var pendingImages by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var pendingVideo by rememberSaveable(stateSaver = preparedVideoSaver) { mutableStateOf<PreparedVideo?>(null) }
    var preparingVideo by remember { mutableStateOf(false) }
    // Survives rotation/capture: the camera writes into this file while we are away.
    var pendingRecordingPath by rememberSaveable { mutableStateOf<String?>(null) }
    var playingVideoId by remember { mutableStateOf<String?>(null) }
    var viewerPath by remember { mutableStateOf<String?>(null) }
    var showImageSourceSheet by remember { mutableStateOf(false) }
    var cameraUri by remember { mutableStateOf<Uri?>(null) }

    var actionMessage by remember { mutableStateOf<MessageWithAttachments?>(null) }
    var editMessage by remember { mutableStateOf<Message?>(null) }
    var editDraft by remember { mutableStateOf("") }
    var showSearch by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    val listState = rememberLazyListState()
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val clipboard = LocalClipboardManager.current

    /**
     * Copy the clip into app storage, extract its poster and 8 frames. Runs before
     * sending so the chip can show duration/cost and the send path never blocks.
     */
    fun preparePendingVideo(uri: Uri) {
        if (!uiState.isRemoteEnabled) {
            // A recording lives in our cache; don't strand it when we refuse to ingest.
            if (uri.scheme == "file") {
                runCatching {
                    uri.path?.let(::File)
                        ?.takeIf { it.canonicalPath.startsWith(context.cacheDir.canonicalPath) }
                        ?.delete()
                }
            }
            scope.launch {
                snackbarHostState.showSnackbar("Video needs the local server — enable Local Model in Settings → Remote")
            }
            return
        }
        preparingVideo = true
        scope.launch {
            try {
                val prepared = VideoIngest.prepare(context, uri)
                pendingVideo?.let { VideoIngest.discard(it) }
                pendingImages = emptyList()
                pendingVideo = prepared
            } catch (e: Exception) {
                snackbarHostState.showSnackbar(e.message ?: "Could not prepare the video")
            } finally {
                preparingVideo = false
            }
        }
    }

    // Launchers
    val galleryLauncher = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(maxItems = 4)) { uris ->
        if (uris.isNotEmpty()) {
            val remaining = 4 - pendingImages.size
            val toAdd = uris.take(remaining)
            pendingImages = pendingImages + toAdd
        }
    }
    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { success ->
        if (success && cameraUri != null) {
            if (pendingImages.size < 4) {
                pendingImages = pendingImages + cameraUri!!
            }
            cameraUri = null
        }
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            try {
                val cacheImagesDir = File(context.cacheDir, "images").apply { mkdirs() }
                val file = File(cacheImagesDir, "camera_${System.currentTimeMillis()}.jpg")
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                cameraUri = uri
                cameraLauncher.launch(uri)
            } catch (e: Exception) {
                scope.launch { snackbarHostState.showSnackbar("Camera error: ${e.message}") }
            }
        } else {
            scope.launch { snackbarHostState.showSnackbar("Camera permission denied") }
        }
    }

    val videoPickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) preparePendingVideo(uri)
    }
    val videoCaptureLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val recorded = pendingRecordingPath?.let(::File)
        pendingRecordingPath = null
        if (result.resultCode == android.app.Activity.RESULT_OK && recorded != null &&
            recorded.exists() && recorded.length() > 0
        ) {
            preparePendingVideo(Uri.fromFile(recorded))
        } else {
            recorded?.delete()
            if (result.resultCode == android.app.Activity.RESULT_OK) {
                scope.launch { snackbarHostState.showSnackbar("Recording failed — no video was written") }
            }
        }
    }

    fun launchVideoCapture() {
        val dir = File(context.cacheDir, "videos").apply { mkdirs() }
        val file = File(dir, "rec_${System.currentTimeMillis()}.mp4")
        pendingRecordingPath = file.absolutePath
        try {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val intent = Intent(MediaStore.ACTION_VIDEO_CAPTURE).apply {
                putExtra(MediaStore.EXTRA_OUTPUT, uri)
                putExtra(MediaStore.EXTRA_VIDEO_QUALITY, 1)
                // Best-effort limits; some camera apps ignore them, ingest enforces them.
                putExtra(MediaStore.EXTRA_DURATION_LIMIT, 180)
                // Documented type is int; a Long is read back as 0 by camera apps.
                putExtra(MediaStore.EXTRA_SIZE_LIMIT, VideoIngest.MAX_VIDEO_BYTES.toInt())
                addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            videoCaptureLauncher.launch(intent)
        } catch (e: Exception) {
            pendingRecordingPath = null
            file.delete()
            scope.launch { snackbarHostState.showSnackbar("No camera app available for video") }
        }
    }

    val videoPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            launchVideoCapture()
        } else {
            scope.launch { snackbarHostState.showSnackbar("Camera permission denied") }
        }
    }

    fun launchVideoCaptureChecked() {
        val hasPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        if (hasPerm) launchVideoCapture() else videoPermissionLauncher.launch(Manifest.permission.CAMERA)
    }

    fun openVideo(attachment: MessageAttachment) {
        try {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                File(attachment.localPath)
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, attachment.mimeType)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(intent)
        } catch (e: Exception) {
            scope.launch { snackbarHostState.showSnackbar("No app can play this video") }
        }
    }

    fun launchCamera() {
        val hasPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        if (hasPerm) {
            try {
                val cacheImagesDir = File(context.cacheDir, "images").apply { mkdirs() }
                val file = File(cacheImagesDir, "camera_${System.currentTimeMillis()}.jpg")
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                cameraUri = uri
                cameraLauncher.launch(uri)
            } catch (e: Exception) {
                scope.launch { snackbarHostState.showSnackbar("Camera error: ${e.message}") }
            }
        } else {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    fun launchGallery() {
        val remaining = 4 - pendingImages.size
        if (remaining <= 0) {
            scope.launch { snackbarHostState.showSnackbar("Max 4 images") }
            return
        }
        galleryLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }

    LaunchedEffect(Unit) {
        viewModel.initialize()
        withContext(Dispatchers.IO) { VideoIngest.sweepCache(context) }
    }

    // --- Scroll ---
    // The list renders with reverseLayout = true and index 0 is the newest item, so the
    // bottom edge of the content is the layout anchor: token growth, the streaming→saved
    // bubble swap and adjustResize IME changes all grow/shrink upward without any scroll
    // call. We only ever scroll when the user asks for it (send, regenerate, FAB,
    // conversation switch) or when they are already parked at the bottom.
    val showStreamingTail = uiState.isGenerating ||
        uiState.partialResponse.isNotBlank() || uiState.partialReasoning.isNotBlank()
    var wantBottom by remember { mutableStateOf(true) }
    val atBottom by remember {
        derivedStateOf {
            // In reverseLayout "backward" is toward older content, so at the bottom
            // there is nothing to scroll backward to.
            listState.layoutInfo.totalItemsCount == 0 || !listState.canScrollBackward
        }
    }
    // A real finger drag takes over; letting go at the bottom hands control back.
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect { interaction ->
            when (interaction) {
                is DragInteraction.Start -> wantBottom = false
                is DragInteraction.Stop, is DragInteraction.Cancel ->
                    wantBottom = !listState.canScrollBackward
            }
        }
    }
    // Coming back to the bottom (drag, fling) re-arms following.
    LaunchedEffect(listState) {
        snapshotFlow { !listState.canScrollBackward }.collect { atEnd ->
            if (atEnd) wantBottom = true
        }
    }
    // New or switched conversation starts parked on the newest message.
    LaunchedEffect(uiState.currentConversation?.id) {
        wantBottom = true
        listState.scrollToItem(0)
    }
    // Content changed (user message, saved assistant row, stream ended) → pin at the next
    // measure. requestScrollToItem is consumed by the next layout pass: instant, no retries.
    LaunchedEffect(uiState.messages.size, uiState.isGenerating, uiState.partialResponse.isNotEmpty()) {
        if (wantBottom) listState.requestScrollToItem(0)
    }

    LaunchedEffect(uiState.errorMessage) {
        uiState.errorMessage?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.dismissError()
        }
    }

    LaunchedEffect(uiState.showConversationDrawer) {
        if (uiState.showConversationDrawer) drawerState.open() else drawerState.close()
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ConversationDrawer(
                conversations = uiState.conversations,
                currentId = uiState.currentConversation?.id,
                onSelect = { scope.launch { drawerState.close() }; viewModel.switchConversation(it) },
                onDelete = { viewModel.deleteConversation(it.id) },
                onRename = { conv, newTitle -> viewModel.renameConversation(conv.id, newTitle) },
                onNew = { scope.launch { drawerState.close() }; viewModel.newConversation() },
            )
        },
        gesturesEnabled = true,
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text(
                                text = uiState.currentConversation?.title ?: "Orbal",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                color = Color.White,
                            )
                            if (uiState.isRemoteEnabled) {
                                val toolsSuffix = if (uiState.toolsEnabled) " · tools" else ""
                                val rawId = uiState.remoteModelId
                                when {
                                    rawId.isBlank() -> Text(
                                        text = "Local ● no model",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    uiState.isGenerating -> Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = "Local ● ",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = Color.White,
                                        )
                                        Text(
                                            text = rawId,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = Color.White,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false)
                                        )
                                        Text(
                                            text = " — generating…$toolsSuffix",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = Color.White,
                                            maxLines = 1,
                                        )
                                    }
                                    else -> {
                                        val tpsSuffix = uiState.tokensPerSecond?.let { String.format(" • %.1f tok/s", it) } ?: ""
                                        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                text = "Local ● ",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = Color.White,
                                            )
                                            Text(
                                                text = rawId,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = Color.White,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f, fill = false)
                                            )
                                            if (tpsSuffix.isNotEmpty()) {
                                                Text(
                                                    text = tpsSuffix,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = Color.White,
                                                    maxLines = 1,
                                                )
                                            }
                                            if (toolsSuffix.isNotEmpty()) {
                                                Text(
                                                    text = toolsSuffix,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = Color.White,
                                                    maxLines = 1,
                                                )
                                            }
                                        }
                                    }
                                }
                            } else {
                                when (uiState.modelState) {
                                    is ModelManager.ModelState.Loading -> {
                                        Text(
                                            text = "Loading model…",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = Color.White,
                                        )
                                    }
                                    is ModelManager.ModelState.Ready -> {
                                        uiState.tokensPerSecond?.let { tps ->
                                            Text(
                                                text = String.format("%.1f tok/s", tps),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = Color.White,
                                            )
                                        }
                                    }
                                    is ModelManager.ModelState.Error -> {
                                        Text(
                                            text = "Model error",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.error,
                                        )
                                    }
                                    else -> {}
                                }
                            }
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = { scope.launch { drawerState.open() } }) {
                            Icon(Icons.Filled.Menu, contentDescription = "Menu", tint = Color.White)
                        }
                    },
                    actions = {
                        IconButton(onClick = { showSearch = !showSearch; if (!showSearch) searchQuery = "" }) {
                            Icon(
                                if (showSearch) Icons.Filled.Close else Icons.Filled.Search,
                                contentDescription = "Search",
                                tint = Color.White,
                            )
                        }
                        IconButton(onClick = { viewModel.newConversation() }) {
                            Icon(Icons.Filled.Add, contentDescription = "New Chat", tint = Color.White)
                        }
                        IconButton(onClick = onNavigateToSettings) {
                            Icon(Icons.Filled.Settings, contentDescription = "Settings", tint = Color.White)
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                    ),
                )
            },
            snackbarHost = { SnackbarHost(snackbarHostState) },
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .then(sensitiveDataModifier)
            ) {
                if (uiState.modelState is ModelManager.ModelState.Ready && uiState.contextMax > 0) {
                    val fraction = (uiState.contextUsed.toFloat() / uiState.contextMax.toFloat())
                        .coerceIn(0f, 1f)
                    val barColor = when {
                        fraction > 0.85f -> MaterialTheme.colorScheme.error
                        fraction > 0.65f -> MaterialTheme.colorScheme.tertiary
                        else -> MaterialTheme.colorScheme.primary
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "Context",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = "${uiState.contextUsed} / ${uiState.contextMax}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(modifier = Modifier.height(2.dp))
                        LinearProgressIndicator(
                            progress = { fraction },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(3.dp),
                            color = barColor,
                            trackColor = MaterialTheme.colorScheme.surfaceVariant,
                        )
                    }
                }

                if (showSearch) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                        placeholder = { Text("Search messages…") },
                        singleLine = true,
                        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                        trailingIcon = {
                            if (searchQuery.isNotEmpty()) {
                                IconButton(onClick = { searchQuery = "" }) {
                                    Icon(Icons.Filled.Close, contentDescription = "Clear")
                                }
                            }
                        },
                    )
                }

                val displayMessages = if (searchQuery.isBlank()) uiState.messages
                    else uiState.messages.filter { it.message.content.contains(searchQuery, ignoreCase = true) }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                ) {

                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize(),
                        state = listState,
                        // Bottom-anchored: index 0 is the newest item and the content's
                        // bottom edge is the layout anchor, so streaming growth and the
                        // bubble swap never need a scroll call.
                        reverseLayout = true,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                    if (uiState.messages.isEmpty() && !showStreamingTail) {
                        item(key = "empty") {
                            Box(
                                modifier = Modifier.fillParentMaxSize(),
                                contentAlignment = Alignment.Center
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(
                                        text = "Orbal",
                                        style = MaterialTheme.typography.headlineMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                                    )
                                    Spacer(modifier = Modifier.height(8.dp))
                                    Text(
                                        text = when {
                                            uiState.isRemoteEnabled && uiState.remoteModelId.isBlank() ->
                                                "Remote mode — no model.\nPick one in Settings → Remote Model."
                                            uiState.isRemoteEnabled -> {
                                                val sId = if (uiState.remoteModelId.length > 24) uiState.remoteModelId.take(24) + "…" else uiState.remoteModelId
                                                "Local — $sId${if (uiState.toolsEnabled) " · tools" else ""}\nSend a message to start chatting."
                                            }
                                            uiState.modelState is ModelManager.ModelState.Loading -> "Loading model…"
                                            uiState.modelState is ModelManager.ModelState.NotLoaded -> "No model loaded.\nImport a GGUF in Settings."
                                            uiState.modelState is ModelManager.ModelState.Error -> (uiState.modelState as ModelManager.ModelState.Error).message
                                            uiState.modelState is ModelManager.ModelState.Ready -> "Send a message or add an image \uD83D\uDCF7"
                                            else -> "Send a message to start chatting"
                                        },
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                                    )
                                    if (!uiState.isRemoteEnabled && uiState.modelState is ModelManager.ModelState.Loading) {
                                        Spacer(modifier = Modifier.height(16.dp))
                                        CircularProgressIndicator()
                                    }
                                }
                            }
                        }
                    }

                    // Streaming tail is the newest item, so it comes first under reverseLayout.
                    // It also stays up during the stream→saved handoff (partial still populated,
                    // pendingAssistantId set) so the list never loses its newest item.
                    if (showStreamingTail) {
                        item(key = "streaming") {
                            if (uiState.partialResponse.isNotEmpty() || uiState.partialReasoning.isNotEmpty()) {
                                StreamingMessage(
                                    partialResponse = uiState.partialResponse,
                                    partialReasoning = uiState.partialReasoning
                                )
                            } else {
                                LoadingIndicator()
                            }
                        }
                    }

                    // Reversed: index 0 must be the newest message.
                    items(displayMessages.asReversed(), key = { it.message.id }) { mwa ->
                        val message = mwa.message
                        MessageBubble(
                            modifier = Modifier,
                            content = message.content,
                            isUser = message.role == "user",
                            attachments = mwa.attachments,
                            reasoningContent = message.reasoningContent,
                            onImageClick = { path -> viewerPath = path },
                            onOpenVideo = { attachment -> openVideo(attachment) },
                            playingVideoId = playingVideoId,
                            onPlayVideo = { attachment ->
                                playingVideoId = if (playingVideoId == attachment.id) null else attachment.id
                            },
                            onLongPress = {
                                if (!uiState.isGenerating) {
                                    actionMessage = mwa
                                }
                            },
                            onSpeak = if (message.role == "assistant") {
                                { viewModel.speakMessage(message.id, message.content) }
                            } else null,
                            onStopSpeaking = { viewModel.stopSpeaking() },
                            isSpeaking = uiState.speakingMessageId == message.id,
                            onRegenerate = if (message.role == "assistant" && !uiState.isGenerating) {
                                {
                                    wantBottom = true
                                    listState.requestScrollToItem(0)
                                    viewModel.regenerateFromMessage(message.id)
                                }
                            } else null,
                        )
                    }

                    }
                    // Scroll-to-bottom FAB — shows whenever we're not at the true bottom
                    val showJump by remember {
                        derivedStateOf {
                            !atBottom && (uiState.messages.isNotEmpty() || uiState.isGenerating ||
                                uiState.partialResponse.isNotBlank())
                        }
                    }
                    androidx.compose.animation.AnimatedVisibility(
                        visible = showJump,
                        enter = fadeIn() + scaleIn(),
                        exit = fadeOut() + scaleOut(),
                        modifier = Modifier.align(Alignment.BottomEnd)
                    ) {
                        androidx.compose.material3.SmallFloatingActionButton(
                            onClick = {
                                wantBottom = true
                                scope.launch {
                                    if (uiState.isGenerating) listState.scrollToItem(0)
                                    else listState.animateScrollToItem(0)
                                }
                            },
                            modifier = Modifier
                                .padding(end = 16.dp, bottom = 16.dp)
                                .windowInsetsPadding(WindowInsets.navigationBars),
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        ) {
                            Icon(
                                imageVector = Icons.Filled.KeyboardArrowDown,
                                contentDescription = "Scroll to bottom"
                            )
                        }
                    }
                }

                HorizontalDivider()
                // Model ready check (independent of compaction/generation — typing allowed even while compacting per user clarification)
                val isModelReady = when {
                    uiState.isRemoteEnabled && uiState.remoteModelId.isNotBlank() -> true
                    uiState.isRemoteEnabled -> false
                    else -> uiState.modelState is ModelManager.ModelState.Ready
                }
                // During compaction: allow typing but not sending/queuing. During generation: allow queuing.
                if (uiState.isCompacting) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.6f))
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                        Text(
                            text = "Compacting conversation — you can keep typing, sending paused until done…",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                    }
                }
                if (uiState.queuedMessageCount > 0) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f))
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                        Text(
                            text = "${uiState.queuedMessageCount} message${if (uiState.queuedMessageCount > 1) "s" else ""} queued — will send after current response",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                        Spacer(modifier = Modifier.weight(1f))
                        TextButton(onClick = {
                            // Clear queue? For now just inform
                            scope.launch { snackbarHostState.showSnackbar("${uiState.queuedMessageCount} queued") }
                        }) { Text("View", style = MaterialTheme.typography.labelSmall) }
                    }
                }
                InputBar(
                    value = inputText,
                    onValueChange = { inputText = it },
                    onSend = {
                        if (uiState.isCompacting) {
                            scope.launch { snackbarHostState.showSnackbar("Compacting — please wait before sending") }
                            return@InputBar
                        }
                        wantBottom = true
                        listState.requestScrollToItem(0)
                        viewModel.sendMessageWithMedia(inputText, pendingImages, pendingVideo)
                        inputText = ""
                        pendingImages = emptyList()
                        pendingVideo = null
                    },
                    onStop = { viewModel.stopGeneration() },
                    isGenerating = uiState.isGenerating,
                    isCompacting = uiState.isCompacting,
                    queuedCount = uiState.queuedMessageCount,
                    enabled = isModelReady && !preparingVideo,
                    pendingImages = pendingImages,
                    onAddMedia = { showImageSourceSheet = true },
                    onRemoveImage = { uri -> pendingImages = pendingImages.filterNot { it == uri } },
                    pendingVideo = pendingVideo,
                    onRemoveVideo = {
                        pendingVideo?.let { VideoIngest.discard(it) }
                        pendingVideo = null
                    },
                )
            }
        }
    }

    if (preparingVideo) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Preparing video") },
            text = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                    Spacer(modifier = Modifier.width(12.dp))
                    Text("Copying the clip and extracting a poster plus 8 frames…")
                }
            },
            confirmButton = {},
        )
    }

    if (showImageSourceSheet) {
        val hasPendingImages = pendingImages.isNotEmpty()
        AlertDialog(
            onDismissRequest = { showImageSourceSheet = false },
            title = { Text("Add media") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(
                        onClick = { showImageSourceSheet = false; launchGallery() },
                        enabled = !hasPendingImages || pendingImages.size < 4,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Filled.PhotoLibrary, contentDescription = null, modifier = Modifier.padding(end = 8.dp))
                        Text("Choose photos")
                        Spacer(modifier = Modifier.weight(1f))
                    }
                    TextButton(
                        onClick = { showImageSourceSheet = false; launchCamera() },
                        enabled = !hasPendingImages || pendingImages.size < 4,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Filled.CameraAlt, contentDescription = null, modifier = Modifier.padding(end = 8.dp))
                        Text("Take photo")
                        Spacer(modifier = Modifier.weight(1f))
                    }
                    TextButton(
                        onClick = {
                            showImageSourceSheet = false
                            videoPickerLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
                        },
                        enabled = !hasPendingImages,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Filled.VideoLibrary, contentDescription = null, modifier = Modifier.padding(end = 8.dp))
                        Text("Choose video")
                        Spacer(modifier = Modifier.weight(1f))
                    }
                    TextButton(
                        onClick = { showImageSourceSheet = false; launchVideoCaptureChecked() },
                        enabled = !hasPendingImages,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Filled.Videocam, contentDescription = null, modifier = Modifier.padding(end = 8.dp))
                        Text("Record video")
                        Spacer(modifier = Modifier.weight(1f))
                    }
                    Text(
                        text = when {
                            pendingVideo != null ->
                                "Video ${ChatMedia.formatDuration(pendingVideo!!.durationMs)} ready. One video per message."
                            hasPendingImages ->
                                "${pendingImages.size}/4 photos selected. Tap X on a preview to remove."
                            else ->
                                "Up to 4 photos (JPEG) or one video (max 100 MB / 10 min). Needs the local server."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = { TextButton(onClick = { showImageSourceSheet = false }) { Text("Close") } },
            dismissButton = {}
        )
    }

    // Full-screen image viewer
    if (viewerPath != null) {
        Dialog(
            onDismissRequest = { viewerPath = null },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.85f))
                    .padding(12.dp),
                contentAlignment = Alignment.Center
            ) {
                AsyncImage(
                    model = File(viewerPath!!),
                    contentDescription = "Full image",
                    modifier = Modifier.fillMaxWidth()
                )
                IconButton(
                    onClick = { viewerPath = null },
                    modifier = Modifier.align(Alignment.TopEnd)
                ) {
                    Icon(Icons.Filled.Close, contentDescription = "Close", tint = MaterialTheme.colorScheme.onPrimary)
                }
            }
        }
    }

    if (actionMessage != null) {
        val mwa = actionMessage!!
        val msg = mwa.message
        val isUser = msg.role == "user"
        AlertDialog(
            onDismissRequest = { actionMessage = null },
            title = { Text(if (isUser) "Message Actions" else "Response Actions") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(
                        onClick = {
                            clipboard.setText(AnnotatedString(msg.content))
                            scope.launch { snackbarHostState.showSnackbar("Copied") }
                            actionMessage = null
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.padding(end = 8.dp))
                        Text("Copy")
                        Spacer(modifier = Modifier.weight(1f))
                    }
                    if (isUser) {
                        TextButton(
                            onClick = {
                                editMessage = msg
                                editDraft = msg.content
                                actionMessage = null
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Filled.Edit, contentDescription = null, modifier = Modifier.padding(end = 8.dp))
                            Text("Edit & Resend")
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                    TextButton(
                        onClick = {
                            wantBottom = true
                            listState.requestScrollToItem(0)
                            viewModel.regenerateFromMessage(msg.id)
                            actionMessage = null
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.padding(end = 8.dp))
                        Text(if (isUser) "Resend" else "Regenerate")
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { actionMessage = null }) { Text("Close") }
            },
            dismissButton = {}
        )
    }

    if (editMessage != null) {
        val isUserEdit = editMessage!!.role == "user"
        AlertDialog(
            onDismissRequest = { editMessage = null },
            title = { Text(if (isUserEdit) "Edit & Resend" else "Edit Message") },
            text = {
                OutlinedTextField(
                    value = editDraft,
                    onValueChange = { editDraft = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("Enter message...") },
                    minLines = 3,
                    maxLines = 8,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val trimmed = editDraft.trim()
                        if (trimmed.isNotEmpty() && trimmed != editMessage!!.content) {
                            viewModel.editMessage(editMessage!!.id, trimmed)
                        }
                        editMessage = null
                    },
                    enabled = editDraft.trim().isNotEmpty()
                ) {
                    Text(if (isUserEdit) "SAVE & RESEND" else "SAVE")
                }
            },
            dismissButton = {
                TextButton(onClick = { editMessage = null }) { Text("CANCEL") }
            }
        )
    }
}

@Composable
private fun ConversationDrawer(
    conversations: List<Conversation>,
    currentId: String?,
    onSelect: (Conversation) -> Unit,
    onDelete: (Conversation) -> Unit,
    onRename: (Conversation, String) -> Unit,
    onNew: () -> Unit,
) {
    var renameTarget by remember { mutableStateOf<Conversation?>(null) }
    var renameText by remember { mutableStateOf("") }

    ModalDrawerSheet(
        modifier = Modifier.width(300.dp),
        drawerContainerColor = MaterialTheme.colorScheme.surface,
        drawerContentColor = MaterialTheme.colorScheme.onSurface,
        drawerTonalElevation = 0.dp,
    ) {
        // Header inherits AMOLED black via surface + Quicksand via OrbalTheme typography
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .background(MaterialTheme.colorScheme.primary, shape = androidx.compose.foundation.shape.CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Filled.Menu,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(16.dp),
                )
            }
            Text(
                text = "Conversations",
                style = MaterialTheme.typography.titleLarge,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))

        NavigationDrawerItem(
            label = { Text("New Chat", style = MaterialTheme.typography.labelLarge, color = Color.White) },
            selected = false,
            onClick = onNew,
            icon = { Icon(Icons.Filled.Add, contentDescription = null, tint = Color.White) },
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            colors = NavigationDrawerItemDefaults.colors(
                unselectedContainerColor = Color.Transparent,
                unselectedIconColor = Color.White,
                unselectedTextColor = Color.White,
                unselectedBadgeColor = Color.Transparent,
            ),
        )

        HorizontalDivider(
            modifier = Modifier.padding(vertical = 4.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f),
        )

        androidx.compose.foundation.lazy.LazyColumn(
            modifier = Modifier.weight(1f, fill = false),
        ) {
            items(conversations) { conversation ->
                val isSelected = conversation.id == currentId
                NavigationDrawerItem(
                    label = {
                        Text(
                            text = conversation.title,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    },
                    selected = isSelected,
                    onClick = { onSelect(conversation) },
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
                    colors = NavigationDrawerItemDefaults.colors(
                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        selectedIconColor = Color.White,
                        selectedTextColor = Color.White,
                        selectedBadgeColor = MaterialTheme.colorScheme.primaryContainer,
                        unselectedContainerColor = Color.Transparent,
                        unselectedIconColor = Color.White,
                        unselectedTextColor = Color.White,
                        unselectedBadgeColor = Color.Transparent,
                    ),
                    badge = {
                        Row {
                            IconButton(onClick = {
                                renameTarget = conversation
                                renameText = conversation.title
                            }) {
                                Icon(
                                    Icons.Filled.Edit,
                                    contentDescription = "Rename",
                                    tint = Color.White,
                                )
                            }
                            IconButton(onClick = { onDelete(conversation) }) {
                                Icon(
                                    Icons.Filled.Delete,
                                    contentDescription = "Delete",
                                    tint = Color.White,
                                )
                            }
                        }
                    }
                )
            }
        }
    }

    if (renameTarget != null) {
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename Chat") },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    label = { Text("Chat name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        renameTarget?.let { onRename(it, renameText) }
                        renameTarget = null
                    },
                    enabled = renameText.isNotBlank(),
                ) {
                    Text("Rename")
                }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) {
                    Text("Cancel")
                }
            },
        )
    }
}