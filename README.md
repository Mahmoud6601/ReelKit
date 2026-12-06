# ReelKit

**ReelKit** is a native Android studio built with Kotlin and Jetpack Compose for video editing, WhatsApp status & sticker workflows, voice/audiogram tools, public link saving (excluding YouTube), and an AES-256-GCM encrypted private media vault — with full English (LTR) and Arabic (RTL) localization and Porcelain Light / Obsidian Dark themes.

## Features

- **Video & Reels Studio**
  - **Video Compressor:** WhatsApp (`<= 15 MB`), Space Saver, and Custom target sizing via Media3 H.264/AAC encoding with frame-rate adaptation and automatic size verification.
  - **Audio Extractor:** Trim and extract audio tracks to M4A (AAC) or MP3.
  - **Vertical Blur (9:16):** Reframe landscape videos onto blurred video, solid dark, or gradient backgrounds.
  - **Quick Edit:** Mute audio, replace audio track, or adjust playback speed (`0.5x`–`2.0x`).
  - **Frame Grabber:** Scrub frame-by-frame and export PNG/JPEG snapshots.
- **WhatsApp Tools**
  - **Status Splitter:** Split long videos into 30s/60s or custom status segments using keyframe copy with automatic Media3 fallback.
  - **Status Saver:** Browse, preview, save, and share WhatsApp / WhatsApp Business / custom status folders via Android SAF.
  - **Sticker Maker:** Create animated WebP sticker packs (`512x512`, `<= 500 KB`) and export directly to WhatsApp.
- **Voice & Link Studio**
  - **Voice Tools & Audiogram:** Merge audio clips, convert formats, and render 9:16 / 1:1 waveform audiograms.
  - **Link Saver:** Check and download supported direct or public social media videos (YouTube domains strictly blocked).
- **Library & Private Vault**
  - Searchable Room library with collections and case-insensitive deduplicated tags.
  - Streaming **AES-256-GCM** Private Vault backed by Android Keystore: uses a device-authentication-bound master key (`900s` (15-minute) validity window via BiometricPrompt / device credential on secured devices, with legacy key fallback when no device lock screen is configured), Keystore-encrypted PIN & recovery hashes stored in DataStore, a 6-digit **600,000-iteration PBKDF2** PIN with escalating lockout (`30s → 60s → 300s → 900s`), automatic in-place V1 → V2 upgrade on decrypt, and `FLAG_SECURE` screen protection.

## Requirements

- **JDK 21** (e.g., Eclipse Temurin 21)
- **Android SDK** (`compileSdk 36`, `targetSdk 36`, `minSdk 26`)

Set `JAVA_HOME` to your JDK 21 installation and `ANDROID_HOME` / `ANDROID_SDK_ROOT` to your Android SDK location (or define `sdk.dir` in `local.properties`).

## Windows & MuMu Local Setup

On Windows development machines using the standard toolchain layout:

- **JDK 21:** `D:\Android\jdk-21`
- **Android SDK:** `D:\Android\Sdk`
- **MuMu Android Emulator ADB endpoint:** `127.0.0.1:16384`

```powershell
# Verify JDK 21, Android SDK, licenses, and ADB readiness
powershell -ExecutionPolicy Bypass -File scripts/verify-env.ps1

# Connect and verify the MuMu emulator at 127.0.0.1:16384
powershell -ExecutionPolicy Bypass -File scripts/connect-mumu.ps1
```

## Build & Test

```bash
# Run JVM unit tests
./gradlew testDebugUnitTest

# Run Android Lint
./gradlew lintDebug

# Build Debug APK
./gradlew assembleDebug

# Build Minified Release APK
./gradlew assembleRelease

# Build Signed Android App Bundle (.aab for Google Play)
./gradlew bundleRelease

# Run instrumented E2E and Compose navigation tests (requires a connected device or emulator)
./gradlew connectedDebugAndroidTest
```

## Release Signing & AdMob Configuration

- Copy `keystore.properties.example` to `keystore.properties` (gitignored) and point `storeFile` to your `.jks` upload keystore to sign `assembleRelease` and `bundleRelease`.
- Copy `admob.properties.example` to `admob.properties` (gitignored) with your production AdMob App ID and ad unit IDs. Debug builds always use Google's official test ad IDs, and AdMob initialization is gated behind Google UMP consent.
