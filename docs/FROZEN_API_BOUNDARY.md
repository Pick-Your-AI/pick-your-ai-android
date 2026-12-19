# Frozen API body admission

`FrozenApiBoundary` checks the JSON bodies of the fourteen operations in the
frozen [`contracts/v1/api/openapi.yaml`](../contracts/v1/api/openapi.yaml) before
any other Android code relies on them. It is a library boundary: it never opens a
connection, reads a header or chooses a server.

This is partial implementation of criterion 21.1 of
[Android #21](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/21):
"validate canonical kinds, enums, decimal strings and unknown values at API/storage
boundaries". It covers the API body side. It does not close #21, and it does not
supply the transport, repositories or typed error mapping that
[#58](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/58) owns, or the
import/export flow of [#30](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/30).

## Operation table

`FrozenApiOperation` lists every frozen `operationId` with its method, relative
path (under the frozen `/v1` server value), declared request body and declared
response statuses. `FrozenApiBoundaryTest` pins the source file to its imported
SHA-256 `6a08d7230c23576889167da6cff48d95093da9dc04d4bfa6ece443ff35089a79` and
compares the table with that file line by line, so a changed contract cannot
silently leave the table behind. It also reads that file as YAML and checks that
each of the five inline schemas the boundary carries (`Error`, the
`listComponentKinds` and `listCompatibleOptions` responses, and the
`evaluateBuild` and `estimateCost` requests) equals its block there.

| Body | Checked against |
| --- | --- |
| Catalog snapshot, dependency graph, ruleset, pricebook, build, evaluation report, resource estimate, cost estimate, quality evaluation run, deployment manifest | The bundled, unchanged frozen schema through `FrozenSchemaValidator` |
| Every declared 404, 409 and 422 | The closed `components/schemas/Error` object |
| `listComponentKinds` 200 and `listCompatibleOptions` 200 | Their inline response schemas |
| `evaluateBuild` and `estimateCost` requests | Their inline request schemas |

The five inline schemas are JSON transcriptions held in `FrozenApiBoundary`. They
are compiled by the same validator configuration as the bundled schemas: the
2020-12 dialect, format assertions, Unix-line patterns and exact integer bounds.

## Results

`admitResponse(operation, status, body)` returns one of:

| Result | When |
| --- | --- |
| `Document` | The status declares a frozen document, `schema_version` is `"1.0.0"` and the fixed schema passes. The retained `json` keeps exact numeric values (not byte-identical number text) and decimal-string money; decode it with the document's typed decoder when typed values are needed. |
| `ErrorResponse` | A declared error status carries a valid closed `Error` object. Its `code`, `message`, `correlation_id` and `field_path` are server text, not product copy or a retry policy. |
| `ComponentKinds` | The registry response is valid and names exactly the 29 kinds of the bundled frozen registry. Kind metadata stays recorded JSON. |
| `CompatibleOptions` | The ranking response is valid, its `kind` is a canonical registry kind, verdicts are one of `compatible`, `incompatible` or `unknown`, and `build_revision` is kept as an exact `BigInteger`. |
| `UndeclaredStatus` | The operation declares no response for that status. The body is not read. |
| `InvalidInput` | The bounded reader rejected the bytes: malformed or duplicate-key JSON, invalid UTF-8, a non-object root, trailing content, a read failure or a size, depth or number budget. |
| `UnsupportedVersion` | A textual `schema_version` other than `"1.0.0"` is present in a frozen document body or the `listComponentKinds` 200 body. The closed `Error`, `listCompatibleOptions` and inline request bodies treat any `schema_version` field as `SchemaMismatch`. |
| `SchemaMismatch` | Any other schema failure, including a missing or non-text `schema_version`, unknown fields, unknown enum members, unknown catalog kinds and binary-number money. |
| `NonCanonicalKind` | A schema-valid response names a kind outside the pinned registry, or the registry response omits one. |

`admitRequest(operation, body)` applies the same schema checks to an outbound
body, and the same version check to frozen document bodies (the inline
`evaluateBuild` and `estimateCost` bodies treat any `schema_version` field as
`SchemaMismatch`). It returns `Valid`, `NoRequestBody`, `InvalidInput`,
`UnsupportedVersion` or `SchemaMismatch`. A valid request is only well formed. It
grants no write, approval or deployment authority.

Version checks run after complete strict parsing, so a malformed body is always
`InvalidInput` whatever version it names. Results and models omit recorded values
from their default `toString()`. Callers own their streams: the boundary never
closes them, on success or failure.

## Not decided here

- Origins, authentication, the `ETag`, `If-Match` and `Idempotency-Key` headers,
  media types, timeouts, cancellation, retries, caching and pagination.
- How a recorded error or rejected body is shown to the user, and which failures
  can be retried. #58 owns the typed asynchronous error boundary.
- Whether a compatible option may be selected, or whether a ranking still applies
  to the current draft. Admission records a response; it is not a compatibility
  verdict.
- Any successor contract. A new version stays `UnsupportedVersion` until a
  versioned revision is accepted through
  [research #40](https://github.com/Pick-Your-AI/pick-your-ai-research/issues/40)
  and imported as described in [the revision handoff](CONTRACT_REVISION_HANDOFF.md).

No frozen byte, schema, dependency, parser budget or existing reader changes. The
only edit outside the new files is an internal hook on `FrozenSchemaValidator`
that compiles the fixed inline schemas and validates an already-parsed tree. The
test reads the frozen OpenAPI file from the checkout, so the build script, whose
bytes the delivery ledger pins, is unchanged.
