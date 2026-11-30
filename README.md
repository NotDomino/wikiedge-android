# WikiEdge

An offline-first Android RAG assistant pairing **on-device Gemma 4 / Gemini Nano 4** with your local **Kiwix `.zim`** archives (Wikipedia, WikiMed, etc.). Ask medical, field-survival, science, or general questions completely offline — WikiEdge searches your local `.zim` archives, cross-checks sources, and cites exact articles like `[WikiMed: Hypothermia]` and `[Wikipedia: Penicillium rubens]`.

**Zero `INTERNET` permission.** Designed from the ground up for private, offline use.

---

## Highlights (v0.5.0)

- **Guided First-Run Onboarding & Modular Knowledge Bank Catalog:**
  - Welcoming 3-step setup walkthrough tailored to brand-new users with zero prior models, `.zim` files, or Kiwix installed (still 100% network-free — zero `INTERNET` permission).
  - **Device-Aware AI Recommendations:** Automatically picks the smoothest AI backend for your phone — built-in Pixel AICore (0 GB extra storage), Tensor G5 NPU `.litertlm`, or RAM-aware standalone open-weights models (`Gemma 4 E4B` on 12 GB+ RAM, `Gemma 4 E2B` on 8 GB RAM, `Qwen 2.5 1.5B` on < 8 GB RAM).
  - **Browser-Direct `.zim` Knowledge Banks (No Kiwix App Required):** Curated evergreen shelves for Quick Starter Simple Wikipedia, WikiMed, English Wikipedia (`mini`/`nopic`), iFixit repair guides, Wikivoyage travel guides, Stack Exchange Q&A, and Project Gutenberg — drop in *any* `.zim` source and the AI searches and cites across all of them.
  - **Zero-Friction Download → Open:** Auto-detects finished browser downloads in `Download/` to auto-load your first model and auto-enable your first `.zim`, plus an optional **Copy into WikiEdge storage** (`ZimFileImporter`) fallback if All-files access is declined.
- **Dual On-Device AI Backends:**
  - **Standalone `.litertlm` Models (LiteRT-LM):** Runs open-weights Gemma 4 `.litertlm` bundles strictly in-process with **Tensor G5 NPU → GPU → CPU** automatic fallback and native-crash protection — ideal for GrapheneOS, non-AICore devices, zero-IPC privacy, or unlimited quota-free offline use. Includes a built-in zero-login Apache-2.0 model catalog (opens in your browser while WikiEdge stays network-free).
  - **Built-in Pixel AI (Android System AICore):** Uses **Gemini Nano 4 Full (Gemma 4 E4B)** or **Nano 4 Fast (Gemma 4 E2B)** directly on the Tensor NPU with **0 GB extra app storage** and native `FunctionDeclaration` wiki tool calling (~23–34 tok/s on Pixel 10 Pro Tensor G5).
- **Offline Kiwix `.zim` RAG Engine (`libkiwix` 2.7 / `libzim` 9.8):**
  - Auto-discovers `.zim` archives across internal storage, SD cards, and USB-C drives (`Android/media/org.kiwix.kiwixmobile`, `Kiwix`, `Download`, `Documents`, etc.).
  - Searches every enabled archive separately (`results_by_source`), cross-checks WikiMed vs. Wikipedia, flags disagreements explicitly (`Sources differ: ...`), and handles both full-section ZIMs and intro-only mini ZIMs (`full_lead`).
  - Honest abstention when no local article exists — labels commentary as unverified base-model memory without fabricating citations.
- **Swipeable 3-Pane Mobile UX (`History ◀️ Chat ▶️ Vault`):**
  - Full-bleed edge-to-edge Chat screen with non-intrusive streaming scroll, collapsible **Sources & tools** trace chips, live `tok/s` metrics, thumb-zone **`+`** New Chat button, and **history-driven starter prompt suggestions** (plus optional on-device LLM brainstorm).
  - **Human-first History & Summaries:** Every chat automatically saves a readable topic & subtopic recap (*"Today at 6:15 PM — You generally asked about..."*) linked straight back to the full conversation, with **Folders**, **Topic Stacks**, **Merge into 1 thread**, search, multi-select, and age/topic pruning.
  - **Simple 1-Screen Vault:** Active model card (`tok/s`, backend, **Change model** sheet), ZIM switches right above the fold, and a live **Setup Checklist** that guides first-time setup and tucks away once all checks pass.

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
# Run all 122 JVM unit tests, Android Lint, and build Debug + Release APKs
./gradlew testDebugUnitTest --rerun-tasks lintDebug assembleDebug assembleRelease

# Verify 16 KB page alignment & APK signature
"$ANDROID_HOME/build-tools/36.0.0/zipalign" -c -P 16 4 app/build/outputs/apk/release/app-release.apk
"$ANDROID_HOME/build-tools/36.0.0/apksigner" verify --verbose app/build/outputs/apk/release/app-release.apk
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
