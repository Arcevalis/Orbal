# AGENTS.md

Operating manual for agents working in this repo. It records what the code does,
how it is built and tested, and the traps that have already cost time. When code
and this file disagree, the code wins; then fix this file.

`README.md` is the user-facing document (features, install, model picks). This
file is the engineering one.

---

## 1. What Orbal is

A privacy-first Android chat app. One activity, Compose Material 3, package
`me.fss.orbal`, minSdk 33 / compileSdk and targetSdk 37, `arm64-v8a` and
`x86_64`, MIT. Two mutually exclusive inference paths:

1. **On-device:** any GGUF through llama.cpp via the `smollm/` JNI module
   (Vulkan plus 7 CPU kernel variants).
2. **Local server** ("Remote Model" in Settings): an OpenAI-compatible endpoint
   on the LAN. The reference implementation is llama.cpp's `llama-server`, and it
   is the **engine of record** for capability work: if a feature does not run
   there, it does not ship. The chat header shows the model and whether tools are
   on.

No analytics, no accounts, no cloud. Network use is limited to the user's server
and the optional `web_search` / `read_url` tools.

---

## 2. Repo map

```
app/                      Android app (me.fss.orbal)
  src/main/java/me/fss/orbal/
    ai/                   InferenceEngine (JNI), ModelManager, PromptFormatter,
                          SystemPrompts, ThinkingParser
    ai/remote/            LmStudioClient, RemoteInferenceEngine, OpenAiModels,
                          VideoUpload
    ai/tools/             ToolRegistry, ToolExecutor, ToolTypes, ToolResultUtil
    ai/compaction/        CompactionManager, TokenEstimator
    data/local/           ChatDatabase + DAOs + entities (Room v6)
    data/rag/             Chunking, RetrievalService
    data/repository/      ChatRepository, KnowledgeRepository, SettingsRepository
    di/                   AppContainer (hand-rolled DI, no Hilt)
    ui/screens/           ChatScreen, ChatViewModel, Settings*, KnowledgeBase*,
                          Onboarding*, About, Help
    ui/components/        MessageBubble, InputBar, StreamingMessage, ThinkingBlock,
                          InlineVideoPlayer, MarkdownText, LoadingIndicator
    ui/navigation/        NavGraph, Routes
    ui/theme/             Theme, ThemeColors, Ptyxis palettes, Type
    utils/                ChatMedia, VideoIngest, MediaGc, ImageCompressor,
                          FileUtils, SecurityUtils, SignatureVerifier,
                          BiometricHelper, MemoryMonitor, TtsHelper,
                          MarkdownUtils, VulkanDetector
  src/main/res/xml/       file_paths.xml (FileProvider), network_security_config.xml
smollm/                   Native module: JNI wrappers + CMake for llama.cpp,
                          Vulkan shader generation (glslc), CPU variants
llama.cpp/                git submodule (ggerganov/llama.cpp)
Vulkan-Headers/,          Khronos checkouts required by the native build.
SPIRV-Headers/            Gitignored, ~56 MB, must exist at repo root.
Screenshots/              README assets
me.fss.orbal.yml          F-Droid metadata (builds from a tag, subdir app)
```

No test sources exist (`app/src/test` and `androidTest` are empty). Verification
is manual on a device; see section 8.

---

## 3. Build and run

Toolchain requirements. Install them however the host OS prefers; nothing
machine-specific is committed. Point Gradle at the SDK with `ANDROID_HOME` or
`local.properties` (gitignored, since it holds an absolute path).

| Thing | Requirement |
| :-- | :-- |
| JDK | 17 |
| Android SDK | platform 37 + build-tools |
| NDK | `27.3.13750724` (pinned in `smollm/build.gradle.kts`) |
| CMake | `3.22.1` (SDK package; the fallback logic lives in the same file) |
| Host toolchain | gcc/g++ for Vulkan shader generation |
| Khronos headers | `Vulkan-Headers/` and `SPIRV-Headers/` at the repo root, clone commands in the README, gitignored |

Gradle wrapper 9.7.0, AGP 9.3.1, Kotlin 2.3.21, KSP 2.3.11.

```bash
# from the repo root
./gradlew :app:assembleDebug             # ~176 MB APK, fast if native is warm
./gradlew :app:assembleRelease           # minified + shrunk, ~104 MB
CCACHE_DISABLE=1 ./gradlew assembleDebug # if ccache corrupts a native rebuild

adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/release/app-release.apk
```

