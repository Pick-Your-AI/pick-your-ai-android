# Adaptive form width

This is a partial slice of [Android #80](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/80),
adaptive layouts. It defines how the preview's main form uses the window's width at the
width classes that the [acceptance baseline](ACCEPTANCE_BASELINE.md) selects, and implements
that behavior. It does not accept #80 and claims no emulator, installed or physical-device result.

## Behavior by width class

The baseline's width boundaries are 600, 840, 1200 and 1600 dp (its source S3). The width is the
width the form is actually given: the window minus the system-window insets that the scroll
viewport already applies (see [system bars](PREVIEW_SYSTEM_BARS.md)). The form never reads the
screen size, so split-screen, freeform and inset changes use the same rule.

| Width given to the form | Form width | Position |
|---|---|---|
| Compact, below 600 dp | Fills the width | From the start edge |
| Medium, 600 to 839 dp | Fills the width | From the start edge |
| Expanded and wider, 840 dp or more | 840 dp | Centred |

840 dp includes the form's existing 24 dp design spacing on each side. It equals the first expanded
width, so an expanded, large or extra-large window shows the same form geometry as the widest medium
window instead of stretching text fields and buttons across up to 1600 dp. The form keeps one column
and one route in every class; the children, their order, focus order, saved state and the 24 dp
spacing are unchanged. Centring is symmetric, so right-to-left layouts match left-to-right ones.

`PreviewFormLayout` (in `preview/src/main/kotlin/ai/pickyour/android/preview/PreviewFormLayout.kt`)
clamps only a width wider than 840 dp, keeping the parent's measure mode, and the scroll viewport
centres it with `Gravity.CENTER_HORIZONTAL`. A size change still recreates the Activity, as the
[device and lifecycle matrix](DEVICE_LIFECYCLE_MATRIX.md) records, and the existing pending-input
recovery runs unchanged.

## Checks

`PreviewFormWidthActivityTest` (`preview/src/test/kotlin/ai/pickyour/android/preview/`) runs the
actual Activity under Robolectric at SDK 28. Its twelve tests cover:

- the form width and start at 320, 600, 839, 840, 1200 and 1600 dp windows;
- a landscape navigation-bar inset that leaves 820 dp (the form fills it) and a 48 dp start inset at
  1600 dp (the form is centred inside the protected viewport);
- right-to-left centring and a 2x density window, where the limit is 840 dp, not 840 px;
- a recreation from 600 dp to 1200 dp and back, with pending title and objective, the saved baseline
  and the stored title unchanged, and the form adapting each time;
- the width clamp itself for exact, limited and unspecified offers.

Each layout row also checks that window insets stay on the viewport, the 24 dp spacing stays on the
form, the save button and title field sit inside the form's spacing, and the pending title and its
selection are untouched. The core workflow requires all twelve names in the suite's report.

These are JVM-simulated Activity checks. Each layout row lays the scroll viewport out by hand at the
row's size, as the other window-size tests do; Robolectric does not resize a live window.

## Separate windows

The separate inspection and comparison windows follow the same limit. They are the catalog detail,
comparison, price and source browsers, the alternative, cost and resource inspections, the revision
comparison and the findings navigator. The platform sizes each of these alert windows from its
content and from a minimum share of the display, so on an expanded window a long value, or that
minimum share alone on a tall extra large display (72% of the width in portrait, 864 dp of a 1200 dp
display), could stretch the window past the form.

| Width the window is laid out at | Window width |
|---|---|
| 840 dp or less | Unchanged: the width the platform gives it |
| More than 840 dp | 840 dp, centred by the platform |

`limitPreviewWindowWidth` (in `preview/src/main/kotlin/ai/pickyour/android/preview/PreviewWindowWidth.kt`)
runs before each draw of a shown window. When the window was laid out wider than 840 dp, it gives the
window exactly 840 dp and skips that draw, so the wide frame is never shown. The 840 dp includes the
window's own background inset. Like the form, it reads the width the window was actually laid out at,
never the screen size. Compact and medium windows, and short windows that stay under 840 dp, keep the
platform's width. The window's height, content, order, focus, scroll position and dismissal are unchanged.

`PreviewWindowWidthActivityTest` (`preview/src/test/kotlin/ai/pickyour/android/preview/`) runs under
Robolectric at SDK 28. Its eight tests cover the limit itself (including 2x and 2.625x densities and a
window already held at 840 dp, which is never asked again); a long value at 600 and 839 dp (unchanged)
and at 1200 dp (held at 840 dp); a short value in a tall 1200 by 1600 dp window, where the minimum
share alone lays it out at 864 dp (held at 840 dp); a 2x density window held at 840 dp, not 840 px;
the actual catalog detail browser
at 1600 dp; and a dismissed window, which is not resized. Each held row first checks that the
platform's own pass after showing has held the window, then gives the window back its wrapping width
and lays it out by hand twice, as the platform would: first with the whole display offered, where the
window must grow past 840 dp and the wide draw must be skipped, then at exactly 840 dp, where it is
drawn. The core workflow requires all eight names in the
suite's report.

## Left for #80

- Live resize, split-screen and rotation on the EW35/EW37 resizable emulators, and the P2 tablet.
- Keyboard (IME) transitions, display cutouts and gesture navigation on installed builds.
- Navigation behavior by width class (for example a rail or two panes), which depends on the
  navigation and lifecycle work in [#76](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/76).
- Width inside the other dialogs, which keep the platform's width: editors, pickers, choice lists and
  notices, and these inspection windows: the library revision comparison, the snapshot inspection, the
  finding detail, and the current check's detail, selection and full text windows. The summary is part
  of the form and already follows the form's limit.
- The Taskbar modal contrast follow-up in [#778](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/778).
- Android UX/accessibility review and the acceptance record named in the issue.
