# Test build notes

<!--
What's changed on dev since the last test build. When Build Test App's "What changed" box is left
empty, the test build uses this list (headings with nothing under them are left out), and then
removes the lines it used, so the next test build only shows what's new since. Add lines under the
headings as changes land on dev. Typing in the box uses the box instead and leaves this file alone.
-->

## Live TV

- Channels matched by hand (Assign EPG) to another playlist's built-in guide now keep that guide when syncing between the TV and phone apps
- DRM channels from playlists added before the update now play (each playlist is read once more after updating); quoted User-Agent lines are read correctly
- Backups now find copies of a channel even when playlists space its name differently (e.g. "itv1" and "itv 1"); also used for series recording backup channels

## Recordings
- Series recordings: if catch-up keeps failing on the series' playlist, the episode is saved from the same channel in your other playlists (Backup channels in the series sheet: Automatic, Off, or untick copies)

## Faster and lighter

## Sports

## Other
- Updated to Nuvio Mobile 1.1.0-beta.6: Calendar wide and landscape layouts, a Premieres switch, direct trailer streams, next-episode sources ready before the post-credits skip, Debrid "link expired" false alarms fixed, Usenet connection fixes, movie resume on MDBList and Simkl, and translation updates

- Home: hold an On Demand card for Details, "Remove from Home", or "Remove from Continue Watching" on Continue Watching On Demand
