# Apple release verification

Updated 2026-12-18, 18:06 UTC. This release remains incomplete.

## Current distribution scope

Only the restricted iOS/iPadOS edition is authorized for TestFlight upload. The restricted macOS and tvOS workflows must export signed packages without uploading. The full Mac edition uses Developer ID and notarization for distribution outside TestFlight. Existing full and unsigned sideload workflows remain separate.

- App: RoosterTV; universal identifier: `com.roostertv`; SKU: `ROOSTERTV-001`.
- Downloads widget: `com.roostertv.DownloadsWidgetExtension`.
- Website: `https://roostertv.app`; account and playback backend: `https://api.roostertv.app`.
- The production iOS destination guard requires both the main branch and the iOS platform. The Mac caller explicitly passes `publish: false`; tvOS exports.

## Verified delivery evidence

- [Current restricted Mac signing/export run 50347695023](https://github.com/FutureLine67/RoosterTV-iOS/actions/runs/50347695023) successfully exported 1.1.0 (2401) from Desktop source `06adafbc86ff95e88aa79cf49b6bda3fd44bbbba`. The actual log verifies distribution signatures, identifiers, versions and embedded profiles. The retained ZIP, artifact `17253086862`, was independently SHA-256 verified in memory (`785de09b445bedf85d8ebc9ce49beaf9ac3d6b0d61983422e7076077c7ca8a06`). This run did not upload to TestFlight.
- The [current Mac prerelease](https://github.com/FutureLine67/RoosterTV-iOS/releases/tag/apple-restricted-macos-1.1.0-2401) is published with its package, `provenance.json` and `SHA256SUMS`. [Publication run 50356365906](https://github.com/FutureLine67/RoosterTV-iOS/actions/runs/50356365906) rechecked the source and successful signing job, verified the artifact digest, and read back all three release assets. Package SHA-256: `a0a0277da6fb8d41f95148412744af8b0e7caa1e9ce1a9657c6abd34eeea3553`. It is an App Store distribution package, not a sideload installer; publication used `--latest=false`.
- [iOS upload run 50302011836](https://github.com/FutureLine67/RoosterTV-iOS/actions/runs/50302011836) signed and uploaded 1.1.0 (4301). App Store Connect build `bc5afc22-ccad-4fb8-96c6-749a33fe1a93` processed to `VALID`.
- [Independent Apple status audit](https://github.com/FutureLine67/RoosterTV-iOS/actions/runs/50300010657), attempt inspected at 15:53 UTC, found exactly one uploaded build, IOS 4301. Both beta states were `MISSING_EXPORT_COMPLIANCE`; encryption declaration was unset. Beta review contact fields were empty. English beta description, marketing URL and privacy URL were subsequently verified present by the metadata run below; feedback email remains absent.
- [Beta metadata run 50329552611](https://github.com/FutureLine67/RoosterTV-iOS/actions/runs/50329552611) saved and read back the personal-media-player description, `https://roostertv.app/` marketing URL and `https://roostertv.app/privacy` privacy URL. It did not submit for review or enable a public link.
- External group `597818e8-c9f1-416e-ab13-952a3771b27e`, RoosterTV iOS Public Beta, exists. Its public link is disabled and build assignment returned HTTP 422 while compliance is missing. This is not yet a public beta.
- [Restricted Mac signing run 50299332639](https://github.com/FutureLine67/RoosterTV-iOS/actions/runs/50299332639) exported and verified a Mac App Store package from Desktop source `b06c5823ba26b2ab9da1bb4feca005db4189b924`. [tvOS run 50299331782](https://github.com/FutureLine67/RoosterTV-iOS/actions/runs/50299331782) exported and verified its signed IPA. Neither uploaded to App Store Connect.
- The [restricted Mac/tvOS prerelease](https://github.com/FutureLine67/RoosterTV-iOS/releases/tag/apple-restricted-1.1.0-mac-tvos) contains the verified earlier packages, checksums and provenance. These are App Store distribution packages, not sideload installers.
- [Full Mac verification run 50308424161](https://github.com/FutureLine67/RoosterTV-iOS/actions/runs/50308424161) passed seven tests, including actual native libmpv plugin playback, and retained the unsigned full archive. Its separate Developer ID export attempt failed with a cloud signing permission error and no available Developer ID Application identity. No full signed/notarized artifact has been verified.
- Backend probes at 15:18 UTC returned HTTP 200 from `/health` and `/auth/v1/health`, and the expected HTTP 401 sign-in response from `/api/account/profiles`. These probes verify routing and service availability, not authenticated account synchronization.

## Availability fix pending final verification

The additional `fix/restricted-detail-availability` branches revalidate externally opened and cached details against current source inventory. Saved previews, recommendations, collections and continue watching share the current-source rules; completed downloads remain available only while their files exist. Series details contain only source-confirmed episodes. IPTV matching retains provider titles and existing category, parental and source authorization checks.

The final [Mac regression run 50330269103](https://github.com/FutureLine67/RoosterTV-Desktop/actions/runs/50330269103), source `06adafbc86ff95e88aa79cf49b6bda3fd44bbbba`, passed both editions. Restricted XML reports contain 20 tests with no failures, errors or skips, including two executed source-change/completed-cache regressions. Full XML reports contain 23 tests with no failures, errors or skips, including three executed plugin runtime cases and the full-edition completed-search reuse regression. Edition-specific tests return early in the opposite mode; the totals do not imply every conditional assertion executes in both modes. The earlier shelf-label encoding issue is fixed.

The report ZIPs were SHA-256 verified before their XML was inspected: restricted artifact `17242762387`, digest `f22395e38c70680f151e8998c3eb3a42a21d37fcdbaf998bca860349741b7fdb`; full artifact `17245040401`, digest `af9d22d28384a6ea33df2819ab84712b908d504602fc2ebac5a247805ec33e0e`. The Desktop `release/mac-app-store` branch was advanced to this verified source. Its replacement signed package is verified and published above.

The earlier native iOS check compiled main sources but failed test compilation because an existing backtick test name contained a comma. The method was renamed without changing assertions. Corrected [iOS run 50332578924](https://github.com/FutureLine67/RoosterTV-iOS/actions/runs/50332578924), source `4e382ce8b2457ea4dab1fcb1ce2c84eb35188e65`, compiled and linked successfully, then executed 19 tests: 18 passed and `loadedDetailsAreHiddenAsSoonAsTheSourceIsDisabled` timed out. Artifact `17250095260` was SHA-256 verified (`e89a3fcfad6f803e60d799679c800bf3f446c276cc43d7619562432b7ef46828`) before inspecting the XML. The repository singleton captured the native main dispatcher before the test replaced Main. The restricted launch now selects the current main dispatcher at launch, and the test reports terminal load errors directly while retaining source-removal assertions. Native verification of that fix is pending. Do not expose build 4301 as the final public beta before the corrected source passes and a replacement iOS build is signed, uploaded and processed.

The source check workflow is reusable. Production restricted archives depend on the iOS native availability test gate. Restricted Mac packaging also executes the availability suites. A signing-only workflow can restore the exact hash-verified full Mac archive and attempt Developer ID export and notarization without another build; it is manual and has not yet signed successfully.

## Owner actions and remaining acceptance work

1. Complete the Apple encryption questionnaire for the release. The linked media libraries include OpenSSL/GnuTLS; do not declare Apple-OS-only cryptography without accurately classifying the application. Do not invent an exemption or documentation determination.
2. Supply the beta review contact first and last name, email and phone, and confirm reviewer account access or guest-mode instructions. Then complete beta localization/review submission and verify public link approval.
3. Resolve full Mac Developer ID cloud signing access, or supply a supported local certificate signing route. Admin API access alone did not make the observed export succeed. Apple documents a separate cloud-managed Developer ID permission.
4. Finish the new source checks, sign/export current Mac and tvOS packages, upload only corrected iOS, and recheck processing and beta eligibility.
5. Real-device playback, configured Plex/Jellyfin/Emby/NAS/IPTV account flows, account synchronization, profiles, notifications and widget behavior need device/account validation beyond inventory fixtures. File inventory tests do not assert arbitrary codec support. Preserve all unrelated features and unsigned/full distribution paths.

The local isolated checkout encountered a full disk; limited space was recovered from one verified generated JAR. Current source fixes are preserved on the remote feature branches. A locally committed workflow correction also aligns the App Store runtime version with numeric Apple bundle metadata while retaining full/unsigned versioning. The original dirty repositories were not modified.
