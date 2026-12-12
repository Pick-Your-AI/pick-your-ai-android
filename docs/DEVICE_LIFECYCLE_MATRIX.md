# Device and lifecycle matrix

This document is partial evidence for [Android #107](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/107), the device and lifecycle matrix for the Pick Your AI Android preview. It maps the supported API levels, form factors, window sizes and lifecycle cases in the [acceptance baseline](ACCEPTANCE_BASELINE.md) to what the repository contains today. For each cell it gives the evidence label that the existing check earns, and what the open part of the cell waits on.

It does not accept that issue. It reports no physical-device result, no installed result beyond the recorded results of the hosted emulator job, and no production result. JVM and Robolectric checks are labeled as such and never count as device or installed evidence.

## Evidence labels

Every cell uses one of five labels, written exactly as shown:

- `JVM`: a test that runs on the JVM with no Android component.
- `JVM-simulated Activity`: a Robolectric test of an Activity, run on the JVM. It involves no device and no emulator.
- `emulator (hosted lane)`: the result of the hosted installed job on its single emulator image. It is a claim about that job only.
- `physical device`: a run on real hardware. No such run exists for this matrix.
- `none`: no check exists for the cell, or it has not been run.

A cell earns a label only when a recorded check produces it.

## Supported matrix

The [acceptance baseline](ACCEPTANCE_BASELINE.md) selects these environments. They are requirements for qualification, not results.

- Target: a standard Android phone/tablet application "on API 26 through API 37, with a usable app window at least 320 dp wide and 480 dp high." The baseline adds that this is "a target to qualify before publishing support, not a statement that the current diagnostic runs correctly across that range."
- Emulator rows E26 to E37: one image for each integer API from 26 to 37, with a compact 360 × 800 dp app window.
- Resizable emulator rows EW35 and EW37: API 35 and API 37, widths of 320, 599, 600, 839, 840, 1199, 1200, 1599 and 1600 dp, heights of 480 and 900 dp, in portrait and landscape, with live resizing.
- Physical witnesses P1 and P2: a Google Pixel 6a and a Google Pixel Tablet, each on Android 17 (API 37). The baseline states that "P1/P2 are required future witnesses, not equipment known to be available."
- Outside the selected target: Wear OS, TV, Auto and XR. For fold posture, ChromeOS and desktop-specific interaction, the baseline requires "additional qualification work before advertising those form factors."
- The app pins compile SDK 35 and target SDK 35, and minimum SDK 26 (`preview/build.gradle.kts`, lines 15, 18 and 19).

The [acceptance record](delivery/android/work-packages/01.06.md) states: "These are selected requirements and actual decision preparation."

## Matrix

Paths are repository-relative. Short file names in the tables sit under `preview/src/main/kotlin/ai/pickyour/android/preview/` (the Activity) or `preview/src/test/kotlin/ai/pickyour/android/preview/` (Robolectric tests), unless a full path is given. A cell marked `none` has no check in the repository.

### API levels and form factors

| Cell | What exists today | Evidence label | What it waits on | Limits |
|---|---|---|---|---|
| API 26, minimum SDK | Minimum SDK 26 (`preview/build.gradle.kts`, line 18). The legacy Back path applies below API 31 (`PreviewActivity.kt`, lines 1725 to 1728). No check runs at API 26. | none | An API 26 image in the hosted lane, and a JVM-simulated check at SDK 26 (planned, see below). | Back behavior on the route stack waits on the navigation and lifecycle issue. |
| API 27 to 34 and 36 to 37, one emulator each | None. | none | One emulator image per API in the hosted lane. This is a CI change. | Nothing has run on these APIs. |
| API 28 under Robolectric | `sdk = [28]` appears in 113 `@Config` annotations under `preview/src/test`, 86 of them as `@Config(sdk = [28])` alone. That is 112 and 85 before this change, which adds one class-level SDK 28 configuration at `PreviewWindowWidthInputTest.kt`, line 23. | JVM-simulated Activity | Nothing for the existing checks. | Robolectric on the JVM. Not a device and not an emulator. |
| Legacy Back, API 26 to 30 | `LegacyBackNavigationTest.kt`: class-level `@Config(sdk = [28])` at line 33 and twelve test methods, for example `sdk28BackKeepsInvalidPendingFieldsUntilExplicitChoice` (line 48). | JVM-simulated Activity | A check at SDK 26 and at the other APIs in the range. | Only SDK 28 is simulated. Route-stack Back waits on the navigation and lifecycle issue. |
| API 35, target SDK, hosted emulator | The android-installed job (`.github/workflows/core.yml`, lines 4513 to 4520) starts one AOSP API 35 x86_64 image (line 4562) and runs four installed cases (see the lifecycle tables). | emulator (hosted lane) | A run on the current tree. The receiving run recorded in the [emulator notes](EMULATOR_SMOKE.md) was on an earlier source revision, and a later main-push attempt failed during SDK image preparation. | One image. Not a physical device. Route restore and back wait on the navigation and lifecycle issue. |
| P1, phone: Pixel 6a on Android 17 (API 37) | None. | none | Equipment and a qualified operator. The baseline says "Access and a qualified operator remain unresolved." | "An emulator named after either model cannot satisfy a physical cell." |
| P2, tablet: Pixel Tablet on Android 17 (API 37) | None. | none | Equipment and a qualified operator, as for P1. | As for P1. |
| Foldable | None. | none | A product decision on whether fold posture is a supported form factor. It is outside the selected target. | Not claimed. |

### Window sizes and resize

| Cell | What exists today | Evidence label | What it waits on | Limits |
|---|---|---|---|---|
| Compact phone window, 360 × 800 dp | Robolectric qualifiers at 320 × 640 dp (`CompatibleOptionsActivityTest.kt`, line 377) and at 320 × 480 dp (`CurrentDraftFindingContextActivityTest.kt`, line 411, with RTL and ar-EG qualifiers). Neither is 360 × 800 dp. Added with this change: `PreviewWindowDensityInsetsActivityTest.kt` (`preview/src/test/kotlin/ai/pickyour/android/preview/`), four JVM-simulated Activity tests at lines 44 to 60, under a class-level SDK 28 configuration (line 30): two at 360 × 800 dp, one at 100% and one at 200% font, and the same two rows at 600 × 900 dp. Each row pins that an inset update replaces the inset padding and never accumulates it, that the form's design spacing stays independent of window insets, that a pending title, objective and context, their focus and selection and the saved baseline identity survive every inset and window size, that the form is clipped inside the inset, and that the save button stays reachable by scrolling. Recorded result: with this change applied, the four tests ran with 0 failures, in the same run as `PreviewWindowInsetsActivityTest.kt` (2 tests) and `PreviewActivityTest.kt` (102): 108 tests, 0 failures, and the whole `preview` suite went from 113 classes and 1222 tests to 114 classes and 1226 tests with 0 failures in both. When each of four temporary main-source changes was applied alone: the top inset forced to 0 in the inset listener (`PreviewActivity.kt`, line 481) failed 8 of the 108, the four new tests at the inset padding equality (expected Rect(11, 29 - 17, 43), was Rect(11, 0 - 17, 43)) plus `systemBarInsetsStayOnViewportWhenContentScrolls` and `repeatedAndRotatedSystemInsetsReplaceViewportPadding` (`PreviewActivityTest.kt`) plus `changingInsetsAndWindowSizePreservesPendingInputFocusAndSavedIdentity` and `scrolledFormStaysInsideAllFourSystemWindowInsets` (`PreviewWindowInsetsActivityTest.kt`); `clipToPadding` flipped to false (`PreviewActivity.kt`, line 479) failed 6 of the 108, the four new tests at the clip assertion (at 360 × 800 expected Rect(11, 29 - 343, 757), was Rect(11, 0 - 343, 800); at 600 × 900 expected Rect(11, 29 - 583, 857), was Rect(11, 0 - 583, 900)) plus `systemBarInsetsStayOnViewportWhenContentScrolls` and `scrolledFormStaysInsideAllFourSystemWindowInsets`; the 24 dp design padding removed (`PreviewActivity.kt`, lines 472 to 473) failed 4 of the 108, the four new tests at the design-spacing assertion (expected Rect(24, 24 - 24, 24), was Rect(0, 0 - 0, 0)), and with that change alone the whole `preview` suite, 113 classes and 1222 tests, had 0 failures, so no earlier test pinned that spacing; `viewport.requestApplyInsets()` removed (`PreviewActivity.kt`, line 487) failed 0 of the 108 and 0 of the whole `preview` suite, because every new row dispatches its own insets by hand. Each temporary change was reverted and is not part of this change. | JVM-simulated Activity | P1 for a physical result. | A qualifier is a configuration, not a live window change. The recorded window density is 1.0, so 360 × 800 dp measures 360 × 800 px. No IME, cutout, fold or resize claim. Each row takes the scroll viewport out of the simulated window, which keeps a fixed display size, and measures and lays it out at the row's size by hand; the Activity's own inset listener, child layout, scrolling and clipping still run. |
| Tablet and resizable widths, 320 to 1600 dp | One tablet qualifier at 840 × 360 dp (`CurrentDraftSummaryActivityTest.kt`, line 476). Its height of 360 dp is not a listed height. Added with this change: `PreviewWindowWidthInputTest.kt` (`preview/src/test/kotlin/ai/pickyour/android/preview/`), nine JVM-simulated Activity tests at lines 35 to 43, one for each listed width at 480 dp height, under a class-level SDK 28 configuration (line 23). Each test pins that a pending title and objective survive recreation, that the draft identity is unchanged, and that the stored title, fields and context input are unchanged after recreation, so a recreation does not make the pending edit durable. It pins input survival across recreation at each width, not width-specific behaviour: the preview main sources read no screen width, smallest width or configuration value (checked by search), and the manifest declares no configuration changes, so a size change recreates the Activity. Added with this change: `PreviewWindowDensityInsetsActivityTest.kt` covers the 900 dp height at 600 × 900 dp with two rows, one at 100% and one at 200% font. Recorded result: with this change applied, the nine tests ran with 0 failures. When the stored title was temporarily uppercased on read (a one-line change in the stored-draft decode, not part of this change), 11 of the 12 tests run failed: all nine width tests, at the stored-title re-read (expected `baseline`, was `BASELINE`), plus `acknowledgedFieldsAndExplicitEmptySurviveRecreation` (`PreviewActivityTest.kt`, failed on a timeout) and `newerDiskHeadCannotAdoptStalePendingFormAfterRecreation` (`PreviewActivityTest.kt`). `recreationRetiresOldEntryAndPreservesPendingDraft` (`LocalPrivacyActivityTest.kt`) stayed green under that change. When the 599 qualifier was temporarily changed to 598, only the 599 test failed, with the message "The qualifier did not apply the width typed beside it". Each temporary change was reverted and is not part of this change. | JVM-simulated Activity | An API 35 and API 37 resizable emulator; P2 for a physical result. | Robolectric does not run a live window resize, and the added tests do not either. The nine widths do land as configuration today: a probe run asserted `screenWidthDp` 320 and 1600 on the two ends and both held. Each row asserts its own qualifier: the shared helper checks `screenWidthDp` against the width typed beside that row's qualifier string, so a mistyped qualifier fails its own row. |
| Live resize and split-screen, API 35 and API 37 emulators | None. The manifest declares no resize or configuration handling (`preview/src/main/AndroidManifest.xml`, line 6). | none | An emulator that can resize live (the hosted job uses a fixed 720 × 1280 display profile, `.github/workflows/core.yml`, line 4520), and a product and platform decision on manifest handling. | Not claimed. |
| Live resize and split-screen, physical (P2) | None. | none | Equipment and a qualified operator. | Not claimed. |

### Rotation, backgrounding, process death and low memory

| Cell | What exists today | Evidence label | What it waits on | Limits |
|---|---|---|---|---|
| Rotation, simulated recreate | The recreate helper (`PreviewActivityTest.kt`, lines 83 to 86), `acknowledgedFieldsAndExplicitEmptySurviveRecreation` (line 462) and `workloadInputsRetainExactValuesAndInvalidPendingTextAcrossRecreation` (line 2411). | JVM-simulated Activity | Nothing for these fields. Restoring the correct screen across rotation waits on the navigation and lifecycle issue. | The helper recreates the Activity without a framework configuration change. |
| Rotation, hosted lane | Case `pending_fields_survive_rotation`: invalid pending fields survive two orientations on the API 35 image. The harness locks orientation with `wm user-rotation` (`scripts/android_emulator_smoke.py`, line 2369). | emulator (hosted lane) | A run on the current tree. Route restore waits on the navigation and lifecycle issue. | Two orientations, one image, synthetic input. |
| Rotation, physical | None. | none | Equipment and a qualified operator. | Not claimed. |
| Backgrounding, simulated pause and resume | `onResume` (`PreviewActivity.kt`, line 1826) and `onPause` (line 1834). Tests `pausedActivityDismissesDisclosureAndReopensOnlyAfterResume` (`LocalPrivacyActivityTest.kt`, line 100) and `actualPauseRetiresEveryCurrentDetailChildBeforeItsCallbacksCanReopen` (`CatalogDetailBrowserActivityTest.kt`, line 496). `pausedNewConfirmationCannotCreateOrSwitchDraftAfterResume` (`StorageDialogLifecycleActivityTest.kt`, line 144) pauses and resumes the Activity while a draft has pending, unsaved edits (title, objective and workload budget, set after an acknowledged save). It asserts that a New-draft confirmation retained across the pause creates no draft and switches none after resume, and that the pending fields, the baseline identity, the active draft and the current draft are unchanged and still unsaved. No new test was added for this cell. | JVM-simulated Activity | The route and back stack after backgrounding (navigation and lifecycle issue). | A simulated pause is not a process moved to the background. |
| Backgrounding, HOME then force-stop | Case `acknowledged_save_survives_force_stop` presses HOME and then force-stops the process. | emulator (hosted lane) | A run on the current tree. | The case does not return to the app after HOME. |
| Backgrounding, HOME, wait, return to the same screen | None. | none | A planned hosted case. | Not claimed. |
| Process death, installed | `am force-stop`, then a cold relaunch that must show a new process ID (`scripts/android_emulator_smoke.py`, lines 823 to 829). Case `acknowledged_save_survives_force_stop`. | emulator (hosted lane) | A planned hosted case for a kill during a pending edit. Route restore waits on the navigation and lifecycle issue. | "force-stop is not low-memory process death or storage power loss" (`scripts/android_emulator_smoke.py`, line 2609). |
| Process death, simulated | The recreate helper does not kill a process. | JVM-simulated Activity | Nothing for the simulated recreate. | Not process death. |
| Low memory | LMK statistics are read only (`scripts/android_emulator_smoke.py`, line 116). The preview and core main sources contain no `onTrimMemory`, `onLowMemory` or `ComponentCallbacks2` (checked by search). | none | A low-memory method: a hosted-lane memory-pressure step, a physical test, or a stated limitation. No method is chosen. | Low-memory death is not claimed. |
| Interrupted write or cleanup, data level | Interrupted final cleanup can be retried after recreation (`PreviewActivityTest.kt`, line 801, `interruptedFinalCleanupCanBeRetriedAfterRecreationWithoutLibraryRow`). | JVM-simulated Activity | Nothing for the existing check. | Not an upgrade interruption. |

### Upgrades

| Cell | What exists today | Evidence label | What it waits on | Limits |
|---|---|---|---|---|
| Interrupted upgrade, data level: legacy bootstrap scan failure | `legacy bootstrap scan failure during upgrade creates no guest and keeps predecessor records` (`core/src/test/kotlin/ai/pickyour/core/preview/PreviewDraftLibraryUpgradeFaultTest.kt`, line 14), added with this change. It injects an I/O failure into the directory scan through the library's existing `directoryStream` constructor parameter (test line 19; `core/src/main/kotlin/ai/pickyour/core/preview/PreviewDraftLibrary.kt`, line 55). It asserts that `openLegacy()` throws `IllegalArgumentException` with the message `Draft unavailable: IO_FAILURE` (line 20), that no `guest-draft` directory is created (line 21), and that the SHA-256 of every regular file under the root is unchanged (lines 18 and 22). A retry with a working scan returns an empty guest draft (`load()` is `Missing`, line 23), and the predecessor record still loads with its baseline identity and fields (lines 24 to 26). | JVM | Nothing for this check. Recorded result: with this change applied, this test and its three neighbour classes ran 27 tests, 0 failed. When the failure was reported as `CORRUPT` instead of `IO_FAILURE` by a temporary one-line change in the open-legacy handler of the library (not part of this change), only this test failed, on its assertion of the message `Draft unavailable: IO_FAILURE`; its three neighbours stayed green. That temporary change was reverted and is not part of this change. | The test pins that the failure surfaces. The scan `IOException` is caught at `PreviewDraftLibrary.kt`, line 320, and returned as `IO_FAILURE`. The failure handler passed to `locked` in `openLegacy` (line 82) then throws `IllegalArgumentException("Draft unavailable: ...")`. The test therefore pins the failure surfacing through that handler, not an exception type reached by accident. Injected scan failure only; not a process interruption. |
| Interrupted upgrade, process level | None. | none | A process-level upgrade or fault harness on an installed build. | Not claimed. The interrupted cache download test (`core/src/test/kotlin/ai/pickyour/core/cache/VerifiedArtifactCacheRecoverySequenceTest.kt`, line 24) is not an upgrade. |
| Predecessor records, data level | `predecessor guest and UUID records keep identities pins histories context and selection` (`core/src/test/kotlin/ai/pickyour/core/preview/PreviewDraftLibraryUpgradeTest.kt`, line 19). Migration fixtures: `exactPrivateMigrationCases` (`core/src/test/kotlin/ai/pickyour/core/conformance/LocalMigrationFixtureTest.kt`, line 28). | JVM | Nothing for these data checks. | Data only. No installed upgrade is run. |
| Release-to-release upgrade with retained data, installed | None. The only version is `0.0.1-synthetic` (`preview/build.gradle.kts`, line 21). The hosted install is a fresh install with no `-r` flag (`scripts/android_emulator_smoke.py`, line 2754). | none | A baseline release and its retained signed artifact. This is an open release decision. | Not claimed. |

### Navigation and back

These cells are held by the navigation and lifecycle issue, [Android #76](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/76).

| Cell | What exists today | Evidence label | What it waits on | Limits |
|---|---|---|---|---|
| Cold external entry by an explicit view intent | `componentRoute` accepts only an explicit `ACTION_VIEW` with no type, clip data, selector or grant flags (`PreviewActivity.kt`, lines 501 to 506). The manifest declares only the MAIN and LAUNCHER filter (`preview/src/main/AndroidManifest.xml`, lines 7 to 10). Tests in `IncomingComponentLinkActivityTest.kt`: line 176 and line 210. | JVM-simulated Activity | The external-entry and back journeys (navigation and lifecycle issue). | No App Link and no verified deep link are declared. |
| Route restore for a component link across recreation | `PreviewComponentRoute.restore` in the saved-state path (`PreviewActivity.kt`, lines 155 to 158). Test `coldComponentLinkStaysUnboundAcrossRecreationUntilAnExplicitLocalChoice` (`IncomingComponentLinkActivityTest.kt`, line 176). | JVM-simulated Activity | Route identities for the other screens (below). | Only the component link has a route type. |
| Stable routes for the catalog, editor, library, comparison and shared-entry screens | None. The preview and core main sources have no navigation library and no navigation host (checked by search). | none | The navigation and lifecycle issue. | Not claimed. |
| Back on the route stack, API 31 and later | The source comment at `PreviewActivity.kt`, line 1725, says "API 31+ retains the platform's task-background/predictive Back behavior unchanged." No check in this matrix covers route-stack Back. | none | The navigation and lifecycle issue. | Not claimed. |

## Planned checks, not added by this change

This change adds the three test files named in the matrix and no other test; the third is `PreviewWindowDensityInsetsActivityTest.kt`, whose four rows at 360 × 800 dp and 600 × 900 dp are the matrix rows above. The checks below are planned only: no test is written for them and no result is recorded. Each earns the label shown only when a recorded run passes.

- JVM-simulated Activity: a check at SDK 26 for the legacy Back path.
- emulator (hosted lane): a kill during a pending edit, and a HOME, wait, return case.
- emulator (hosted lane): one image for each API from 26 to 34 and from 36 to 37.

## Not claimed

- Physical devices (P1 and P2), including physical rotation, live resize, backgrounding, low-memory behavior, process death under load, and assistive technology.
- Installed behavior beyond the four cases recorded for the hosted job, and any result from a source revision other than the one a recorded run names.
- Production behavior, store delivery or any release decision.
- Foldable and other form factors outside the selected target.
- Low-memory death.
- Power loss.
- Installed upgrade from an older build.

## How to refresh

Re-read the [acceptance baseline](ACCEPTANCE_BASELINE.md) whenever the target SDK or the supported API range changes. The baseline itself says: "At release review, re-read the latest public platform and official support pages." If a newer public API becomes current, add it through a reviewed update of this matrix. Re-read the [hosted job](../.github/workflows/core.yml) after any change to its image, API level or scenarios, and record a new hosted run before changing any label in the tables above.
