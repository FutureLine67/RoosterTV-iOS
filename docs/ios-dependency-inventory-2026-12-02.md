# iOS distribution dependency inventory — 2026-12-02

License review approval status: COMPLETE (user-confirmed 2026-12-02; component-level evidence unchanged)
Dependency inventory status: INCOMPLETE
Dependency inventory disposition: ACCEPTED_OUT_OF_SCOPE (user-confirmed 2026-12-02)
SBOM status: INCOMPLETE
SBOM disposition: ACCEPTED_OUT_OF_SCOPE (user-confirmed 2026-12-02)
Corresponding-source status: INCOMPLETE
Corresponding-source disposition: ACCEPTED_OUT_OF_SCOPE (user-confirmed 2026-12-02)
Privacy policy status: NOT PUBLISHED
Privacy policy disposition: ACCEPTED_OUT_OF_SCOPE (user-confirmed 2026-12-02)
Security contact/process status: NOT PROVIDED
Security contact/process disposition: ACCEPTED_OUT_OF_SCOPE (user-confirmed 2026-12-02)
Overall audit status: INCOMPLETE

This is a reproducible, source-based inventory for the current **full iOS distribution**. The license-review approval above records the user's sign-off only; it does not add component-level license texts, sources, binary provenance, or notices. The user accepted the incomplete dependency inventory, SBOM, corresponding-source work, unpublished iOS privacy extension, and missing separate security contact as out of scope for this release. Their factual statuses below remain incomplete, unpublished, or not provided. The machine-readable companion is [`ios-dependency-sbom.cdx.json`](ios-dependency-sbom.cdx.json), which remains incomplete.

## Snapshot and scope

- Repository: `homelessbrian/NuvioPlusIPTV-Mobile`.
- Verified source snapshot inspected: `codex/ios-final-app-verified-20261202` at `d00d3f81d9a0b2e7af51dec5ca512dade1cf776c`.
- iOS distribution: `full`, selected by the IPA workflows through `NUVIO_IOS_DISTRIBUTION=full`.
- App identity: `com.nuvio.iptv.app`; widget: `com.nuvio.iptv.app.DownloadsWidgetExtension`; minimum iOS: 16.1.
- The full distribution includes `commonMain` and the iOS `main` compilation. The build adds `src/fullCommonMain/kotlin` and `src/iosFull/kotlin` as source directories to that compilation; these are directories, not KMP source sets. `src/iosAppStore/kotlin` is the alternate App Store source directory and is **not** selected by the IPA workflows.
- Gradle and SwiftPM inputs are identified from tracked build files and lockfiles. A 245-coordinate iOS arm64 graph and Maven license scan were resolved with the reproducible KMP-only fixture documented below. The root project report remains blocked by its Android NDK license guard, so that fixture is not represented as the canonical root Gradle model.

## Gradle/Kotlin direct iOS runtime dependencies

The following declarations enter `commonMain` and therefore the iOS app. License IDs below come from version-specific published Maven POM metadata, except where a row is explicitly marked pending. This table records source-declared direct dependencies; the next section records the separately resolved iOS arm64 transitive graph and its license metadata.

