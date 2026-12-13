# Ringing preparation (2.10.28)

Ringing preparation previously ran in `TogetherScreen` composition effects. Those effects
observe lifecycle-aware UI state, so a retained session could wait for its screen to resume
before connecting the reserved room and preparing its authenticated transport. This is a
confirmed lifecycle dependency, not proof that it explains every slow physical-device call.

The same preparation now observes pairing state in `TogetherSession.viewModelScope`.
An already-created session can prepare while its activity is paused. A separate observer
releases cancelled/expired preparations using the existing five-second acceptance grace.
Unrelated room/member updates do not reset that timer. Accepted launches and active calls
cannot be expired by this preparation timer.

The media controller, camera pipeline, codecs, quality adaptation, congestion control,
orientation, video recovery and audio behavior have no changes in this release. Preparation
uses the existing disabled tracks and consent checks; it cannot accept a call, start capture,
or send microphone/camera media before local acceptance.

This is compatible with 2.10.27 and the existing server. Updating both phones gives both
retained sessions this lifecycle fix. No VPS deployment or configuration change is needed.
An Android process that has been killed still needs to wake; a cold wake, immediate pickup,
network latency or delayed identity verification can still prevent an instant connection.

Verification covers lease/acceptance policy, reserved-room reuse and consent boundaries on
the backend, and an emulator regression that supplies a ring without creating any activity,
checks preparation with disabled media, and checks cancellation cleanup without a screen.
The next two-phone call is still needed to measure the real pickup-to-media improvement.

Local validation on 2026-12-14:

- 177 Android JVM tests passed (zero failures/errors/skips).
- All five backend call-session tests passed, including ringing-room reuse and disabled
  mic/camera flags before acceptance. These ran against an isolated local server.
- `CallPreparationLifecycleTest` executed on API 35 x86-64 without an activity and passed
  in 5.736 seconds; it was not skipped. No physical phone pairing data was used.
- Normal ARM64 build passed with the native inventory checks enabled. Signing certificate
  matches the stable APK, 16 KiB alignment passes, and all 14 packaged native libraries are
  byte-identical to 2.10.27. The x86-64 emulator fixture alone bypassed the offline conversion
  encoder inventory gate because that unrelated x86-64 binary is absent locally.

APK: `SAOREO-2.10.28-Ringing-Preparation-arm64.apk` (version code 48).
SHA-256: `5A004A98B6A5B8E345E641FAEF2BD44808CDBE1FA16F8D0209A2A9A170969EEB`.
