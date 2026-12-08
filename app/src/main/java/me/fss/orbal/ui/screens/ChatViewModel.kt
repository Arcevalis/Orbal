package me.fss.orbal.ui.screens

import android.app.Application
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import me.fss.orbal.ai.InferenceEngine
import me.fss.orbal.ai.ModelManager
import me.fss.orbal.ai.SystemPrompts
import me.fss.orbal.ai.remote.RemoteInferenceEngine
import me.fss.orbal.ai.remote.VideoUpload
import me.fss.orbal.data.local.entities.Conversation
import me.fss.orbal.data.local.entities.Message
import me.fss.orbal.data.local.entities.MessageAttachment
import me.fss.orbal.data.repository.ChatRepository
import me.fss.orbal.data.repository.ExportData
import me.fss.orbal.data.repository.ExportedChat
import me.fss.orbal.data.repository.ExportedMessage
import me.fss.orbal.data.repository.MediaAttachmentSpec
import me.fss.orbal.data.repository.MessageWithAttachments
import me.fss.orbal.data.repository.SettingsRepository
import me.fss.orbal.utils.ChatMedia
import me.fss.orbal.utils.CompressedImage
import me.fss.orbal.utils.PreparedVideo
import me.fss.orbal.utils.ImageCompressor
import me.fss.orbal.utils.MediaGc
import me.fss.orbal.utils.MemoryMonitor
import me.fss.orbal.utils.TtsHelper
import me.fss.orbal.utils.SecurityUtils
import me.fss.orbal.ai.compaction.CompactionManager
import me.fss.orbal.ai.compaction.TokenEstimator
import me.fss.orbal.ai.remote.LmStudioClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class ChatUiState(
    val conversations: List<Conversation> = emptyList(),
    val currentConversation: Conversation? = null,
    val messages: List<MessageWithAttachments> = emptyList(),
    val partialResponse: String = "",
    val partialReasoning: String = "",
    val isGenerating: Boolean = false,
    val modelState: ModelManager.ModelState = ModelManager.ModelState.NotLoaded,
    val tokensPerSecond: Float? = null,
    val memoryStatus: me.fss.orbal.utils.MemoryStatus? = null,
    val showConversationDrawer: Boolean = false,
    val errorMessage: String? = null,
    val speakingMessageId: String? = null,
    val sensitiveDataAccessibilityEnabled: Boolean = false,
    val contextUsed: Int = 0,
    val contextMax: Int = 4096,
    val isRemoteEnabled: Boolean = false,
    val remoteModelId: String = "",
    val remoteBaseUrl: String = "",
    val toolsEnabled: Boolean = false,
    val compactionSummary: String = "",
    val compactionMessageCount: Int = 0,
    val compactionUpToMessageId: String? = null,
    val isCompacting: Boolean = false,
    val serverCtx: Int = 0,
    val queuedMessageCount: Int = 0,
    // Row id of the assistant message the finished stream is being handed off to.
    // While set, partialResponse/partialReasoning stay populated so the UI can keep
    // rendering the streaming bubble until the persisted row actually arrives.
    val pendingAssistantId: String? = null,
)
class ChatViewModel(
    private val application: Application,
    private val chatRepository: ChatRepository,
    private val settingsRepository: SettingsRepository,
    private val modelManager: ModelManager,
    private val inferenceEngine: InferenceEngine,
    private val remoteInferenceEngine: RemoteInferenceEngine,
    private val knowledgeRepository: me.fss.orbal.data.repository.KnowledgeRepository,
    private val compactionManager: CompactionManager,
    private val lmStudioClient: LmStudioClient,
) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(ChatUiState())
    val uiState: StateFlow<ChatUiState> = _uiState

    private val exportJson = Json { prettyPrint = true }

    private val memoryMonitor = MemoryMonitor(application)
    private val ttsHelper = TtsHelper(application)
    private var navigationJob: kotlinx.coroutines.Job? = null

    // Queue for messages sent while generating (input allowed, send queues). CompactING blocks queue.
    private val generationQueue = ArrayDeque<String>()
    private fun updateQueuedCount() {
        _uiState.update { it.copy(queuedMessageCount = generationQueue.size) }
    }

    init {
        setupCollectors()
        memoryMonitor.startMonitoring(viewModelScope)
        viewModelScope.launch {
            memoryMonitor.memoryStatus.collect { status ->
                _uiState.update { it.copy(memoryStatus = status) }
            }
        }

        viewModelScope.launch {
            while (true) {
                val conv = _uiState.value.currentConversation
                val dbConv = conv?.let { try { chatRepository.getConversation(it.id) } catch (_: Exception) { null } }
                _uiState.update {
                    it.copy(
                        sensitiveDataAccessibilityEnabled = settingsRepository.sensitiveDataAccessibilityEnabled,
                        contextMax = settingsRepository.effectiveContextSize,
                        isRemoteEnabled = settingsRepository.remoteEnabled,
                        remoteModelId = settingsRepository.remoteModelId,
                        remoteBaseUrl = settingsRepository.remoteBaseUrl,
                        toolsEnabled = settingsRepository.toolsEnabled,
                        compactionSummary = dbConv?.compactionSummary ?: it.compactionSummary,
                        compactionMessageCount = dbConv?.compactionMessageCount ?: it.compactionMessageCount,
                        compactionUpToMessageId = dbConv?.compactionUpToMessageId,
                        serverCtx = settingsRepository.serverReportedCtx,
                    )
                }
                delay(500)
            }
        }
        // Periodically refresh server-reported context length when remote is enabled
        viewModelScope.launch {
            while (true) {
                delay(10000)
                if (settingsRepository.remoteEnabled && settingsRepository.remoteModelId.isNotBlank()) {
                    try { refreshServerContext() } catch (_: Exception) {}
                }
            }
        }

        viewModelScope.launch {
            var lastContextSize = settingsRepository.contextSize
            while (true) {
                delay(1000)
                val current = settingsRepository.contextSize
                if (current != lastContextSize) {
                    lastContextSize = current
                    val conv = _uiState.value.currentConversation
                    val ready = _uiState.value.modelState is ModelManager.ModelState.Ready
                    if (conv != null && ready && !_uiState.value.isGenerating) {
                        modelManager.unloadModel()
            _uiState.update { it.copy(contextUsed = 0) }
                        loadModelForConversation(conv)
                    }
                }
            }
        }
    }

    private fun setupCollectors() {
        viewModelScope.launch {
            chatRepository.getAllConversations().collect { conversations ->
                _uiState.update { it.copy(conversations = conversations) }
            }
        }

        viewModelScope.launch {
            modelManager.modelState.collect { state ->
                _uiState.update { it.copy(modelState = state) }
            }
        }

        viewModelScope.launch {
            _uiState.map { it.currentConversation?.id }
                .distinctUntilChanged()
                .collectLatest { conversationId ->
                    if (conversationId != null) {
                        chatRepository.getMessagesForConversation(conversationId)
                            .collect {
                                val enriched = chatRepository.getMessagesWithAttachmentsSync(conversationId)
                                val conv = try { chatRepository.getConversation(conversationId) } catch (_: Exception) { null }
                                _uiState.update { s ->
                                    // Atomic stream→bubble handoff: the cleared partial state lands in
                                    // the same emission as the persisted row, so the chat list never
                                    // loses its newest item (no collapse-to-user-prompt flash).
                                    val arrived = s.pendingAssistantId
                                        ?.let { id -> enriched.any { it.message.id == id } } == true
                                    s.copy(
                                        messages = enriched,
                                        compactionSummary = conv?.compactionSummary ?: "",
                                        compactionMessageCount = conv?.compactionMessageCount ?: 0,
                                        compactionUpToMessageId = conv?.compactionUpToMessageId,
                                        pendingAssistantId = if (arrived) null else s.pendingAssistantId,
                                        partialResponse = if (arrived && !s.isGenerating) "" else s.partialResponse,
                                        partialReasoning = if (arrived && !s.isGenerating) "" else s.partialReasoning,
                                    )
                                }
                            }
                    } else {
                        _uiState.update { it.copy(messages = emptyList(), compactionSummary = "", compactionMessageCount = 0, compactionUpToMessageId = null) }
                    }
                }
        }
    }

    suspend fun refreshServerContext() {
        val base = settingsRepository.remoteBaseUrl
        val model = settingsRepository.remoteModelId
        if (base.isBlank() || model.isBlank()) return
        val result = lmStudioClient.fetchModelContextLength(base, model, settingsRepository.remoteApiKey)
        result.onSuccess { ctx ->
            if (ctx > 512) {
                Log.i("ChatViewModel", "Server reports ctx=$ctx for $model")
                settingsRepository.serverReportedCtx = ctx
                settingsRepository.serverReportedCtxModel = model
                _uiState.update { it.copy(serverCtx = ctx, contextMax = ctx) }
            }
        }.onFailure { e ->
            Log.w("ChatViewModel", "Failed to fetch server ctx: ${e.message}")
        }
    }

    private suspend fun maybeCompactBeforeGeneration(
        conversationId: String,
        systemPrompt: String
    ) {
        if (!settingsRepository.compactionEnabled) return
        val effectiveMax = settingsRepository.effectiveContextSize
        if (effectiveMax <= 0) return
        val enriched = chatRepository.getMessagesWithAttachmentsSync(conversationId)
        if (enriched.size <= settingsRepository.compactionKeepRecent) return
        var estimated = TokenEstimator.estimateHistoryWithAttachments(systemPrompt, enriched)
        // The pending clip is part of the prompt too; without this the pre-turn check
        // underestimates by up to the native-video cap.
        val triggerVideo = enriched.lastOrNull { it.message.role == "user" }?.let { ChatMedia.video(it) }
        if (triggerVideo != null && nativeVideoFits(triggerVideo, estimated)) {
            estimated += TokenEstimator.estimateVideoTokens(triggerVideo.durationMs, settingsRepository.videoFps)
        }
        // update bar immediately
        _uiState.update { it.copy(contextUsed = estimated, contextMax = effectiveMax) }
        if (!compactionManager.shouldCompact(estimated, effectiveMax)) return
        _uiState.update { it.copy(isCompacting = true) }
        try {
            val res = compactionManager.compact(enriched, keepRecent = settingsRepository.compactionKeepRecent)
            res.onSuccess { cr ->
                val conv = chatRepository.getConversation(conversationId) ?: return@onSuccess
                val updated = conv.copy(
                    compactionSummary = cr.summary,
                    compactionUpToMessageId = cr.upToMessageId,
                    compactionMessageCount = cr.summarizedCount,
                    compactionUpdatedAt = System.currentTimeMillis(),
                    updatedAt = System.currentTimeMillis()
                )
                chatRepository.updateConversation(updated)
                _uiState.update {
                    it.copy(
                        currentConversation = if (it.currentConversation?.id == conversationId) updated else it.currentConversation,
                        compactionSummary = cr.summary,
                        compactionMessageCount = cr.summarizedCount,
                        compactionUpToMessageId = cr.upToMessageId
                    )
                }
                Log.i("ChatViewModel", "Compaction applied: ${cr.summarizedCount} msgs -> ${cr.summary.take(80)}")
            }.onFailure { e ->
                Log.w("ChatViewModel", "Compaction failed: ${e.message}")
            }
        } finally {
            _uiState.update { it.copy(isCompacting = false) }
        }
    }

    private suspend fun getCompactionAugmentedPrompt(basePrompt: String, conversationId: String): String {
        val conv = try { chatRepository.getConversation(conversationId) } catch (_: Exception) { null }
        val summary = conv?.compactionSummary
        if (summary.isNullOrBlank()) return basePrompt
        val count = conv.compactionMessageCount
        val keep = settingsRepository.compactionKeepRecent
        return "$basePrompt\n\n[Earlier conversation summary ($count older messages compacted; recent $keep kept verbatim):\n$summary\n]"
    }

    fun clearCompaction(conversationId: String) {
        viewModelScope.launch {
            try {
                val conv = chatRepository.getConversation(conversationId) ?: return@launch
                val cleared = conv.copy(compactionSummary = "", compactionUpToMessageId = null, compactionMessageCount = 0, compactionUpdatedAt = 0L)
                chatRepository.updateConversation(cleared)
                if (_uiState.value.currentConversation?.id == conversationId) {
                    _uiState.update { it.copy(currentConversation = cleared, compactionSummary = "", compactionMessageCount = 0, compactionUpToMessageId = null) }
                }
            } catch (_: Exception) {}
        }
    }

    fun initialize() {
        viewModelScope.launch {
            // Drop media files no message owns any more (left over from older installs
            // or interrupted deletes). Recent files are spared so the composer is safe.
            try { MediaGc.sweepOrphans(getApplication(), chatRepository) } catch (_: Exception) {}
            val existing = chatRepository.getMostRecentConversation()
            val conversation = existing ?: chatRepository.createConversation()
            _uiState.update {
                it.copy(
                    currentConversation = conversation,
                    isRemoteEnabled = settingsRepository.remoteEnabled,
                    remoteModelId = settingsRepository.remoteModelId,
                    remoteBaseUrl = settingsRepository.remoteBaseUrl,
                    toolsEnabled = settingsRepository.toolsEnabled,
                    contextMax = settingsRepository.effectiveContextSize,
                    serverCtx = settingsRepository.serverReportedCtx,
                    compactionSummary = conversation.compactionSummary,
                    compactionMessageCount = conversation.compactionMessageCount,
                    compactionUpToMessageId = conversation.compactionUpToMessageId,
                )
            }

            if (settingsRepository.remoteEnabled) {
                // Refresh server-reported ctx so compaction & bar use real window
                try { refreshServerContext() } catch (_: Exception) {}
                return@launch
            }

            val modelId = settingsRepository.activeModelId
            if (modelId != -1L) {
                loadModelForConversation(conversation)
            }
        }
    }

    private suspend fun loadModelForConversation(conversation: Conversation) {
        val modelId = settingsRepository.activeModelId
        if (modelId == -1L) return

        val systemPrompt = SystemPrompts.getPrompt(
            settingsRepository.systemPromptKey,
            settingsRepository.customSystemPrompt,
            settingsRepository.translatorFrom,
            settingsRepository.translatorTo,
        ).let {
            if (settingsRepository.mathLatexHints)
                "$it\nFor mathematical expressions, always use \$...\$ for inline math and \$\$...\$\$ for block math."
            else it
        }

        val messages = chatRepository.getMessagesSync(conversation.id)
        val history = messages.map { it.role to it.content }

        modelManager.loadModel(
            modelId = modelId,
            systemPrompt = systemPrompt,
            conversationHistory = history,
            onSuccess = {},
            onError = { e ->
                _uiState.update { it.copy(errorMessage = e.message) }
            }
        )
    }

    private fun getSystemPrompt(): String {
        return SystemPrompts.getPrompt(
            settingsRepository.systemPromptKey,
            settingsRepository.customSystemPrompt,
            settingsRepository.translatorFrom,
            settingsRepository.translatorTo,
        ).let {
            if (settingsRepository.mathLatexHints)
                "$it\nFor mathematical expressions, always use \$...\$ for inline math and \$\$...\$\$ for block math."
            else it
        }
    }

    private suspend fun getAugmentedSystemPrompt(query: String): String {
        val base = getSystemPrompt()
        return try {
            val kbPrompt = knowledgeRepository.search(query = query, contextLength = settingsRepository.effectiveContextSize)
            if (kbPrompt.isNotBlank()) "$base\n\n$kbPrompt" else base
        } catch (e: Exception) {
            base
        }
    }

    companion object {
        /**
         * Native-video ceiling for one turn. Measured on the RTX 2060: ~160 tokens per
         * video frame and ~176 tok/s prefill, so 16k tokens is ~100 s of 2 fps video
         * for ~90 s of waiting. Longer clips go out as sampled frames instead.
         */
        private const val NATIVE_VIDEO_TOKEN_CAP = 16_000
        private const val MAX_HISTORY_IMAGES = 12
        /** Reserve for the reply and template overhead when sizing a native video. */
        private const val OUTPUT_RESERVE_TOKENS = 2_048
    }

    // --- Media (images + video) ---

    private data class QueryMedia(
        val imageDataUrls: List<String>,
        val video: VideoUpload?,
        val note: String,
        /** Set whenever the message had a video, even when it goes out as frames. */
        val videoDurationMs: Long? = null,
    )

    /** Servers that rejected a video once; later turns go straight to frames. */
    private val unsupportedVideoServers = mutableSetOf<String>()

    private fun serverKey(): String =
        "${settingsRepository.remoteBaseUrl.trimEnd('/')}|${settingsRepository.remoteModelId}"

    /** True when the failure looks like the server rejecting the video itself. */
    private fun isVideoRejection(e: Exception): Boolean {
        val message = e.message ?: return false
        val lower = message.lowercase()
        if (Regex("HTTP (400|413|415|422)").containsMatchIn(message)) return true
        return lower.contains("video") || lower.contains("unsupported content")
    }

    /**
     * Native video is only worth it when the whole prompt still fits and prefill is
     * not absurd. Measured on the 6GB card: ~160 tokens/frame, ~176 tok/s prefill,
     * so [NATIVE_VIDEO_TOKEN_CAP] is roughly 100 s of 2 fps video (~90 s of waiting).
     */
    private fun nativeVideoFits(video: MessageAttachment, promptOverheadTokens: Int): Boolean {
        if (!settingsRepository.remoteEnabled || !settingsRepository.videoNativeEnabled) return false
        if (serverKey() in unsupportedVideoServers) return false
        if (!File(video.localPath).exists()) return false
        val serverCtx = settingsRepository.serverReportedCtx
        // Without a reported window we cannot know that a clip fits; fall back to
        // frames rather than risking a silent context shift. The app probes the
        // server at startup, so this is only the cold/offline case.
        if (serverCtx <= 0) return false
        val tokens = TokenEstimator.estimateVideoTokens(video.durationMs, settingsRepository.videoFps)
        val budget = minOf(NATIVE_VIDEO_TOKEN_CAP, serverCtx - promptOverheadTokens - OUTPUT_RESERVE_TOKENS)
        return tokens in 1..budget
    }

    private suspend fun dataUrlFor(attachment: MessageAttachment): String? = try {
        ImageCompressor.uriToBase64DataUrl(getApplication(), attachment.localPath)
    } catch (e: Exception) {
        Log.w("ChatViewModel", "base64 failed for ${attachment.localPath}", e)
        null
    }

    /**
     * What to send for the message that triggered this turn: the clip itself when the
     * engine can take it and the context affords it, otherwise the stored frame set
     * plus a note listing the frame times.
     */
    private suspend fun buildQueryMedia(
        messageId: String,
        forceFrames: Boolean = false,
        promptOverheadTokens: Int = 0,
    ): QueryMedia {
        val attachments = chatRepository.getAttachmentsForMessageSync(messageId)
        val images = attachments
            .filter { it.kind == MessageAttachment.KIND_IMAGE }
            .take(ImageCompressor.MAX_IMAGES_PER_MESSAGE)
            .mapNotNull { dataUrlFor(it) }

        val video = attachments.firstOrNull { it.kind == MessageAttachment.KIND_VIDEO }
            ?: return QueryMedia(images, null, "")

        val frames = attachments
            .filter { it.kind == MessageAttachment.KIND_VIDEO_FRAME }
            .sortedBy { it.timestampMs }

        if (!forceFrames && nativeVideoFits(video, promptOverheadTokens)) {
            return QueryMedia(images, VideoUpload(File(video.localPath), video.mimeType), "", video.durationMs)
        }

        val frameUrls = frames.mapNotNull { dataUrlFor(it) }
        val note = if (frames.isNotEmpty()) {
            ChatMedia.frameNote(video.durationMs, frames.map { it.timestampMs }, historical = false)
        } else {
            "[video ${ChatMedia.formatDuration(video.durationMs)} attached — frames unavailable]"
        }
        return QueryMedia(images + frameUrls, null, note, video.durationMs)
    }

    /**
     * History for everything before [beforeMessageId]. A video is never re-uploaded:
     * each one contributes up to [HISTORY_FRAMES_PER_VIDEO] stored frames and a note,
     * sharing the image budget with ordinary attachments.
     */
    private suspend fun buildHistoryBefore(
        conversationId: String,
        beforeMessageId: String,
    ): Pair<List<Pair<String, String>>, List<List<String>>> {
        val enriched = chatRepository.getMessagesWithAttachmentsSync(conversationId)
        val index = enriched.indexOfFirst { it.message.id == beforeMessageId }
        if (index <= 0) return emptyList<Pair<String, String>>() to emptyList()

        val before = enriched.take(index)
        val conversation = try { chatRepository.getConversation(conversationId) } catch (_: Exception) { null }
        val hasCompaction = !conversation?.compactionSummary.isNullOrBlank() && settingsRepository.compactionEnabled
        val keep = settingsRepository.compactionKeepRecent.coerceIn(4, 20)
        val sliced = if (hasCompaction && before.size > keep) before.takeLast(keep) else before

        data class HistoryRow(val role: String, val content: String, val urls: List<String>)

        var imagesLeft = MAX_HISTORY_IMAGES
        val rows = sliced.reversed().map { mwa ->
            val urls = mutableListOf<String>()
            var note = ""
            if (mwa.message.role == "user") {
                val video = ChatMedia.video(mwa)
                // Frame choice is independent of the image budget: the note must still
                // tell the model a video was attached once older images have been shed.
                val picked = if (video == null) {
                    emptyList()
                } else {
                    val frames = ChatMedia.frames(mwa)
                    if (frames.size <= TokenEstimator.HISTORY_FRAMES_PER_VIDEO) {
                        frames
                    } else {
                        frames.filterIndexed { frameIndex, _ -> frameIndex % 2 == 0 }
                            .take(TokenEstimator.HISTORY_FRAMES_PER_VIDEO)
                    }
                }

                if (imagesLeft > 0) {
                    ChatMedia.images(mwa)
                        .take(ImageCompressor.MAX_IMAGES_PER_MESSAGE)
                        .forEach { image ->
                            if (imagesLeft > 0) dataUrlFor(image)?.let { urls.add(it); imagesLeft-- }
                        }
                    picked.forEach { frame ->
                        if (imagesLeft > 0) dataUrlFor(frame)?.let { urls.add(it); imagesLeft-- }
                    }
                }

                if (video != null && picked.isNotEmpty()) {
                    note = "\n\n" + ChatMedia.frameNote(
                        video.durationMs, picked.map { it.timestampMs }, historical = true
                    )
                }
            }
            HistoryRow(mwa.message.role, mwa.message.content + note, urls)
        }.reversed()

        return rows.map { it.role to it.content } to rows.map { it.urls }
    }

    // Legacy text-only entry — delegates
    fun sendMessage(text: String) {
        sendMessageWithImages(text, emptyList())
    }

    fun sendMessageWithImages(text: String, imageUris: List<Uri>) =
        sendMessageWithMedia(text, imageUris, null)

    fun sendMessageWithMedia(text: String, imageUris: List<Uri>, video: PreparedVideo?) {
        // During compaction: allow typing but not sending/queuing — block send
        if (_uiState.value.isCompacting) {
            _uiState.update { it.copy(errorMessage = "Compacting conversation — you can keep typing, but sending is paused until compaction finishes.") }
            return
        }
        val sanitized = SecurityUtils.sanitizePrompt(text)
        if (sanitized.isBlank() && imageUris.isEmpty() && video == null) return
        val displayText = sanitized
        val conversation = _uiState.value.currentConversation ?: return
        viewModelScope.launch {
            // Compress images first (max 4)
            val limitedUris = imageUris.take(ImageCompressor.MAX_IMAGES_PER_MESSAGE)
            val compressed = mutableListOf<CompressedImage>()
            for (uri in limitedUris) {
                try {
                    val ci = ImageCompressor.compressForVision(getApplication(), uri)
                    compressed.add(ci)
                } catch (e: Exception) {
                    _uiState.update { it.copy(errorMessage = e.message) }
                }
            }
            if ((compressed.isNotEmpty() || video != null) && !settingsRepository.remoteEnabled) {
                _uiState.update { it.copy(errorMessage = "Vision needs the local server — enable Local Model in Settings to let the model see images or video.") }
            }

            val specs = mutableListOf<MediaAttachmentSpec>()
            compressed.forEach { image ->
                specs.add(
                    MediaAttachmentSpec(
                        kind = MessageAttachment.KIND_IMAGE,
                        localPath = image.localPath,
                        mimeType = image.mimeType,
                        width = image.width,
                        height = image.height,
                        sizeBytes = image.sizeBytes,
                    )
                )
            }
            if (video != null) {
                val videoId = UUID.randomUUID().toString()
                specs.add(
                    MediaAttachmentSpec(
                        id = videoId,
                        kind = MessageAttachment.KIND_VIDEO,
                        localPath = video.file.absolutePath,
                        mimeType = video.mimeType,
                        width = video.width,
                        height = video.height,
                        sizeBytes = video.sizeBytes,
                        durationMs = video.durationMs,
                        posterPath = video.posterFile.absolutePath,
                    )
                )
                video.frames.forEach { frame ->
                    specs.add(
                        MediaAttachmentSpec(
                            kind = MessageAttachment.KIND_VIDEO_FRAME,
                            localPath = frame.file.absolutePath,
                            mimeType = "image/jpeg",
                            parentId = videoId,
                            timestampMs = frame.timestampMs,
                        )
                    )
                }
            }

            // Save user message immediately so queued messages appear in chat
            val saved: MessageWithAttachments = if (specs.isNotEmpty()) {
                chatRepository.addMessageWithMedia(conversation.id, "user", displayText, specs)
            } else {
                val msg = chatRepository.addMessage(conversation.id, "user", displayText)
                MessageWithAttachments(msg, emptyList())
            }
            if (conversation.title.startsWith("Chat ") || conversation.title == "New Chat") {
                val titleBase = displayText.ifBlank {
                    when {
                        video != null -> "Video ${ChatMedia.formatDuration(video.durationMs)} 🎬"
                        compressed.isNotEmpty() -> "Image ${compressed.size} 📷"
                        else -> "New Chat"
                    }
                }
                val autoTitle = titleBase.take(40).let { if (titleBase.length > 40) "$it..." else it }
                val updated = conversation.copy(title = autoTitle)
                chatRepository.updateConversation(updated)
                _uiState.update { it.copy(currentConversation = updated) }
            }
            // If already generating or queue not empty, enqueue for later (queuing allowed during generation, not during compaction)
            if (_uiState.value.isGenerating || generationQueue.isNotEmpty()) {
                generationQueue.addLast(saved.message.id)
                updateQueuedCount()
                Log.i("ChatViewModel", "Queued ${saved.message.id} while generating, queue=${generationQueue.size}")
                return@launch
            }
            // No queue — start generation immediately for this message
            launchGenerationForMessage(conversation.id, saved.message.id, displayText)
        }
    }

    private fun launchGenerationForMessage(conversationId: String, triggerMessageId: String, triggerContent: String) {
        viewModelScope.launch {
            // Compaction check before each generation
            if (settingsRepository.compactionEnabled) {
                try {
                    maybeCompactBeforeGeneration(conversationId, getSystemPrompt())
                    if (!settingsRepository.remoteEnabled) {
                        val convAfter = chatRepository.getConversation(conversationId)
                        if (!convAfter?.compactionSummary.isNullOrBlank() && inferenceEngine.isModelLoaded.get()) {
                            val keep = settingsRepository.compactionKeepRecent.coerceIn(4, 20)
                            val enrichedForLoad = chatRepository.getMessagesWithAttachmentsSync(conversationId).takeLast(keep)
                            val historyForLoad = enrichedForLoad.map { it.message.role to it.message.content }
                            val systemForLoad = getCompactionAugmentedPrompt(getSystemPrompt(), conversationId)
                            try {
                                modelManager.unloadModel()
                                _uiState.update { it.copy(contextUsed = 0) }
                                val modelId = settingsRepository.activeModelId
                                if (modelId != -1L) {
                                    suspendCancellableCoroutine<Unit> { cont ->
                                        viewModelScope.launch {
                                            modelManager.loadModel(
                                                modelId = modelId,
                                                systemPrompt = systemForLoad,
                                                conversationHistory = historyForLoad,
                                                onSuccess = { cont.resume(Unit) },
                                                onError = { e -> cont.resumeWithException(e) }
                                            )
                                        }
                                    }
                                }
                            } catch (e: Exception) {
                                Log.w("ChatViewModel", "Compaction local reload failed: ${e.message}")
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.w("ChatViewModel", "Compaction check failed: ${e.message}")
                }
            }
            if (_uiState.value.isCompacting) {
                // Compaction started — re-queue and wait
                generationQueue.addFirst(triggerMessageId)
                updateQueuedCount()
                viewModelScope.launch {
                    var tries = 0
                    while (_uiState.value.isCompacting && tries < 50) {
                        delay(200)
                        tries++
                    }
                    if (!_uiState.value.isCompacting) {
                        val nextId = if (generationQueue.isNotEmpty() && generationQueue.first() == triggerMessageId) {
                            generationQueue.removeFirst()
                        } else {
                            triggerMessageId
                        }
                        updateQueuedCount()
                        launchGenerationForMessage(conversationId, nextId, triggerContent)
                    }
                }
                return@launch
            }
            _uiState.update { it.copy(isGenerating = true, partialResponse = "", partialReasoning = "", tokensPerSecond = null) }
            // History first: the native-video guard has to subtract the rest of the
            // prompt from the server window, not just the clip.
            val (history, historyImages) = buildHistoryBefore(conversationId, triggerMessageId)
            val promptOverhead = TokenEstimator.estimateHistory(getSystemPrompt(), history, historyImages)
            val media = buildQueryMedia(triggerMessageId, promptOverheadTokens = promptOverhead)
            if (settingsRepository.remoteEnabled) {
                startRemote(conversationId, triggerMessageId, triggerContent, media, history, historyImages)
            } else {
                startLocal(conversationId, triggerContent, media)
            }
        }
    }

    /** On-device GGUF: text only, so media is announced instead of sent. */
    private fun startLocal(conversationId: String, triggerContent: String, media: QueryMedia) {
        val notice = when {
            media.videoDurationMs != null ->
                "\n\n[User attached a video (${ChatMedia.formatDuration(media.videoDurationMs)}) — vision is off, so say you cannot see it and ask to enable the local server.]"
            media.imageDataUrls.isNotEmpty() ->
                "\n\n[User attached ${media.imageDataUrls.size} image(s) — vision is off, so describe that you cannot see images and ask to enable the local server.]"
            else -> ""
        }
        inferenceEngine.generateResponse(
            query = triggerContent + notice,
            onToken = { partial -> _uiState.update { it.copy(partialResponse = partial) } },
            onReasoning = { reasoning -> _uiState.update { it.copy(partialReasoning = reasoning) } },
            onComplete = { result ->
                viewModelScope.launch {
                    completeAssistantTurn(conversationId, result.response, result.reasoning, result.tokensPerSecond, result.contextLengthUsed)
                    processNextQueued()
                }
            },
            onCancelled = {
                val partial = _uiState.value.partialResponse
                val reasoning = _uiState.value.partialReasoning
                viewModelScope.launch {
                    completeAssistantTurn(conversationId, partial, reasoning.ifEmpty { null })
                }
                processNextQueued()
            },
            onError = { e ->
                _uiState.update { it.copy(isGenerating = false, partialResponse = "", partialReasoning = "", errorMessage = e.message) }
                processNextQueued()
            }
        )
    }

    /**
     * Local server. A rejected video is retried once with the sampled frames and the
     * server+model is remembered so later turns skip the failing path.
     */
    private suspend fun startRemote(
        conversationId: String,
        triggerMessageId: String,
        triggerContent: String,
        media: QueryMedia,
        history: List<Pair<String, String>>,
        historyImages: List<List<String>>,
    ) {
        val promptBase = getAugmentedSystemPrompt(
            triggerContent.ifBlank { if (media.video != null) "Describe the video" else "Describe the images" }
        )
        val prompt = getCompactionAugmentedPrompt(promptBase, conversationId)
        val query = if (media.note.isBlank()) triggerContent else triggerContent + "\n\n" + media.note

        remoteInferenceEngine.generateResponse(
            query = query,
            queryImageDataUrls = media.imageDataUrls,
            queryVideo = media.video,
            conversationHistory = history,
            conversationHistoryImageDataUrls = historyImages,
            systemPrompt = prompt,
            onToken = { partial -> _uiState.update { it.copy(partialResponse = partial) } },
            onReasoning = { reasoning -> _uiState.update { it.copy(partialReasoning = reasoning) } },
            onComplete = { result ->
                viewModelScope.launch {
                    completeAssistantTurn(conversationId, result.response, result.reasoning, result.tokensPerSecond)
                    processNextQueued()
                }
            },
            onCancelled = {
                val partial = _uiState.value.partialResponse
                val reasoning = _uiState.value.partialReasoning
                viewModelScope.launch {
                    completeAssistantTurn(conversationId, partial, reasoning.ifEmpty { null })
                }
                processNextQueued()
            },
            onError = { e ->
                val rejectedVideo = media.video != null && _uiState.value.partialResponse.isBlank()
                if (rejectedVideo && !isVideoRejection(e)) {
                    // A timeout or dead link is not evidence that the server cannot read
                    // video; surface it instead of silently downgrading the session.
                    _uiState.update {
                        it.copy(isGenerating = false, partialResponse = "", partialReasoning = "", errorMessage = "Remote: ${e.message}")
                    }
                    processNextQueued()
                } else if (rejectedVideo) {
                    unsupportedVideoServers.add(serverKey())
                    _uiState.update {
                        it.copy(
                            partialResponse = "",
                            partialReasoning = "",
                            errorMessage = "Server could not read the video — retrying with sampled frames.",
                        )
                    }
                    viewModelScope.launch {
                        try {
                            if (!_uiState.value.isGenerating) return@launch
                            val fallback = buildQueryMedia(triggerMessageId, forceFrames = true)
                            startRemote(conversationId, triggerMessageId, triggerContent, fallback, history, historyImages)
                        } catch (retry: Exception) {
                            _uiState.update {
                                it.copy(
                                    isGenerating = false,
                                    partialResponse = "",
                                    partialReasoning = "",
                                    errorMessage = "Remote: ${retry.message}",
                                )
                            }
                            processNextQueued()
                        }
                    }
                } else {
                    _uiState.update {
                        it.copy(isGenerating = false, partialResponse = "", partialReasoning = "", errorMessage = "Remote: ${e.message}")
                    }
                    processNextQueued()
                }
            }
        )
    }

    /**
     * Ends an assistant turn without tearing the streaming bubble down early.
     *
     * Clearing partialResponse here would leave a hole: the streaming item disappears
     * before Room re-emits the saved row, so the list collapses to the previous (user)
     * message for a frame or two, then grows again — the visible "recovery scroll".
     * Instead the partial text stays on screen and we record [ChatUiState.pendingAssistantId];
     * the messages collector clears both in the same emission that delivers the row.
     */
    private suspend fun completeAssistantTurn(
        conversationId: String,
        content: String,
        reasoning: String?,
        tokensPerSecond: Float? = null,
        contextUsed: Int? = null,
    ) {
        if (content.isBlank()) {
            _uiState.update {
                it.copy(
                    isGenerating = false,
                    partialResponse = "",
                    partialReasoning = "",
                    tokensPerSecond = tokensPerSecond ?: it.tokensPerSecond,
                    contextUsed = contextUsed ?: it.contextUsed,
                )
            }
            return
        }
        val messageId = UUID.randomUUID().toString()
        _uiState.update {
            it.copy(
                isGenerating = false,
                pendingAssistantId = messageId,
                tokensPerSecond = tokensPerSecond ?: it.tokensPerSecond,
                contextUsed = contextUsed ?: it.contextUsed,
                contextMax = if (contextUsed != null) settingsRepository.effectiveContextSize else it.contextMax,
            )
        }
        try {
            chatRepository.addMessage(
                conversationId = conversationId,
                role = "assistant",
                content = content,
                reasoningContent = reasoning,
                id = messageId,
            )
        } catch (_: Exception) {
            _uiState.update {
                if (it.pendingAssistantId != messageId) it
                else it.copy(pendingAssistantId = null, partialResponse = "", partialReasoning = "")
            }
            return
        }
        // Safety net only — normally the collector clears this the moment the row lands.
        viewModelScope.launch {
            delay(2000)
            _uiState.update {
                if (it.pendingAssistantId == messageId && !it.isGenerating) {
                    it.copy(pendingAssistantId = null, partialResponse = "", partialReasoning = "")
                } else {
                    it
                }
            }
        }
    }

    private fun processNextQueued() {
        if (_uiState.value.isCompacting) {
            viewModelScope.launch {
                var tries = 0
                while (_uiState.value.isCompacting && tries < 50) {
                    delay(200)
                    tries++
                }
                if (!_uiState.value.isCompacting) processNextQueuedInner()
            }
            return
        }
        processNextQueuedInner()
    }
    private fun processNextQueuedInner() {
        if (_uiState.value.isGenerating) return
        if (generationQueue.isEmpty()) {
            updateQueuedCount()
            return
        }
        val nextId = generationQueue.removeFirst()
        updateQueuedCount()
        val conv = _uiState.value.currentConversation ?: return
        viewModelScope.launch {
            val message = chatRepository.getMessagesSync(conv.id).find { it.id == nextId }
            if (message == null) {
                processNextQueued()
                return@launch
            }
            launchGenerationForMessage(conv.id, nextId, message.content)
        }
    }

    fun editMessage(messageId: String, newContent: String) {
        if (_uiState.value.isCompacting) {
            _uiState.update { it.copy(errorMessage = "Compacting conversation — please wait before editing.") }
            return
        }
        generationQueue.clear()
        updateQueuedCount()
        val sanitized = SecurityUtils.sanitizePrompt(newContent)
        if (sanitized.isBlank()) return
        val conversation = _uiState.value.currentConversation ?: return
        viewModelScope.launch {
            val all = chatRepository.getMessagesSync(conversation.id)
            val target = all.find { it.id == messageId } ?: return@launch
            if (target.role != "user") return@launch
            stopGeneration()
            chatRepository.updateMessageContent(messageId, sanitized)
            chatRepository.deleteMessagesAfter(conversation.id, messageId)
            triggerRegeneration(conversation, editedUserId = messageId, editedContent = sanitized)
        }
    }

    fun regenerateFromMessage(messageId: String) {
        if (_uiState.value.isCompacting) {
            _uiState.update { it.copy(errorMessage = "Compacting conversation — please wait before regenerating.") }
            return
        }
        generationQueue.clear()
        updateQueuedCount()
        val conversation = _uiState.value.currentConversation ?: return
        viewModelScope.launch {
            val all = chatRepository.getMessagesSync(conversation.id)
            val target = all.find { it.id == messageId } ?: return@launch
            stopGeneration()
            if (target.role == "user") {
                chatRepository.deleteMessagesAfter(conversation.id, target.id)
                triggerRegeneration(conversation, editedUserId = target.id, editedContent = target.content)
            } else {
                val idx = all.indexOf(target)
                val prevUser = all.take(idx).lastOrNull { it.role == "user" } ?: return@launch
                chatRepository.deleteMessagesAfter(conversation.id, prevUser.id)
                triggerRegeneration(conversation, editedUserId = prevUser.id, editedContent = prevUser.content)
            }
        }
    }

    fun regenerateLastResponse() {
        val conversation = _uiState.value.currentConversation ?: return
        viewModelScope.launch {
            val all = chatRepository.getMessagesSync(conversation.id)
            if (all.isEmpty()) return@launch
            val lastAssistant = all.lastOrNull { it.role == "assistant" }
            if (lastAssistant != null) {
                regenerateFromMessage(lastAssistant.id)
            } else {
                val lastUser = all.lastOrNull { it.role == "user" } ?: return@launch
                regenerateFromMessage(lastUser.id)
            }
        }
    }

    private suspend fun triggerRegeneration(conversation: Conversation, editedUserId: String, editedContent: String) {
        val sanitized = SecurityUtils.sanitizePrompt(editedContent)
        if (sanitized.isBlank()) return
        _uiState.update {
            it.copy(isGenerating = true, partialResponse = "", partialReasoning = "", tokensPerSecond = null, errorMessage = null)
        }
        // Compaction check after edit (opt-in, server-driven)
        if (settingsRepository.compactionEnabled) {
            try { maybeCompactBeforeGeneration(conversation.id, getSystemPrompt()) } catch (_: Exception) {}
        }

        val enriched = chatRepository.getMessagesWithAttachmentsSync(conversation.id)
        val index = enriched.indexOfFirst { it.message.id == editedUserId }
        val rawHistoryBefore = if (index > 0) enriched.take(index) else emptyList()
        val convAfter = try { chatRepository.getConversation(conversation.id) } catch (_: Exception) { null }
        val hasCompaction = !convAfter?.compactionSummary.isNullOrBlank() && settingsRepository.compactionEnabled
        val keep = settingsRepository.compactionKeepRecent.coerceIn(4, 20)
        val historyBefore = if (hasCompaction && rawHistoryBefore.size > keep) rawHistoryBefore.takeLast(keep) else rawHistoryBefore

        val (historyPairs, historyImages) = buildHistoryBefore(conversation.id, editedUserId)
        val promptOverhead = TokenEstimator.estimateHistory(getSystemPrompt(), historyPairs, historyImages)
        val media = buildQueryMedia(editedUserId, promptOverheadTokens = promptOverhead)

        if (settingsRepository.remoteEnabled) {
            startRemote(conversation.id, editedUserId, sanitized, media, historyPairs, historyImages)
            return
        }

        try {
            val systemPrompt = getCompactionAugmentedPrompt(getSystemPrompt(), conversation.id)
            modelManager.unloadModel()
            _uiState.update { it.copy(contextUsed = 0) }
            val historyForLoad = historyBefore.map { it.message.role to it.message.content }
            val modelId = settingsRepository.activeModelId
            if (modelId != -1L) {
                suspendCancellableCoroutine<Unit> { cont ->
                    viewModelScope.launch {
                        modelManager.loadModel(
                            modelId = modelId,
                            systemPrompt = systemPrompt,
                            conversationHistory = historyForLoad,
                            onSuccess = { cont.resume(Unit, null) },
                            onError = { e -> cont.resumeWithException(e) }
                        )
                    }
                }
            }
        } catch (e: Exception) {
            _uiState.update { it.copy(isGenerating = false, errorMessage = e.message) }
            return
        }

        startLocal(conversation.id, sanitized, media)
    }

    fun stopGeneration() {
        inferenceEngine.stopGeneration()
        remoteInferenceEngine.stopGeneration()
        _uiState.update { it.copy(isGenerating = false, partialReasoning = "") }
    }

    fun newConversation() {
        generationQueue.clear()
        updateQueuedCount()
        navigationJob?.cancel()
        navigationJob = viewModelScope.launch {
            val partial = _uiState.value.partialResponse
            val currentConv = _uiState.value.currentConversation
            if (partial.isNotBlank() && currentConv != null) { val reasoning = _uiState.value.partialReasoning; chatRepository.addMessage(currentConv.id, "assistant", partial, reasoningContent = reasoning.ifEmpty { null }) }
            _uiState.update { it.copy(isGenerating = false, partialResponse = "", partialReasoning = "") }

            modelManager.unloadModel()
            _uiState.update { it.copy(contextUsed = 0) }

            val conversation = chatRepository.createConversation(
                title = "Chat ${chatRepository.getConversationCount() + 1}"
            )
            _uiState.update {
                it.copy(
                    currentConversation = conversation,
                    showConversationDrawer = false,
                )
            }
            loadModelForConversation(conversation)
        }
    }

    fun switchConversation(conversation: Conversation) {
        if (conversation.id == _uiState.value.currentConversation?.id) {
            _uiState.update { it.copy(showConversationDrawer = false) }
            return
        }
        generationQueue.clear()
        updateQueuedCount()
        navigationJob?.cancel()
        navigationJob = viewModelScope.launch {
            val partial = _uiState.value.partialResponse
            val currentConv = _uiState.value.currentConversation
            if (partial.isNotBlank() && currentConv != null) { val reasoning = _uiState.value.partialReasoning; chatRepository.addMessage(currentConv.id, "assistant", partial, reasoningContent = reasoning.ifEmpty { null }) }
            _uiState.update { it.copy(isGenerating = false, partialResponse = "", partialReasoning = "") }

            modelManager.unloadModel()
            _uiState.update { it.copy(contextUsed = 0) }
            _uiState.update {
                it.copy(
                    currentConversation = conversation,
                    showConversationDrawer = false,
                )
            }
            loadModelForConversation(conversation)
        }
    }

    fun deleteConversation(conversationId: String) {
        viewModelScope.launch {
            chatRepository.deleteConversation(conversationId)
            if (_uiState.value.currentConversation?.id == conversationId) {
                val next = chatRepository.getMostRecentConversation()
                    ?: chatRepository.createConversation()
                _uiState.update { it.copy(currentConversation = next) }
                loadModelForConversation(next)
            }
        }
    }

    fun deleteMessage(messageId: String) {
        viewModelScope.launch {
            chatRepository.deleteMessage(messageId)
        }
    }

    fun renameConversation(conversationId: String, newTitle: String) {
        if (newTitle.isBlank()) return
        viewModelScope.launch {
            val conversation = chatRepository.getConversation(conversationId) ?: return@launch
            val updated = conversation.copy(title = newTitle.trim(), updatedAt = System.currentTimeMillis())
            chatRepository.updateConversation(updated)
            if (_uiState.value.currentConversation?.id == conversationId) {
                _uiState.update { it.copy(currentConversation = updated) }
            }
        }
    }

    fun toggleDrawer() {
        _uiState.update { it.copy(showConversationDrawer = !it.showConversationDrawer) }
    }

    fun dismissError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    suspend fun exportChats(): String {
        val conversations = _uiState.value.conversations
        val exportedChats = conversations.map { conv ->
            val messages = chatRepository.getMessagesSync(conv.id)
            ExportedChat(
                title = conv.title,
                systemPromptKey = conv.systemPromptKey,
                createdAt = conv.createdAt,
                messages = messages.map { msg ->
                    ExportedMessage(
                        role = msg.role,
                        content = msg.content,
                        timestamp = msg.timestamp,
                        reasoningContent = msg.reasoningContent,
                    )
                }
            )
        }
        val data = ExportData(chats = exportedChats)
        return exportJson.encodeToString(data)
    }

    fun speakMessage(messageId: String, text: String) {
        _uiState.update { it.copy(speakingMessageId = messageId) }
        ttsHelper.speak(text) {
            _uiState.update { it.copy(speakingMessageId = null) }
        }
    }

    fun stopSpeaking() {
        ttsHelper.stop()
        _uiState.update { it.copy(speakingMessageId = null) }
    }

    override fun onCleared() {
        super.onCleared()
        memoryMonitor.stopMonitoring()
        ttsHelper.shutdown()
    }
}
