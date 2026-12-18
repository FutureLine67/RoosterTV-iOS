# Apple release verification

Updated 2026-12-18, 15:20 UTC. This release remains incomplete.

## Current distribution scope

Only the restricted iOS/iPadOS edition is authorized for TestFlight upload. The restricted macOS and tvOS workflows must export signed packages without uploading. The full Mac edition uses Developer ID and notarization for distribution outside TestFlight. Existing full and unsigned sideload workflows remain separate.

- App: RoosterTV; universal identifier: `com.roostertv`; SKU: `ROOSTERTV-001`.
- Downloads widget: `com.roostertv.DownloadsWidgetExtension`.
- Website: `https://roostertv.app`; account and playback backend: `https://api.roostertv.app`.
- The production iOS destination guard requires both the main branch and the iOS platform. The Mac caller explicitly passes `publish: false`; tvOS exports.

## Verified delivery evidence

- [iOS upload run 50302011836](https://github.com/FutureLine67/RoosterTV-iOS/actions/runs/50302011836) signed and uploaded 1.1.0 (4301). App Store Connect build `bc5afc22-ccad-4fb8-96c6-749a33fe1a93` processed to `VALID`.
- [Independent Apple status audit](https://github.com/FutureLine67/RoosterTV-iOS/actions/runs/50300010657), attempt inspected at 15:03 UTC, found exactly one uploaded build, IOS 4301. Both beta states were `MISSING_EXPORT_COMPLIANCE`; encryption declaration was unset. Beta review contact fields and beta localizations were empty.
- External group `597818e8-c9f1-416e-ab13-952a3771b27e`, RoosterTV iOS Public Beta, exists. Its public link is disabled and build assignment returned HTTP 422 while compliance is missing. This is not yet a public beta.
- [Restricted Mac signing run 50299332639](https://github.com/FutureLine67/RoosterTV-iOS/actions/runs/50299332639) exported and verified a Mac App Store package from Desktop source `b06c5823ba26b2ab9da1bb4feca005db4189b924`. [tvOS run 50299331782](https://github.com/FutureLine67/RoosterTV-iOS/actions/runs/50299331782) exported and verified its signed IPA. Neither uploaded to App Store Connect.
- The [restricted Mac/tvOS prerelease](https://github.com/FutureLine67/RoosterTV-iOS/releases/tag/apple-restricted-1.1.0-mac-tvos) contains the verified earlier packages, checksums and provenance. These are App Store distribution packages, not sideload installers.
- [Full Mac verification run 50308424161](https://github.com/FutureLine67/RoosterTV-iOS/actions/runs/50308424161) passed seven tests, including actual native libmpv plugin playback, and retained the unsigned full archive. Its separate Developer ID export attempt failed with a cloud signing permission error and no available Developer ID Application identity. No full signed/notarized artifact has been verified.
- Backend probes at 15:18 UTC returned HTTP 200 from `/health` and `/auth/v1/health`, and the expected HTTP 401 sign-in response from `/api/account/profiles`. These probes verify routing and service availability, not authenticated account synchronization.

## Availability fix pending final verification

The additional `fix/restricted-detail-availability` branches revalidate externally opened and cached details against current source inventory. Saved previews, recommendations, collections and continue watching share the current-source rules; completed downloads remain available only while their files exist. Series details contain only source-confirmed episodes. IPTV matching retains provider titles and existing category, parental and source authorization checks.

The first extended Mac regression run executed 17 tests: 16 passed, and an existing shelf-label test found a UTF-8 transfer error. The UI text was restored from the original source; a final run is required. Native iOS simulator checks and both Desktop edition checks are running. Do not expose build 4301 as the final public beta before the corrected source passes and a replacement iOS build is signed, uploaded and processed.

The source check workflow is reusable. Production restricted archives depend on the iOS native availability test gate. Restricted Mac packaging also executes the availability suites. A signing-only workflow can restore the exact hash-verified full Mac archive and attempt Developer ID export and notarization without another build; it is manual and has not yet signed successfully.

## Owner actions and remaining acceptance work

1. Complete the Apple encryption questionnaire for the release. The linked media libraries include OpenSSL/GnuTLS; do not declare Apple-OS-only cryptography without accurately classifying the application. Do not invent an exemption or documentation determination.
2. Supply the beta review contact first and last name, email and phone, and confirm reviewer account access or guest-mode instructions. Then complete beta localization/review submission and verify public link approval.
3. Resolve full Mac Developer ID cloud signing access, or supply a supported local certificate signing route. Admin API access alone did not make the observed export succeed. Apple documents a separate cloud-managed Developer ID permission.
4. Finish the new source checks, sign/export current Mac and tvOS packages, upload only corrected iOS, and recheck processing and beta eligibility.
5. Real-device playback, configured Plex/Jellyfin/Emby/NAS/IPTV account flows, account synchronization, profiles, notifications and widget behavior need device/account validation beyond inventory fixtures. File inventory tests do not assert arbitrary codec support. Preserve all unrelated features and unsigned/full distribution paths.

The local isolated checkout encountered a full disk. Current follow-up source edits are preserved on the remote feature branches; the original dirty repositories were not modified.
