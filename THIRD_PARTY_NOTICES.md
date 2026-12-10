# Third-party notices for iOS distribution

iOS notice status: INCOMPLETE
iOS notice disposition: ACCEPTED_OUT_OF_SCOPE (user-confirmed 2026-12-02)
License review approval status: COMPLETE (user-confirmed 2026-12-02; component-level evidence unchanged)

The application source is licensed under GNU GPL version 3. See [LICENSE](LICENSE). The dated inventory and CycloneDX SBOM apply to the **full** iOS distribution. The user confirmed license-review approval on 2026-12-02; this adds no component-level evidence. The notice, dependency inventory, SBOM, corresponding-source, privacy-policy, and security-contact statuses remain incomplete, unpublished, or not provided as recorded. The user accepted these items as out of scope for this release; the workflow does not treat them as complete.

## Verified iOS license evidence included in this checkout

- The isolated iOS arm64 Gradle graph contains 245 selected Maven coordinates. Their version-specific POMs declare 225 Apache-2.0 and 20 MIT licenses. The generic Apache text and project-specific MIT texts are staged under `third-party-license-files/ios/`; `kmcifs-client`'s Apache-2.0 text is staged at `third-party-license-files/kmcifs-client-0.2.0-Apache-2.0.txt`. Full coordinates, graph edges, POMs, source-archive links and selection limits are in the [dated inventory](docs/ios-dependency-inventory-2026-12-02.md), [captured Gradle graph](docs/ios-gradle-dependency-graph-2026-12-02.txt), and [SBOM](docs/ios-dependency-sbom.cdx.json).
- Nuvio Engine Apple archive v0.1.6 has SHA-256 `f556718ec0fd122a61bc5408307b19fcd54397595954c46c6ff8db1e5a179421`, matching the mobile dependency script and published release checksum. Its bundled notice declares Engine GPL-3.0-or-later, libtorrent BSD-3-Clause, Boost BSL-1.0, OpenSSL Apache-2.0 and try_signal BSD-3-Clause. Exact try_signal revision `105cce59972f925a33aa6b1c3109e4cd3caf583d` is pinned and checked by the Engine source script. The archive's seven license/notice files are copied under `third-party-license-files/ios/nuvio-engine/`. Release-source correspondence is still pending.
- Upstream MPVKit release `0.41.0-n8.1.2` declares its default product LGPL-3.0 and its license text is copied under `third-party-license-files/ios/mpvkit/`. The pinned NuvioMedia fork itself has no license/notice file. Upstream source projects for the selected native targets have been identified and their declared license expressions are listed in the inventory/SBOM, but the binary archives' exact contents, notices and source correspondence are not yet verified.
- The pinned WhiteGiso builder source for custom `Libmpv` contains nine identified patches and sets `--enable-nonfree` in the default FFmpeg configure arguments. FFmpeg's own `n8.1.2` license documentation says a build using that flag is unredistributable. Whether the release archives were produced with that source/configuration is not attested. The actual archives' effective flags remain unknown; this user-approved scope disposition is not evidence of redistributability.
- `subfont.ttf` matches Noto Sans CJK SC Regular 2.004 by SHA-256 and uses SIL OFL 1.1. The exact upstream license text is staged at `third-party-license-files/ios/fonts/Noto-CJK-OFL-1.1.txt`. `NotoSans-Regular.ttf` SHA-256 `b85c38ecea8a7cfb39c24e395a4007474fa5a4fc864f6ee33309eb4948d232d5` matches upstream Noto Sans at commit `ffebf8c1ee449e544955a7e813c54f9b73848eac`; the accompanying OFL text hash matches that commit's license. Both are included in the release license bundle.

## License and notice files staged for an iOS release

The main-only Release workflow packages the unsigned IPA, checksum, root GPL license, this notice, dated dependency inventory, captured Gradle report, CycloneDX SBOM, source notice and checked-in license files. The workflow requires the documented license-review approval and verifies that incomplete inventory/source/privacy/security items have the user-approved ACCEPTED_OUT_OF_SCOPE disposition. Their underlying status markers remain incomplete.

## Known unresolved evidence (accepted out of scope for this release)

The following findings are retained for transparency. User acceptance changes release scope only; it does not change the evidence or mark these records complete.

- The root Gradle model could not complete its iOS dependency report because the Android NDK license guard stopped root configuration. The separate iOS-only KMP report resolves the source-set graph but needs root-model comparison.
- Native MPVKit archives still lack artifact-to-source/build provenance, exact binary-internal notice/copyright inventory, and release-matched corresponding source. The FFmpeg builder source's `--enable-nonfree` flag creates a specific redistribution concern; user acceptance does not establish the selected archives' effective flags or redistribution status.
- The uavs3d binary builder tag pulls the latest source without recording its revision; uchardet's exact per-file licensing and the contents/notices of MoltenVK/shaderc and related binaries need review.
- The Nuvio Engine archive hash and tag source are verified, but no release build attestation proves that archive came from the inspected source commit.
- A reviewed, release-specific corresponding-source delivery plan is still missing for the GPL/LGPL iOS application and statically linked native binaries.
- The linked privacy page does not name iOS. The user accepted iOS policy extension as out of scope; no iOS policy coverage is claimed.
- No separate security-disclosure process/contact has been provided; this gap is accepted out of scope for this release. Do not direct sensitive reports to public Discord support or invent a security contact.

## Checked-in notices outside the iOS runtime scope

These files concern Android, shared native DVR or other non-iOS content and are not copied into the iOS release license ZIP unless an iOS dependency review shows they apply:

- `native/dvr/licenses/Argtable-LICENSE`
- `native/dvr/licenses/Comskip-LICENSE`
- `androidApp/src/main/cpp/seekthumb/ffmpeg/COPYING.LGPLv2.1`
- `vpn-android/native/internal/netstack/LICENSE`
- `vpn-android/src/main/assets/vpn-licenses/`
- `composeApp/src/androidMain/assets/licenses/react-native-jelly-tabs.txt`
- Android AARs in `composeApp/libs/`
