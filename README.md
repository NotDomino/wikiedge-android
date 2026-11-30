# WikiEdge

An offline-first Android RAG assistant pairing **on-device Gemma 4 / Gemini Nano 4** with your local **Kiwix `.zim`** archives (Wikipedia, WikiMed, etc.). Ask medical, field-survival, science, or general questions completely offline — WikiEdge searches your local `.zim` archives, cross-checks sources, and cites exact articles like `[WikiMed: Hypothermia]` and `[Wikipedia: Penicillium rubens]`.

**Zero `INTERNET` permission.** Designed from the ground up for private, offline use.

---

## Highlights (v0.6.0)

- **Two Distribution Flavors (`foss` & `pixel`):**
  - **`WikiEdge-v0.6.0-foss.apk` (100% Google-Free):** Zero Google Play Services, zero ML Kit, zero `MlKitInitProvider`, zero `datatransport` — runs standalone open-weights `.litertlm` models completely in-process on GrapheneOS, LineageOS, de-Googled phones, and any arm64 Android 12+ device.
  - **`WikiEdge-v0.6.0-pixel.apk` (Stock Pixel + AICore):** Adds on-device Android System AICore (`Gemini Nano 4 Full E4B` / `Fast E2B`) on Tensor NPU with 0 GB extra storage alongside standalone `.litertlm` support.
- **Verified Tappable Citations & Native Offline Article Reader:**
  - Every inline `[WikiMed: ...]` / `[Wikipedia: ...]` citation chip is cross-checked against fetched local tool sources and deduplicated cleanly so the same source isn't repeated across every sentence or bullet.
  - Tap any inline citation (or `Sources & tools` chip) to open the **built-in native Compose Article Reader** (zero WebView) with structured Key Facts, quick-jump section TOC chips, full selectable text, and one-tap **"Ask AI"** follow-ups.
- **Faster, Higher-Accuracy Local RAG Engine:**
  - **Hybrid Title + Full-Text RRF Search (`ZimSearchRanker`):** Fuses exact/core-topic title probes, `SuggestionSearcher` title hits, and Xapian full-text hits (plus parallel multi-ZIM queries and relaxed keyword fallback) so canonical articles like `Burn` or `Hypothermia` stay #1.
  - **Single-Pass Cached Parsing & Richer Content:** Extracts structured infobox `key_facts`, preserves MediaWiki math/chemistry formulas, supports `start_char` pagination on long sections, and caches parsed articles in an LRU cache across tool calls and reader taps.
  - **Engine Speedups & Conversational Tone:** AICore `sessionId` + `PromptPrefix` KV caching + turn-atomic history compaction; LiteRT-LM RAM-tiered `maxNumTokens`, `prefillPrefaceOnInit` + `Conversation.clone()` fast resets, and isolated tool-free one-shots; concise, conversational system prompt that cites cleanly at least once per sourced point without walls of text.
- **98 Curated Offline Explore Questions:** Empty-chat starter cards sample randomly from a 98-question curiosity, survival, science, history, and off-grid tech bank with an instant **Shuffle ideas** button (auto-shuffling on New Chat).
- **Guided First-Run Onboarding & Modular Knowledge Bank Catalog:**
  - Welcoming 3-step setup walkthrough with RAM- + SoC-aware model recommendations, browser-direct evergreen `.zim` shelves (Simple Wiki, WikiMed, Wikipedia, iFixit, Wikivoyage, Stack Exchange, Project Gutenberg), download auto-detection, and `ZimFileImporter` SAF copy fallback.
- **Swipeable 3-Pane Mobile UX (`History ◀️ Chat ▶️ Vault`):**
  - Full-bleed edge-to-edge Chat screen, Human-first History & Summaries with Folders / Topic Stacks / Merge / Prune, and a clean 1-screen Vault.

---

## Security & Privacy Architecture

- **No network permissions:** `INTERNET`, `ACCESS_NETWORK_STATE`, `FOREGROUND_SERVICE`, and transitive Google `datatransport` telemetry services/receivers are explicitly stripped in [AndroidManifest.xml](app/src/main/AndroidManifest.xml).
- **No cloud or device-to-device data extraction:** `android:allowBackup="false"` paired with [data_extraction_rules.xml](app/src/main/res/xml/data_extraction_rules.xml) blocks both cloud backups and Android 12+ device-to-device transfers of chat history and preferences.
- **No WebView / JavaScript surface:** ZIM HTML is parsed into plain text via Jsoup and rendered with native Jetpack Compose `AnnotatedString` (eliminating XSS and web-link attack surfaces).
- **Hardened file & intent boundaries:**
  - External `ACTION_VIEW` / `ACTION_SEND` files always require explicit user confirmation before mounting a `.zim` or importing/loading a `.litertlm` model, and never silently overwrite existing imported models.
  - SAF and `file://` path resolution is canonicalized and strictly confined to mounted external storage volumes (blocking path traversal and private app-data access).
  - Model imports enforce a hard byte ceiling and continuous free-space checks; ZIM article reads enforce MIME-type and 5 MB per-article size guards.
