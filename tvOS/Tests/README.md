# Sports broadcaster matching

From the repository root on macOS:

```sh
swiftc tvOS/SportsNetworkRules.swift tvOS/SportsNetworkMatcher.swift tvOS/Tests/main.swift -o /tmp/rooster-sports-matching
/tmp/rooster-sports-matching
```

The guest simulator workflow runs this check before launching tvOS and additionally
checks `Account.sportsChannels` and followed-game card matching in FULL and STORE.
Cases cover plus signs, numbered channels, broadcaster aliases, local-network
exclusions, regional network words, replay channels, banners, and word boundaries.

`SportsNetworkRules.swift` is generated from the owned Android TV matcher by
`python tvOS/sync-network-rules.py`, with the sibling AndroidTV checkout present.
The matcher prepares channel names once when building followed-game cards; All
Events scans current channels only after opening a game. It does not download any
additional data. Android's guide-time, custom-binding and full event-name matching
remain separate parity work.
