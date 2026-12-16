# Saved-draft check status announcements

Part of [#101](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/101)
(Android 09.03: Findings and remediation), for one clause of its fourth
implementation step: result-change announcements without flooding them during
recalculation.

## What changed

The saved-draft check status (`R.id.current_draft_check_status`) and the
summary's copy of it (`R.id.draft_summary_evaluation`) are both polite live
regions. Every edit to the draft re-renders the check section, and before this
change each re-render set the same "unavailable while editing" sentence on both
views again, once per keystroke. Setting a live region's text is what asks an
accessibility service to read it.

`CurrentDraftCheckSection` now sets its status, and passes it to the summary,
only when the words differ from what is already shown. A real change (editing,
rechecking, a completed result, a withheld result, the screen going inactive)
still updates both views once. The check's state machine, outcomes, counts,
affected-selection line, Retry and Inspect are unchanged.

## Tests

`CurrentDraftCheckAnnouncementTest` (Robolectric, SDK 28) has two cases:

- `repeatedSameReasonRendersKeepTheStatusTextAndSendItOnOnlyWhenTheWordsChange`:
  five repeated editing renders keep the same text object on the live region and
  send nothing more to the summary; a different reason and the return to editing
  each send exactly once.
- `typingIntoTheDraftTitleKeepsBothPoliteStatusRegionsUnchangedAfterTheFirstKeystroke`:
  in the real `PreviewActivity`, after a completed check, the first keystroke in
  the title moves both views to the editing sentence and the next twelve
  keystrokes leave both text objects untouched.

The android-preview job requires both named cases to run and pass.

## Limits

This is simulated Android. It does not establish what TalkBack or another
service actually speaks on an installed device, and it does not cover the
other live regions in the preview (catalog, snapshot, cost and resource
inspection). Accessible grouping and navigation of findings, the remaining
#101 criteria, the receiving review and the acceptance record
`docs/delivery/android/work-packages/09.03.md` in the website repository stay
open.