First build compiles llama.cpp, about 1,400 Vulkan shaders and 7 CPU variants:
**20 to 30 minutes**. Later builds are incremental; native changes are not.

**Signing.** `app/build.gradle.kts` signs `release` with the default Android
debug keystore, `~/.android/debug.keystore` (`androiddebugkey`, password
`android`). One is created by Android Studio or by building a debug variant, so a
fresh checkout needs no setup. Consequences:

- Release installs over debug in place, with no data wipe, and the reverse works
  too.
- The certificate SHA-256 `359a3629...f17139` is pinned in
  `SignatureVerifier.TRUSTED_DIGEST`. Re-sign with another key and **update that
  constant**, or the release build refuses to start ("Unverified App"). The check
  is skipped when `BuildConfig.DEBUG`.
- Version code and name are `1` and `1.0.0` for every build, so `-r -d` is needed
  to reinstall the same version.

**Dependency pins are load-bearing.** `gradle/libs.versions.toml` documents why:
Kotlin stays on 2.3.x because KSP has no 2.4.x release (Room runs on KSP), and
`multiplatform-markdown-renderer` is capped at 0.41.0 because 0.42+ is built
against Kotlin 2.4 metadata. Bump them in lockstep or not at all.

---

## 4. Architecture

### DI

There is no Hilt (removed in `2d38260`). `OrbalApplication.onCreate` builds one
`AppContainer`, `MainActivity` publishes it through `LocalAppContainer`, and
screens get their `ViewModel` from `AppContainer.Factory`, which is a `when` over
`modelClass`. To add a ViewModel, add its constructor there; that is the whole
registration step.

### Database

Room, file `orbal_database`, **version 6**, `exportSchema = false`.

Entities: `conversations`, `messages`, `models`, `knowledge_documents`,
`knowledge_chunks`, `message_attachments` (cascade delete off `messages`).

Migrations live inline in `AppContainer` as `MIGRATION_n_m` objects and are
registered on the builder. `fallbackToDestructiveMigration()` is enabled, so a
missing migration silently wipes user data. Always add the next migration when
the schema changes. Current chain: 1 to 2 adds the knowledge base, 2 to 3
attachments, 3 to 4 compaction columns, 4 to 5 `reasoningContent`, 5 to 6 the
video columns (`kind`, `durationMs`, `parentId`, `timestampMs`, `posterPath`).

Known wart: the entity classes do not declare `@ColumnInfo(defaultValue = ...)`,
so a fresh install and a migrated install describe the same table with different
defaults. Room validation passes today. Fixing it properly means adding the
annotations **and** a schema or migration test; doing it blind risks the
destructive fallback.

### Repositories and settings

- `ChatRepository` owns conversations, messages and attachments. The only
  supported way to persist a message with media is `addMessageWithMedia(...)`,
  which inserts the message and every attachment inside
  `database.withTransaction`. Splitting that into two inserts is what made fresh
  media invisible until the turn ended. Deletes unlink files through
  `ChatMedia.filesOf`.
- `SettingsRepository` wraps `EncryptedSharedPreferences` (AES256_GCM master key,
  StrongBox when available). All keys and defaults are `companion object`
  constants; add new settings there and expose them through `SettingsViewModel`.
  Because prefs are encrypted, **`run-as` cannot read them**, and release builds
  are not debuggable at all, so inspect settings through the UI.
- `KnowledgeRepository` and `RetrievalService` handle 800/100 character chunking
  and top 5 `LIKE` retrieval, injected into the system prompt.

### Inference

- `InferenceEngine` is the on-device path. `initBackends(nativeLibDir)` must run
  before load; streaming goes through `onToken` / `onComplete` / `onError`, and
  `stopGeneration()` flips an atomic flag the native loop checks.
- `LmStudioClient` does the HTTP work. Base URL normalisation appends `/v1`, and
  context probing is a cascade: LM Studio's `/api/v0/models` first, then extra
  fields on `/v1/models`, then llama.cpp's `/props`, then Ollama's `/api/show`.
  `serverReportedCtx` in the UI comes from here and gates native video
  (section 5).