| Source set | Coordinates and pinned versions | POM license evidence |
|---|---|---|
| `commonMain` | `io.coil-kt.coil3:coil-compose:3.6.3`; `coil-network-ktor3:3.6.3`; `coil-network-cache-control:3.6.3`; `coil-svg:3.6.3` | Apache-2.0: [Compose POM](https://repo.maven.apache.org/maven2/io/coil-kt/coil3/coil-compose/3.6.3/coil-compose-3.6.3.pom), [Ktor POM](https://repo.maven.apache.org/maven2/io/coil-kt/coil3/coil-network-ktor3/3.6.3/coil-network-ktor3-3.6.3.pom), [cache-control POM](https://repo.maven.apache.org/maven2/io/coil-kt/coil3/coil-network-cache-control/3.6.3/coil-network-cache-control-3.6.3.pom), [SVG POM](https://repo.maven.apache.org/maven2/io/coil-kt/coil3/coil-svg/3.6.3/coil-svg-3.6.3.pom) |
| `commonMain` | `dev.chrisbanes.haze:haze:1.7.3` | Apache-2.0: [POM](https://repo.maven.apache.org/maven2/dev/chrisbanes/haze/haze/1.7.3/haze-1.7.3.pom) |
| `commonMain` | `org.jetbrains.compose.runtime:runtime:1.13.0-beta01`; `org.jetbrains.compose.foundation:foundation:1.13.0-beta01`; `org.jetbrains.compose.material3:material3:1.13.0-beta01`; `org.jetbrains.compose.material:material-ripple:1.13.0-beta01`; `org.jetbrains.compose.ui:ui:1.13.0-beta01`; `org.jetbrains.compose.components:components-resources:1.13.0-beta01`; `org.jetbrains.compose.ui:ui-tooling-preview:1.13.0-beta01` | Apache-2.0 in the version-specific POMs: [runtime](https://repo.maven.apache.org/maven2/org/jetbrains/compose/runtime/runtime/1.13.0-beta01/runtime-1.13.0-beta01.pom), [foundation](https://repo.maven.apache.org/maven2/org/jetbrains/compose/foundation/foundation/1.13.0-beta01/foundation-1.13.0-beta01.pom), [material3](https://repo.maven.apache.org/maven2/org/jetbrains/compose/material3/material3/1.13.0-beta01/material3-1.13.0-beta01.pom), [ripple](https://repo.maven.apache.org/maven2/org/jetbrains/compose/material/material-ripple/1.13.0-beta01/material-ripple-1.13.0-beta01.pom), [ui](https://repo.maven.apache.org/maven2/org/jetbrains/compose/ui/ui/1.13.0-beta01/ui-1.13.0-beta01.pom), [resources](https://repo.maven.apache.org/maven2/org/jetbrains/compose/components/components-resources/1.13.0-beta01/components-resources-1.13.0-beta01.pom), [preview](https://repo.maven.apache.org/maven2/org/jetbrains/compose/ui/ui-tooling-preview/1.13.0-beta01/ui-tooling-preview-1.13.0-beta01.pom) |
| `commonMain` | `org.jetbrains.compose.material:material-icons-extended:1.7.3` (provided by the Compose dependency helper) | Apache-2.0: [POM](https://repo.maven.apache.org/maven2/org/jetbrains/compose/material/material-icons-extended/1.7.3/material-icons-extended-1.7.3.pom) |
| `commonMain` | `org.jetbrains.androidx.lifecycle:lifecycle-viewmodel-compose:2.11.0`; `lifecycle-runtime-compose:2.11.0` | Apache-2.0: [ViewModel POM](https://repo.maven.apache.org/maven2/org/jetbrains/androidx/lifecycle/lifecycle-viewmodel-compose/2.11.0/lifecycle-viewmodel-compose-2.11.0.pom), [Runtime POM](https://repo.maven.apache.org/maven2/org/jetbrains/androidx/lifecycle/lifecycle-runtime-compose/2.11.0/lifecycle-runtime-compose-2.11.0.pom) |
| `commonMain` | `org.jetbrains.androidx.savedstate:savedstate:1.4.0`; `savedstate-compose:1.4.0` | Apache-2.0: [SavedState POM](https://repo.maven.apache.org/maven2/org/jetbrains/androidx/savedstate/savedstate/1.4.0/savedstate-1.4.0.pom), [Compose POM](https://repo.maven.apache.org/maven2/org/jetbrains/androidx/savedstate/savedstate-compose/1.4.0/savedstate-compose-1.4.0.pom) |
| `commonMain` | `org.jetbrains.androidx.navigation3:navigation3-ui:1.2.0` | Apache-2.0: [POM](https://repo.maven.apache.org/maven2/org/jetbrains/androidx/navigation3/navigation3-ui/1.2.0/navigation3-ui-1.2.0.pom) |
| `commonMain` | `org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2`; `kotlinx-serialization-json:1.10.0`; `atomicfu:0.32.1` | Apache-2.0: [Coroutines POM](https://repo.maven.apache.org/maven2/org/jetbrains/kotlinx/kotlinx-coroutines-core/1.10.2/kotlinx-coroutines-core-1.10.2.pom), [Serialization POM](https://repo.maven.apache.org/maven2/org/jetbrains/kotlinx/kotlinx-serialization-json/1.10.0/kotlinx-serialization-json-1.10.0.pom), [AtomicFU POM](https://repo.maven.apache.org/maven2/org/jetbrains/kotlinx/atomicfu/0.32.1/atomicfu-0.32.1.pom) |
| `commonMain` | `com.materialkolor.palette:core:4.0.0-beta02` | MIT: [POM](https://repo.maven.apache.org/maven2/com/materialkolor/palette/core/4.0.0-beta02/core-4.0.0-beta02.pom) |
| `commonMain` | `co.touchlab:kermit:2.0.5` | Apache-2.0: [POM](https://repo.maven.apache.org/maven2/co/touchlab/kermit/2.0.5/kermit-2.0.5.pom) |
| `commonMain` | `io.github.jan-tennert.supabase:postgrest-kt:3.4.1`; `auth-kt:3.4.1`; `functions-kt:3.4.1`; `storage-kt:3.4.1`; `realtime-kt:3.4.1` | MIT: version-specific POMs declare the shared license: [PostgREST](https://repo.maven.apache.org/maven2/io/github/jan-tennert/supabase/postgrest-kt/3.4.1/postgrest-kt-3.4.1.pom), [Auth](https://repo.maven.apache.org/maven2/io/github/jan-tennert/supabase/auth-kt/3.4.1/auth-kt-3.4.1.pom), [Functions](https://repo.maven.apache.org/maven2/io/github/jan-tennert/supabase/functions-kt/3.4.1/functions-kt-3.4.1.pom), [Storage](https://repo.maven.apache.org/maven2/io/github/jan-tennert/supabase/storage-kt/3.4.1/storage-kt-3.4.1.pom), [Realtime](https://repo.maven.apache.org/maven2/io/github/jan-tennert/supabase/realtime-kt/3.4.1/realtime-kt-3.4.1.pom) |
| `commonMain` | `sh.calvin.reorderable:reorderable:3.0.0` | Apache-2.0: [POM](https://repo.maven.apache.org/maven2/sh/calvin/reorderable/reorderable/3.0.0/reorderable-3.0.0.pom) |
| `iosMain` | `io.ktor:ktor-client-darwin:3.4.1` | Apache-2.0: [POM](https://repo.maven.apache.org/maven2/io/ktor/ktor-client-darwin/3.4.1/ktor-client-darwin-3.4.1.pom). The build script declares this dependency in two equivalent configuration paths; Gradle normally deduplicates the same module/version. |
| `iosMain` | `com.sorrowblue.kmcifs:kmcifs-client:0.2.0` | Apache-2.0: [POM](https://repo.maven.apache.org/maven2/com/sorrowblue/kmcifs/kmcifs-client/0.2.0/kmcifs-client-0.2.0.pom); a license text is already tracked at `third-party-license-files/kmcifs-client-0.2.0-Apache-2.0.txt`. |
| `iosFull` + `fullCommonMain` | `io.github.dokar3:quickjs-kt:1.0.15` | Apache-2.0: [POM](https://repo.maven.apache.org/maven2/io/github/dokar3/quickjs-kt/1.0.15/quickjs-kt-1.0.15.pom) |
| `iosFull` + `fullCommonMain` | `com.fleeksoft.ksoup:ksoup:0.2.6` | MIT: [POM](https://repo.maven.apache.org/maven2/com/fleeksoft/ksoup/ksoup/0.2.6/ksoup-0.2.6.pom) |

The Apache-2.0 text and MIT license texts used for these verified direct dependencies are included under `third-party-license-files/ios/`. Project-specific MIT texts for Supabase Kotlin, KMPalette, and KSoup are stored under `third-party-license-files/ios/mit/`. The POM evidence verifies each direct module's declared license; it does not enumerate every transitive module, embedded notice, or copyright statement.

## Resolved iOS arm64 Gradle graph and license metadata

A separate Kotlin Multiplatform-only fixture under [`tools/ios-gradle-inventory/`](../tools/ios-gradle-inventory/) mirrors the app's 29 `commonMain` declarations and the four iOS-target declarations, including the two full-distribution dependencies. It applies Kotlin Multiplatform 2.4.10, declares iOS arm64 and simulator arm64 targets, and deliberately applies no Android Gradle plugin. The captured [`iosArm64CompileKlibraries` report](ios-gradle-dependency-graph-2026-12-02.txt) contains **245 selected Maven coordinates**, including Gradle's conflict-selected versions and Kotlin Native `iosArm64` variants; 34 are direct roots when Kotlin's implicit stdlib root is counted. The standalone model selected 116 coordinate names with the `-iosarm64` variant suffix.

All 245 version-specific Maven/Google Maven POMs were retrieved and each declares a license: **225 Apache-2.0 and 20 MIT**. All 245 matching `-sources.jar` archives were available. A filename scan found 88 `LICENSE.txt` members with the standard Apache-2.0 text, two `Copyright.kt` members, and no `NOTICE` members. The Apache-2.0 text and the project-specific MIT texts for Supabase Kotlin, KMPalette, and KSoup are included in the release license bundle. The SBOM records each selected coordinate, resolved version, POM URL, source-archive URL, POM-declared SPDX license, and dependency edge. For Maven entries, “verified” means the version-specific POM declares that license and the corresponding source archive is available; it does not mean every archive contains its own license file or that compiled-artifact copyright/NOTICE obligations have been audited. The POM/source-JAR metadata does not prove the full copyright/NOTICE obligations inside compiled artifacts.

Reproduce the dependency report, without building the app or running tests, with a JDK 17 installation and the repository Gradle wrapper:

```sh
JAVA_HOME=/path/to/jdk17 PATH=/path/to/jdk17/bin:$PATH \
  ./gradlew -p tools/ios-gradle-inventory --no-daemon dependencies \
  --configuration iosArm64CompileKlibraries --console=plain
```

The fixture's `iosArm64RuntimeKlibraries` configuration does not exist; `iosArm64CompileKlibraries` is the Kotlin/Native selected-library graph used by the iOS compilation/link inputs. This is a source-set model, not the root project's Gradle task model. The release workflow's `iosArm64` build also resolves the repository's real root project on macOS, so compare a root-project report from a permitted host before treating the model as definitive. No SDK license bypass or synthetic SDK metadata was used.


## Swift Package Manager and binary frameworks

The committed lockfile at `iosApp/RoosterTV-ios.xcodeproj/project.xcworkspace/xcshareddata/swiftpm/Package.resolved` resolves exactly one source-control package:

| Package | URL | Resolved revision | Selected product |
|---|---|---|---|
| `MPVKit` (`mpvkit`) | [`https://github.com/NuvioMedia/MPVKit.git`](https://github.com/NuvioMedia/MPVKit/tree/1671d3016195f8a703cc21296121ea6b988325a8) | `1671d3016195f8a703cc21296121ea6b988325a8` | `MPVKit` (not `MPVKit-GPL`) |

The pinned [NuvioMedia `Package.swift`](https://github.com/NuvioMedia/MPVKit/blob/1671d3016195f8a703cc21296121ea6b988325a8/Package.swift) selects `_MPVKit`, which links `Libmpv`, `_FFmpeg`, `Libuchardet`, and `Libbluray`. The `_FFmpeg` target selects the following binary XCFramework targets; checksums and exact release URLs are in the SBOM. The `Libmpv` archive is a custom WhiteGiso release, not the stock MPVKit release.

| Selected target | Pinned artifact version/release |
|---|---|
| `Libmpv` | `0.41.0-n8.1.2-nuvio.5-long-form-video.2` |
| `Libavcodec`, `Libavdevice`, `Libavfilter`, `Libavformat`, `Libavutil`, `Libswresample`, `Libswscale` | `0.41.0-n8.1.2` |
| `Libcrypto`, `Libssl` | OpenSSL build `3.3.5` |
| `gmp`, `nettle`, `hogweed`, `gnutls` | GnuTLS build `3.8.11` |
| `Libunibreak`, `Libfreetype`, `Libfribidi`, `Libharfbuzz`, `Libass` | libass build `0.17.5` |
| `Libbluray` | `1.4.0` |
| `Libuavs3d` | `1.2.1-xcode` |
| `Libdovi` | `3.3.2` |
| `MoltenVK` | `1.4.1` |
| `Libshaderc_combined` | `2025.5.0` |
| `lcms2` | `2.17.0` |
| `Libplacebo` | `7.360.1` |
| `Libdav1d` | `1.5.2-xcode` |
| `Libuchardet` | `0.0.8-xcode` |

`Libmpv-GPL` and the `Libav*-GPL` targets are not dependencies of the selected product. `Libsmbclient` occurs only in `_FFmpeg-GPL` and is not selected. `Libluajit` is conditional on macOS and is not selected for iOS. Apple frameworks and system libraries linked by the package include AVFoundation, CoreAudio, AudioToolbox, CoreVideo, CoreFoundation, CoreMedia, Metal, VideoToolbox, bz2, iconv, expat, resolv, xml2, z, and libc++; these are supplied by the Apple SDK, not vendored third-party packages.

The upstream [MPVKit release README](https://github.com/mpvkit/MPVKit/blob/0.41.0-n8.1.2/README.md) describes its default product as LGPL-3.0; its [license text](https://github.com/mpvkit/MPVKit/blob/0.41.0-n8.1.2/LICENSE) is copied to `third-party-license-files/ios/mpvkit/`. The selected product is `MPVKit`, not `MPVKit-GPL`, and the pinned NuvioMedia manifest selects 28 non-GPL binary targets. The exact manifest revision pins an archive URL and SHA-256 for every target; the SBOM records each. The prebuilt archives themselves were not downloaded or rehashed here.

The custom [WhiteGiso `Libmpv` release](https://github.com/WhiteGiso/MPVKit/releases/tag/0.41.0-n8.1.2-nuvio.5-long-form-video.2) has source tag commit `da4b7da256a5d67dee74f576762ceb9067fc7a71`, archive SHA-256 `8d1b2b098615ecfb4cf0c29e11a50a0377c385ef0c74ba6b11e89d5856d067eb`, and nine source patch files in that tag. The patch names are `0001-player-add-moltenvk-context.patch`, `0002-revert-build-static.patch`, `0003-allow-avfoundation-on-ios.patch`, `0004-guard-audiounit-render-buffers.patch`, `0005-validate-audio-frame-buffers.patch`, `0006-negotiate-shared-audiounit-channels.patch`, `0007-optional-ios-picture-in-picture.patch`, `0008-replay-gop-after-videotoolbox-session-loss.patch`, and `0009-keep-host-audio-session-category.patch`. The builder source pins mpv `v0.41.0`, FFmpeg `n8.1.2`, OpenSSL `3.3.5`, GnuTLS `3.8.11`, libass `0.17.5`, FreeType `VER-2-14-3`, FriBidi `v1.0.16`, HarfBuzz `14.2.0`, libbluray `1.4.0`, dav1d `1.5.2`, libplacebo `v7.360.1`, libdovi `3.3.2`, MoltenVK `v1.4.1`, shaderc `v2025.5`, libunibreak `libunibreak_6_1`, and libuchardet `v0.0.8`. For uavs3d, the binary wrapper release is `1.2.1-xcode`, but its pinned builder commit `49c90b98698277373a144087dd0876474347de9e` clones the latest upstream source, so the actual source revision is not pinned.

The pinned WhiteGiso source's default FFmpeg argument path assigns `ffmpegConfiguers`, which includes both `--enable-version3` and `--enable-nonfree`; `--enable-gpl` is only appended if the opt-in GPL build flag is set. Upstream [FFmpeg license documentation](https://github.com/FFmpeg/FFmpeg/blob/n8.1.2/LICENSE.md) says a build using `--enable-nonfree` is unredistributable. The Package.swift checksum proves only which archive the package manager is expected to fetch; it does not attest which builder source/config produced it. This is a release-blocking uncertainty: the owner/supplier must provide the exact archive build configuration and provenance, or replace the FFmpeg/libmpv archives with a demonstrably redistributable build and matching source.

Upstream source-project license declarations are now mapped per selected target in the inventory and SBOM (LGPL, Apache-2.0, MIT, ISC, BSD, Zlib, and FreeType's FTL/GPL alternatives). These are source-level findings, not proof that each binary contains only those files or includes all transitive notices. The exact native archive contents, license texts/NOTICE files, build inputs, patched source, and release-matched corresponding-source delivery remain unresolved for the 28 targets. The pinned NuvioMedia fork tree itself has no `LICENSE`, `NOTICE`, or `COPYING` file.

### Selected MPVKit native target source-license matrix

The license entries below identify the upstream source-project terms used by each builder/source version. They do **not** resolve what is inside a specific XCFramework archive or replace the missing source/build attestation. All 28 native binary targets keep an unresolved SBOM status until binary-specific notices and corresponding source are confirmed.

| Selected target(s) | Source version in pinned builder | Upstream license evidence | Review status |
|---|---|---|---|
| `Libmpv` | mpv `v0.41.0`; default builder uses `-Dgpl=false` | [mpv copyright/license modes](https://github.com/mpv-player/mpv/blob/v0.41.0/Copyright): LGPL-2.1-or-later in LGPL mode; GPL-2.0-or-later otherwise | Nine custom patches are identified at the WhiteGiso tag, but release artifact provenance and matching source delivery remain pending. |
| `Libavcodec`, `Libavdevice`, `Libavfilter`, `Libavformat`, `Libavutil`, `Libswresample`, `Libswscale` | FFmpeg `n8.1.2` | [FFmpeg license](https://github.com/FFmpeg/FFmpeg/blob/n8.1.2/LICENSE.md): LGPL-2.1-or-later normally; builder's `--enable-version3` selects LGPL-3.0-or-later absent GPL code | The same default argument list includes `--enable-nonfree`; FFmpeg says that makes the build unredistributable. Exact asset build flags are not attested. The user approved the license review, but that approval does not prove the archives' effective flags or redistribution status. |
| `Libcrypto`, `Libssl` | OpenSSL `3.3.5` | [OpenSSL release license](https://github.com/openssl/openssl/tree/openssl-3.3.5): Apache-2.0 | Exact binary lineage, notices and source delivery remain pending. |
| `gmp` | GMP `v6.2.1` | [GNU MP 6.2.1 copying terms](https://gmplib.org/gmp-man-6.2.1.pdf): LGPL-3.0-or-later **or** GPL-2.0-or-later | Exact compiled selection and source correspondence pending. |
| `nettle`, `hogweed` | Nettle `nettle_3.10_release_20240616` | [Nettle copying terms](https://sources.debian.org/src/nettle/3.10.1-1/debian/copyright/): LGPL-3.0-or-later **or** GPL-2.0-or-later, with per-file exceptions | Exact compiled selection and source correspondence pending. |
| `gnutls` | GnuTLS `3.8.11` | [GnuTLS licensing](https://github.com/gnutls/gnutls/tree/3.8.11): core library LGPL-2.1-or-later; other source can be GPL-3.0-or-later | Exact compiled source set and notices pending. |
| `Libunibreak` | libunibreak `6.1` (`libunibreak_6_1`) | [Upstream project](https://github.com/adah1972/libunibreak/tree/libunibreak_6_1): Zlib | Binary lineage and bundled notices pending. |
| `Libfreetype` | FreeType `2.14.3` (`VER-2-14-3`) | [FreeType license choices](https://github.com/freetype/freetype/blob/VER-2-14-3/LICENSE.TXT): FreeType License (FTL) **or** GPL-2.0-or-later | Builder's selected license choice and exact source/notice set pending. |
| `Libfribidi` | FriBidi `1.0.16` | [GNU FriBidi](https://github.com/fribidi/fribidi/tree/v1.0.16): LGPL-2.1-or-later | Binary lineage and corresponding source pending. |
| `Libharfbuzz` | HarfBuzz `14.2.0` | [HarfBuzz COPYING](https://github.com/harfbuzz/harfbuzz/blob/14.2.0/COPYING): Old MIT; individual subdirectories can add licenses | Binary lineage and additional third-party notices pending. |
| `Libass` | libass `0.17.5` | [libass project](https://github.com/libass/libass/tree/0.17.5): ISC | Binary lineage and transitive notices pending. |
| `Libbluray` | libbluray `1.4.0` | [VideoLAN libbluray](https://images.videolan.org/developers/libbluray.html): LGPL | Exact release-source license text and binary/source correspondence pending. |
| `Libuavs3d` | XCFramework release `1.2.1-xcode`; source wrapper clones latest uavs3d | [uavs3d project](https://github.com/uavs3/uavs3d): BSD-3-Clause | Source commit is not pinned by the selected builder, so the exact build input is unresolved. |
| `Libdovi` | libdovi `3.3.2` | [libdovi source tag](https://github.com/quietvoid/dovi_tool/tree/libdovi-3.3.2): MIT | Binary lineage and notices pending. |
| `MoltenVK` | MoltenVK `1.4.1` | [MoltenVK license](https://github.com/KhronosGroup/MoltenVK/tree/v1.4.1): Apache-2.0 | Binary target may include upstream dependencies; archive-specific third-party notices/source pending. |
| `Libshaderc_combined` | shaderc `2025.5` | [shaderc license](https://github.com/google/shaderc/tree/v2025.5): Apache-2.0 | Combined archive's glslang/SPIRV dependency licenses/notices and source provenance pending. |
| `lcms2` | Little CMS `2.17` | [Little CMS release](https://github.com/mm2/Little-CMS/tree/lcms2.17): MIT | Binary lineage and notices pending. |
| `Libplacebo` | libplacebo `v7.360.1` | [libplacebo source tag](https://github.com/haasn/libplacebo/tree/v7.360.1): LGPL-2.1-or-later | Binary lineage and corresponding source pending. |
| `Libdav1d` | dav1d `1.5.2` | [VideoLAN dav1d](https://code.videolan.org/videolan/dav1d/-/tree/1.5.2): BSD-2-Clause | Binary lineage and notices pending. |
| `Libuchardet` | uchardet `0.0.8` | [upstream license page](https://www.freedesktop.org/projects/uchardet/): MPL-1.1, GPL-2.0-or-later and LGPL-2.1-or-later are present | Exact per-file license mapping and binary notices pending. |

The pinned WhiteGiso builder tag is [`da4b7da256a5d67dee74f576762ceb9067fc7a71`](https://github.com/WhiteGiso/MPVKit/tree/da4b7da256a5d67dee74f576762ceb9067fc7a71). The selected `Libmpv` archive's pinned manifest SHA-256 is `8d1b2b098615ecfb4cf0c29e11a50a0377c385ef0c74ba6b11e89d5856d067eb`; its release tag notes iOS slice rebuilds and carries the nine source patches listed above. No archive source-build attestation was available in this review.

## Nuvio Engine Apple framework

Full iOS includes the Apple XCFramework produced from the `NuvioEngine.xcframework` package. `scripts/prepare-ios-dependencies.sh` downloads and SHA-256 verifies the archive before extracting the iOS device and simulator slices.

| Property | Value |
|---|---|
| Version | `0.1.6` |
| Source archive | [`nuvio-engine-apple-0.1.6.zip`](https://github.com/NuvioMedia/nuvio-engine/releases/download/v0.1.6/nuvio-engine-apple-0.1.6.zip); upstream [release](https://github.com/NuvioMedia/nuvio-engine/releases/tag/v0.1.6), [third-party notices](https://github.com/NuvioMedia/nuvio-engine/blob/v0.1.6/THIRD_PARTY_NOTICES.md), and [project license](https://github.com/NuvioMedia/nuvio-engine/blob/v0.1.6/LICENSE) |
| SHA-256 | `f556718ec0fd122a61bc5408307b19fcd54397595954c46c6ff8db1e5a179421` |
| Bundled license/notice files | `NUVIO-ENGINE-LICENSE.txt`, `THIRD_PARTY_NOTICES.md`, `LIBTORRENT-LICENSE.txt`, `LIBTORRENT-COPYING.txt`, `BOOST-LICENSE_1_0.txt`, `OPENSSL-LICENSE.txt`, `TRY_SIGNAL-LICENSE.txt` |
| Declared licenses | Nuvio Engine GPL-3.0-or-later; libtorrent BSD-3-Clause; Boost BSL-1.0; OpenSSL Apache-2.0; try_signal BSD-3-Clause |

The v0.1.6 notice identifies libtorrent `2.0.12`, commit `740a0b9aeabe00e762cc0efe4a0f27593db2550b`; Boost `1.86.0`, archive SHA-256 `1bed88e40401b2cb7a1f76d4bab499e352fa4d0c5f31c0dbae64e24d34d7513b`; and OpenSSL `3.5.7`, archive SHA-256 `a8c0d28a529ca480f9f36cf5792e2cd21984552a3c8e4aa11a24aa31aeac98e8`. The exact tag source commit is `167f8541d2e07212a9cf7034b9ca4a0c3b6be4d3`; release v0.1.6 publishes the archive checksum above, which matches the archive downloaded and verified against the mobile dependency script. The tag's `scripts/prepare-native-dependencies.sh` pins libtorrent and try_signal and checks the try_signal submodule revision `105cce59972f925a33aa6b1c3109e4cd3caf583d`; its `.gitmodules` URL is `https://github.com/arvidn/try_signal.git`. That resolves the exact try_signal identity and BSD-3-Clause notice. The tag also includes native build source/scripts and twelve Nuvio libtorrent patches. The Engine release page has no build attestation tying the published XCFramework archive to that source commit; that source-to-archive correspondence still requires the release owner's build provenance. `Text::Template` 1.61 is a checksummed OpenSSL build-time input, not shipped; llvm-mingw is Windows-only and not shipped in iOS. The license and notice files from the exact verified Engine archive are checked in under `third-party-license-files/ios/nuvio-engine/`.

## Other iOS-shipped source and native assets

- `iosApp/iosApp/Resources/Fonts/NotoSans-Regular.ttf` SHA-256 `b85c38ecea8a7cfb39c24e395a4007474fa5a4fc864f6ee33309eb4948d232d5` exactly matches `hinted/ttf/NotoSans/NotoSans-Regular.ttf` at the pinned upstream [`notofonts/noto-fonts` commit `ffebf8c1ee449e544955a7e813c54f9b73848eac`](https://github.com/notofonts/noto-fonts/tree/ffebf8c1ee449e544955a7e813c54f9b73848eac). Its adjacent `OFL.txt` SHA-256 `0dab92d0544f7b233403f14b84a663bdbfa746982eda629e7f4f9ffe1b036feb` exactly matches that commit’s root `LICENSE`, which declares SIL OFL 1.1. The upstream font and license evidence are exact byte matches; the license text is included in the release bundle.
- `iosApp/iosApp/Resources/Fonts/subfont.ttf` is Noto Sans CJK SC Regular. Its SHA-256 `2c76254f6fc379fddfce0a7e84fb5385bb135d3e399294f6eeb6680d0365b74b` exactly matches the official [`Sans2.004` Noto CJK source file](https://raw.githubusercontent.com/notofonts/noto-cjk/Sans2.004/Sans/OTF/SimplifiedChinese/NotoSansCJKsc-Regular.otf). The tag's `LICENSE` declares SIL OFL 1.1; the exact license text is staged at `third-party-license-files/ios/fonts/Noto-CJK-OFL-1.1.txt`. The earlier filename `NotoSansCJKsc-Regular.otf` was renamed to `subfont.ttf`; the binary was not modified. This font's identity/license gap is resolved.
- No `.framework`, `.xcframework`, `.a`, `.dylib`, `.so`, or `.aar` is checked into the iOS app tree. The Nuvio Engine XCFramework is fetched from the pinned release archive; MPVKit and its native XCFrameworks are fetched by SwiftPM from the pinned manifest URLs.
- `composeApp/libs/*.aar` contains Android-only artifacts (including Android Media3/MPV/FFmpeg, Nuvio Engine Android, libass, and QuickJS). Android source sets and these AARs do not enter the iOS target.
- iOS uses Apple SDK frameworks and system libraries listed above; those are platform components, not third-party notices.

## Test-only and host/build-only dependencies

These do not ship in the iOS app:

- `commonTest` / `iosTest` test classpath: `org.jetbrains.kotlin:kotlin-test:2.4.10`, `org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2`, and `io.ktor:ktor-client-mock:3.4.1`.
- `androidHostTest`: MockK `1.13.12`, Robolectric `4.16`, Compose UI test JUnit4 and manifest `1.13.0-beta01`, WorkManager testing `2.10.3`, and OkHttp MockWebServer `5.3.2`.
- Build plugins/tooling include Kotlin Multiplatform and serialization `2.4.10`, Android Gradle Plugin `9.2.1`, Compose Multiplatform/compiler `1.13.0-beta01`, Sentry Gradle plugin `6.14.0`, and Android baseline profile plugin `1.5.0`. Gradle, Kotlin/Native, Xcode, Apple SDKs, and generated Compose framework glue are build/runtime toolchain inputs rather than separately selected app dependencies.
- Android-only app dependencies include VPN modules, SMBJ, AndroidX Activity/AppCompat/WorkManager/Media3, OkHttp, Gson, Guava, Coil GIF, Android Ktor/ Sentry, Android MPV/FFmpeg/libass/QuickJS binaries, and Android-only source sets. They are excluded from iOS distribution selection.
- Nuvio Engine `Text::Template` and Windows `llvm-mingw` are build-only/platform-excluded as described above.

## Resolution limits and accepted release scope

The canonical root Gradle report was attempted with JDK 17 and the committed wrapper, without building the app. Root configuration evaluated `:vpn-android` and stopped because Android NDK license `ndk;29.0.14206865` has not been accepted. No Android SDK/NDK terms were accepted, no SDK package was installed, and no fake SDK metadata was used. The blocked command was:

```sh
./gradlew :composeApp:dependencies \
  --configuration iosArm64MainResolvableDependenciesMetadata \
  -Pnuvio.ios.distribution=full \
  --configure-on-demand
```

The standalone iOS-only resolution succeeded as a dependency report; the app was not built and no tests were run. Xcode/SwiftPM binary resolution was unavailable because neither Xcode nor Swift is installed. SwiftPM evidence therefore comes from the committed `Package.resolved`, its exact pinned `Package.swift`, release metadata, and checksum declarations.

The audit and underlying evidence remain **INCOMPLETE**. The user accepted the following inventory, source, privacy, and security gaps as out of scope for this release. The Release workflow checks for these recorded dispositions; it does not mark any technical status complete or assert the missing evidence exists:

1. **Canonical Gradle model (accepted out of scope):** a root-project iOS arm64 dependency report from a permitted host, or owner review confirming the KMP-only mirror matches every effective iOS exclusion/resolution rule. The current report stays a KMP-only model; no SDK/NDK terms were accepted and no SDK metadata was fabricated.
2. **FFmpeg archive configuration (accepted with license-review sign-off):** the exact archive build flags remain unverified. The pinned builder source includes `--enable-nonfree`; this inventory does not claim that the selected archives are redistributable or that the flag was used. The user confirmed license-review approval without supplying new component evidence.
3. **MPVKit binary provenance/notices (accepted out of scope):** the pinned 28 archives still lack artifact-to-source/build attestations, exact per-binary transitive notices, complete patched source/build materials, and release-specific corresponding-source delivery evidence. The Package.swift URLs/checksums alone do not establish these facts. The selected uavs3d builder pulls `latest`; uchardet per-file licensing is not mapped.
4. **Engine archive correspondence (accepted out of scope):** no release/build provenance ties the hash-verified Nuvio Engine v0.1.6 Apple archive to source commit `167f8541d2e07212a9cf7034b9ca4a0c3b6be4d3`. The try_signal submodule revision itself is resolved and recorded above.
5. **Corresponding-source materials (accepted out of scope):** the current draft and main commit do not establish release-matched source, patches, build scripts/configurations, notices, or rebuild/relink instructions for every static native archive. The corresponding-source status remains INCOMPLETE.
6. **Privacy policy (accepted out of scope):** the external policy remains Android-only and the iOS supplement remains unpublished. No iOS coverage is claimed.
7. **Security contact/process (accepted out of scope):** no separate security-disclosure channel or contact was supplied. The public Discord support channel is not a sensitive-report route.

The SBOM includes the selected 245 Maven coordinates and Gradle edges, the one resolved Swift package and all 28 selected binary target checksums, the Engine components, and identified fonts. It intentionally remains marked INCOMPLETE; its separate disposition is ACCEPTED_OUT_OF_SCOPE for this release. That acceptance does not make it a complete SBOM or resolve source/binary mismatches.
