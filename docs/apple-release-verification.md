# RoosterTV Apple release verification

Snapshot: 2026-12-18. This records evidence and remaining work; it is not a release-completion declaration.

## Distribution scope

- Upload only the restricted iOS/iPadOS edition to TestFlight for now.
- Sign/export restricted macOS and tvOS without uploading them to TestFlight.
- Sign the full Mac edition separately with Developer ID and notarization. Preserve the full and unsigned sideload editions.
- The restricted editions allow OpenSubtitles subtitles and IntroDB intro skipping, with content addons, plugin installation, torrents, and other unrestricted source paths disabled.

## Apple identity and services

| Setting | Value |
| --- | --- |
| Universal App Store bundle ID | `com.roostertv` |
| App Store Connect SKU | `ROOSTERTV-001` |
| Downloads widget ID | `com.roostertv.DownloadsWidgetExtension` |
| Website | `https://roostertv.app` |
| Account/playback API | `https://api.roostertv.app` |
| Existing separate full Mac bundle ID | `cc.nolanslab.roostertv.desktop` |

The workflows use the existing `ASC_PRIVATE_KEY`, `ASC_KEY_ID`, `ASC_ISSUER_ID`, and `APPLE_TEAM_ID` secrets. No secret values belong in this document or release assets. Versions passed to Apple are numeric; the current workflows use marketing version `1.1.0` and generated numeric build numbers.

## Verified evidence

| Area | Evidence | What it proves |
| --- | --- | --- |
| Restricted Mac distribution | [Successful Mac export](https://github.com/FutureLine67/RoosterTV-iOS/actions/runs/50289574867) | The archive exported successfully and passed distribution-signature, identifier, version, sandbox, and embedded-profile checks. This run predates the latest Search/Discover invalidation fix. |
| Restricted tvOS distribution | [Successful tvOS archive job](https://github.com/FutureLine67/RoosterTV-iOS/actions/runs/50299331782) | The tvOS matrix job signed/exported successfully. The iOS job in the same run is separate. |
| Signed tvOS artifact retention | [Earlier export with retained IPA](https://github.com/FutureLine67/RoosterTV-iOS/actions/runs/50289574506) | Artifact `RoosterTV-tvOS-restricted-signed` was retained for seven days. An App Store Connect signed IPA is not evidence of sideload installation compatibility. |
| Apple API and beta metadata audit | [Read-only inspection](https://github.com/FutureLine67/RoosterTV-iOS/actions/runs/50300010657) | Credentials can read the universal app and TestFlight resources. The first attempt found no builds, beta groups, localizations, or review contact fields. |
| Source changes | `SearchSourceAvailabilityTest` in both shared codebases | Two restricted-host tests passed for source disable/re-enable/removal and unavailable titles after a refresh retaining the same catalog IDs. This does not prove every real provider's playback behavior. |
| Full plugin runtime | `PluginRuntimeDesktopTest` | Three local full-edition runtime tests passed. Local native playback failed because the Windows player bridge DLL was absent from this isolated checkout. |
| iOS packaging classifier | `.github/scripts/test-ios-framework-packaging.py` on the packaging-fix commit | Five tests passed for static/universal archives, malformed headers, static wrapper removal, runtime dependency protection, and preservation of unknown resources. |

## Confirmed iOS upload failure and correction under test

[The first production iOS upload attempt](https://github.com/FutureLine67/RoosterTV-iOS/actions/runs/50289574506) reached Apple's upload validation, which rejected signatures on embedded MPV/FFmpeg/Sherpa/ONNX framework bundles and the minimum-OS metadata of `onnxruntime.framework`.

Inspection of the pinned MPV `Libswresample` artifact verified that its universal binary contains a static archive slice. The packaging correction identifies static iOS XCFramework source slices, checks app/extension/remaining-framework runtime linkage, and removes only unused static wrappers. It stops if a candidate is still referenced or contains resources that require explicit preservation. It does not change the media engines linked into the executable or lower a dynamic binary's deployment requirement.

[The packaging-fix run](https://github.com/FutureLine67/RoosterTV-iOS/actions/runs/50302011836) must complete before claiming the correction has fixed Apple's validation errors. Failed future distribution attempts retain the archive for two days so packaging/signing can be diagnosed without immediately repeating compilation.

## Running or queued validation

- [Latest shared availability fix: iOS/tvOS](https://github.com/FutureLine67/RoosterTV-iOS/actions/runs/50299331782).
- [Latest restricted Mac source and signed-package retention](https://github.com/FutureLine67/RoosterTV-iOS/actions/runs/50299332639).
- [Full Mac Developer ID signing and notarization](https://github.com/FutureLine67/RoosterTV-iOS/actions/runs/50300542159).
- [Full Mac run including the native playback test enabled on macOS](https://github.com/FutureLine67/RoosterTV-iOS/actions/runs/50301331650).

Inspect the current run state and actual logs; queue/running status and an exported archive are not proof of an accepted TestFlight build.

## Required before completion

- Verify the newest restricted iOS archive passes Apple upload validation and reaches App Store Connect with processing state `VALID`.
- Inspect final native test/signing/notarization results for the newest Mac sources and retained artifacts.
- Complete the browsing/playback audit against configured authorized sources, no sources, unavailable titles/episodes, and removed sources. Verify account/profile sync, IPTV, sports/EPG, downloads, recordings, and favorites at the requested platform scope; host fixtures alone are insufficient.
- Obtain the beta review contact first/last name, email, and phone. Confirm reviewer access for account features or the intended guest review path. These details were requested from the owner and must not be invented.
- Prepare beta descriptions/review notes, the external testing group, build assignment, and beta review submission using the final accepted iOS build. Verify Apple's resulting beta review state and public invitation link.
- Publish the requested GitHub releases using verified final artifacts and accurate distribution notes. Do not label App Store signed artifacts as ready-to-install sideload packages.
- Preserve unsigned/full workflows and verify future restricted-release upload gates continue to allow only iOS until the owner changes the scope.

No successful iOS TestFlight upload, external beta approval, public invitation link, full Mac Developer ID notarization, or end-to-end device playback/account-sync result is claimed by this snapshot.
