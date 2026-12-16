# Dependency maintenance checklist

This is a defensive maintenance checklist for the pinned Android preview and its
build and reference tools, supporting [#69](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/69).
It does not establish release acceptance or an incident. Use the current checkout's
locks and verification metadata as the source of versions; do not assume an old
inventory describes a later build.

## Review a proposed update or advisory

- [ ] Identify the exact component, version, configuration and source revision.
  Check direct and transitive Gradle locks, build plugins, the Python lock and
  test-only inputs as applicable. Record the advisory identifier, affected version
  range, published correction and upstream source, along with retrieval date.
- [ ] Compare the affected range to the actual resolved graph and artifact hashes
  in the [runtime inventory](RUNTIME_INVENTORY.md). A runtime graph is not proof
  of packaging or reachability; assess build-time, test-only and native inputs
  separately. Record unknowns rather than assuming exposure or non-exposure.
- [ ] An advisory or scanner match is a maintenance signal, not evidence of an
  intrusion or observed exploitation. Record observed incident evidence separately
  from applicability and assumptions. Route sensitive findings privately using
  [security response](SECURITY_RESPONSE.md); do not publish sensitive details.
- [ ] For an update, verify the exact upstream release, provenance and applicable
  compatibility requirements. Review transitive changes, license obligations and
  notices, including unresolved or inherited metadata. A checksum verifies bytes
  against the reviewed pin; it does not establish that the publisher or code is safe.
- [ ] Update only the relevant version, lock and verification metadata together;
  investigate unexpected changes at an existing coordinate. Follow
  [Python dependency integrity](PYTHON_DEPENDENCIES.md) or
  [Robolectric runtime](ROBOLECTRIC_RUNTIME.md) for those inputs. Retain the
  upstream sources and reviewed diff with the change.

## Verify and hand off

- [ ] Run the applicable repository checks from [CONTRIBUTING.md](../CONTRIBUTING.md)
  and the relevant toolchain instructions, including strict dependency verification
  and compatibility tests for affected paths. Record exact commands, source commit,
  toolchain, results and any unrun checks. A documentation-only review is not a
  compatibility test of an updated library.
- [ ] Generate and review the applicable [runtime inventory](RUNTIME_INVENTORY.md)
  and [SPDX export](RUNTIME_SBOM.md) from the same qualified build. Bind artifacts
  and hashes to that run; review unresolved licenses and notices independently.
  A synthetic preview inventory is not a signed release inventory.
- [ ] Record the disposition, reviewer, remaining uncertainty and follow-up in the
  change record. If a finding indicates a suspected actual exposure, use the response
  procedure and obtain accepted responders and evidence; do not infer containment
  from a version bump or clean scan.

The monitored intake, release-linked inventory and notices, exercised response,
corrected distributable build and receiving acceptance remain separate #69 criteria.
