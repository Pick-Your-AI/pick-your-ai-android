<!-- showcase:banner:start -->
<p align="center">
  <img src="docs/images/banner.png" alt="pick-your-ai-android by Pick Your AI" width="100%">
</p>
<!-- showcase:banner:end -->

<!-- showcase:nav:start -->
**Pick Your AI** · [All repositories](https://github.com/Pick-Your-AI) · [Docs](docs/) · [Contributing](CONTRIBUTING.md) · [Security](https://github.com/Pick-Your-AI/.github/blob/main/SECURITY.md)
<!-- showcase:nav:end -->

<div align="center">

# Pick Your AI — Android

<!-- showcase:badges:start -->
![Language Kotlin](https://img.shields.io/badge/language-Kotlin-115E59)
![Type Mobile app](https://img.shields.io/badge/type-Mobile%20app-0F766E)
![License MIT](https://img.shields.io/badge/license-MIT-115E59)
<!-- showcase:badges:end -->

<!-- showcase:tagline:start -->
**Android planning client for Pick Your AI; delivery tracked in Project 4.**
<!-- showcase:tagline:end -->

</div>

---

## About

The Android planning client for **Pick Your AI** (a volunteer project that is being set up as a non-profit) for discovering, configuring, checking, costing, comparing, and sharing AI stacks. The mobile device is not automatically the inference target.

> [!NOTE]
> **Unreleased, unsigned preview status.** This repository contains a testable Kotlin/JVM `:core` module, an immutable frozen-v1 contract bundle, and an opt-in Android diagnostic `:preview` module that builds an **unsigned debug APK** validating a bundled synthetic fixture. There is **no signed installable product, production backend, or public release yet**. Unknown information is never treated as compatible.

The [repository scope record](docs/REPOSITORY_SCOPE.md) records the adopted Kotlin/JVM core and native Android Views preview. The [foundation review package](docs/proposals/README.md) and [accepted foundation integration record](docs/delivery/android/epics/01.md) document the reviewed product, client, and service decisions. Conditional services, installed-product validation, and release retain their own implementation and acceptance requirements.

The [data inventory and threat model](docs/security/DATA_INVENTORY_AND_THREAT_MODEL.md) maps the implemented local preview and planned service flows to privacy/security controls and verification work. [Android #23's accepted receiving record](docs/delivery/android/work-packages/14.01.md) records the completed inventory and threat-model design, with explicit implementation and verification requirements for enabling affected data flows.

- [Delivery Project 4](https://github.com/orgs/Pick-Your-AI/projects/4) and program [Pick-Your-AI/pick-your-ai-android#1](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/1).
- Repository and framework decision: [Pick-Your-AI/pick-your-ai-android#34](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/34). The [accepted native repository/module decision](docs/delivery/android/work-packages/01.03.md) selects the bounded Kotlin core, platform Views, and local store; product, device, and release requirements remain explicit in the scope record.
- Shared-service decision: [Pick-Your-AI/pick-your-ai-android#35](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/35); reuse canonical services rather than create a competing backend.
- [Repository scope](docs/REPOSITORY_SCOPE.md), [module registry](modules.toml), [vocabulary index](INDEX.md), [glossary](GLOSSARY.md), [contributing](CONTRIBUTING.md), [agent instructions](AGENTS.md), [MIT license](LICENSE).
- [Local help and public app-bug/evidence-correction reports](SUPPORT.md); private reporting and direct in-app support submission remain unavailable.

## Install

Prerequisites for local contract and `:core` JVM verification:

- **JDK** and Gradle wrapper (`./gradlew`, SHA-256 pinned in `gradle/wrapper/wrapper.sha256`)
- **Python 3.12+** with pinned validator dependencies (`requirements-contracts.txt` / `requirements-contracts.lock`)
- **Android SDK** (optional — required only when opting into `-PandroidPreview=true` for `:preview`)

```bash
git clone https://github.com/Pick-Your-AI/pick-your-ai-android.git
cd pick-your-ai-android
python -m pip install --require-hashes -r requirements-contracts.lock
```

## Features

- **Kotlin/JVM `:core` (`core/`):** 14 registered packages under `ai.pickyour.core` implementing deterministic compatibility evaluation, cost and resource estimate inspection, paged catalog search, local draft history and forking from frozen builds, policy-bound HTTPS transport, and asynchronous analysis boundaries ([docs/CORE_FOUNDATION.md](docs/CORE_FOUNDATION.md)).
- **Opt-in Android diagnostic `:preview` (`preview/`):** Native Android Views unsigned debug APK validating bundled synthetic fixtures, recreation input survival, 840 dp inspection/comparison layouts, and device lifecycle rules ([docs/ANDROID_PREVIEW.md](docs/ANDROID_PREVIEW.md), [docs/DEVICE_LIFECYCLE_MATRIX.md](docs/DEVICE_LIFECYCLE_MATRIX.md)).
- **Frozen v1 contract bundle (`contracts/v1/`):** Immutable 43-file `ai-builder-contract-v1` import verified by `scripts/check_contracts.py` and cross-client conformance fixtures.
- **Security, privacy, and incident runbooks:** Automated shipped-source CI guards covering logging sinks, private storage, certificate/hostname validation, signing material, outgoing intents, text-input privacy, and crash side channels, plus [incident and restore runbooks](docs/INCIDENT_AND_RESTORE_RUNBOOKS.md) checked by `scripts/check_incident_runbook.py` and the [compatibility register](docs/COMPATIBILITY_REGISTER.md).

### Repository layout

| Path | Responsibility |
| --- | --- |
| `core/` | Testable Kotlin/JVM client core (`:core` Gradle module) |
| `preview/` | Opt-in native Android Views unsigned debug preview (`-PandroidPreview=true`) |
| `contracts/v1/` | Immutable imported `ai-builder-contract-v1` schemas, baseline rules, and fixtures |
| `scripts/` | Python contract, conformance, incident-runbook, compatibility-register, SBOM, and shipped-source guard scripts (`scripts/tests/`) |
| `tests/` | Fail-closed tamper and reference conformance tests |
| `docs/` | Core foundation, Android preview, incident & restore runbooks, compatibility register, security threat model, and delivery records (`docs/delivery/`) |
| `modules.toml`, `INDEX.md`, `GLOSSARY.md` | Module boundaries, vocabulary index, and planning glossary |

## Platforms

- **JVM (headless):** `:core` unit and contract verification run without an Android SDK.
- **Android (opt-in debug preview only):** `:preview` builds an unsigned debug APK when explicitly enabled (`-PandroidPreview=true`); signed production builds and Google Play distribution are not enabled.

## Quick Start

Verify wrapper integrity, Python contract/guard checks, and the Kotlin/JVM `:core` module:

```bash
sha256sum --check gradle/wrapper/wrapper.sha256
python scripts/check_contracts.py
python -m unittest discover -s tests -v
python -m unittest discover -s scripts/tests -p 'test_android*.py' -v
python scripts/check_incident_runbook.py
python scripts/check_compatibility_register.py
./gradlew --no-daemon --dependency-verification=strict --init-script scripts/runtime_inventory.init.gradle.kts :core:check :core:assemble runtimeInventory
```

## Build

To include the opt-in Android Views diagnostic preview (requires an installed Android SDK):

```bash
./gradlew --no-daemon --dependency-verification=strict -PandroidPreview=true :preview:assembleDebug
```

CI workflows in `.github/workflows/`: `core.yml` (frozen contracts, JVM core, security/privacy guards, SBOM), `secrets.yml`, `brand-check.yml` (`warn` mode, all 6 checks), and `pullfrog.yml`.

## Status

- **Active preview development under [Project 4](https://github.com/orgs/Pick-Your-AI/projects/4):** Core logic, frozen-v1 contract verification, security/privacy source guards, and unsigned debug preview diagnostics are under active iteration.
- **Not a shipped app:** No signed APK/AAB, production backend, live vendor catalog, or store listing exists yet. Passing synthetic fixture checks do not certify device or release readiness.

## Notes

### Maintainer execution guidance

Use the [platform program prompt](https://github.com/Pick-Your-AI/pick-your-ai-research/blob/da3c6045f84260506bd326bb24ddfa8a7e6a23e8/prompts/mobile/ANDROID.md), [shared rules](https://github.com/Pick-Your-AI/pick-your-ai-research/blob/da3c6045f84260506bd326bb24ddfa8a7e6a23e8/prompts/mobile/SHARED.md), [launch instructions](https://github.com/Pick-Your-AI/pick-your-ai-research/blob/da3c6045f84260506bd326bb24ddfa8a7e6a23e8/prompts/mobile/README.md), and [issue/acceptance/handoff index](https://github.com/Pick-Your-AI/pick-your-ai-research/blob/da3c6045f84260506bd326bb24ddfa8a7e6a23e8/prompts/mobile/INDEX.md). These immutable links reference the reviewed migration guidance from [research PR 111](https://github.com/Pick-Your-AI/pick-your-ai-research/pull/111), merged on 2026-10-18 at `da3c6045f84260506bd326bb24ddfa8a7e6a23e8`. It reconciles transferred issue identities and preserves the original guidance's implementation and acceptance boundaries.

Planning issues now live in `Pick-Your-AI/pick-your-ai-android`. Refresh live assignees, native parents, prerequisites, Project fields, active work and linked PRs before execution. Do not create duplicate tracking or controllers. Repository creation does not launch a campaign or satisfy a delivery acceptance criterion.

The issue migration preserves the original history and native relationships. The reviewed placement ADRs linked from the [repository scope record](docs/REPOSITORY_SCOPE.md) place only their named acceptance records in this Android repository. Other website acceptance-record locations remain authoritative until their own scoped placement decision changes them; Apple filenames retain their separate ADR requirements.

### Contributor routing

For a blocked decision, use [the repository routing procedure](CONTRIBUTING.md#routing-decisions).
Start with the existing issue and its accepted owner; preserve its scope and evidence requirements.

## License

Code and documentation are licensed under the MIT License; see [LICENSE](LICENSE).
