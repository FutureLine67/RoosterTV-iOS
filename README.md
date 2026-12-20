<div align="center">

# Rooster TV Mobile (iOS)

**The iOS app in this repository combines Nuvio's media library with personal IPTV sources, Live TV, Sports, Calendar, On Demand, downloads, and recordings. It is a Kotlin Multiplatform fork of [Nuvio Mobile](https://github.com/NuvioMedia/NuvioMobile).**

[![License](https://img.shields.io/badge/license-GPL--3.0-blue?style=for-the-badge)](LICENSE)

[Features](#features) · [First run](#first-run) · [Install](#install) · [Build](#build-from-source) · [Contribute](#contributing) · [Privacy and security](#privacy-and-security)

</div>

---

## iOS support

- iPhone and iPad, running iOS 16.1 or later.
- The full IPA build includes Nuvio plugins and peer-to-peer playback.
- The app does not include channels, playlists, or media. Add sources that you own or are authorized to use.

## Features

- **Nuvio library:** add-ons, Library, Continue Watching, Trakt, Simkl, MDBList, subtitles, and video playback.
- **Live TV:** M3U, Xtream, and Stalker/Ministra sources; XMLTV guides; catch-up; Multiview; channel groups, favorites, search, and backup channels.
- **On Demand:** provider movies and series, search, categories, and downloads for offline viewing.
- **Sports:** scores, schedules, team and league follows, channel matching, game details, and reminders.
- **Calendar:** followed show releases and sports events, with reminders.
- **Recordings:** schedule recordings to app storage and browse and play recordings already on SMB shares.
- **Setup Sync:** sync selected playlists, guides, favorites, follows, and preferences through the configured account backend.

## Current iOS limitations

- **VPN:** No in-app VPN profile import or routing for playback, playlist, or guide traffic.
- **Sports alerts:** Live score updates run while the app is active. They do not continue as background push notifications while iOS suspends the app. Scheduled game reminders can still fire.
- **Background tasks:** Downloads pause when the app enters the background. Scheduled recordings cannot start while the app is backgrounded.
- **Channel tools:** No per-channel audio delay or automatic sports channel availability checks.
- **Recordings:** Recordings cannot be saved to document-provider folders or uploaded to SMB shares. SMB recordings can be browsed and played, but cannot be saved offline from SMB. Commercial detection and HEVC recording conversion or optimization are unavailable.
- **Network recovery:** iOS can reconnect to a stream that ends or freezes, but it does not automatically retry when network connectivity returns while the app remains open.

## First run

1. In **Settings → Live TV**, add an M3U playlist or Xtream login. Stalker/Ministra portals are also supported.
2. Add an XMLTV guide or guide file if your source does not provide one.
3. Open **Live TV**, **Sports**, or **On Demand**. In Sports, follow the teams and leagues you want to see; use Calendar to follow shows and review upcoming events.
4. Sign in and enable **Setup Sync** if you want supported settings and sources to sync through the configured backend.

## Install

The iOS workflows produce an unsigned arm64 IPA. Before installing it on a device, sign it with an Apple signing identity and provisioning profile compatible with the app and device. This repository does not provide signing credentials.

Use the [unsigned IPA test workflow](.github/workflows/test-build.yml) to build the full edition, restricted edition, or both. Select Debug or Release. The workflow uploads artifacts without publishing a release.

- Increase `CURRENT_PROJECT_VERSION` for each distinct IPA candidate. A public Release also requires a three-number numeric `MARKETING_VERSION`.

See [iOS build and sideload instructions](docs/ios-unsigned-ipa.md) for local build requirements, configuration, packaging, and signing details. The workflows use repository secrets for backend and Live TV configuration; keep their values out of source control.

## Build from source

Local iOS builds require macOS with Xcode, Java 17, and the build dependencies described in the [iOS build guide](docs/ios-unsigned-ipa.md). That guide includes the dependency preparation script, the `xcodebuild` command, required local configuration, and IPA packaging steps.

## Contributing

See the [RoosterTV cross-app porting guide](docs/roostertv-cross-app-porting.md) for recent iOS behavior changes, implementation references, and verification status.

Read [CONTRIBUTING.md](CONTRIBUTING.md) before opening an issue or pull request. The project accepts focused fixes for documented issues, small maintenance, documentation corrections, and translations. UI and behavior changes must follow the issue, approval, and evidence requirements in that guide.

For iOS bug reports, include the device model, iOS version, app version or commit, install method, reproduction steps, and expected versus actual behavior.

For setup help and routine support, use the [repository issues](https://github.com/CoreyHayward/NuvioPlusIPTV-IOS/issues) or the project's [Discord `#support`](https://discord.gg/QjrhNt3pK5).

## Privacy and security

Setup Sync can send selected settings and profile data to the backend configured for the build. Provider credentials use a separate sync request; the iOS client code does not encrypt those sync payloads before sending them. Review the [proposed iOS privacy supplement](docs/ios-privacy-policy-proposed-update.md), which is an unpublished draft. The published Nuvio privacy policy does not state that it covers this iOS app.

No separate security-reporting contact or process has been published. Do not post credentials or sensitive security reports in public issues or community channels.

## Credits and legal

This fork builds on [Nuvio Mobile](https://github.com/NuvioMedia/NuvioMobile). It is licensed under the GNU General Public License v3.0. See [LICENSE](LICENSE), [third-party notices](THIRD_PARTY_NOTICES.md), the [iOS dependency inventory](docs/ios-dependency-inventory-2026-12-02.md), and the [CycloneDX SBOM](docs/ios-dependency-sbom.cdx.json) for licensing and dependency records.

This app is a client-side player. It does not provide channels, playlists, or media. Downloads and recordings are saved when you choose to use those features. Use only sources you own or are authorized to access.

---

## Rooster TV

This tree is the **Rooster TV** iOS client, a rebrand of the Nuvio + IPTV fork. It talks to the
Rooster TV backend.

| What | Value |
| --- | --- |
| Account, profile and settings backend | `https://api.roostertv.app` |
| Live TV setup sync | `https://api.roostertv.app/functions/v1/livetv-cloud` |
| Device client name (backend allowlist) | `Rooster TV Mobile` |
| CI variables | `NUVIO_BACKEND_KEY` = Rooster TV publishable key, `LIVETV_APP_KEY` |
| Brand name in the UI | `app_brand_name` = Rooster TV in every locale |
| Launcher name and icons | iOS display name Rooster TV; icons and wordmarks from `brand/` |

The ignored `local.properties` holds `NUVIO_SUPABASE_URL` and `NUVIO_SUPABASE_ANON_KEY`. A local
build without it has no backend address.

Nuvio attribution stays in the licence notices. The bundle identifier (`com.nuvio.iptv.app`) and
the Xcode product name (`Nuvio`) are unchanged so existing signing profiles and build scripts keep
working; the home screen name comes from `CFBundleDisplayName`.
