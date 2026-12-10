<div align="center">

# Rooster TV Mobile (iOS)

**The shared mobile source for the official iOS port of the Nuvio + IPTV fork. It contains the Android app and a Kotlin Multiplatform iOS app. It adds Live TV, Multiview, Sports, Calendar, provider On Demand, downloads, and recording features to Nuvio Mobile. Features vary by platform: VPN and recording commercial processing are Android-only; the full iOS build includes plugins and peer-to-peer playback.**

[![License](https://img.shields.io/badge/license-GPL--3.0-blue?style=for-the-badge)](LICENSE)
[![Official iOS port of Nuvio + IPTV](https://img.shields.io/badge/official%20iOS%20port-Nuvio%20%2B%20IPTV-blue?style=for-the-badge)](https://github.com/homelessbrian/NuvioPlusIPTV-Mobile)
[![Based on Nuvio Mobile](https://img.shields.io/badge/based%20on-NuvioMedia%2FNuvioMobile-8A2BE2?style=for-the-badge)](https://github.com/NuvioMedia/NuvioMobile)

[What's new](#-new-in-this-update) · [Multiview](#-multiview) · [Sports hub](#-sports-hub) · [On Demand](#-on-demand) · [Calendar](#-calendar) · [Android VPN](#-built-in-vpn-android) · [Sync](#-one-setup-every-screen) · [Download](#-installation) · [Features](#-features) · [Setup](#-getting-started) · [iOS build and sideload](docs/ios-unsigned-ipa.md) · [Support](#-bug-reports-feature-requests--league-requests)

**Support:** [Discord `#support`](https://discord.gg/QjrhNt3pK5) · [Ko-fi](https://ko-fi.com/homelessbrian) · [PayPal](https://paypal.me/coreyhayward)<br>
**Privacy:** [Current policy](https://homelessbrian.github.io/privacy.html) (Android-only; iOS policy expansion is accepted out of scope for this release, so the page is not represented as covering iOS). See the [proposed iOS supplement](docs/ios-privacy-policy-proposed-update.md).

> ### 🙌 Big thanks to [ghbarker](https://github.com/ghbarker)
> The **built-in VPN**, **Multiview** and **Stalker / Ministra portals** are his work, and this app is built on his original phone port. Thank you!

</div>

---

## 🆕 New in this update

- **🎞️ On Demand Tidy View:** one switch turns your provider's movies and series into a Nuvio-style page: Trending, Popular and Top Rated rows, every title sorted into Genres, and a Directors collection.
- **📥 Downloads:** save movies and episodes to the phone or a folder you choose and watch them offline, from the ⋯ menu next to Play, from Home or from a title's sources. Add a **Downloaded** row to Home.
- **⏸️ Pause and rewind live TV,** rewind to when you tuned in, and keep catch-up on the phone while it plays.
- **⏭️ Skip commercials in recordings (BETA):** the phone finds the ad breaks in its recordings and skips them, or shows a **Skip commercial** button.
- **🏟️ Live game panel:** while a game plays, the player's **Game** button shows the live table, events, stats and line-ups, plus an optional goal pop-up.
- **🧩 Channels from add-ons:** add an add-on's channel list (like Pengu Play or CNCVerse Bridge) as a Live TV playlist, with the add-on's own guide.
- **📺 Live TV:** **Group duplicate channels**, **Channel filters**, audio sync for each channel, Live TV subtitle size and position, and a channel that keeps freezing moves to a backup by itself.
- **⏺️ Recordings:** **Keyword recording**, renaming, **Recording optimization** to save space, Keep forever, saving to any folder, and a Recordings row for Home.
- **🏆 Sports:** channel checks with quality badges, compact channel rows, team rosters and player profiles, possession icons, and per-league choices.
- **📊 Watch Stats,** and Setup Sync that restores your settings on a new phone.
- **Built on Nuvio Mobile 1.1.0-beta.3.**

---

## 🖥️ Multiview

Watch several channels, or several games, at the same time.

- **Open it** from the player's **Multiview** button on any channel, or choose **Add to Multiview** in a channel's menu.
- **Layouts:** side by side or stacked, with more layouts on tablets (one big pane with the others beside it). **Expand** one pane, then show all of them again, still playing.
- **Pick channels** from your groups, or live games from the **Sports** tab, and choose a game's other streams.
- **Filter the games:** chips over the Sports games for My Sports, All Events, Live Now and each sport that's on.
- **Out of the way:** the top bar, pane names and edges fade after a few seconds; tap to bring them back.
- **The sound follows the pane you pick.**
- **Keeps itself going:** a pane that drops reconnects by itself, and one that won't play moves to a backup copy of the channel. A call or another app pausing it doesn't count.

---

## 📱 One setup, every screen

- **Setup Sync (Nuvio Account Sync):** sign in to Nuvio and supported playlists, guides, favorites, Calendar follows, and preferences can sync across phones, tablets, and TVs. Available settings vary by platform; VPN profiles are Android-only. You can **choose what to sync**.
- **Works with the TV app:** Nuvio + IPTV for Google TV, Android TV and Fire TV uses the same setup. Set it up once, on whichever screen is easier.
- **Setup Sync:** selected settings and profile data sync to the backend configured for the build. Provider credentials use a separate sync request; the iOS client code does not encrypt those sync payloads before sending them. On iOS, Live TV files use iOS file protection and are excluded from Apple device backups. Review the [privacy policy](https://homelessbrian.github.io/privacy.html) and its [proposed iOS supplement](docs/ios-privacy-policy-proposed-update.md).
- **A new phone in minutes:** sign in and your settings and seek previews come back. Choices that depend on the device (Include 4K, buffer and cache sizes, brightness) stay on each phone.
- **Seek preview** remembers the on/off switch, when to make previews and the storage limit across Android phones, tablets and TVs. **Include 4K** stays on each device. Setup Sync can restore preferences even before you add a playlist. Each device generates its own preview images.
- **Look and layout** carries mobile choices such as Channel Display to your other Android phones and tablets. TV layout has its own saved preferences.

---

## 🏆 Sports hub

Sports shows scores and schedules, and works out **which of your own channels are showing each game**.

- **My Sports:** Live & Upcoming first, then a row for every team, league and name you follow, in your teams' colours.
- **All Events:** every game in your region's leagues plus everything you follow, with **day tabs** from a week back to a week ahead.
- **Follow anything:** teams, countries, whole leagues, or a **name** (a player, driver or fighter). One search finds teams and leagues alike.
- **200+ leagues:** NFL, NBA, NHL, MLB, MLS, college sports, the Premier League and the rest of UK and European football, rugby, cricket, F1, NASCAR, IndyCar, golf, tennis, UFC and more. Your own TV guide fills the gaps.
- **Every channel showing the game,** best match first. HD, FHD and SD copies of a channel share one row, and **Channels from** shows one region's or language's channels first. Your own country's TV channels are added to each game, national channels first.
- **League Networks:** each league's own channel in one place (NFL Network, NBA TV, Golf Channel and more), with the option to pick one by hand.
- **Sports addons:** have a sports addon installed in Nuvio, like **HighFly** or **StremVerse**? Sports uses it too, with nothing to set up.
  - **Found automatically:** open a game and the app looks for it in your addons. While the page is open and nothing has shown up yet, it keeps checking, since streams usually appear close to the start.
  - **Live streams in the channel list:** a game that's on shows the addons' streams after your own channels.
  - **Replays & highlights:** a finished game gets its own list of replays, highlights and recaps, including official highlights and condensed games (ESPN, NHL, MLB) and YouTube highlights.
  - **Recording and picking a channel** work on your own playlist channels, not on an addon's streams.
- **Edit League List:** a row on All Events removes leagues you never want to see (and brings them back).
- **Channel checks:** Sports can check a game's channels (**Settings → Live TV → Sports**). Working channels go first, each with a quality badge (4K, FHD, HD, SD, plus 50/60 fps), and **Recheck** tries again on the ones that failed. Channels are compact rows with the playlist name on each.
- **Live game panel:** while you watch a live game, the player's **Game** button opens the live table, events (goals, cards, injuries, tactical changes), stats and line-ups. An optional **goal pop-up** tells you when someone scores.
- **Overtime:** **Watch live channel** on a game marked Final tunes the broadcast if it's still going.
- **Your choice per league:** show scheduled events, TV guide listings or both, and hide guide titles you don't want (like a radio show). An event listed under different names shows as one card.
- **Tables:** league tables with form, place changes and playoff lines, and your team marked.
- **Players:** team rosters and player profiles, and the top players of each game.
- **Game pages:** the score by period, scoring as it happens, team stats, line-ups, leaderboards and fight cards, with possession and batting icons.
- **A clock** in Sports, so you can keep an eye on the time while you browse.
- **Find Channels:** open a game and tap **Fix channel → Find Channels** to check your current guide and playlist for other channels showing that event.
- **Never miss it:** reminders, **Game Alerts** (offered when you first follow a team) with the live score while your team plays, a heads-up when a game starts and the **final score at full time**, even with the app closed, and **Record a game** with extra time for overtime.
- **Score alerts on any game:** turn them on from a game's page, even for teams you don't follow.
- **Spoiler-free:** **Hide Scores** keeps results off the screen until you're ready.

---

## 📅 Calendar

See what's coming for the things you care about: new episodes of the shows you follow, movies, and your teams' games.

- **Views:** List, Week or Month.
- **Airing today, Recently aired and Following,** with a sheet to follow or hide shows.
- **Filters:** On my TV (episodes that are in your guide) and Sports.
- **Watch live, Record, Remind or Choose channel** for an episode found in your guide, and for your teams' games.
- **Follow a show** with the bell on its page or in Live TV. Choose its channel once with **Always use** and it's remembered.
- **On Home:** new-episode cards and an **Upcoming** row for what's coming this week.
- **Found in your guide:** Calendar finds your shows' airings in the guide, and movies can be followed with the bell too. Plan a recording or reminder before a show is listed, and it's set up once it is.
- **Your Country** sets Airing Today and the movie release dates you see.
- **The same as your TV:** followed and hidden shows are part of your synced setup.

---

## 🔐 Built-in VPN (Android)

Protect what you watch without installing a separate VPN app. **Settings → VPN** imports a **WireGuard** or **OpenVPN** profile from your VPN provider and uses it for your playback.

> **Thank you to [ghbarker](https://github.com/ghbarker),** who built the VPN and contributed it to Nuvio + IPTV. This feature exists because of him.

- **Choose how much it protects:** Off, HTTP streams only, HTTP + HTTPS streams, or the Full app (Android asks you to allow it).
- **Import your provider's file:** WireGuard configs and self-contained OpenVPN profiles (UDP or TCP). If the profile needs a username and password, the app asks for them.
- **One choice for every profile,** or a separate one for just the Nuvio profile you're using.
- **Allow LAN access:** a switch on each profile so local add-ons and devices on your home network still work.
- **Updates too:** playlist and guide updates go through the VPN as well.
- **Comes with your setup:** VPN profiles can sync with your account on supported devices. Treat them as sensitive credentials; the linked privacy policy needs to document their handling.
- The same VPN is in the TV app.

---

## ✨ Features

### 📺 Live TV, made for touch
- **Group cards:** each group shows its first channel logos and how many channels it has. Tap to open it, and its name stays pinned at the top while you scroll.
- **Guide:** channels down the side and a timeline across, with what's on now highlighted, a progress bar and a "now" line (which you can hide).
- **Playlist menu:** with more than one playlist, pick one in the group view, the guide and On Demand.
- **Channel Display:** show logos, names, numbers, or any mix. Logos only fills each tile with the logo.
- **Favorite groups:** hold a group to star it and it moves to the top. **Show on Profiles** picks which profiles see each playlist.
- **Favorites** and **Recently watched**, plus a star on the logo of your favorite channels. **Pick favorites** puts a star on each group: open it and star many channels at once, with Select all, Clear and one Save.
- **Change logo:** in a channel's long-press menu, pick a logo from your playlists and guides, tv-logos, iptv-org or TMDB, or paste a link.
- **Group duplicate channels:** the same channel from several playlists shows as one row, and the other copies become its backups.
- **Channel filters:** the guide's filter button filters by language or hides channels with no listings. A small tag shows while a filter is on, and it syncs with your TVs.
- **Guide search** finds channels and has a **Shows in the guide** list with every airing of a show.
- **Rename a playlist** by long-pressing its heading in the guide.

### 🎬 While watching
- **Channel panel:** a Channels button in the player opens your groups and a mini guide beside the video (below it when your phone is upright, along the bottom on a tablet). Switch channels without leaving the player.
- **Swipe to change channel:** swipe up or down in the middle of the picture.
- **Pause and rewind** (Settings → Live TV → Watching, Off by default): pause a channel and pick up where you left off, rewind to when you tuned in, and keep catch-up on the phone while it plays.
- **Audio sync per channel** from the player's Audio › Audio delay, and **Live TV subtitles** with their own size and position.
- **Keeps going:** a channel that keeps freezing reloads, then moves to a backup copy of the same channel. The opt-in **Adaptive Live TV Buffer** builds up more video ahead.
- **Best quality auto-play:** set your own **Quality rules** and put the best quality first (Settings → Playback → Stream Auto-play).
- **Seek thumbnails:** preview pictures above the seek bar. Change them under **Settings → Playback → Video**.
- **Catch-up:** watch past shows with a seek bar, or restart what's on now. The app remembers which kind of replay link your provider answers and tries it first.
- **Backups:** the Backups button lists other channels showing the same game, your sports add-ons' streams and copies of the channel, under headings by playlist, add-on or quality, in the order you set in **Channel Order** (Settings → Live TV → Watching), with preferred groups. Sports uses the same order.
- **Check alternatives** in the guide tests a channel's other copies to see which ones work.
- **Find in Nuvio:** tap a movie or show in the guide or the channel panel to open its page in Nuvio.
- **Reminders** for upcoming shows, with a notification.

### 📡 Your sources, your way
- **Multiple M3U playlists** and **multiple XMLTV guides,** merged into one guide.
- **Xtream logins,** with separate switches for TV channels and for movies & series.
- **Stalker / Ministra portals** for Live TV and On Demand.
- **Channels from add-ons:** **Add channels from an add-on** brings in an add-on's channel list (like Pengu Play or CNCVerse Bridge) as a playlist. Add-ons that have their own guide bring it with them.
- **Guide files:** add a guide from a file on your phone (.xml or .xml.gz).
- **Catch-up format** for each playlist: Automatic, Always HLS or Always TS.
- **Smart guide matching** (fine-tune any channel with **Assign EPG**), plus guide and catch-up time shifts (up to 24 hours) for providers that are off.
- **Past shows stay put:** shows that already aired stay in the guide when a guide update stops listing them (up to your **Past Shows Kept** setting).

### ⏺️ Recordings
- **Record a show, or a whole series,** from the guide, or a game from Sports, and watch it later in **Recordings**, in Recorded, Scheduled and Series tabs. Series recordings skip repeats and episodes you cancelled.
- **Network folder (NAS or computer):** the TVs' recordings on a shared folder show in your phone's Recordings and play from there. Set **Storage** to the network folder and the phone's own recordings are copied there when they finish, so your TVs can watch them too. Set the folder up on the phone or let it come over with Setup Sync; each device keeps its own address for it (a Tailscale address on the phone, say).
- **Episode descriptions** in a recording's details, from TMDB when the guide had none.
- **Save anywhere:** this phone, external storage, a folder you choose, or the network folder. **Move** recordings between places, **Delete recordings after** a number of days, and **Keep forever** the ones you want.
- **Save for offline:** download a recording from the network folder to the phone.
- **Skip commercials (BETA):** the phone finds the ad breaks in recordings made on it while it's charging and idle. A **Skip commercial** button shows during a break, or turn on **Skip commercials automatically**. The original video is always kept.
- **Keyword recording:** record every upcoming show on a channel whose title contains a word or phrase, like "college football" on ESPN.
- **Rename** a finished recording, and recordings of the same show go into one folder.
- **Recording optimization** (Off by default): shrinks finished recordings to HEVC to save space.
- **Recordings row on Home** for your finished recordings.
- **Fix Match:** long-press a recording or an On Demand title to search for the right show or movie. The pick syncs with your TVs.

### 🗂️ Channel management
- **Hide, reorder and rename** channels and groups. **Hide all groups** at once, or **Hide all / Show all** inside a group.
- **New groups** you add to a playlist show up next to their neighbours, and hiding a playlist group never empties your own groups.

### 🎞️ On Demand
- **Movies and series from your Xtream provider,** Stalker portals and M3U playlists, with categories, search and sorting (Shuffle too).
- **Tidy View:** one switch in On Demand Options turns On Demand into a Nuvio-style page:
  - **Trending, Popular and Top Rated** rows, made from your provider's own titles
  - **Genres:** every title sorted into a genre
  - **Directors,** opening that director's movies
  - long-press a genre or director to hide it
  - adult titles stay in a PIN-locked **Adult** folder at the end of Genres
- **📥 Downloads:** save a movie or episode to the phone or a folder you choose and watch it offline. Download from the ⋯ menu next to Play, from a poster on Home, or by long-pressing a source (debrid sources too). You see the file size first, and you can add a **Downloaded** row to Home.
- **On Demand Options:** play straight from your provider or choose from all sources, choose where On Demand search looks, and pick artwork from TMDB, your addons or your provider.
- **Tidier group names:** optionally clean On Demand group names with your Channel Name Cleanup words.
- **📡 On Demand in the source list:** your provider's copy shows up next to your addons' sources on a title's page, in the player's source list and in the Up next window, best quality first, with quality tags. Choose where its tab goes, and whether auto-play may pick it.
- **Adult titles** never appear in Continue watching.

### 🔒 Parental controls
- **PIN locks** for any group or category. Adult content locks automatically.
- **Lock Playlist Logins** asks for your PIN before anyone edits playlists, guides or the network folder.

### 📊 Watch Stats
- **Settings → Account → Watch Stats** (off by default): what you've watched today, this week and in total, for each profile, with your top channels and genres.

### 🔎 Part of Nuvio, not bolted on
- Everything you get in Nuvio Mobile is still here: your addons, library, Continue Watching, Trakt, Simkl and MDBList, subtitles and the player.
- Live TV, Sports, Calendar, On Demand and Recordings sit inside the app, with their settings in Nuvio's own Settings.
- **Search** finds Live TV channels and On Demand movies and series along with everything else.

---

## 📱 Platform support

| Feature | iOS | Android |
|---|---|---|
| Minimum supported version | iOS 16.1 | Android 7.0 |
| VPN profiles | Not available | Available |
| Recording commercial detection/optimization | Not available | Available |
| Full-build plugins and peer-to-peer playback | Included in full IPA | Available in full app |
| Scheduled recording while the app is backgrounded | Not available | Platform-dependent |

## 📥 Installation

### iOS (unsigned IPA)

The manual **Build IPA Artifact** workflow accepts a branch (default `dev`) and uploads an unsigned arm64 IPA as a seven-day Actions artifact. It does not publish a GitHub Release. Public Releases use a separate main-only workflow. License-review approval is user-confirmed; inventory, SBOM, notice, corresponding-source, privacy-policy, and security-contact gaps remain explicitly incomplete or not provided but are accepted out of scope for this release. The build needs repository secrets `NUVIO_BACKEND_URL` (Rooster TV: `https://roostertv-api.nolanslab.cc`), `NUVIO_BACKEND_KEY` (the Rooster TV publishable key), and `LIVETV_APP_KEY`.

An unsigned IPA cannot be installed as-is. Users need a compatible Apple signing identity, provisioning profile, and sideloading tool; publishing the unsigned IPA itself does not require signing. This repository does not provide signing credentials. A numeric three-part marketing version and increased build number are required before a public Release, but not for the manual artifact.

For repeat updates through a signing app, see the [Feather source template](docs/feather-source-template.json). The source only lists releases; each user still needs a compatible signing identity and provisioning profile. The template is not ready for AltStore Classic until the app and widget permission inventory is complete.

See [iOS build and sideload](docs/ios-unsigned-ipa.md) for build steps and limits, and [iOS release readiness](docs/fork-release-readiness.md) for the current publication gates.

### Android

The shared repository still contains Android source, but this iOS port's release workflows do not build or publish Android packages. No APK download is provided here.

---

## 🚀 Getting started

1. **Sign in to Nuvio.** If you already use Nuvio + IPTV on your TV with the same account, your Live TV setup comes over by itself, and you can skip to step 4.
2. Open **Settings → Live TV** and choose **Add M3U playlist** or **Add Xtream login**. Turn on **Import movies & series** if you want your provider's movies and series too.
3. Optionally **Add EPG source** for an extra TV guide.
4. Open **Live TV**, **Sports** or **On Demand**. The first load can take a minute with big providers.
5. In **Sports**, follow your teams and leagues. Set your region, reminders and Game Alerts in Sports settings.
6. Open **Calendar** and follow the shows you watch.
7. On Android, you can optionally import a WireGuard or OpenVPN profile under **Settings → VPN**. VPN profiles are not available in the iOS app.

---

## 🐞 Bug Reports, Feature Requests & League Requests

**Support:** ask questions or report bugs in the fork's [Discord `#support`](https://discord.gg/QjrhNt3pK5). The project also has [Ko-fi](https://ko-fi.com/homelessbrian) and [PayPal](https://paypal.me/coreyhayward) support links. A separate security-disclosure contact/process has not been published; do not post sensitive security reports or credentials in the public support channel.

When you report a problem, please include:
- **What happened,** and what you expected instead
- **Your phone or tablet,** its Android version, and the app version
- **If something doesn't load** (a playlist, the guide or catch-up): open **Settings → Live TV → Help → Start-Up Report** and share it as a text file. Usernames and passwords are hidden in it
- **If something in Sports or the Calendar is wrong:** which game or show, and which channel you expected
- **For a league request:** the league's name and country, and a channel in your guide that shows its games

Problems with Nuvio's movies, shows, addons or accounts that also happen in the official app belong with [Nuvio](https://github.com/NuvioMedia/NuvioMobile/issues).

---

## ❓ FAQ

<details>
<summary><b>Does this include any channels or movies?</b></summary>

No. It only plays what you add yourself: your own playlists, guides, Xtream logins, addons and debrid services.
</details>

<details>
<summary><b>Do I need the TV app?</b></summary>

No. The phone app works on its own. If you have both, sign in to the same Nuvio account and they share one Live TV setup.
</details>

<details>
<summary><b>My TV setup didn't show up on my phone.</b></summary>

Make sure both are signed in to the same Nuvio account and that **Setup Sync** is on in **Settings → Live TV** on the TV (and **Setup Sync** on the phone). Then open Live TV on the phone, or tap **Sync Now**.
</details>

<details>
<summary><b>I don't see On Demand.</b></summary>

Turn on **Import movies & series** for your playlist in **Settings → Live TV**. On Demand appears once the first import finishes.
</details>

<details>
<summary><b>Sports shows the wrong channel for a game, or none at all.</b></summary>

Open the game and pick the right channel. It's remembered from then on. If your team or league is missing, search for it when following: search covers every league, not just your region's.
</details>

<details>
<summary><b>Some channels show "Programming" or the wrong listings.</b></summary>

Choose **Assign EPG** in the channel's menu. If every channel is off by the same amount, use the guide time shift in **Settings → Live TV**.
</details>

<details>
<summary><b>Where do the scores come from?</b></summary>

Scores, schedules, tables, team logos and colours come from ESPN's free public feed, plus HockeyTech, MLB's stats service and TheSportsDB for leagues ESPN doesn't cover. Sports they don't cover are found in your own TV guide.
</details>

<details>
<summary><b>How do I use the VPN?</b></summary>

Open **Settings → VPN**, import the WireGuard config or OpenVPN profile your provider gives you, and pick how much to protect: HTTP streams only, HTTP + HTTPS, or the full app. If the profile asks for a username and password, enter them when prompted.
</details>

<details>
<summary><b>Which VPN files work?</b></summary>

WireGuard configs and OpenVPN profiles that contain everything in one file (the certificates inside it, not separate files). Profiles that need extra files, scripts or interactive login aren't supported yet.
</details>

<details>
<summary><b>What does Nuvio Account Sync store, and where?</b></summary>

Setup Sync can send settings, profile and viewing data, and provider credentials to the configured backend. The linked [privacy policy](https://homelessbrian.github.io/privacy.html) currently covers Android platforms only and does not state iOS coverage. The user accepted extending it as out of scope for this release; see the [source-based iOS policy draft](docs/ios-privacy-policy-proposed-update.md) and [release-readiness notes](docs/fork-release-readiness.md).
</details>

---

## 🧭 Fork maintenance

This repository is the shared mobile source for the official iOS port of the Nuvio + IPTV fork. Support is in Discord `#support`; the existing privacy policy is Android-only, and iOS policy expansion is accepted out of scope for this release. No separate security-disclosure process has been provided; that gap is accepted out of scope and Discord is not a sensitive-report channel. See [release readiness](docs/fork-release-readiness.md).

---

## 🙏 Credits

- **[Nuvio Mobile](https://github.com/NuvioMedia/NuvioMobile)** by the NuvioMedia team: this app is built on their work.
- **[Erik Kaashoek and the Comskip contributors](https://github.com/erikkaashoek/Comskip)** develop the detector used for finding commercials in recordings. The detector uses [Argtable3](https://github.com/argtable/argtable3) and the [FFmpeg](https://ffmpeg.org/) libraries shipped with Nuvio's player.
- **🙌 [ghbarker](https://github.com/ghbarker): a huge thank you.** He built the **built-in VPN** (WireGuard and OpenVPN playback protection), **Multiview** and **Stalker / Ministra portals**, and contributed them to this project. His [port of Nuvio Mobile with IPTV](https://github.com/ghbarker/NuvioMobile-IPTV) is also what this app is built on, with his permission.
- **[Nuvio Arc](https://github.com/Ysosrs123)** by Ysosrs123: thanks for the ideas behind best-quality source sorting and auto-play and fast seek thumbnails.
- Live TV and Sports also appear in the Nuvio + IPTV TV app.
- Sports data from **ESPN**'s public feed, **[TheSportsDB](https://www.thesportsdb.com)**, **HockeyTech** and **MLB**'s stats service. Pictures and logos from **[TMDB](https://www.themoviedb.org)**. Nuvio + IPTV isn't affiliated with any of them, and team and league names and logos belong to their owners.
- Built with Kotlin Multiplatform and Compose Multiplatform.

This repository contains the official iOS port of the Nuvio + IPTV fork. For this fork's support, use Discord `#support`; security reports need a separately published contact/process.

## ⚖️ Legal

This app is a client-side player. It does not host, store or distribute any media, and it ships with no channels, playlists or content sources. Only use sources you own or are authorized to access.

Licensed under the **GNU General Public License v3.0**. See [LICENSE](LICENSE), [third-party notices](THIRD_PARTY_NOTICES.md), the [dated iOS dependency inventory](docs/ios-dependency-inventory-2026-12-02.md), and its [CycloneDX SBOM](docs/ios-dependency-sbom.cdx.json). License-review approval is user-confirmed. Inventory, SBOM, corresponding-source, privacy-policy, and security-contact records remain incomplete or not provided but are explicitly accepted out of scope for this release; none is labeled complete.

---

## Rooster TV

This tree is the **Rooster TV** iOS client, a rebrand of the Nuvio + IPTV fork. It talks to the
Rooster TV backend.

| What | Value |
| --- | --- |
| Account, profile and settings backend | `https://roostertv-api.nolanslab.cc` |
| Live TV setup sync | `https://roostertv-api.nolanslab.cc/functions/v1/livetv-cloud` |
| Device client name (backend allowlist) | `Rooster TV Mobile` |
| CI secrets | `NUVIO_BACKEND_URL=https://roostertv-api.nolanslab.cc`, `NUVIO_BACKEND_KEY` = Rooster TV publishable key, `LIVETV_APP_KEY` |
| Brand name in the UI | `app_brand_name` = Rooster TV in every locale |
| Launcher name and icons | iOS display name Rooster TV; icons and wordmarks from `brand/` |

The ignored `local.properties` holds `NUVIO_SUPABASE_URL` and `NUVIO_SUPABASE_ANON_KEY`. A local
build without it has no backend address.

Nuvio attribution stays in the licence notices. The bundle identifier (`com.nuvio.iptv.app`) and
the Xcode product name (`Nuvio`) are unchanged so existing signing profiles and build scripts keep
working; the home screen name comes from `CFBundleDisplayName`.