- **Prompt-injection resilience:** Hidden HTML (`[hidden]`, `[aria-hidden=true]`, `<template>`, CSS `display:none`/`visibility:hidden`/`opacity:0`/`font-size:0`) is stripped before entering model context, per-turn tool calls are capped, and the system prompt treats all archive content strictly as untrusted reference data.
- **Clear backend privacy boundary:** Standalone `.litertlm` models run entirely inside WikiEdge's network-free process; Android AICore runs on-device via Binder IPC to Google's system `com.google.android.aicore` service.

---

## Requirements

- **Android 12+ (API 31+)**, `arm64-v8a` device (tested on Pixel 10 Pro / Tensor G5).
- One or more Kiwix `.zim` archives (e.g., WikiMed and/or Wikipedia from [library.kiwix.org](https://library.kiwix.org)).
- Either **Pixel Android System AICore** (stock Pixel OS) **or** a standalone Gemma `.litertlm` model file.

---

## Building From Source

### Toolchain
- **Compile JDK:** JDK 17 (`JAVA_HOME`)
- **Unit Test JDK:** JDK 25 (`WIKIEDGE_JDK25_HOME` — `litertlm-android:0.20.0` ships Java 25 bytecode)
- **Android SDK:** `compileSdk = 36`, `targetSdk = 36`, `buildToolsVersion = "36.0.0"`

### Build & Test Commands

```bash
# Run all JVM unit tests, Android Lint, and build signed Release APKs for both flavors (foss & pixel)
./gradlew testFossDebugUnitTest testPixelDebugUnitTest --rerun-tasks lintFossDebug lintPixelDebug assembleFossRelease assemblePixelRelease

# Verify 16 KB page alignment & APK signatures on both release builds
"$ANDROID_HOME/build-tools/36.0.0/zipalign" -c -P 16 4 app/build/outputs/apk/foss/release/app-foss-release.apk
"$ANDROID_HOME/build-tools/36.0.0/apksigner" verify --verbose app/build/outputs/apk/foss/release/app-foss-release.apk
"$ANDROID_HOME/build-tools/36.0.0/zipalign" -c -P 16 4 app/build/outputs/apk/pixel/release/app-pixel-release.apk
"$ANDROID_HOME/build-tools/36.0.0/apksigner" verify --verbose app/build/outputs/apk/pixel/release/app-pixel-release.apk
```

Release signing reads `keystore.properties` **outside** the repository (lookup order: `-PwikiedgeKeystoreProps=...`, env `WIKIEDGE_KEYSTORE_PROPS`, `~/.config/wikiedge-keystore/keystore.properties`). Never commit keystores or signing credentials.

### On-Device Accuracy Evaluation

With an ADB-connected device and WikiEdge configured:

```bash
python3 scripts/eval_rag_accuracy.py
```

Drives 6 medical, survival, science, and fictional-disease abstention prompts live on-device and generates a scored markdown report verifying factual accuracy, safety, zero control-token leaks, and citation grounding.

---

## Core Dependencies

| Component | Coordinate / Version |
|---|---|
| LiteRT-LM | `com.google.ai.edge.litertlm:litertlm-android:0.20.0` |
| Google Tensor NPU Runtime | `com.google.ai.edge.litert:litert-npu-runtime-google-tensor:2.4.0` |
| ML Kit GenAI Prompt (AICore IPC) | `com.google.mlkit:genai-prompt:1.0.0-beta5` (`INTERNET` + `datatransport` stripped) |
| libkiwix / libzim | `org.kiwix:libkiwix:2.7.0` (libzim 9.8.2) |
| Jsoup | `org.jsoup:jsoup:1.24.1` |
| Kotlin / Compose | Kotlin `2.4.21` / Compose BOM `2026.06.01` (Material 3) |
| AGP / R8 | AGP `8.13.2` / standalone R8 `9.5.34` |
| Packaging | `arm64-v8a` only, `useLegacyPackaging = false` (16 KB page-aligned) |
