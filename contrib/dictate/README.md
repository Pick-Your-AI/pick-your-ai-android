# Dictate (contributed prototype)

On-device speech-to-text and text-to-speech for Android, contributed for the module
discussion in the linked cross-post issue. It is a standalone Gradle build: it is not
included in the root `settings.gradle.kts`, not registered in `modules.toml`, and does not
touch `:core`, `:preview` or the frozen contracts.

What it does:
- Parakeet TDT 0.6B v2 (int8) speech-to-text and Kokoro v1.1 (int8) text-to-speech via
  sherpa-onnx, fully offline on the phone.
- Load/unload per model, start/stop recording, last 10 transcripts (copy / speak).
- Every transcript is stored in a local SQLite database (`dictate.db`, table `transcripts`:
  time, session, text, audio seconds, decode ms). No network use.
- Logs page (SQLite, one session per launch, filters) and a resource monitor card.
- Pick Your AI dark palette (`Theme.kt`, tokens from the website's DESIGN_SYSTEM.md).

## Differences from the accepted Android architecture

Reviewers should know before anything here is adopted:
- UI is Jetpack Compose, not native Views (Android #34 chose Views).
- Toolchain is newer than the root build: Gradle 9.8.1, AGP 9.5.1, Kotlin 2.4.21,
  compileSdk 37.2, JDK 17. The root build uses Gradle 8.11.1, AGP 8.9.2, Kotlin 2.1.20, SDK 35.
- Storage is plain SQLite, not the future `module:data`.
Porting it into `module:app`/`module:data` would mean a Views rewrite of `MainActivity.kt`
(about 360 lines); `Engine.kt` and `LogStore.kt` are UI-independent.

## Build

```sh
cd contrib/dictate
scripts/fetch-sherpa.sh          # downloads + sha256-checks the AAR
JAVA_HOME=/path/to/jdk-17 ./gradlew assembleDebug
```

Models (about 840 MB, not in git): place `sherpa-onnx-nemo-parakeet-tdt-0.6b-v2-int8` and
`kokoro-int8-multi-lang-v1_1` from the sherpa-onnx model releases under `models/`, then
`scripts/push-models.sh` with a device attached.

## Evidence

- Local build: `assembleDebug` succeeds (unsigned debug, see PR).
- Emulator (x86_64, 4 cores): Parakeet RTF about 0.5, Kokoro RTF about 3, both loaded about
  1.1 GB PSS; TTS -> STT round trip checked with the debug intent hooks.
- Physical device: earlier builds ran on the contributor's phone; no recorded acceptance evidence.
- No store, signing or release work.