- `RemoteInferenceEngine` handles SSE streaming plus the tool loop (at most
  `max_tool_calls` steps, default 5, 24k character result cap). Only the first
  step of a turn carries the video part; later steps get a text placeholder
  (`replaceVideoPartWithNote`), which cut a measured second-step prompt from
  1,876 to 148 tokens.
- `CompactionManager` and `TokenEstimator` summarise at a fraction of the
  effective context and keep the last N messages verbatim. Estimator constants:
  4 chars per token, 8 tokens per message overhead, 512 per image, 160 per video
  frame, and only `HISTORY_FRAMES_PER_VIDEO = 4` frames per historical video are
  counted because that is what history actually sends.

### ChatViewModel

`ui/screens/ChatViewModel.kt` (about 1,200 lines) is the orchestrator and the
place bugs land. Entry points: `sendMessage`, `sendMessageWithImages`,
`sendMessageWithMedia` (images, video, queueing, auto-title), then
`launchGenerationForMessage` and `startLocal` / `startRemote`, ending in
`completeAssistantTurn`.

Invariants worth preserving:

- **User message is saved before generation starts**, so it renders immediately.
- **`pendingAssistantId` handoff.** On completion the partial text is *not*
  cleared; the streaming item stays on screen until the Room collector emits the
  saved assistant row in the same update. Clearing early collapses the list (the
  old "recovery scroll" glitch).
- Queueing is allowed while generating, blocked while compacting.
- `unsupportedVideoServers` is in-memory only, keyed by `baseUrl|model`, and is
  populated **only** on a video-shaped rejection (400/413/415/422 or a message
  naming video or content), never on timeouts.

---

## 5. Media pipeline

Two independent paths that must not be confused: a **frame is a JPEG but a video
is not an image**. `ChatMedia` is the single place that splits an attachment list
into `images`, `video` and `frames`; every consumer goes through it.

### Stills

`ImageCompressor`: at most 4 per message, max side 1024, JPEG 80, 20 MB input
guard, 2 MB output cap, written to `filesDir/images`. Remote-only, since local
GGUF vision is not wired. Sent as `image_url` data URLs; history keeps at most
`MAX_HISTORY_IMAGES = 12`.

### Video

`VideoIngest.prepare(uri)` is shared by gallery picks and camera recordings:

- the container is copied into `filesDir/videos/<uuid>.<ext>`, renamed from
  `cacheDir/videos` when possible; caps `MAX_VIDEO_BYTES = 100 MB` and
  `MAX_DURATION_MS = 10 min`;
- the `MediaMetadataRetriever` probe keeps **encoded** dimensions plus rotation
  and exposes `displayWidth` / `displayHeight`;
- the poster is taken at the 1 s mark (half the clip if shorter) and written to
  `<name>_poster.jpg`; `FRAME_COUNT = 8` evenly spaced frames go to
  `<name>_f<i>.jpg` with `FRAME_MAX_SIDE = 512` and JPEG 75. Frames are decoded
  with `OPTION_CLOSEST`; `OPTION_CLOSEST_SYNC` snapped to a much later keyframe
  and made labels disagree with pixels.
- on any failure it deletes the container **and** every `<name>_*` derivative,
  `discard(prepared)` removes a pending clip, and `sweepCache` drops `rec_*` files
  older than 12 h.

`MessageAttachment.kind` is `image`, `video` or `video_frame`; frames carry
`parentId` and `timestampMs`.

Sending (remote):

