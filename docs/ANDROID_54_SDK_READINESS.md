# Android #54: target SDK readiness recheck

Official sources checked **2026-12-14**. This is a bounded recheck of the
platform and Play requirements in the [policy register](PLAY_POLICY_REGISTER.md),
not a release qualification or the canonical 16.02 receiving record.

- [Play target API requirements](https://developer.android.com/google/play/requirements/target-sdk):
  since 2026-08-31, new mobile apps and updates submitted to Play must target
  Android 16 (API 36) or higher. Existing-app availability has a separate API 35
  threshold; Wear OS, Automotive, TV and XR have different floors. The page
  describes an extension to 2026-11-01; no project extension is established.
- [16 KB page sizes](https://developer.android.com/guide/practices/page-sizes):
  Play apps targeting API 35 or higher must support 16 KB pages on 64-bit
  devices. The page says unsupported updates cannot be released from 2027-02-01.
  Native code can arrive through dependencies; inspect the selected candidate's
  packaged libraries and alignment, and test in a verified 16 KB environment.
- [Android 16 target-specific behavior](https://developer.android.com/about/versions/16/behavior-changes-16):
  on Android 16, an API 36 target cannot opt out of edge-to-edge enforcement;
  predictive back system animations are enabled by default. The page also
  describes changes to orientation and resizing on qualifying large displays.
  Check the documented exceptions and the separate all-app behavior changes.

The unsigned preview's configuration is not a product support decision or a
signed release candidate. Choose `minSdk` separately from the target, and
recheck the official requirements before submission. The actual publisher,
track, release dependency graph, device behavior, conditional policy decisions
and receiving review remain to be established for the selected candidate. See
[Android #54](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/54)
for the full acceptance criteria and prerequisites.
