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
pya_demo_scratch=$(mktemp -d "${TMPDIR:-/tmp}/pyai-demo.XXXXXXXXXX")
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

The Core job runs these verification commands before Gradle. Use the venv's
`python` and `PYTHONDONTWRITEBYTECODE=1`.

```sh
python -m unittest discover -s scripts/tests -p 'test_python_dependency_lock.py' -v
python scripts/check_contracts.py
python scripts/check_preview_scenarios.py
python -m unittest discover -s scripts/tests -p 'test_preview_scenarios.py' -v
python -O -m unittest discover -s scripts/tests -p 'test_preview_scenarios.py' -v
python -m unittest discover -s tests -v
python scripts/check_delivery_ledger.py
python -m unittest discover -s scripts/tests -p 'test_delivery_ledger.py'
python -m unittest discover -s scripts/tests -p 'test_android*.py' -v
python scripts/check_conformance_fixtures.py
python -m unittest discover -s scripts/tests -p 'test_conformance_fixtures.py' -v
python -m unittest discover -s scripts/tests -p 'test_typed_comparison_fixtures.py' -v
python -O -m unittest discover -s scripts/tests -p 'test_typed_comparison_fixtures.py' -v
python -m unittest discover -s scripts/tests -p 'test_runtime_sbom.py' -v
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
GitHub-hosted runner and refuses to run elsewhere. Use a fresh session for the
manual demo and clear ADB server-address overrides in the dedicated shell so the
emulator and ADB use the same local server.

- Create a **new**, uniquely named AVD in a temporary `ANDROID_AVD_HOME`.
- Sign a **separate copy** of the APK with a disposable key outside the checkout.
- Check the AVD's identity and use its verified ADB transport for each app action.

```bash
unset ADB_SERVER_SOCKET ANDROID_ADB_SERVER_ADDRESS
export ANDROID_AVD_HOME="$pya_demo_scratch/avd"
export ANDROID_USER_HOME="$pya_demo_scratch/user"
export ANDROID_EMULATOR_HOME="$pya_demo_scratch/emu"
mkdir -p "$ANDROID_AVD_HOME" "$ANDROID_USER_HOME" "$ANDROID_EMULATOR_HOME"
pya_demo_avd="pyai_demo_${pya_demo_scratch##*.}"
read -r -p 'Unused even emulator console port [5556]: ' pya_demo_port
pya_demo_port="${pya_demo_port:-5556}"
if [[ ! "$pya_demo_port" =~ ^[1-9][0-9]{3}$ ]] ||
   (( pya_demo_port < 5554 || pya_demo_port > 5682 || pya_demo_port % 2 != 0 )); then
  printf 'Choose an even emulator console port from 5554 through 5682.\n' >&2
  exit 1
fi
pya_demo_serial="emulator-$pya_demo_port"
if ! pya_demo_devices=$(timeout 10 adb devices -l) ||
   ! awk -v target="$pya_demo_serial" '
     NR == 1 { listed = ($0 ~ /^List of devices attached\r?$/) }
     $1 == target { taken = 1 }
     END { exit (!listed || taken) }
   ' <<< "$pya_demo_devices"; then
  printf 'Could not verify that emulator serial %s is free.\n' "$pya_demo_serial" >&2
  exit 1
fi

echo no | avdmanager create avd --name "$pya_demo_avd" --package 'system-images;android-35;default;x86_64' --device pixel_2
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