- **Native path.** The clip is uploaded as a `video_url` data URL.
  `nativeVideoFits` requires `serverReportedCtx > 0` and a prompt where duration
  times fps times 160, plus the surrounding overhead and a 2,048 token reserve,
  still fits inside the smaller of 16,000 and ctx minus overhead.
  `NATIVE_VIDEO_TOKEN_CAP = 16_000` is about 100 s at 2 fps. Settings expose
  `videoNativeEnabled` (default true) and `videoFps` (default 2.0, which matches
  the server's `--video-fps`).
- **Frames path.** Used when the clip does not fit, native video is off, or the
  server rejected video before. The turn being answered sends every sampled
  frame; older turns send at most `HISTORY_FRAMES_PER_VIDEO` (4) frames per clip,
  each carrying a note in the form `[video 0:06, frames at 0.0s, 0.9s]`
  (`ChatMedia.frameNote`; the historical variant says "earlier in this chat").
  The note is independent of the image budget and must not be dropped when images
  are capped.
- `VideoUpload.MARKER` (`__ORBAL_VIDEO_B64__`) lets `LmStudioClient` build a
  request with an **exact `Content-Length`**, because llama.cpp rejects chunked
  bodies. Chunks are 48 KiB (a multiple of 3), filled before encoding, and the
  marker is located with `lastIndexOf`. The write timeout is 60 s and the OkHttp
  call is cancelled from the coroutine's completion handler, so Stop aborts an
  upload.

Deletion and GC: deleting a conversation unlinks clip, poster, frames and images.
`MediaGc.sweepOrphans` runs from `ChatViewModel.initialize()`, walking
`filesDir/images` and `filesDir/videos`, skipping anything referenced by a row,
and only deleting files older than 24 h so a composer clip is never collected.

UI: `MessageBubble` shows a poster tile with play and open-external buttons;
playing swaps in `InlineVideoPlayer` (ExoPlayer plus `PlayerView` with
`surface_type="texture_view"`, `resize_mode="fit"`, lifecycle pause, audio focus,
keep-screen-on, and an explicit "Can't play this video" on decoder failure). **Do
not go back to `VideoView` or `SurfaceView`**; it rendered black at the wrong
resolution. `ChatScreen`'s media sheet offers Choose photos, Take photo, Choose
video and Record video. Recordings use `ACTION_VIDEO_CAPTURE` with
`EXTRA_DURATION_LIMIT` 180 s and `EXTRA_SIZE_LIMIT` (sent as `Int`, because a
`Long` is read back as 0) as best-effort hints, while `VideoIngest` enforces the
real 10 min and 100 MB limits. The pending clip is held in a `rememberSaveable`,
so rotation does not lose it.

---

## 6. Chat scrolling

The message list is a `LazyColumn` with `reverseLayout = true` and the newest item
at index 0, so "bottom" is index 0 and `scrollToItem(0)` is the anchor. This was
the fix for the long-running "half-way scroll" and "recovery snap" bugs
(`d11a169`, `0002f7f`, `902231e`). Rules:

- Keep the list bottom-anchored; do **not** reintroduce `animateScrollToItem` on
  every token for long messages, and do not clear `partialResponse` before the
  Room row arrives (section 4).
- `ThinkingBlock` caps the streaming tail at `STREAM_TAIL_CHARS = 600` and
  `maxLines = 8`; an unbounded block pushed new media off screen.

---

## 7. Inference server contract

Any OpenAI-compatible endpoint works for text. The video path additionally
assumes llama.cpp's `llama-server` (2.86 or newer, with mtmd video support) and
these server-side facts:

- **`video_url` content part.** The server samples the clip itself, so `ffmpeg`
  and `ffprobe` must be present on the server host.
- **`--video-fps` must equal the app's `videoFps` setting** (default 2.0). The
  server samples at that rate and the app prices the prompt from it, so a
  mismatch skews both the frames the model sees and the budget check.
- **`--video-timestamp-interval` (ms)** puts timestamps between frames; the frame
  notes the app writes refer to the same offsets.
- **`--mtmd-batch-max-tokens` of at least 4096** when frames are large, otherwise
  the encoder handles one frame per batch and temporal merging degrades.
- **`--image-min-tokens` / `--image-max-tokens`** only when grounding or OCR
  accuracy matters more than prefill time.
- The app never sends chunked bodies; llama.cpp rejects them, which is why
  `LmStudioClient` computes an exact `Content-Length` (section 5).

Token cost is backend-specific. The estimator's 160 tokens per frame and
`NATIVE_VIDEO_TOKEN_CAP = 16_000` (about 100 s at 2 fps) were calibrated against
a Qwen4 plus `mmproj` stack at 2 fps; on another model, re-measure. Prefill, not
context size, is normally what limits a usable clip length.

Smoke-test the video path directly before blaming the app:

```bash
ffmpeg -f lavfi -i testsrc2=size=640x480:rate=24:duration=6 -pix_fmt yuv420p /tmp/clip.mp4
# POST /v1/chat/completions with
#   {"type":"video_url","video_url":{"url":"data:video/mp4;base64,..."}}
# Require a non-empty answer: an empty reply usually means the thinking budget
# consumed max_tokens.
```

The model card's `video_preprocessor_config.json` (`longest_edge` /
`shortest_edge`) has no llama.cpp equivalent; the real knobs here are `fps` and
`ctx`. vLLM and SGLang compatibility was explicitly ruled out; do not re-propose
it.

