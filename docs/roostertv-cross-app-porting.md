# RoosterTV cross-app porting guide

This is the working record for bringing the iOS changes to the other RoosterTV apps. Desktop and Android TV are also behavior references. Check what each target already does, reuse its native navigation and storage, and apply the relevant shared Kotlin changes first.

Current iOS direction as of build 4604: browsing uses the full Cinemeta catalog again. The optional My Sources catalog below records the earlier experiment. Device language remains the first choice for audio and captions.

### Keep the catalog's shared ID for provider stream lookup

Cinemeta metadata supplies `moviedb_id` alongside the IMDb ID. Preserve that positive numeric ID in `MetaDetails.tmdbId` and use it in `OnDemandStreams` before attempting an external IMDb-to-TMDB lookup. Accept numeric strings too, while ignoring malformed, zero, or negative IDs. Keep the original IMDb ID for navigation and watch history.

This fixes providers being omitted when their title wording differs and no TMDB API key is configured. The reproduced case was **Legends of Tomorrow**, S2 E8. Cinemeta supplied `moviedb_id: 62643`, but the parser discarded it. Title-only lookup found two eagle4k1 copies and omitted tivi1b's **DC's Legends of Tomorrow (2016)**. All 13 imported copies across both providers returned that exact episode. The existing indexed lookup by TMDB ID already supports every provider and applies visibility/category restrictions.

Port the model, parser, and stream lookup changes together. `MetaDetailsParserTest` covers the reported series, a movie, numeric-string IDs, and invalid IDs. The rebuilt iPhone 15 simulator opened the shared S2 E8 page and displayed both eagle4k1 and the previously omitted tivi1b. Verification stopped at the stream picker and did not start playback or add test watch history. All 20 metadata parser tests passed in the focused JVM harness, and the Kotlin framework and Xcode simulator builds succeeded.

## 1. Let the profile choose its catalog

In **Content & Discovery → Browse catalog**, offer **Cinemeta catalog** and **My Sources**. The iOS implementation reuses the effective profile's existing Cinemeta enabled preference, which preserves earlier choices and keeps Cinemeta as the default for new profiles. My Sources shows movies and series from the profile's enabled IPTV imports and selected media-server libraries in Discover. The choice controls browsing. Shared metadata can still enrich a title the user opens from an available source.

The My Sources feed applies profile visibility, hidden VOD categories, parental locks, and portal identity checks before returning pages. Reload the feed when these settings or the source inventory change, including after a profile switch.

See [catalog settings](../composeApp/src/commonMain/kotlin/com/nuvio/app/features/settings/ContentDiscoverySettingsPage.kt), [My Sources catalog](../composeApp/src/commonMain/kotlin/com/nuvio/app/features/search/MySourcesCatalog.kt), and [Discover integration](../composeApp/src/commonMain/kotlin/com/nuvio/app/features/search/SearchScreen.kt).

## 2. Give each title one detail page

When a user opens a movie or series from Home, Discover, search, or an IPTV provider listing, route to the shared movie or series detail page. Keep the provider item ID as a lookup hint. Matched copies of the same title should use the same page regardless of which listing the user tapped. The desktop reference is **On Demand → Arrow (2012)**, which opens the shared synopsis, cast, and seasons.

1. Resolve the source item to a shared title identity. The iOS implementation tries IMDb, TMDB-to-IMDb conversion, and a unique Cinemeta match on cleaned title and release year. When a provider appends a region tag, search the displayed title first and fall back to the title without the tag. It can use the TMDB catalog ID when available. An unresolved item can still open the same detail layout with its local metadata and source.
2. Use shared metadata for the title, artwork, synopsis, cast, and episode descriptions. Build the available episodes and stream choices from the user's configured sources. Merge movies by title identity and series episodes by season and episode number. A series can have different source choices for each episode.
3. Resolve playback using each matched source's own reference, URL, headers, and download identifiers. Apply the active profile's source and library rules. Preserve distinct playable options and collapse duplicate entries.
4. Save progress under the shared title and episode IDs, such as `tt9319668` and `tt9319668:1:1`. Continue Watching and Up Next reopen using those IDs alone. Resolve the shared title and release year when the original provider listing is unavailable so the title can still be matched against configured sources.
5. Keep language, region, and quality variants as separate stream choices. Look up provider IDs and decorated title matches together, including copies whose provider omits a shared ID. Remove the per-title stream count cap and keep the provider's original label visible on each choice. The main picker and the in-player Sources panel combine the streams already resolved for the title with results from other configured providers. Show known choices while additional searches run.

