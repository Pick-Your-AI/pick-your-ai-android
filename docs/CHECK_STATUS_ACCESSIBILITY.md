# Saved-draft check status without colour and at large text

This bounded contribution to [Android #64](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/64)
covers one acceptance criterion for one existing control: "Critical status remains
understandable without color and at supported large-text settings without clipped
controls", for the saved-draft check section (`CurrentDraftCheckSection`). It adds
regression tests and a CI gate. No product source, string, colour or layout changes.

## What the tests pin

The section's status already says its meaning in words. The tests keep it that way:

- **Words, not colour.** A completed check states the count of each outcome by name
  (`pass`, `fail`, `unknown`, `skipped`) and the saved revision. When the check
  cannot be confirmed, the status changes to the failure sentence
  (`current_check_failed`). Across that change every text in the section keeps the
  same text colour, no background and no icon, so the state is never carried by
  colour or decoration. Inspect is disabled once nothing current can be inspected,
  and the status keeps its polite live region.
- **Each finding by name.** Every row in the findings list reads
  `rule · outcome · severity`, and the detail of a failing rule has its own
  `Outcome:` and `Severity:` lines, so `fail` and the severity are words on screen.
- **Complete at 200% font.** At a 2.0 font scale, in a 320 × 640 dp right-to-left
  Arabic-locale window and in an 840 × 360 dp left-to-right window, for both the
  completed and the failed status: every text in the section lays out every
  character with no ellipsis and no vertical clipping, and the status, Retry and
  Inspect controls can each be brought fully into view. Retry and Inspect stay at
  least 48 × 48 dp and focusable.

The suite is `CurrentDraftCheckStatusAccessibilityActivityTest`, four cases. The
unsigned preview workflow requires all four by name and fails on a missing, failed,
errored or skipped case.

## Limits

These are Android API 28 JVM simulations (Robolectric). They do not establish an
installed TalkBack announcement, keyboard traversal, measured contrast, a physical
device or the supported device matrix. The other status surfaces (the summary,
retained snapshots, recorded findings and comparisons) are not covered by this
change. #64's component library, its other criteria and its receiving review stay
open, and its canonical receiving record remains
`docs/delivery/android/work-packages/06.02.md` in `pickyour.ai`; this note does not
move it or change any criterion status.
