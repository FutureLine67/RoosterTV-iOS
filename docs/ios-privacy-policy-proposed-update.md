# Proposed iOS privacy-policy supplement

Publication status: PROPOSED, NOT PUBLISHED
Privacy policy disposition: ACCEPTED_OUT_OF_SCOPE (user-confirmed 2026-12-02)

This is a review draft for the owner of <https://homelessbrian.github.io/privacy.html>. The existing page describes Android TV/Google TV/Fire TV and Android phones/tablets; it does not name iOS, and this repository has not changed it. The user accepted iOS policy expansion as out of scope for this release. This draft is retained for transparency and does not represent the external page as covering iOS or act as a release gate.

This draft describes source-code behavior observed in the iOS full-distribution source. It does not verify the live backend configuration, server-side processing, data retention, or every third-party service's practices. Replace every open question with confirmed operational details before publication.

## Proposed supplement text

### Nuvio + IPTV Mobile for iOS

Nuvio + IPTV Mobile for iOS is the official iOS port of the Nuvio + IPTV fork. It is a media player and client. It does not include TV channels, playlists, or media content. You choose and configure the services and network sources the app connects to.

### Information the app processes

- **Account and device information.** When you sign in to a non-anonymous account, the app can register an installation ID, app version, platform, device model/name, and client name with the Nuvio backend configured for this build. The app also uses the account provider for authentication and stores an anonymous installation identifier and selected local authentication flags on the device. The persistence and backup behavior of all authentication SDK session data has not yet been audited.
- **Settings and profile sync.** If you sign in and enable sync, the app sends selected profile and application settings to the configured Supabase-compatible backend. Source code also sends provider credentials through a separate sync request; the selected provider names and credential JSON can include usernames, passwords, API tokens, or URLs. The app source removes some credentials from the general settings blob, but that does not remove the separate credential-sync request. The observed client code does not encrypt these sync payloads before sending them. Confirm the actual transport, server-side encryption, access controls, subprocessors, storage region, and retention with the backend operator.
- **Library and viewing state.** Features that sync profiles, library entries, watch progress, watched items, or media-server settings send those records to the configured backend. These records may reveal what you watch or the services you use. Confirm exact tables, retention, account deletion, and server access practices with the backend operator.
- **Playlists, guide sources, provider logins, and media URLs.** The app connects to the M3U, EPG, Xtream, Stalker, add-on, debrid, and media-server URLs you configure, as needed to load or play their content. Those services receive ordinary connection information such as your IP address and requests needed for the feature. Their operators' privacy policies apply to their own services. The app can connect to SMB servers on your local network; iOS asks for local-network access for discovery.
- **Other network services.** Depending on enabled features, the app requests artwork, metadata, sport schedules/scores, or other configured integrations from their service endpoints. An external endpoint may receive your IP address and feature-specific request data. The exact recipient, data fields, retention, and region for every integration have not been verified for this build and must be documented by the release owner.
- **Plugins and peer-to-peer playback in the full distribution.** The full iOS build includes plugin execution and peer-to-peer functionality. A plugin may make network requests to endpoints in its code or configuration. Peer-to-peer playback can contact the network endpoints required by the selected torrent or peer source. The app cannot verify those remote operators' retention, location, or privacy practices. Review plugin and source details before use.
- **Local files and preferences.** Settings and some account, device, and feature state are stored locally using iOS storage APIs, including `NSUserDefaults`. Live TV databases/files are placed in Application Support, use `NSFileProtectionCompleteUntilFirstUserAuthentication`, and are marked excluded from device backup. Downloads and recordings are also configured to be excluded from device backup. Those protections do not establish that every setting, authentication session, plugin file, or cached item has the same protection. The source audit has not confirmed the backup behavior of every local data type.
- **Live Activities.** If you use the downloads Live Activity, the app places the download title, subtitle, status, and progress in a local iOS Live Activity. The current implementation requests it with `pushType: nil`, so this code path does not request remote push updates. Activity content can be visible on the Lock Screen according to your device settings.
- **Crash reports and analytics.** The iOS source marks crash-report support as unavailable and does not select the Android Sentry dependency for iOS. This source inspection does not establish that every SDK or external service is free of diagnostics or analytics; the release owner must verify the final binary and service configuration before making a broader claim.

### Network and local-network access

The iOS app declares a local-network usage prompt and Bonjour discovery for `_smb._tcp`. Its `Info.plist` also enables `NSAllowsArbitraryLoads`; the release owner must confirm whether HTTP connections are required, explain the resulting transport behavior, and ensure that sensitive authentication data is only sent to approved secure endpoints.

### Storage, deletion, and your choices

You can choose whether to enable account sync and which provider sources to configure. Local Live TV files have the protections described above. The full iOS build used by the current IPA workflow disables the in-app account-deletion control even though account-deletion backend code exists. Confirm the supported deletion route, its contact, and its data-removal scope before publishing this policy. Local sign-out and local data removal may not delete server-side records.

### Contact and security reports

The current project README directs support questions and bug reports to the fork's Discord `#support` channel at <https://discord.gg/QjrhNt3pK5>. A separate security-disclosure address or process has not been published. Do not send sensitive credentials, provider access details, or private security reports to a public support channel. No separate security-disclosure process is published; the user accepted that gap as out of scope for this release. Discord support is not a sensitive-report channel.

## Owner confirmations if this draft is adopted for a future policy update

1. Identify the exact backend operator and deployed backend URL for the iOS release, all backend processors/subprocessors, storage region, retention, access controls, encryption at rest, backups, and deletion schedule.
2. Confirm Supabase authentication/session persistence, the precise synchronized tables and fields, and whether credentials are protected in transit and at rest. Source inspection found no client-side encryption of sync payloads.
3. Verify all external API/add-on/plugin/P2P recipients and data fields from the exact release configuration; provide their privacy links and retention details.
4. Confirm age eligibility, analytics/diagnostics, crash handling, privacy manifests, local backup behavior, and any Apple privacy-label disclosures from the final binary.
5. Provide an actual account-deletion route and confirm server-side deletion behavior for the full iOS build.
6. Decide whether a separate security-disclosure process will be offered; do not direct sensitive reports to public Discord support.
7. If iOS policy coverage is later brought into scope, have the external policy owner review and publish this supplement at the existing policy URL. Update `Publication status` here only after that external update is live.