See [navigation and download entry points](../composeApp/src/commonMain/kotlin/com/nuvio/app/DetailsDestinations.kt), [identity and merging](../composeApp/src/commonMain/kotlin/com/nuvio/app/features/details/RestrictedMetaDetails.kt), [IPTV matching](../composeApp/src/commonMain/kotlin/com/nuvio/app/features/details/RestrictedIptvDetails.kt), and [stream lookup](../composeApp/src/commonMain/kotlin/com/nuvio/app/features/streams/StreamsRepository.kt).

## 3. Put Download on each available episode

Give each available, aired episode a visible Download action on its card or row, with an accessibility label such as **Download episode 1**. Wire it to the existing download source picker with the chosen episode's ID, season, and episode number. When the user picks a source, use that provider's existing download flow. On TV, confirm the new button can be reached with a remote and has a clear focus state.

On iOS, use the app's local Downloads storage for eligible direct IPTV files. The iOS folder picker returns no external destination. Check the selected playlist and episode against the active profile before enqueueing, and retain the source category so the Downloads screen can enforce profile visibility.

During offline playback, use the saved file to identify the download and credit time watched to the active profile. Keep resume history keyed to the shared title and episode IDs. Watch time follows the app's tracking setting and the active profile's visibility rules. With tracking enabled, downloads open in the built-in player so the app can measure actual playback time.

See [episode cards and rows](../composeApp/src/commonMain/kotlin/com/nuvio/app/features/details/components/DetailSeriesContent.kt) and the [existing source picker](../composeApp/src/commonMain/kotlin/com/nuvio/app/features/streams/StreamsScreen.kt).

### Language order in the player

Show known device-language stream variants first across providers. On playback startup, select a matching audio track when available, using the other audio preferences as fallbacks. Keep a track the viewer explicitly selected. In the captions menu, list device-language groups first among the available languages and keep the Off control available. Test by opening a file whose default audio differs from the device language and that has captions in both languages.

## 4. Make the active profile easy to manage

Put **Switch Profile** and **Edit Current Profile** at the top of profile settings. Show the active profile's name. Reuse the existing PIN-aware chooser and existing editor. For the editor, place an accessible **Close** control in the top corner. On iOS it is a top-right X and dismisses the editor without saving. Verify that switching profiles while browsing clears the previous profile's catalog and source choices.

See [profile shortcuts](../composeApp/src/commonMain/kotlin/com/nuvio/app/features/settings/SettingsRootPage.kt), [active profile editor dialog](../composeApp/src/commonMain/kotlin/com/nuvio/app/features/settings/AccountSettingsPage.kt), and [profile editor header](../composeApp/src/commonMain/kotlin/com/nuvio/app/features/profiles/ProfileEditScreen.kt).

## 5. Retry the initial account setup lookup

The iOS Live TV sync change retries the initial saved setup request after a transient failure. Attempts start immediately, then wait 2, 10, and 30 seconds between retries. Stop when the check completes or the account changes. Keep the existing account ownership, reconciliation, and restore rules. This is the setup path to check when playlists, guides, or sports favorites are missing after sign-in. The retry by itself does not establish that all of those data types sync across devices.

See [cloud setup handling](../composeApp/src/commonMain/kotlin/com/nuvio/app/features/livetv/sync/LiveTvCloudSync.kt) and [retry tests](../composeApp/src/commonTest/kotlin/com/nuvio/app/features/livetv/sync/LiveTvInitialSetupRetryTest.kt).

