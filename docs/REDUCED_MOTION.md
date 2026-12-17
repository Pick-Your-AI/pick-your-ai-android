# Reduced motion in the synthetic preview (#106, partial)

This bounded contribution to [Android #106](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/106)
covers the reduced-motion mode named in its first acceptance criterion. It adds an
automated source check; it changes no screen, string, resource or behaviour.

## What the preview does today

The synthetic preview owns no motion:

- `preview/src/main/res` has no `anim`, `animator` or `transition` resource
  directories and no animated drawables.
- Its theme, dialog theme, layouts and manifest set no window, activity, layout
  or state-list animation attributes. Dialog and activity transitions are the
  platform defaults.
- Its Kotlin source calls no animation, transition or animated-scroll API.
- The four places that bring a control into view with `requestRectangleOnScreen`
  (the catalog kind control after a kind is requested, catalog search after pin
  recovery, the workload field that objective guidance points to, and the T6
  planning heading) pass `true` for the `immediate` argument, so the content jumps into place
  instead of scrolling smoothly.

Because nothing in the app animates, a person who turns on **Remove animations**
(or sets animation scales to off) gets the same content, controls and focus order
as everyone else. There is no motion-only meaning to lose.

## The check

`scripts/check_preview_motion.py` reads every Kotlin, Java and XML file under
`preview/src/main` and fails, with a code and `path:line`, when it finds:

| Code | Meaning |
| --- | --- |
| `MOTION_RESOURCE_DIRECTORY` | An `anim*`, `animator*` or `transition*` resource directory. |
| `MOTION_ELEMENT` | An animated drawable or motion resource element, such as `<animated-vector>` or `<animation-list>`. |
| `MOTION_ATTRIBUTE` | A motion attribute, such as `android:animateLayoutChanges`, `android:stateListAnimator`, `android:windowAnimationStyle`, any `android:window…Transition` or `android:inAnimation`, or a reference to an animation resource, including the framework's (`@android:anim/…`). |
| `MOTION_API` | An animation or transition API (`ValueAnimator`, `ObjectAnimator`, `animate()`, `TransitionManager`, `startAnimation`, `postOnAnimation`, `overridePendingTransition`, `setCustomAnimations`, `ViewFlipper`/`ViewSwitcher`, `R.anim.…` and similar) or an animated scroll (`smoothScrollTo/By`, `fullScroll`, `pageScroll`, `arrowScroll`, `fling`, `Scroller`, `OverScroller`). |
| `ANIMATED_SCROLL_REQUEST` | A `requestRectangleOnScreen` or `requestChildRectangleOnScreen` call whose last argument is not `true` (a trailing comma is allowed). |
| `SYMLINK_NOT_INSPECTED` | A symbolic link to a file or directory under the preview source, which the check does not follow. |

Comments and string contents are ignored, so documentation that names an API
does not fail. Code inside a Kotlin string template (`"${…}"`) runs, so it is
still checked. A missing preview tree, or a tree with no source to inspect,
fails closed. The **Core verification** workflow runs the check and its
`scripts/tests/test_preview_motion.py` regressions on every pull request.

Run it locally:

```
python scripts/check_preview_motion.py
python -m unittest discover -s scripts/tests -p 'test_preview_motion.py' -v
```

The check is a guard, not a ban on motion. A change that needs animation should
add it together with behaviour that honours the system setting (for example
`ValueAnimator.areAnimatorsEnabled()`), a regression that exercises the setting,
and a reviewed update to this check and document.

## What this does not establish

| #106 acceptance criterion | This slice | Remaining acceptance |
| --- | --- | --- |
| Primary flows with TalkBack/font scale/RTL/keyboard/reduced motion and automated semantics checks. | An automated check that the preview owns no motion and scrolls focused content immediately. | Installed-device runs with animations removed, together with TalkBack, font scale, RTL and keyboard on the accepted layouts. |
| Each supported primary journey can be completed with the agreed assistive/input modes without hidden required controls or color-only meaning. | No control or meaning depends on motion today. | The agreed mode list and a journey-by-journey device record. |
| Automated checks and manual review evidence cover the release layouts, including error/unknown states and comparison content. | Source-level coverage of all preview code and resources. | Manual review evidence and release-layout coverage. |

Platform-owned motion is outside this check and is unverified: dialog window
transitions, ripples, the system back animation and the framework `ScrollView`'s
own keyboard scrolling. Whether each one stops when animations are removed needs
checking on an installed device. In particular, `ScrollView` D-pad and page
scrolling runs through `OverScroller`, which does not read the animator duration
scale, so it may still move smoothly with **Remove animations** on.

Existing partial evidence: the installed emulator smoke run
(`scripts/android_emulator_smoke.py`) already sets the window, transition and
animator duration scales to 0 before its journeys. That shows the journeys it
covers complete with animations off; it does not check TalkBack, font scale or
keyboard scrolling.
This is a static source check on the synthetic preview only; it makes no
installed-device, emulator, release or receiving-review claim and does not close
#106.
