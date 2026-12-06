# Local synthetic demo checklist

This checklist reproduces the bounded synthetic guest preview on a contributor's
own machine. It collects existing commands from [Core verification](../.github/workflows/core.yml),
[CORE_FOUNDATION.md](CORE_FOUNDATION.md), [ANDROID_PREVIEW.md](ANDROID_PREVIEW.md) and
[EMULATOR_SMOKE.md](EMULATOR_SMOKE.md) into one ordered path, then records the gates
that a local run cannot satisfy. It adds no build input, signing policy, device
matrix, service or release step.

Every result below is **local** evidence. It is separate from hosted CI, the
installed-emulator lane receipt, physical-device testing, TalkBack observation,
store submission and release. Record the exact commit (`git rev-parse HEAD`) with
any result you report.

## 0. Preflight

| Need | Used by | Check |
| --- | --- | --- |
| Python 3.12 with `venv`/`ensurepip` | Steps 1–2 | `python3.12 -m venv --help` |
| JDK 21 (Java 17 bytecode is emitted) | Steps 3–5 | `java -version` |
| Android SDK platform 35 and build-tools 35.0.0, with the SDK license reviewed and accepted by you | Steps 4–5 | `test -f "$ANDROID_HOME/platforms/android-35/android.jar"` |
| Emulator, `system-images;android-35;default;x86_64`, writable `/dev/kvm` | Step 5 only | `emulator -accel-check` |

Keep `JAVA_HOME`, `ANDROID_HOME` and any proxy in your environment, never in
source. Gradle may use a private `GRADLE_USER_HOME` to avoid touching a shared cache.
Accepting the Android SDK license is your own decision. This checklist does not
accept it, and it does not provide a way around it.

## 1. Locked Python reference environment

Run the following in a dedicated Bash shell. Keep this shell open through the
walkthrough so its exit handler can clean up the session.

```bash
set -e
pya_demo_scratch=$(mktemp -d)
pya_demo_pid=
cleanup_pya_demo() {
  if [[ -n "$pya_demo_pid" ]]; then
    kill "$pya_demo_pid" 2>/dev/null || true
    wait "$pya_demo_pid" 2>/dev/null || true
  fi
  rm -r -- "$pya_demo_scratch"
}
trap cleanup_pya_demo EXIT
python3.12 -m venv "$pya_demo_scratch/venv"
"$pya_demo_scratch/venv/bin/python" -m pip install --require-hashes --only-binary=:all: -r requirements-contracts.lock
source "$pya_demo_scratch/venv/bin/activate"
export PYTHONDONTWRITEBYTECODE=1
```

## 2. Frozen contracts and synthetic data (no JDK or SDK)

These are the non-Gradle steps of the Core job, in workflow order. Use the venv's
`python` and `PYTHONDONTWRITEBYTECODE=1`.

```sh
python -m unittest discover -s scripts/tests -p 'test_python_dependency_lock.py'
python scripts/check_contracts.py
python scripts/check_preview_scenarios.py
python -m unittest discover -s scripts/tests -p 'test_preview_scenarios.py'
python -m unittest discover -s tests
python scripts/check_delivery_ledger.py
python -m unittest discover -s scripts/tests -p 'test_delivery_ledger.py'
python -m unittest discover -s scripts/tests -p 'test_android*.py'
python scripts/check_conformance_fixtures.py
sha256sum --check gradle/wrapper/wrapper.sha256
```

The workflow file is authoritative. If it adds or renames a step, follow the
workflow rather than this list.

## 3. JVM core

```sh
./gradlew --no-daemon --dependency-verification=strict :core:check :core:assemble
```

Count results from `core/build/test-results/test/*.xml`. The Gradle summary line
alone does not show skipped or missing suites.

## 4. Unsigned preview build, lint and simulated UI

```sh
./gradlew --no-daemon --dependency-verification=strict -PandroidPreview=true \
  :preview:assembleDebug :preview:lintDebug :preview:testDebugUnitTest
```

Output: `preview/build/outputs/apk/debug/preview-debug-unsigned.apk`, package
`ai.pickyour.android.preview`. It is unsigned by design and cannot be installed
directly. Robolectric results are simulated, not installed. See
[ROBOLECTRIC_RUNTIME.md](ROBOLECTRIC_RUNTIME.md).

## 5. Optional manual demo on your own fresh Linux AVD

The [installed harness](../scripts/android_emulator_smoke.py) runs only on a
GitHub-hosted runner and refuses to run elsewhere. Do not weaken that guard. To try
the demo locally, repeat its isolation by hand:

- Create a **new** AVD in a temporary `ANDROID_AVD_HOME`.
- Sign a **separate copy** of the APK with a disposable key outside the checkout.
- Install only on that emulator serial.