---

## 8. Testing on a device

There is no CI and no unit-test suite; a change is done when it was seen working
on a device. An emulator is fine for layout work, but media decode, camera
capture, inline video and Vulkan offload need real hardware.

```bash
adb install -r app/build/outputs/apk/release/app-release.apk
adb shell am start -n me.fss.orbal/.MainActivity
adb exec-out screencap -p > /tmp/shot.png  # look at the image, not just the log
adb logcat -d | grep -iE 'FATAL|AndroidRuntime|me.fss.orbal'
```

Practical notes learned the hard way:

- Get tap targets from `adb shell uiautomator dump /sdcard/ui.xml` and read the
  real `bounds`; coordinates eyeballed from a downscaled screenshot miss.
- `adb shell input text` splits on spaces. Either avoid spaces or use `%s`
  (`input text "hello%sworld"`).
- `run-as me.fss.orbal ...` only works on **debug** builds; release answers
  `run-as: package not debuggable`, so no DB, prefs or file poking there.
- `run-as` needs a single quoted payload:
  `adb shell "run-as me.fss.orbal sh -c 'ls files/images'"`.
- Media lives in `filesDir/images`, `filesDir/videos`, plus `cacheDir/videos` for
  in-flight recordings. Clearing chats should leave those empty; check before
  reporting a leak fixed.
- The device reaches the server directly over the LAN using the URL the user
  configured (emulator: `10.0.2.2`); `adb reverse` is not part of the workflow, so
  a phone on the wrong Wi-Fi looks exactly like a server bug.
- An `adb install` can kill the app mid-generation; re-run the scenario rather
  than trusting a stale screenshot.

Scenarios worth rerunning after media or streaming changes: media visible during
generation (not only after the turn), pending clip across rotation, inline
playback at a known timestamp, tool call prompt tokens on the second step, and
delete-conversation leaving no files behind.

---

## 9. Conventions

- **Plain, human English, ASCII only.** No em dashes or en dashes, no arrows
  (write "then" or ">" instead), no curly quotes, no decorative glyphs in docs,
  comments or commit messages. Use commas, colons, parentheses or a full stop.
  This applies to new text; older source comments still carry some and are not
  worth a sweep on their own.
- **Work on `main`; never push unless asked.** Commits are imperative and
  scoped: `Fix chat scroll: bottom-anchored list + atomic stream->bubble
  handoff`, `Video review fixes: cancellation, tool loop, media cleanup, guards`.
- **Do not use Python to edit files.** Use the edit and write tools; shell
  heredocs that rewrite source files are also out.
- Match the surrounding file: this codebase is comment-dense and explains *why*
  (failure modes, measurements, rejected alternatives). Keep that style; a bare
  "what" comment is noise.
- No new DI framework, no new HTTP client, no new image loader. `AppContainer`,
  OkHttp 4.12 and Coil 2.7 are the chosen stack.
- No analytics, no telemetry, no third-party services. New permissions need a
  manifest comment explaining why.
- Keep R8 in mind: release is minified. kotlinx-serialization and Room already
  have rules; reflection or JNI additions may need `proguard-rules.pro` entries.
- Do not ship debug logging in hot paths. `Log.d` survives in `LmStudioClient`
  for probe failures by design; do not multiply it.
- Keep `README.md`, `me.fss.orbal.yml` and this file honest when behaviour
  changes. Both documents describe the video work as it stands; keep them that
  way.

---

## 10. Known limitations / tech debt

- No tests anywhere; a migration or estimator change has no automated guard.
- Entity columns lack `@ColumnInfo(defaultValue = ...)` (section 4), so fresh and
  migrated schemas are not identical.
- Accessibility: media buttons are under the 48 dp target and lack play/stop
  semantics; the "Preparing video" dialog is not cancellable.
- `InlineVideoPlayer` releases the player on dispose without detaching
  `PlayerView.player` first; harmless today, worth tidying.
- Vision (stills) is remote-only; local GGUF vision is not wired.
- `MediaGc` runs only when the chat screen initialises and only deletes files
  older than 24 h.
