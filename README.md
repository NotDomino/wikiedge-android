# WikiEdge

**A private, completely offline AI for Android that looks up answers in your own local libraries — and shows its sources.**

Cloud AIs need an internet connection, track what you ask, and still make things up. Offline wikis are huge and slow to dig through when you just need an answer. WikiEdge puts both together on your phone: ask a question in airplane mode, and it searches your local encyclopedias, compares sources, gives a concise answer, and lets you tap any citation to read the original article right inside the app.

WikiEdge has **zero `INTERNET` permission**. Android itself prevents the app from sending or receiving network traffic.

---

## Who It's For

- **Off-grid, travel, and emergencies:** Hiking, camping, flights, or power outages — carry medical references, survival guides, and world knowledge in your pocket with no signal required.
- **Privacy-first Android & GrapheneOS users:** Everything runs locally on your phone. A 100% Google-free (`foss`) build is available with zero Play Services or telemetry.
- **Tinkerers, students, and curious minds:** Plug in Wikipedia, iFixit repair manuals, travel guides, coding Q&A, or books and explore them conversationally.

---

## What You Can Do With It

- **Hot-swappable knowledge packs (`.zim`):** Drop in any Kiwix `.zim` archive — Simple Wikipedia, full Wikipedia, WikiMed, iFixit, Wikivoyage, Stack Exchange, Project Gutenberg — and toggle them on or off anytime like cartridges. No Kiwix app required.
- **Tappable citations & built-in article reader:** Answers cite the exact local articles used (like `[WikiMed: Hypothermia]`). Tap any citation to open the cleaned offline article directly inside WikiEdge and verify details yourself.
- **Cross-checked, honest answers:** When multiple libraries are enabled, WikiEdge compares them and flags disagreements. If an answer isn't in your local files, it tells you upfront instead of inventing fake citations.
- **Pick how it talks:** Choose from 5 built-in personalities (from *Friendly & Concise* to *Direct & Tactical* for field use), or write your own custom personality override.
- **Clean 3-pane mobile flow:** Swipe right for organized chat summaries and folders (**History**), stay centered for **Chat** (with 98 shuffled offline explore questions), and swipe left to swap models or libraries (**Vault**).

---

## Getting Started (3 Minutes)

### 1. Download the right APK
Grab the latest release from [GitHub Releases](https://github.com/NotDomino/wikiedge-android/releases/latest) (requires **Android 12+**, `arm64-v8a`):

| Build | Best For | What's Inside |
|---|---|---|
| **`WikiEdge-*-foss.apk`** | **GrapheneOS, LineageOS, Samsung, or any de-Googled Android phone** | 100% Google-free. Runs standalone open-weights `.litertlm` AI models completely on-device. |
| **`WikiEdge-*-pixel.apk`** | **Stock Google Pixel phones** | Adds built-in Pixel AI (Gemini Nano on Tensor NPU, 0 GB extra storage) alongside standalone `.litertlm` models. |

### 2. Activate an AI brain
Open WikiEdge and follow the guided setup. It checks your phone's RAM and recommends a model that fits comfortably:
- **Standalone models (works everywhere):** Opens a zero-login download link in your browser (e.g. Gemma 4 or Qwen 2.5 `.litertlm`). WikiEdge detects the finished download automatically and loads it.
- **Built-in Pixel AI (`pixel` build only):** Uses the NPU model already on your Pixel with zero extra storage.

### 3. Add one or more knowledge packs (`.zim`)
Open **Get wikis** inside Onboarding or Vault to grab any pack in your browser — start small with **Simple Wikipedia (~200 MB)** or **WikiMed (~1.5 GB)**, or go all the way up to full English Wikipedia. Once downloaded, WikiEdge finds and enables it automatically.

---

## Privacy & Security

- **No internet access:** `INTERNET` and `ACCESS_NETWORK_STATE` permissions are explicitly stripped from [AndroidManifest.xml](app/src/main/AndroidManifest.xml).
- **No cloud backups:** `android:allowBackup="false"` paired with [data_extraction_rules.xml](app/src/main/res/xml/data_extraction_rules.xml) keeps your chat history and preferences strictly on your device.
- **No WebView or JavaScript:** Offline articles are parsed into plain text via Jsoup and rendered natively in Jetpack Compose, eliminating browser/XSS attack surfaces.
- **Prompt-injection scrubbing:** Hidden HTML/CSS elements are stripped before article text ever enters the model context.
- **Hardened file boundaries:** External `ACTION_VIEW` / `ACTION_SEND` files require explicit confirmation before mounting or importing, and path resolution is confined to mounted storage volumes.

---

## For Developers (Building From Source)

<details>
<summary>Toolchain, build commands, and core dependencies</summary>

### Toolchain
- **Compile JDK:** JDK 17 (`JAVA_HOME`)
- **Unit Test JDK:** JDK 25 (`WIKIEDGE_JDK25_HOME` — `litertlm-android:0.20.0` ships Java 25 bytecode)
- **Android SDK:** `compileSdk = 36`, `targetSdk = 36`, `buildToolsVersion = "36.0.0"`

### Build, Test & Verify
```bash
# Run all JVM unit tests, Android Lint, and build signed release APKs for both flavors (foss & pixel)
./gradlew testFossDebugUnitTest testPixelDebugUnitTest --rerun-tasks lintFossDebug lintPixelDebug assembleFossRelease assemblePixelRelease

# Verify 16 KB page alignment & APK signatures
"$ANDROID_HOME/build-tools/36.0.0/zipalign" -c -P 16 4 app/build/outputs/apk/foss/release/app-foss-release.apk
"$ANDROID_HOME/build-tools/36.0.0/apksigner" verify --verbose app/build/outputs/apk/foss/release/app-foss-release.apk
"$ANDROID_HOME/build-tools/36.0.0/zipalign" -c -P 16 4 app/build/outputs/apk/pixel/release/app-pixel-release.apk
"$ANDROID_HOME/build-tools/36.0.0/apksigner" verify --verbose app/build/outputs/apk/pixel/release/app-pixel-release.apk
```

Release signing reads `keystore.properties` **outside** the repository (lookup order: `-PwikiedgeKeystoreProps=...`, env `WIKIEDGE_KEYSTORE_PROPS`, `~/.config/wikiedge-keystore/keystore.properties`). Never commit keystores or signing credentials.

### Core Dependencies

| Component | Coordinate / Version |
|---|---|
| LiteRT-LM | `com.google.ai.edge.litertlm:litertlm-android:0.20.0` |
| Google Tensor NPU Runtime | `com.google.ai.edge.litert:litert-npu-runtime-google-tensor:2.4.0` |
| ML Kit GenAI Prompt (`pixel` flavor only) | `com.google.mlkit:genai-prompt:1.0.0-beta5` (`INTERNET` + `datatransport` stripped) |
| libkiwix / libzim | `org.kiwix:libkiwix:2.7.0` (libzim 9.8.2) |
| Jsoup | `org.jsoup:jsoup:1.24.1` |
| Kotlin / Compose | Kotlin `2.4.21` / Compose BOM `2026.06.01` (Material 3) |
| AGP / R8 | AGP `8.13.2` / standalone R8 `9.5.34` |
| Packaging | `arm64-v8a` only, `useLegacyPackaging = false` (16 KB page-aligned) |

</details>
