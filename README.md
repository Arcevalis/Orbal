<div align="center">

<img src="Screenshots/orbal-icon.png" width="220" />

# Orbal

**Private AI for Android, on-device or on your own server**

On-device inference via **llama.cpp**. Optional **Remote Mode** for LM Studio or Ollama (OpenAI-compatible). Tools, images, video, RAG and auto-compaction, all in one Material 3 app.

[![Kotlin](https://img.shields.io/badge/Kotlin-2.3-111111.svg?logo=kotlin&logoColor=white&labelColor=0A1020&color=0066FF)](https://kotlinlang.org)
[![Android](https://img.shields.io/badge/Android-13%2B-111111.svg?logo=android&logoColor=white&labelColor=0A1020&color=0066FF)](https://developer.android.com)
[![Version](https://img.shields.io/badge/Version-1.0.0-111111.svg?labelColor=0A1020&color=0066FF)](https://github.com/Arcevalis/Orbal/releases)
[![License](https://img.shields.io/badge/License-MIT-111111.svg?labelColor=0A1020&color=0066FF)](https://github.com/Arcevalis/Orbal/blob/main/LICENSE)
[![llama.cpp](https://img.shields.io/badge/llama.cpp-GGUF-111111.svg?labelColor=0A1020&color=0066FF)](https://github.com/ggerganov/llama.cpp)
[![GPU](https://img.shields.io/badge/GPU-Vulkan-111111.svg?labelColor=0A1020&color=0066FF)]()
[![Jetpack Compose](https://img.shields.io/badge/Compose-Material%203-111111.svg?logo=jetpackcompose&logoColor=white&labelColor=0A1020&color=0066FF)](https://developer.android.com/jetpack/compose)

</div>

> **Package** `me.fss.orbal` | **Min SDK 33, target 37** | **arm64-v8a and x86_64**

## Why Orbal

- **Your model, your device.** Run any GGUF locally through llama.cpp. No cloud, no account, no telemetry.
- **Or your server.** Turn on Remote Model in Settings and point Orbal at `http://host:1234/v1`. LM Studio, Ollama and llama.cpp all speak this API. Same chat UI, same tools, bigger model on the other end of the LAN.
- **Images and video.** Shoot a photo, pick a few from the gallery, or record a clip. The model sees them in the same turn as tool calls, and video plays inline in the conversation.
- **Built for long conversations.** Auto-compaction with headroom estimation, queued follow-ups, a message list that stays pinned to the bottom, and a context bar that reports the server's real limit rather than the model's theoretical maximum.

<details>
<summary><b>Screenshots</b></summary>

<p align="center"><em>Fresh Orbal screenshots coming soon. See `Screenshots/orbal-icon.png` above for the new icon.</em></p>

</details>

## Features

- **Dual inference.** On-device GGUF (Vulkan plus CPU dispatch across 7 kernel variants), or an OpenAI-compatible remote with streaming `POST /v1/chat/completions` and context probing through `/api/v0/models`, `/v1/models`, `/props` and `/api/show`.
- **Vision.** Images, remote only: up to four per message, 1024 px on the longest side, JPEG 80, 20 MB in and 2 MB out, sent as `data:image/jpeg`. Camera, gallery, lightbox, and image plus tool calls in one turn.
- **Video.** Record with the system camera or pick a clip you already have, up to 10 minutes and 100 MB. Orbal copies it into private storage and extracts a poster plus eight evenly spaced frames. If the clip fits the server's context it goes up as a native `video_url` part. Otherwise, or when the server refuses video, the model gets the sampled frames with their timestamps, and older turns replay at most four per clip. Playback is inline in the bubble, and the file can be opened externally.
- **Tools (standard).** Clock, calculator, web search, URL read, knowledge-base search, expression parser. Everything runs locally except `web_search`. The loop stops after 5 steps (1 to 10 in Settings) and tool output is capped at 24k characters.
- **Knowledge base.** `knowledge_documents` and `knowledge_chunks` (800 and 100 character chunks, Room), top 5 `LIKE` retrieval injected into the system prompt before generation.
- **Compaction.** Opt in and Orbal summarises at 60 to 85 percent of the effective context, 85 by default. The summary comes from the configured remote model (temperature 0.2, 600 tokens) or from the loaded on-device model, with a heuristic fallback when neither is available. The last 4 to 20 messages stay verbatim, and images or clip lengths inside the summarised range turn into text notes.
- **Queueing.** Queue follow-ups while a reply is generating. During compaction you can keep typing, but sending pauses until it finishes.
- **Streaming.** Reasoning is kept apart from the answer. Thinking blocks are recognised for `<think>`, Gemma's `<|channel>thought` and Qwen's `<|channel|>analysis`, and tokens per second update live.
- **Chat polish.** Single-line header with ellipsis, edit and regenerate, markdown rendering, TTS, context bar, scroll-to-bottom button.
- **Theming.** 11 Ptyxis palettes (Cobalt Neon among them), plus Catppuccin and Dracula variants, system, light, dark and AMOLED modes, Material You, a monochrome toggle, 13 fonts and a text scale slider.
- **Performance controls.** GPU layers, CPU threads, mmap, mlock, quantised KV cache, and settings that apply on the next load.
- **Security.** EncryptedSharedPreferences, biometric lock, `memtagMode="sync"`, FileProvider, cleartext restricted to the local network, and signature verification against a pinned certificate.

## Install

**Requires Android 13+ and arm64-v8a** (most devices since 2019).

1. Download the APK from [Releases](https://github.com/Arcevalis/Orbal/releases).
2. Allow installs from your file manager under **Settings > Apps > Install unknown apps**.
3. Install the APK and finish onboarding.
4. Pick a path:
   - **On device:** **Settings > Model > Import GGUF**.
   - **Remote:** **Settings > Remote Model**, enable it, set `http://YOUR_HOST:1234/v1`, and load a model on the server first. Images and video need a multimodal server, see [Images and video](#images-and-video).

Or via ADB:

```bash
adb install Orbal_v1.0.0.apk
```

> **Signing.** Release builds are signed with the Orbal debug keystore for now (`359a362...`). If you re-sign, update `SignatureVerifier.TRUSTED_DIGEST`.

## Remote Model Setup

- **Emulator:** `http://10.0.2.2:1234/v1`
- **Physical device:** `http://192.168.1.x:1234/v1`, using your host's LAN address.
- **LM Studio:** enable the server and CORS, then run `lms load google_gemma-4-e2b-it -y`. Its `mmproj` loads automatically, which is what makes images work.
- **Ollama and llama.cpp:** any OpenAI-compatible endpoint on `/v1` works for text.
- Orbal polls `GET /api/v0/models` for `loaded_context_length`, then falls back to `/v1/models`, `/props` and `/api/show`. The effective context drives the context bar and the compaction thresholds.

### Images and video

Text works against any compatible server. Media needs more:

- **Images** need a server with vision support, which in practice means a text model paired with an `mmproj`.
- **Video** needs llama.cpp's `llama-server`, version 2.86 or newer, built with mtmd video support. The server samples the clip itself, so `ffmpeg` and `ffprobe` have to be installed on the host. The flags that matter:
  - `--video-fps 2.0`, which must match **Settings > Video > Frame rate**. The server samples at that rate and Orbal prices the prompt from it.
  - `--video-timestamp-interval 1000`, which gives the model timestamps to reason about.
  - `--mtmd-batch-max-tokens 4096`, so several frames fit in one encoder batch. Below that, temporal merging degrades.
- Budget roughly 150 prompt tokens per sampled frame, so a clip costs about `duration x fps x 150` tokens. A 30 second clip at 2 fps lands near 9k tokens. Prefill time is the real limit, not context size. For a long clip, halving the frame rate buys back more than widening the window.

## Recommended Models (GGUF, Q4_K_M)

| Model | Size | Best for |
| :--- | :--- | :--- |
| `gemma-3-270m-it-qat-Q4_K_M.gguf` | ~300 MB | 2 to 4 GB RAM, fast |
| `Qwen3 0.8B Q4_K_M` | ~530 MB | 4 to 6 GB RAM |
| `gemma-4-E2B-it` (2.3B eff.) + `mmproj` | ~1.3 GB | **6 to 8 GB RAM** |
| `gemma-4-E4B-it` (4.5B eff.) | ~2.5 GB | **8 GB+ RAM** |

Search `+ GGUF` on [HuggingFace](https://huggingface.co). These are the on-device text models. Images and video run against the local server and need a multimodal `mmproj` there.

## Build from Source

**Prereqs:** JDK 17, Android SDK (compileSdk 37), NDK 27.3, CMake 3.22.1+, host gcc/g++ for Vulkan shader gen.

```bash
git clone --recurse-submodules https://github.com/Arcevalis/Orbal.git
cd Orbal

# Khronos headers for Vulkan (inside project root, gitignored)
git clone --branch v1.4.351 --depth 1 https://github.com/KhronosGroup/Vulkan-Headers.git
git clone https://github.com/KhronosGroup/SPIRV-Headers.git
cmake -S SPIRV-Headers -B SPIRV-Headers/build -DCMAKE_INSTALL_PREFIX=SPIRV-Headers/install
cmake --install SPIRV-Headers/build

# Optional: bundle a GGUF
cp /path/to/model.gguf app/src/main/assets/model/

# Debug APK (fast)
CCACHE_DISABLE=1 ./gradlew assembleDebug

# Release (minified, 100M+ universal)
./gradlew clean assembleRelease
# writes app/build/outputs/apk/release/app-release.apk
```

First build compiles llama.cpp, roughly 1,400 Vulkan shaders and 7 CPU variants, so expect 20 to 30 minutes. Later builds are incremental.

<details>
<summary><b>Project structure</b></summary>

- **`smollm/`**: Native llama.cpp JNI module (`me.fss.orbal.smollm`)
  - `src/main/cpp/`: `smollm.cpp`, `GGUFReader.cpp`, `LLMInference.*`
  - `src/main/java/`: `SmolLM.kt`, `GGUFReader.kt`
- **`app/`**: Android app (`me.fss.orbal`)
  - `ai/`: `InferenceEngine`, `ModelManager`, `remote/*` (OpenAI client, tool loop, video upload), `tools/*`, `compaction/*`
  - `data/`: Room v6, DAOs, `rag/`, repositories
  - `di/`: `AppContainer`, the hand-rolled replacement for Hilt
  - `ui/`: Compose screens, components (markdown, thinking block, inline video), `theme/` (`OrbalTheme`), `navigation/`
  - `utils/`: `ChatMedia`, `VideoIngest`, `MediaGc`, `ImageCompressor`, `BiometricHelper`, `SignatureVerifier`
- **`llama.cpp/`**: submodule

`AGENTS.md` is the engineering companion to this README. It covers architecture, migration and media rules, the server contract, and how to verify a change on a device.
</details>

## Performance Notes

- **CPU.** 7 ggml-cpu variants, scored at load, covering armv8.0 through armv9.2. Prompt processing uses all cores and generation runs on the big ones. `DOTPROD + MATMUL_INT8` is the fast path, `NEON` alone is the baseline.
- **GPU.** Vulkan is opt in, with per-layer offload. Adreno with cooperative matrix wins, Mali midrange often ties the CPU, and Orbal falls back to CPU when a load fails.
- **Long chats.** Incremental prompting, so only the new message is processed.
- **Compaction.** Triggers when the input exceeds the threshold times the effective context, with headroom reserved for the reply.
- **Video.** Cost scales with frame rate times duration. Measure your server before assuming a long clip is practical.

## Security and Privacy

- On-device path has no required network. With Remote off, your data stays on the device.
- Remote path: **you** choose the server on your LAN. Only that host, plus `web_search` if you use it, is contacted. No analytics, no Firebase, no tracking.
- Images, clips and the frames extracted from them live in app-private storage. Deleting a conversation deletes its files, and an orphan sweep runs at startup.
- Encrypted settings, biometric lock, `memtagMode="sync"`, secure deletion, and `network_security_config` cleartext only for the local network.

## License

MIT. llama.cpp is also MIT. Wrapper adapted from [SmolChat-Android](https://github.com/shubham0204/SmolChat-Android) (Apache 2.0).

---

<div align="center">

**Orbal** | `me.fss.orbal` | built with Kotlin, Compose and llama.cpp

</div>
