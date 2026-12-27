# iOS Connect native route integration

Source-only integration on the latest iOS branch. No iOS build, archive, release, or physical-device verification was performed for this change.

The iosApp target links exactly one Cast product: GoogleCastDynamic 4.8.6 from https://github.com/googlecast/google-cast-ios-sdk. This package includes the UI resource bundle. The app uses Google's Default Media Receiver (CC1AD845); Info.plist includes both required Bonjour services. Cast context is installed before the Compose UI, with discovery deferred until a user requests Cast. The process-owned Swift adapter opens the SDK chooser/expanded controls and loads direct supported media after the local decoder acknowledges disposal. It does not transmit Connect grants or profile credentials to Google Cast. No SDK debug logger is installed.

AirPlay uses the retained AVPlayer route controller and a native AVPlayerViewController with system route controls. It seeks after readiness, reports actual playback time, pauses on external route loss, and removes observations on teardown. Source validation rejects unsupported media and credential-bearing headers for these initial external routes. Connect's TV overlay/profile/guest rules do not apply to Apple's and Google's independent transports.

KMP's active iOS platform methods now call the installed provider. Native playback observations update the original phone watch session only while the initiating profile remains active. Automatic successor queues are not sent to external receivers; external routes do not imply a Rooster TV Connect remote session. Closing a Cast sender connection leaves the receiver's current item alone.

The Connect handoff gate now samples the native position, detaches the player surface, awaits a decoder disposal acknowledgement, and returns the final position for commit. Retries await the same release operation. Unknown/loading owners fail closed. This local acknowledgement does not replace the plan's still-required receiver preflight/sender-released protocol or resolve ambiguous server commits.

Verification still required on a Mac/device: resolve Swift packages (including the SDK's GTMSessionFetcher dependency), compile Kotlin/Swift interoperability, confirm target resource embedding, discovery permission denial, receiver selection cancellation, route failure, provider connection counts, actual external video, resume/seek, lock/background/interruption, route loss, watch history, and safe recovery after a failed load. No signed release or successful runtime claim is implied by source integration.

Official integration references consulted:
- https://developers.google.com/cast/docs/ios_sender
- https://developers.google.com/cast/docs/ios_sender/integrate
- https://developers.google.com/cast/docs/reference/ios/category_g_c_k_cast_context_07_u_i_08
- https://raw.githubusercontent.com/googlecast/google-cast-ios-sdk/4.8.6/Package.swift
