# Seeded-secret inspection of the packaged preview

Part of [#89](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/89), whose
validation asks to "inspect release artifacts, diagnostic output and backup/restore
behavior with seeded secrets and private build metadata", and whose acceptance asks
that an artifact inspection find "no embedded service credentials".

The source guards look at where a secret could be wired into the build:
[`check_signing_material.py`](../scripts/check_signing_material.py) for signing and
secret-named build configuration, and the pinned scanner in
[`check_secrets.py`](../scripts/check_secrets.py) for secret values in history.
[`check_packaged_secrets.py`](../scripts/check_packaged_secrets.py) looks at what
actually came out of the build.

## How the preview job runs it

1. **Seed**, right before Gradle builds the preview. Three fresh, random, fake
   credentials go where real ones usually sit:

   | Seed | Where it lives during the build | What could pick it up |
   | --- | --- | --- |
   | `seeded-environment-variable` | `PYAI_SEEDED_SERVICE_TOKEN` environment variable | `System.getenv`, `providers.environmentVariable` |
   | `seeded-gradle-project-property` | `ORG_GRADLE_PROJECT_pyaiSeededApiKey`, which Gradle exposes as the project property `pyaiSeededApiKey` | `providers.gradleProperty`, `findProperty`, `-P` handling |
   | `seeded-gradle-user-home-property` | `pyaiSeededSigningPassword` in the Gradle user home's `gradle.properties` | the usual place for signing passwords |

   The values are written to `$GITHUB_ENV` for the rest of the job and masked in its
   log. They are made again on every run and are not real credentials.

2. **Inspect**, after `:preview:assembleDebug` and the packaged policy check. Every
   entry of `preview-debug-unsigned.apk` is read decompressed, one level of any archive
   packed inside it is opened too, and the raw APK bytes (including the archive
   comment) are searched. A check fails when the random part of any seed appears in
   UTF-8, UTF-16LE or UTF-16BE, in lower or upper case, in an entry's content or name.
   It also fails when the runner's home directory, workspace path, temporary directory
   or host name appears, because a build path or machine name in an APK tells anyone
   who unzips it about the build machine. A path shorter than six characters, or a
   generic host name such as `localhost`, is reported as skipped rather than searched.

The inspection fails closed. A missing or malformed seed, a Gradle user home that no
longer carries the seeded property, or an APK older than the seed fails the step, so
removing the seed step, or moving it after the build, can't turn the check into a
silent pass. The regressions also pin the wiring in `core.yml`: exactly one seed step
before every Gradle build in the preview job, exactly one inspection of the same
`preview-debug-unsigned.apk` that the job hashes and hands off, neither step
conditional or allowed to fail, and no Gradle run after the inspection, so dropping,
reordering or redirecting either step fails the Core job. Findings name only the seed
or metadata kind and the APK entry, as an `entry #N` index when the name has unusual
characters or itself carries a seed or path; no seed, path or other APK text is
printed.

The synthetic regressions in
[`test_android_packaged_secrets.py`](../scripts/tests/test_android_packaged_secrets.py)
run in the Core job's `test_android*.py` discovery and again before the inspection.
They prove each seed is caught in a compressed dex, a UTF-16 string pool, upper case,
a nested jar, an entry name and the archive comment, that build-machine paths and the
host name are caught, and that nothing secret reaches the output, including when the
leak is in an entry's name.

## What this does not prove

- The preview has no release variant (`preview/build.gradle.kts` disables release), so
  this inspects the packaged debug preview, not a signed release. A release pipeline
  ([#91](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/91)) should run
  the same inspection on its artifact.
- It finds only what was seeded. A secret that reaches the build some other way, or a
  transformed value (base64, hashed, split), is outside this check.
- It does not run the app, inspect diagnostic exports on a device, or exercise backup
  and restore. Those #89 criteria stay open, as do Keystore and session-secret
  protection, which only apply once secret material exists in the app.
- Security and privacy reviewer acceptance for #89 is not established here.