```bash
export ANDROID_AVD_HOME="$pya_demo_scratch/avd"
export ANDROID_USER_HOME="$pya_demo_scratch/user"
export ANDROID_EMULATOR_HOME="$pya_demo_scratch/emu"
mkdir -p "$ANDROID_AVD_HOME" "$ANDROID_USER_HOME" "$ANDROID_EMULATOR_HOME"
read -r -p 'Unused even emulator console port [5556]: ' pya_demo_port
pya_demo_port="${pya_demo_port:-5556}"
pya_demo_serial="emulator-$pya_demo_port"
if adb devices | awk -v target="$pya_demo_serial" '$1 == target { taken=1 } END { exit !taken }'; then
  printf 'Emulator serial is already in use: %s\n' "$pya_demo_serial" >&2
  exit 1
fi

echo no | avdmanager create avd --name pyai_demo --package 'system-images;android-35;default;x86_64' --device pixel_2
read -r -s -p 'Disposable key password (at least 6 characters): ' pya_demo_pass
printf '\n'
export pya_demo_pass
keytool -genkeypair -noprompt -alias demo -keyalg RSA -keysize 2048 -validity 2 -storetype PKCS12 \
  -dname 'CN=Disposable Synthetic Demo' -keystore "$pya_demo_scratch/demo.p12" \
  -storepass:env pya_demo_pass -keypass:env pya_demo_pass
"$ANDROID_HOME/build-tools/35.0.0/apksigner" sign --ks "$pya_demo_scratch/demo.p12" \
  --ks-key-alias demo --ks-pass env:pya_demo_pass --out "$pya_demo_scratch/demo.apk" \
  preview/build/outputs/apk/debug/preview-debug-unsigned.apk
unset pya_demo_pass

emulator -avd pyai_demo -port "$pya_demo_port" -no-snapshot -no-metrics -no-audio &
pya_demo_pid=$!
timeout 120 adb -s "$pya_demo_serial" wait-for-device
```

Once the emulator home screen is ready, install and launch the preview:

```bash
adb -s "$pya_demo_serial" install "$pya_demo_scratch/demo.apk"
adb -s "$pya_demo_serial" shell am start -W -n ai.pickyour.android.preview/.PreviewActivity
```

Use this emulator alone. Keep the disposable key, signed APK and AVD data local.
Exit the dedicated shell after rehearsal to stop the emulator process it started
and clear the scratch directory.

### Demo walkthrough

These steps follow the four installed cases in [EMULATOR_SMOKE.md](EMULATOR_SMOKE.md#cases-and-evidence-limits).
They use the exact labels the harness matches.

1. **Launch.** The `SYNTHETIC DATA` notice and `Active local draft ID: guest-draft`
   are visible.
2. **Autosave across process death.** Fill *Draft title (up to 120 characters)*,
   *Draft objective (optional)* and *Draft context (optional)*. Wait for
   `Saved locally.` with *Save locally* disabled. Press HOME, then run
   `adb -s "$pya_demo_serial" shell am force-stop ai.pickyour.android.preview`. Relaunch:
   the same fields and ID return.
3. **Pending input across rotation.** Enter `invalid` in *Requests per day*. The
   invalid-workload explanation appears and *Save locally* stays disabled. Rotate
   to landscape and back. The raw text and the unsaved-changes notice remain.
4. **Deletion.** Open *Manage local drafts*, select the `guest-draft` row and
   confirm *Delete local draft*. Pending editor text is kept. After another
   relaunch, the library shows `No local draft directories found.`
5. **Catalog and validation.** Open *Browse synthetic samples*; the catalog
   reports that structural validation does not establish compatibility. Run
   *Validate bundled synthetic build and evidence*. The result states the
   compatibility verdict is **unknown**. Unknown is not a pass.

Each walkthrough step is a manual local observation on one AOSP image. It does
not replace the hosted installed receipt or any criterion below.

## Gates a local run cannot close

| Gate | Owning lane | What remains |
| --- | --- | --- |
| Installed-emulator receipt on the exact head | [#59](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/59), [EMULATOR_SMOKE.md](EMULATOR_SMOKE.md) | An observed passing **Installed synthetic Android preview (hosted KVM)** job for that commit. Its workflow definition and local runs are preparation only |
| TalkBack, Switch Access and keyboard traversal | [#101](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/101) and its open prerequisite drafts | Source-built TalkBack prerequisite, an enabled service and manual assistive transcripts. Labelled controls are not a TalkBack result |
| Physical-device witness | [#47 baseline](ACCEPTANCE_BASELINE.md) | Installed runs on the selected P1/P2 devices, with exact OS builds recorded. No physical-device evidence exists for this preview |
| Signing, publisher identity and Play delivery | [Repository scope](REPOSITORY_SCOPE.md), [Play policy register](PLAY_POLICY_REGISTER.md) | Unregistered experimental ID. Release variants are disabled, and only disposable test keys exist. No upload key, Play registration, submission or approval |
| Shared service and network data | [#35](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/35), [#58](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/58), [SERVICE_BASELINE.md](SERVICE_BASELINE.md) | The preview has no network, account or real-data mode. Synthetic fixtures are not product evidence |
| Contract adoption boundaries | [#21](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/21) criterion 1, [#30](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/30) | API and import boundary validation waits on native import/export and network integration |

## Observed local run (2026-12-03)

On source `341da99db84a2cc86c959698c4bcf826dafa08cf` (Linux x86_64, Python 3.12.14,
Temurin 21.0.13.1, private `GRADLE_USER_HOME`):

- All ten step 2 commands exited 0. The unittest runs reported 4, 21 + 5 + 7, 14,
  201, 221 and 344 tests OK.
- Step 3 passed under strict dependency verification: 8,428 tests in 149 XML
  suites, with zero failures, errors or skips.
- Steps 4–5 did **not** run. The host had no Android SDK, and the SDK license was
  not accepted on the contributor's behalf.

This run produced no APK, no installed, emulator, physical-device or TalkBack
result, and no hosted-CI result.
