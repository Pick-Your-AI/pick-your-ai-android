# Publisher and app identity readiness fixture

This is a preparation aid for [Android #53](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/53), not publisher acceptance or permission to release. The intended acceptance-record path is `Pick-Your-AI/pickyour.ai/docs/delivery/android/work-packages/16.01.md`; its designation does not establish that the record exists. Do not put credentials, identity documents, private account details or recovery secrets in this repository.

## Repository observation

At the revision containing this note, [`preview/build.gradle.kts`](../preview/build.gradle.kts) declares both `namespace` and `applicationId` as `ai.pickyour.android.preview`. It sets debug `signingConfig` to null and disables the release variant. The preview is synthetic; this identifier is not evidence of control of a production package, a Play listing, a publisher account or a signing key. Check the exact source revision and built artifact again when an authorized release candidate exists. The existing preview policy fixture can be checked with:

```sh
python3 -m unittest scripts.tests.test_preview_policy.PreviewPolicyTest.test_adopted_policy_accepts
```

This test exercises synthetic manifest policy; it does not read a publisher console or verify ownership.

## Handoff checklist

The authorized custodian should record sanitized evidence, the observation date and exact artifact/version, the responsible reviewer, and failures or recovery for each item in the canonical record. Unknown means unverified; do not fill a value by inference from this fixture.

| Input or observation | Evidence required before acceptance |
| --- | --- |
| Publishing entity and account | Actual account type, creation and verification status, authorized administrators and accountable release owner, read back through authorized access. |
| App identity | Intended production application ID (`ai.pickyour.android`, selected in [Android #34](https://github.com/Pick-Your-AI/pick-your-ai-android/issues/34) and the [native architecture decision](proposals/02-native-architecture.md); registration and control unverified), its control and its correspondence to the actual candidate artifact and account. The preview ID above is only a source observation. |
| Signing and recovery | Approved signing custody, release permissions and recovery responsibility, evidenced without publishing keys or secrets. |
| Support and privacy | Working support and privacy domains, control and recovery responsibility; distinguish a URL's reachability from proof of control. |
| Distribution requirements | Chosen regions and account-specific testing and verification conditions checked against current official guidance and the actual account. |
| Receiving review | Publisher/release owner and quality/security review of the exact evidence and unresolved failures; link accepted decisions in the canonical record. |

Missing access or evidence must remain an explicit outstanding item; a completed table or passing local check is not a substitute for console readback or accepted ownership. Account, domain, signing and policy changes require their own authority and are outside this fixture. See the [Android developer verification guidance](https://developer.android.com/developer-verification), [Play Console account guidance](https://support.google.com/googleplay/android-developer/answer/6112435?hl=en) and [Play Console app setup guidance](https://support.google.com/googleplay/android-developer/answer/9859152?hl=en) at execution time; applicability depends on the actual account and distribution choices.
