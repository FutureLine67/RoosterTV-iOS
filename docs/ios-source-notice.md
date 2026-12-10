# iOS source and corresponding-source notice

Source notice status: INCOMPLETE
Corresponding-source disposition: ACCEPTED_OUT_OF_SCOPE (user-confirmed 2026-12-02)
License review approval status: COMPLETE (user-confirmed 2026-12-02; component-level evidence unchanged)

This file documents the source material identified so far. The user accepted the incomplete corresponding-source work as out of scope for this release. The status remains INCOMPLETE: no additional source evidence, build attestations, patches, or written offers were added by that decision.

The mobile application source will be the exact `main` commit used for the release. The GitHub Release notes identify that commit and link to its source tree. The principal separately downloaded native inputs identified so far are:

- Nuvio Engine Apple archive `0.1.6`: <https://github.com/NuvioMedia/nuvio-engine/releases/download/v0.1.6/nuvio-engine-apple-0.1.6.zip>, SHA-256 `f556718ec0fd122a61bc5408307b19fcd54397595954c46c6ff8db1e5a179421`.
- Swift package source `NuvioMedia/MPVKit` revision `1671d3016195f8a703cc21296121ea6b988325a8`: <https://github.com/NuvioMedia/MPVKit/tree/1671d3016195f8a703cc21296121ea6b988325a8>.
- The MPVKit package points `Libmpv` to a separate WhiteGiso binary archive. The pinned builder source contains nine patches, and its default FFmpeg arguments include `--enable-nonfree`; FFmpeg states that such builds are unredistributable. The exact archive build provenance, flags, full native source bundle, and release-specific corresponding-source delivery remain unverified.

The Nuvio Engine tag source pins try_signal at `105cce59972f925a33aa6b1c3109e4cd3caf583d`, but no release attestation ties the Apple framework archive to its source tag. This notice does not yet provide all corresponding source, build scripts, patches, notices, or written offers for the exact prebuilt MPVKit and Engine components. The user accepted this incomplete corresponding-source work as out of scope for the current release; it is not a release gate. Keep this status INCOMPLETE unless release-matched evidence closes the gap.