## iOS build and branding reference

The project is [RoosterTV-ios.xcodeproj](../iosApp/RoosterTV-ios.xcodeproj/project.pbxproj) and its existing shared scheme is `iosApp`. The Apple product and executable name is `RoosterTV`, set in [Config.xcconfig](../iosApp/Configuration/Config.xcconfig). The build failure shown in Xcode was a Swift package resolution failure involving missing or invalid binary artifacts. The iOS build was restored using valid artifacts for the pinned package versions. Each target app should retain its own build configuration, application ID, and signing identity.

## Verification to carry forward

| Check | iOS evidence or remaining work |
| --- | --- |
| Build and launch | Signed Debug builds passed and were installed on iPhone 13 and iPhone 15 simulators. The last picker changes were checked on iPhone 15. |
| Catalog and profiles | Browsed imported movies and series in My Sources. Opened the profile chooser and confirmed the editor's Close button returned to settings. On each port, also verify persistence, locked categories, and switching between profiles with different sources. |
| Shared title, history, and Up Next | The baseline **Go to details** action failed in My Sources because history reopened without the provider listing. After the fix, the iPhone 15 simulator saved offline playback of *1899* as `tt9319668:1:1`, showed **The Boy** as S1 E2 in Up Next after completion, and opened the shared *1899* page from that card. The offline *Arrow* pilot completed under `tt2193021:1:1`. Up Next then opened the shared stream picker for S1 E2, **Honor Thy Father**, and played from it. |
| Episode download and watch time | The baseline iPhone picker stalled on **Finding streams…**. The signed test builds downloaded episode 1 of *1899* and episode 1 of *Arrow* and played their saved files after the fixture server was stopped. Both files matched the fixture bytes. Offline *Arrow* resumed the same episode record as online playback, added 114 seconds of on-demand watch time, and counted one episode play on the simulator profile. The focused eligibility check also covered hidden and locked sources. |
| Audio, captions, and source variants | A focused check retained all 16 Arrow variants across two fixture providers. The rebuilt app opened *Arrow UK* on the shared *Arrow* page and showed six English-labeled choices first. Inside the player for S1 E2, playback switched from Fixture A to the Brazilian-tagged stream from Fixture B and retained the shared episode title. The player selected English audio from the French-first file and listed English first among the caption languages, after the None control. |
| Account setup | Retry and cancellation cases are recorded in the test source. On each port, test sign-in after a transient failure and verify source lists and team favorites against a second device using a test account. |

When landing a port, add its app and version, source commit, and verification results here or link to its release notes.

Use the profile-scoped My Sources inventory for Home’s IPTV rows and for Discover when the profile selects My Sources or Cinemeta’s manifest is unavailable. Home keeps the IPTV rows available alongside any enabled Cinemeta rows. Recheck the active profile and category permissions when loading each page. A failed catalog manifest or page should leave source rows usable and display a short, localized error if Home has no rows to show.

Bundle OpenSubtitles lookup and intro-skipping support with the player. They use the shared IMDb title ID and, for a series, the active season and episode. OpenSubtitles works without a profile add-on manifest. Intro skipping uses file chapters and published segment markers, with a bounded remote lookup that preserves chapter markers on network changes. Test both with Cinemeta browsing disabled and confirm the Skip Intro button during an episode with a published intro marker.

The simulator console also returned a missing `watch_party_enabled` backend function. This was observed during startup, independently of the local episode download and playback tests.

Two iPhone 15 simulator exits during accessibility inspection ended in `AccessibilityElement.scrollableProtocol` in Compose Multiplatform 1.13.0. One happened while scrolling the choices and one while entering the player. The later visual pass opened the regional tile, started the download, and played it offline. Repeat the accessibility scenarios on a physical device before treating them as resolved. [Compose release notes](https://github.com/JetBrains/compose-multiplatform/releases)
