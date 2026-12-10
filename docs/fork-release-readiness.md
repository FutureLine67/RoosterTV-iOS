# iOS release readiness

This is the public native fork `CoreyHayward/NuvioPlusIPTV-Mobile`, the shared mobile source for the **official iOS port of the Nuvio + IPTV fork**. This guide covers its iOS IPA workflows, accepted scope decisions, and release-readiness status.

## Workflow flow

1. **Build IPA Artifact** is a manual `workflow_dispatch` with a branch input defaulting to `dev`. It calls the same-repository reusable IPA build workflow, passes the selected branch as its checkout `ref`, builds an unsigned full-distribution arm64 IPA, and uploads only that IPA as a seven-day Actions artifact. It creates no tag or GitHub Release and does not push source.
2. Review and test the changes on `dev`, then merge the approved source to `main` under the repository's branch protection rules.
3. **Release iOS IPA to Users** can be dispatched only from `main`; it calls the same-repository reusable IPA build workflow with the dispatch's exact `github.sha` as its checkout `ref`, then creates a separate GitHub Release. Configure the GitHub `ios-release` environment with required reviewers and limit its deployment branches to `main` before enabling releases.
4. The Release workflow packages the unsigned IPA, checksum, GPL license, third-party notices, dated dependency inventory, CycloneDX SBOM, source notice, and checked-in license texts. It requires the user-confirmed license-review approval and checks that incomplete inventory, SBOM, source, notice, privacy, and security-contact items carry the user-approved ACCEPTED_OUT_OF_SCOPE disposition. It does not relabel them complete.
5. **Merge Nuvio Update** continues to merge upstream updates into `dev`.

There are no Android APK build or release workflows, artifacts, or release assets in this mobile distribution path. The shared source still contains Android code, but these release workflows build only iOS.

## Accepted scope decisions and remaining operational requirements

- The dependency inventory, SBOM, third-party notice, and corresponding-source notice remain technically INCOMPLETE. The user accepted these gaps as out of scope for this release. The root Gradle model remains unresolved because the host stopped at an unaccepted Android NDK license guard; no SDK/NDK terms were accepted. MPVKit binary provenance and notices, FFmpeg effective flags, and Engine archive-to-source attestation are still unverified. The workflow packages these records with their incomplete labels and checks the user-approved disposition instead of requiring false COMPLETE markers.
- [`ios-privacy-policy-proposed-update.md`](ios-privacy-policy-proposed-update.md) remains an unpublished draft. The existing [privacy policy](https://homelessbrian.github.io/privacy.html) describes Android platforms and does not name iOS. The user accepted iOS policy expansion as out of scope for this release; no claim is made that the current policy covers iOS, and the external page is unchanged.
- `MARKETING_VERSION` is currently `1.1.0-beta.3`, build `161`. The manual artifact workflow accepts this beta version and does not require a version/build bump. Before a public IPA Release, set a three-number numeric `MARKETING_VERSION` and increase `CURRENT_PROJECT_VERSION`.
- The intended public release asset is an unsigned arm64 IPA. Publishing that file does not require code signing. The build sets `CODE_SIGNING_ALLOWED=NO`; installation on a device requires signing with a compatible Apple identity and provisioning profile. App ID is `com.nuvio.iptv.app`, widget ID is `com.nuvio.iptv.app.DownloadsWidgetExtension`, and minimum iOS is 16.1.
- Protect `main` with the project's review and CI rules. The release workflow's `ios-release` environment needs required reviewers and a `main` branch deployment rule; this repository file cannot configure those GitHub settings.
- The current iOS scheme has no testables in its `TestAction`, and the existing Live TV check is an Android host workflow. This task did not run builds or tests. Ensure the release candidate receives appropriate iOS validation and approval on `main` before dispatch.
- Support links: [Discord `#support`](https://discord.gg/QjrhNt3pK5), [Ko-fi](https://ko-fi.com/homelessbrian), and [PayPal](https://paypal.me/coreyhayward). No separate security-disclosure process/contact was specified; the user accepted this gap as out of scope for this release. Discord is not a sensitive security-report route.

## Identity and public-facing links

- Project identity: official iOS port of the Nuvio + IPTV fork. Do not describe it as an unofficial port of the base Nuvio app.
- Support: Discord invite above, questions and bug reports in `#support`; Ko-fi and PayPal support links are also listed above.
- Privacy: the external policy remains Android-only; iOS extension is accepted out of scope for this release. Do not claim that the existing URL covers iOS.
- Security: no separate published security channel/process was found; the user accepted this gap as out of scope. Avoid directing sensitive reports to the public support channel.

## Feather source template

[`feather-source-template.json`](feather-source-template.json) is a placeholder feed. Replace its repository URLs and developer information, then populate its version, build, size, and release URL from an actual published IPA. The source is only a download feed; it does not sign or install the app. Complete the app/widget entitlement and privacy-usage audit before claiming AltStore Classic compatibility.

## Required release asset set

- Unsigned arm64 IPA
- `SHA256SUMS`
- Root GPL `LICENSE`
- `THIRD_PARTY_NOTICES.md`
- `IOS_DEPENDENCY_INVENTORY.md`
- `IOS_GRADLE_DEPENDENCY_GRAPH.txt`
- `IOS_DEPENDENCY_SBOM.cdx.json`
- `IOS_SOURCE_NOTICE.md`
- `THIRD_PARTY_LICENSE_FILES.zip`

License-review approval is user-confirmed. The user closed the dependency inventory, SBOM, notice, corresponding-source, privacy-policy extension, and separate security-contact gaps as out of scope for this release. Their factual incomplete/not-published/not-provided statuses remain unchanged; these accepted scope decisions do not block the release workflow. Main-branch, version, and configured release-environment requirements still apply.
