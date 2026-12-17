# ADR 0016: Hold the app's look values in one res-only module until wiring is allowed

Date: 2026-12-12. Status: proposed; effective upon normal reviewed delivery of this
ADR into Android main.

## Authority and actual inspected inputs

The maintainer authorized focused project implementation, engineering decisions and
reviewed publication for the Android issues this repository now owns. The website
(Pick-Your-AI/pickyour.ai) publishes its look as design tokens in its
`src/styles/brand/tokens.css` (`--color-*` properties, palette values one-to-one) and
the type scale and spacing steps used by its styles.

Today the preview writes its look inline: 19 `textSize` sites (13 direct literals, 5
heading-conditional and 1 taking a variable) and 62 `dp()` occurrences on 35 lines in
`preview/src/main/kotlin`. Those literals are the whole set of named places the
values below can be read at. No radius literal exists in the preview sources, so no
radius value is proposed.

This decision places Android's look values in one resource-only tree with a build-time
rule tying every value to the code that reads it; it selects no new module wiring, no
code change and no Gradle change.

## Decision and alternatives

One new resource tree, `config/src/main/res/`, holds the app's look values, values
only: `values/colors.xml`, `values-night/colors.xml` and `values/dimens.xml`. The
module is registered in `modules.toml` with `status = "future"`: the entry and its
comment exist so the tree has a name and a description, but registering it as a Gradle
module is deliberately not part of this slice.

### The consumer rule

Every value carries a `<!-- consumer: path#anchor -->` comment on the line before it,
naming the code that reads the value: the path of the consuming file relative to the
tree, and an anchor that occurs in that file's text. `scripts/check_config_consumers.py`
enforces the rule at build time with two rules: RULE 1, every value names a consumer,
the consumer path exists inside the tree, is a .kt, .kts, .java or .xml file outside docs/,
scripts/, hidden folders and tests and is not reached through a symlink, and the anchor
occurs in it; RULE 2, the
module holds one-level `values*/` XML only (a `values*` folder may carry any number of
qualifiers, such as `values-night-v27`), so no code, scripts, tests, or values at a
deeper path can be smuggled in. The checker parses each values file as XML: every
direct child of `<resources>` is a value, whatever line it opens on, the `<item>`s
nested in a `<style>`, `<array>` or `<plurals>` belong to that one value, and a file
that is not well-formed XML with a `<resources>` root is red. The checker runs in the
plain Python unit test tier
(`scripts/tests/test_android_config_consumers.py`, 42 tests) and in CI's
`test_android*.py` pattern, so the rule holds with no Gradle wiring at all. A value
with no consumer is red on the spot, so no value can sit in the tree without code that
reads it. The checker does not compare values with the website; that mapping is the
table below, checked at review.

### The colours (12)

One-to-one from the website's semantic colour tokens, light theme in `values/colors.xml`
and the five that differ in `values-night/colors.xml` (the token's name minus the
`color-` prefix, prefixed `pyai_color_`). The literal values and the website property
and line each maps to:

| token | value (light) | website property | line | night value | line |
|---|---|---|---|---|---|
| pyai_color_bg | #f4f8f7 | --color-bg | 196 | #080e16 | 148 |
| pyai_color_surface | #ffffff | --color-surface | 198 | #101927 | 150 |
| pyai_color_text | #12302e | --color-text | 204 | #eaf2f3 | 156 |
| pyai_color_accent | #13775e | --color-accent | 207 | #69e5bd | 159 |
| pyai_color_focus | #13775e | --color-focus | 211 | #69e5bd | 163 |
| pyai_color_brand | #0f766e | --color-brand | 164 | same | 164 |
| pyai_color_on_brand | #ffffff | --color-on-brand | 165 | same | 165 |
| pyai_color_brand_dot | #fbbf24 | --color-brand-dot | 166 | same | 166 |
| pyai_color_preview_bg | #21113b | --color-preview-bg | 185 | same | 185 |
| pyai_color_preview_border | #4b286a | --color-preview-border | 186 | same | 186 |
| pyai_color_preview_text | #d7cee9 | --color-preview-text | 187 | same | 187 |
| pyai_color_preview_emphasis | #ffffff | --color-preview-emphasis | 188 | same | 188 |

The colour tokens' consumers are the styles they replace the stock look in:
`preview/src/main/res/values/styles.xml#PreviewTheme` for the eight app tokens (bg,
surface, text, accent, focus, brand, on_brand, brand_dot) and
`preview/src/main/res/values-v27/styles.xml#PreviewAlertDialogTheme` for the four
preview tokens.

### The type scale and spacing (10)

One entry per literal that has a named place today, each consumed at the current code
literal it will replace (path#anchor of the literal):

| token | value | the literal it replaces | occurrences |
|---|---|---|---|
| text_size_16 | 16sp | 16f | 3 (heading branch) |
| text_size_18 | 18sp | 18f | 6 (4 direct, 2 heading) |
| text_size_20 | 20sp | 20f | 5 (all heading) |
| text_size_22 | 22sp | 22f | 9 (direct) |
| spacing_6 | 6dp | dp(6) | 6 |
| spacing_8 | 8dp | dp(8) | 10 |
| spacing_12 | 12dp | dp(12) | 2 |
| spacing_16 | 16dp | dp(16) | 16 |
| spacing_20 | 20dp | dp(20) | 6 |
| spacing_48 | 48dp | dp(48) | 22 |

Each consumer comment names one site (one representative site) and the anchor is the literal
itself; the occurrence counts above are the full set the token will replace.

### Why not wired

Registering the module in the Gradle build edits pinned foundation inputs:
`settings.gradle.kts` and `preview/build.gradle.kts` are both pinned, CI-checked
files, and the pins can only move with the maintainer's decision on how they are
updated. Wiring is therefore a follow-up, not a silent side effect: the values tree,
the checker, the tests and the `modules.toml` entry ship now; the Gradle registration
and the Kotlin call-site edits wait for that answer. Until then the literals remain in
the code and the consumer comments are the link.

### What is not in this slice

- Fonts. `res/font` takes TTF or OTF, and the website ships WOFF2
  (dm-sans-var.woff2, space-grotesk-var.woff2, ibm-plex-mono-400.woff2,
  ibm-plex-mono-600.woff2, per the stylesheet's four self-hosted families: DM Sans,
  Space Grotesk, IBM Plex Mono, licensed SIL OFL 1.1). The binaries and the OFL
  licence text and the copyright notices are not part of this repository, and this
  change fetches nothing, so the three families WAIT on the maintainer; slice 1
  ships with the platform's system fonts. Shipping them later requires the font files
  plus the licence text and notices accompanying them.
- Radius: no radius literal exists in the preview sources today, so there is no value
  to add.
- Night values for the type scale and spacing: none differ between themes today, so
  `values-night` carries colours only.
- The theme switch to the new tokens: a code change that belongs with the wiring.

### Alternatives considered

Register the module in Gradle now and edit the pinned files: rejected, the pins are
foundation inputs and their update is the maintainer's decision. Ship the values
without the consumer comments: rejected, the link to the code is what keeps every value
tied to a place that reads it. Invent values for radius or the fonts: rejected, nothing
in the running code reads them.

## Receiving and completion

Receiving is normal reviewed delivery of this ADR together with the change it records:
the two colour files, the dimens file, the checker script and its test class, and the
`modules.toml` entry. The values are adopted on delivery; the Gradle wiring, the Kotlin
call-site edits and the three font families remain open items owned by the
maintainer's answers, and this ADR is amended when those answers land.
