# Android Box — Windows 11 tutorial

Goal: specification → local AI → Kotlin project → tests → APK → Pixel 9a → feedback → rebuild. No cloud model required.

## 1. Prerequisites (one time)

- Android Studio / SDK Manager: Android SDK Platform 36, Build Tools, Platform Tools; retain API 34 if needed.
- JDK 21 (use a different JDK if the project's Gradle/AGP requires it), Kotlin, Git, PowerShell, scrcpy.
- LM Studio with an installed coding model and local server support. OpenCode is optional as an agent frontend.
- Use the existing AndroidBox-v0.1.zip and Phase-Source.zip from your project library if the original folders are missing. Extract each into its own folder; do not overwrite existing work.
- Your machine: Core Ultra 7 258V, Arc 140V, 32 GB RAM. No NVIDIA GPU required for CPU inference.

## 2. Open the workspace

```powershell
Set-Location 'C:\omarchiandroid gpt dec16th2026'
Get-ChildItem -Recurse -Filter AndroidBox.ps1 | Select-Object FullName
Get-ChildItem -Recurse -Filter gradlew.bat | Select-Object FullName
```

Open the directory containing AndroidBox.ps1:

```powershell
.\AndroidBox.ps1 Doctor
Get-Help .\AndroidBox.ps1 -Full
Get-Content .\AndroidBox.ps1
```

Use the script's actual command names and parameters for build, test, install, mirror and model operations. The exact v0.1 parameter definitions are not available in this chat; do not guess them. Native fallback commands are below.

## 3. Check tools

```powershell
java -version
adb version
scrcpy --version
git --version
$env:ANDROID_HOME
$env:JAVA_HOME
```

If ADB is missing from PATH, add the SDK's `platform-tools` directory (normally `$env:LOCALAPPDATA\Android\Sdk\platform-tools`). Configure the SDK location in Android Studio or the project's `local.properties`. Set `JAVA_HOME` to the compatible JDK directory if necessary. Reopen PowerShell after permanent PATH changes.

## 4. Start local AI

In LM Studio, load OmniCoder Qwen3.5 9B Q4_K_M or Qwen3 4B (if available in a compatible runtime). Initial settings: context 4096, CPU threads 6, GPU offload 0. Start the local API server on port 1234. Unload other models to save RAM.

```powershell
$models = Invoke-RestMethod 'http://127.0.0.1:1234/v1/models'
$models.data | Select-Object id
$model = Read-Host 'Enter the loaded model ID'
```

Local benchmark: OmniCoder 9B 6.52 tokens/s, Qwen3 4B 5.61 tokens/s; both passed 2/4 tasks. Neither is reliable without tests. Martha 9B is another review candidate. No new model download needed.

## 5. Create or open an Android project

For PHASE, use the existing source project. For a new app, create an Android Studio Empty Views Activity (Kotlin), choose package name and minimum SDK, then let Gradle sync. Keep the generated Gradle wrapper. PHASE uses minimum API 26, Android SDK 36 for compilation and AGP 8.13.0; do not change target SDK without checking requirements.

Open the directory containing `gradlew.bat`:

```powershell
git status
# For a new project only, if no repository exists:
# git init
# git add .
# git commit -m 'Initial project'
git switch -c feature/audio-player
```

Commit existing work first; choose a different branch name if it already exists. Exclude secrets, signing keys, local.properties and build outputs from Git.

## 6. Generate code with local AI

Specify features, files, SDK constraints and acceptance tests. For PHASE: local audio import, persistent playlist, reorder, seek, shuffle, repeat, background playback, media notification, headphone disconnect, dark UI.

Example direct local request (or use Android Box's model command):

```powershell
$task = 'Implement a Kotlin playlist navigation function. Handle empty lists, invalid indices, repeat and integer overflow. Return code and unit tests.'
$body = @{model=$model; messages=@(@{role='user';content=$task}); temperature=0.1; max_tokens=2048} | ConvertTo-Json -Depth 8
$r = Invoke-RestMethod 'http://127.0.0.1:1234/v1/chat/completions' -Method Post -ContentType 'application/json' -Body $body
$r.choices[0].message.content
```

For existing code, include relevant source and compiler errors in `$task`. Review and apply the proposed changes in the editor; this API request does not edit files. Alternatively configure OpenCode to use the local OpenAI-compatible endpoint and exact model ID, then launch it in the project directory. Verify provider configuration before use; avoid hosted models if local-only is required.

## 7. Build and verify

Use Android Box's build/test commands where available. Equivalent native commands from the project root:

```powershell
.\gradlew.bat --offline :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
if ($LASTEXITCODE -ne 0) { throw 'Build or validation failed' }
Get-ChildItem .\app\build\outputs\apk\debug\*.apk
```

If dependencies are missing, sync/download approved dependencies once, then retry offline. If module is not `app`, use its actual name. Inspect test reports in `app/build/reports/tests/` and lint reports in `app/build/reports/`. Do not treat generated code as validated until checks pass.

## 8. Connect Pixel 9a (one time)

Phone: Settings → About phone → tap Build number seven times. Settings → System → Developer options → USB debugging ON. Connect a data-capable USB cable, unlock phone, accept RSA authorization.

```powershell
adb devices -l
$env:ANDROID_SERIAL = '59231JEBF31028'
adb -s $env:ANDROID_SERIAL get-state
```

Expected: `device`. If unauthorized, accept the prompt. If absent, check cable/USB driver. If multiple devices (including offline emulator), always specify `-s` or set `ANDROID_SERIAL` in each new PowerShell window.

## 9. Install and launch

Existing PHASE APK:

```powershell
adb -s $env:ANDROID_SERIAL install -r 'C:\omarchiandroid gpt dec16th2026\Phase-1.0.apk'
```

For a new build, use the actual APK path reported in step 7:

```powershell
adb -s $env:ANDROID_SERIAL install -r '.\app\build\outputs\apk\debug\app-debug.apk'
scrcpy -s $env:ANDROID_SERIAL
```

Expected: `Success`. Open the app on the mirrored phone. If signatures conflict, do not uninstall without backing up app data and approving its loss.

## 10. Test on the phone

- Launch; import several audio files; play/pause; seek; next/previous.
- Reorder playlist; shuffle; repeat; close/reopen and verify persistence.
- Minimize and lock screen; verify background playback and media controls.
- Disconnect headphones; verify pause; rotate screen; check layout.

## 11. Capture evidence and errors

In another PowerShell window:

```powershell
$env:ANDROID_SERIAL = '59231JEBF31028'
New-Item -ItemType Directory -Force .\diagnostics | Out-Null
adb -s $env:ANDROID_SERIAL shell screencap -p /sdcard/phase.png
adb -s $env:ANDROID_SERIAL pull /sdcard/phase.png .\diagnostics\phase.png
adb -s $env:ANDROID_SERIAL logcat -d -s AndroidRuntime | Out-File .\diagnostics\crashes.txt
```

For live logs: `adb -s $env:ANDROID_SERIAL logcat -s AndroidRuntime` (Ctrl+C to stop). Remove personal data before sharing logs.

## 12. Correct and repeat

Send failing test, expected/actual behavior, relevant source and error to local AI. Review patch; run steps 7–11 again. Use a second model for review if needed. Commit only verified changes:

```powershell
git diff
git add -p
git commit -m 'Verified audio player changes'
```

## 13. Release (optional)

Debug APK is for testing. In Android Studio: Build → Generate Signed App Bundle or APK → Android App Bundle (Play Store) or APK (direct distribution). Create/use a release keystore, back it up securely, never commit passwords or keys. Select release variant, build, test signed artifact, then publish only after approval. Check current Play Store target SDK and policy requirements before submission.

## Status / limitations

PHASE v1.0: offline build, 6/6 unit tests, lint and debug signature passed in previous session; user confirmed it runs on Pixel 9a. Individual playback tests remain unconfirmed. This tutorial uses the existing workflow plus explicit native fallback commands; the original AndroidBox script and source could not be inspected in the current chat. Dashboard, automatic agent patching and fine-tuning queue are not assumed implemented. Work mode is not required for manual PowerShell execution.