emulator -avd "$pya_demo_avd" -port "$pya_demo_port" -no-snapshot -no-metrics -no-audio &
pya_demo_pid=$!
timeout 120 adb -s "$pya_demo_serial" wait-for-device
```

Once the emulator home screen is ready, define `pya_demo_adb` in the same shell.
It checks that the launch process is alive, the ADB transport reports the expected
serial and emulator property, and the console returns the exact disposable AVD
name. Each app command uses the transport ID that passed those checks.

```bash
pya_demo_adb() {
  local devices transport serial qemu identity
  if [[ -z "$pya_demo_pid" ]] || ! kill -0 "$pya_demo_pid" 2>/dev/null ||
     ! devices=$(timeout 10 adb devices -l) ||
     ! transport=$(awk -v target="$pya_demo_serial" '
       { sub(/\r$/, "") }
       NR == 1 { listed = ($0 == "List of devices attached") }
       $1 == target {
         matches++
         if ($2 == "device") {
           for (i = 3; i <= NF; i++) {
             if ($i ~ /^transport_id:/) {
               ids++
               id = $i
               sub(/^transport_id:/, "", id)
             }
           }
         }
       }
       END {
         if (!listed || matches != 1 || ids != 1 || id !~ /^[1-9][0-9]*$/) exit 1
         print id
       }
     ' <<< "$devices"); then
    printf 'Could not verify one live emulator transport for %s.\n' "$pya_demo_serial" >&2
    return 1
  fi

  if ! serial=$(timeout 10 adb -t "$transport" get-serialno) ||
     [[ "${serial%$'\r'}" != "$pya_demo_serial" ]] ||
     ! qemu=$(timeout 10 adb -t "$transport" shell getprop ro.kernel.qemu) ||
     [[ "${qemu%$'\r'}" != 1 ]] ||
     ! identity=$(timeout 10 adb -s "$pya_demo_serial" emu avd name); then
    printf 'The ADB transport for %s did not verify as an emulator.\n' "$pya_demo_serial" >&2
    return 1
  fi
  identity=${identity//$'\r\n'/$'\n'}
  if [[ "${identity%$'\r'}" != "$pya_demo_avd"$'\nOK' ]] ||
     ! kill -0 "$pya_demo_pid" 2>/dev/null; then
    printf 'The running emulator at %s does not match AVD %s.\n' "$pya_demo_serial" "$pya_demo_avd" >&2
    return 1
  fi

  adb -t "$transport" "$@"
}

pya_demo_adb install "$pya_demo_scratch/demo.apk"
pya_demo_adb shell am start -W -n ai.pickyour.android.preview/.PreviewActivity
```

Use this emulator alone. Keep the disposable key, signed APK and AVD data local.
Exit the dedicated shell after rehearsal to stop the emulator process it started
and clear the scratch directory.

### Demo walkthrough

Steps 1–4 follow the installed cases in [EMULATOR_SMOKE.md](EMULATOR_SMOKE.md#cases-and-evidence-limits).
Step 5 is an additional local observation.

1. **Launch.** The `SYNTHETIC DATA` notice and `Active local draft ID: guest-draft`
   are visible.
2. **Autosave across process death.** Fill *Draft title (up to 120 characters)*,
   *Draft objective (optional)* and *Draft context (optional)*. Wait for
   `Saved locally.` with *Save locally* disabled. Press HOME, then run
   `pya_demo_adb shell am force-stop ai.pickyour.android.preview`. Relaunch with
   the guarded launch command above and check that the same fields and ID return.
3. **Pending input across rotation.** Enter `invalid` in *Requests per day*. The
   invalid-workload explanation appears and *Save locally* stays disabled. Rotate
   to landscape and back. The raw text and the unsaved-changes notice remain.
4. **Deletion.** Open *Manage local drafts*, select the `guest-draft` row, then
   tap *Delete local draft*. In the dialog for `guest-draft`, tap *Delete local
   draft* again to confirm. Tap *Close* and check that the pending editor text
   remains. Force-stop and relaunch with the guarded commands above. Reopen
   *Manage local drafts*, verify `No local draft directories found.`, then tap
   *Close* to return to the preview.
5. **Catalog and validation.** Scroll to the *Browse synthetic samples* heading.
   The catalog reports that structural validation does not establish
   compatibility. Run *Validate bundled synthetic build and evidence*. The result
   states the compatibility verdict is **unknown**. Unknown is not a pass.

Each walkthrough step is a manual local observation on one AOSP image. It does
not replace the hosted installed receipt or any criterion below.

## Gates a local run cannot close

| Gate | Owning lane | What remains |
| --- | --- | --- |
| Hosted installed-emulator receipt for the tested source | [#59](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/59), [EMULATOR_SMOKE.md](EMULATOR_SMOKE.md) | A passing **Installed synthetic Android preview (hosted KVM)** job with its installed and restored KVM ACL receipts. For a PR merge checkout, verify the [source binding](#bind-a-hosted-pr-receipt-to-the-tested-merge) |
| TalkBack, Switch Access and keyboard traversal | [#101](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/101) and its open prerequisite drafts | Source-built TalkBack prerequisite, an enabled service and manual assistive transcripts. Labelled controls are not a TalkBack result |
| Physical-device witness | [#47 baseline](ACCEPTANCE_BASELINE.md) | Installed runs on the selected P1/P2 devices, with exact OS builds recorded. No physical-device evidence exists for this preview |
| Signing, publisher identity and Play delivery | [Repository scope](REPOSITORY_SCOPE.md), [Play policy register](PLAY_POLICY_REGISTER.md) | Unregistered experimental ID. Release variants are disabled, and only disposable test keys exist. No upload key, Play registration, submission or approval |
| Shared service and network data | [#35](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/35), [#58](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/58), [SERVICE_BASELINE.md](SERVICE_BASELINE.md) | The preview has no network, account or real-data mode. Synthetic fixtures are not product evidence |
| Contract adoption boundaries | [#21](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/21) criterion 1, [#30](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/30) | API and import boundary validation waits on native import/export and network integration |

### Bind a hosted PR receipt to the tested merge

For the workflow's `pull_request` merge checkout, record the PR head and base
SHAs from that run and the merge SHA actually checked out. Retain the run ID,
attempt, and the artifact identity from the passing installed job.

With the tested merge and its parents available locally, set `tested_merge` to
the checkout SHA. Read the commit, tree, and parents with
`git --no-replace-objects show -s --format='%H%n%T%n%P' "$tested_merge"`.
The merge must have exactly two parents in order, the run's base SHA first and its
PR head SHA second.

Read the installed receipt from that run's artifact. Its `source_commit` and
`workflow_commit` must both match the tested merge SHA, and its `source_tree`
must match the merge tree. Its `event`, `run_id`, and `run_attempt` must match the
original `pull_request` run. Missing or conflicting evidence leaves the source
binding unverified.

Keep this source binding separate from the Core result, the owner's draft
decision, independent receiving review, the manual walkthrough including catalog
validation, physical-device testing, and accessibility evidence.

## Observed local run (2026-12-03)

On source `341da99db84a2cc86c959698c4bcf826dafa08cf` (Linux x86_64, Python 3.12.14,
Temurin 21.0.13.1, private `GRADLE_USER_HOME`):

- All ten commands in the original step 2 passed. The unittest runs reported
  4, 21 + 5 + 7, 14, 201, 221 and 344 tests OK.
- Step 3 passed under strict dependency verification: 8,428 tests in 149 XML
  suites, with zero failures, errors or skips.
- Steps 4–5 did **not** run. The host had no Android SDK, and the SDK license was
  not accepted on the contributor's behalf.

This run produced no APK, no installed, emulator, physical-device or TalkBack
result, and no hosted-CI result.
