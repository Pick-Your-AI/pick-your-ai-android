# Saved-draft check status announcements

Part of [#101](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/101)
(Android 09.03: Findings and remediation), for one clause of its fourth
implementation step: result-change announcements without flooding them during
recalculation.

## What changed

The saved-draft check status (`R.id.current_draft_check_status`) is a polite
live region, and the draft summary shows a plain copy of the same sentence
(`R.id.draft_summary_evaluation`, not a live region). Every edit to the draft
re-renders the check section, and before this change each re-render set the
same "unavailable while editing" sentence on the live region again, once per
keystroke, and copied it to the summary again. Setting a live region's text is
what asks an accessibility service to read it.

`CurrentDraftCheckSection` now sets its status, and passes it to the summary,
only when the words differ from what is already shown. The summary copy stays
a plain view; whether it should ever announce is not changed here. A real change (editing,
rechecking, a completed result, a withheld result, the screen going inactive)
still updates both views once. The check's state machine, outcomes, counts,
affected-selection line, Retry and Inspect are unchanged.

## Tests

`CurrentDraftCheckAnnouncementTest` (Robolectric, SDK 28) has two cases:

- `repeatedSameReasonRendersKeepTheStatusTextAndSendItOnOnlyWhenTheWordsChange`:
  five repeated editing renders set no text on the live region and send nothing
  more to the summary; a different reason and the return to editing each set and
  send exactly once.
- `typingIntoTheDraftTitleSetsTheCheckStatusAndItsSummaryCopyOnlyOnTheFirstKeystroke`:
  in the real `PreviewActivity`, after a completed check, the first keystroke in
  the title sets the editing sentence once on each view and the next twelve
  keystrokes set neither again.

Both cases count every text assignment with a `TextWatcher`, which a
`TextView` notifies even when the new words equal the old ones, so they fail
on the earlier code that re-set the same sentence.

The android-preview job requires both named cases to run and pass.

## Limits

This is simulated Android. It does not establish what TalkBack or another
service actually speaks on an installed device, and it does not cover the
other live regions in the preview (catalog, snapshot, cost and resource
inspection). Accessible grouping and navigation of findings, the remaining
#101 criteria, the receiving review and the acceptance record
`docs/delivery/android/work-packages/09.03.md` in the website repository stay
open.
