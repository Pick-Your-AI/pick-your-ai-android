# Offline catalog correction verification

This is a synthetic verification example for the correction portion of #55,
using the reference fixture from #39. Run from the repository root:

```sh
python3 tests/reference/catalog_corrections_39/catalog_workflow.py tests/reference/catalog_corrections_39/scenario.json
python3 -m unittest discover -s tests/reference/catalog_maintenance_55 -v
python3 -m unittest discover -s tests/reference/catalog_corrections_39 -v
```

The first command prints JSON; the second checks the invocation and the example
below, while the third checks the underlying reference. All inputs are fictional
and local. No catalog, source feed, publication, or client state is changed.

In `views.new_release_leaves_old_pin.links.engine`, the saved record is
`engine-v1` with value `true`, and there are no notices. At
`views.first_correction.links.engine`, the saved record remains the same, while
`notice-1`, effective `2030-01-04T00:00:00Z`, identifies a superseding record
with value `false`. At `views.withdrawn_evidence.links.engine`, the saved record
still remains unchanged, and `notice-3` records a retraction with no replacement.
The recorded value is historical metadata; it must not be presented as the
current corrected value. The dates are fixture timestamps, not real events.

This example checks a reference replay, not an accepted operating procedure or
product delivery. Approved source rights and freshness, real correction and
publication audit trails, propagation to affected cached clients and saved
builds, and receiving acceptance remain pending for #55 and #39. Do not use the
fictional policy or dates as production authority.
