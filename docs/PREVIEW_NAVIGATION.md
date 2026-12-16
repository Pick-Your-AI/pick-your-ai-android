# Preview navigation route model

Part of [#76](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/76).
This is the SDK-independent route model that the issue's first, second and fourth
implementation steps need. It lives in `core` as
[`PreviewNavigation.kt`](../core/src/main/kotlin/ai/pickyour/core/preview/PreviewNavigation.kt)
with [tests](../core/src/test/kotlin/ai/pickyour/core/preview/PreviewNavigationTest.kt).
It is not yet wired into `PreviewActivity`, and it is not installed-device,
process-death or task-stack evidence.

## Stable routes

| Destination | Saved token | Bound build | Up parent |
| --- | --- | --- | --- |
| Catalog | `catalog` | none | none (root) |
| Library | `library` | none | Catalog |
| Builder | `builder:<local draft ID>` | one local draft | Library |
| Comparison | `comparison:<local draft ID>` | the same draft as its editor | that Builder |
| Shared entry | `shared` | none; holds no token | Catalog |

Saved state is the versioned list `v1, <token>, ...`. The local draft ID is the
existing directory identity (`guest-draft` or `draft-<uuid>`), never a title,
account or share token. A route never selects the active draft, acknowledges a
save or grants fetch, share or edit authority. Transient screen state (query
text, scroll, open dialogs, pending field text) stays with each section's own
saved state.

## Back, Up and external entry

- **Back** is chronological. At the catalog root it is refused so the platform
  default (finish or background the task) applies.
- **Up** is hierarchical: it returns to the parent above, adding it when it is
  not in the history.
- Each destination appears at most once. Re-entering an open destination returns
  to it, so there is never a second editor. Opening another build replaces the
  editor and its comparison.
- A comparison opens only above the editor of the same build, with no shared
  view between them.
- Every move reports the routes it removes. A caller holding pending editor input
  applies its existing Stay/Leave guard before committing a move whose
  `removesEditor` is true.
- External entry admits only the catalog and the read-only shared view. A warm
  shared entry keeps the editor underneath, so Back returns to it with its
  pending fields, only when the shared view is not already in history. A warm
  catalog entry, or a shared view already below the editor, returns to that
  route and reports `removesEditor = true`, so the caller applies its Stay/Leave
  guard first. A launcher re-tap keeps the existing local-entry path and must not
  go through `receiveExternal(Catalog)`. External Builder, Comparison and Library targets are refused, so an
  incoming target can never open or replace a local build. No App Link authority
  or shared-build URI is defined here.

## Restoration and invalid targets

`restore` accepts the exact saved list or resets to the catalog root as a whole;
it never keeps a partially valid history. After restoring, `reconcile` checks the
editor route against the durable active-draft pointer and the caller's read of
local storage. A route whose build is missing, pending deletion, unreadable, or
does not match the active draft (or whose identity is unresolved) is dropped with
everything above it, and the user lands on the library to choose. It is never
redirected to another build.

The caller resolves an absent active pointer to the legacy `guest-draft` before
calling `reconcile`, as the preview's cold start already does, so a recreated
guest editor is kept. Passing `null` means only an identity that truly cannot be
resolved, and drops the editor as `IDENTITY_UNRESOLVED`.

## Remaining #76 work

- Wire this model into `PreviewActivity` saved state, Back dispatch and the
  existing incoming-entry fence.
- Observe installed rotation, backgrounding, process death and relaunch during
  editing on this model, plus accessibility, as the issue's acceptance requires.
- Verified App Links and remote share behavior keep their dedicated issues.
- The #67 prerequisite and the 02.03 receiving record are unchanged.
