# Implementation and verification checklist

This is a repository-side implementation and test record; it is not a production release or a field-performance certification. Earlier security scope and unresolved risks are recorded in [SECURITY_HARDENING_STATUS.md](SECURITY_HARDENING_STATUS.md), and the previous call recovery work is recorded in [CALL_RELIABILITY_VERIFICATION.md](CALL_RELIABILITY_VERIFICATION.md).

The exact original numbering for phases 7–13 was not supplied in the latest request. The checklist below maps those slots to the earlier requested reliability/UI work without asserting that an undocumented phase was finished.

| Phase | Scope | Repository status / remaining verification |
| --- | --- | --- |
| 1 | Backend hardening | Prior commit preserved; backend tests rerun. Live limits and resource use pending. |
| 2 | Call security | Prior consent and authenticated signaling preserved; real devices and relay testing pending. |
| 3 | Chat/pairing security | Prior changes preserved; full ratchet, encrypted DB, device proof-of-possession and independent pairing verification were not demonstrated in the checkout. |
| 4 | Media/downloader security | Prior changes preserved; full encrypted legacy/relay streaming not demonstrated. |
| 5 | Application/VPS security | Prior repository changes preserved; dependency/history scan and live VPS work outstanding. |
| 6 | Security verification | Unit/server suites and APK can run; device/infrastructure validation outstanding. |
| 7 | Final security/performance review | Prior audit preserved; outstanding limitations above remain. |
| 8 | Biometric lock and upload progress | Existing screen and footer inspected; physical UI/authentication verification pending. |
| 9 | Camera recording | Single shutter and mode selection implemented in phase 16. |
| 10 | Audio call design/upgrade/proximity | Existing call controls, upgrade consent and native proximity policy preserved; device verification pending. |
| 11 | Media drafts/trimming | Existing lossless trim path preserved; thumbnail policy shared. |
| 12 | Together settings/call history | Existing compact rows and filters preserved; visual verification pending. |
| 13 | Real-world call recovery | Previous watchdogs, authenticated video refresh, ICE recovery and diagnostics preserved; physical and VPS measurements outstanding. |
| 14 | Fast call establishment | Granted permissions bypass launcher; locally consented paired call can prepare service while socket opens; signaling and audio preparation precede camera start. Added monotonic setup-stage diagnostics. Audio/video time targets require two physical phones. |
| 15 | Stable viewport | Same TextureView renderer across chat transitions; no hardware buffer-size scaler; stable self-preview proportions and selected feed; resolution-independent fit/fill geometry; synthetic geometry test. Real camera/renderer changes pending. |
| 16 | Camera UI | Tap/swipe Photo/Video labels, one shutter, recording timer, flashlight and gallery. CameraX recording/lens behavior needs device test. |
| 17 | Sent media viewer | Fit layout, slim seek bar, single play/pause, playback-aware controls and loading state; existing save/share/mute remain. |
| 18 | Autoplay | Sent video plays on the selected settled page only; player released on page exit; no repeat. |
| 19 | Grouped and fullscreen navigation | Lazy vertical collection; keyset-paged chronological fullscreen navigation across conversation; group scroll state retained. Physical swipe/video transitions pending. |
| 20 | Thumbnails | Shared first-frame extraction; stable encrypted descriptor preferred; bounded memory-only fallback cache. |
| 21 | Answer swipe | Spring-back and threshold retained; brief intermittent hint, suppressed during gesture. |
| 22 | Chat anchoring | Stable end sentinel, near-bottom tracking, layout-change anchor and unread jump action; pure policy regression test. IME and attachment layout tests pending. |
| 23 | Advanced controls | Single sheet per call mode, compact three-column grid, context-sensitive camera controls, input/output routing and diagnostics. |
| 24 | Live message previews | Paired-chat stream observed while call active; body-only short-lived preview, suppressed while chat open. |
| 25 | Fresh in-call chat | Authenticated call identifier inside existing encrypted message payload; SQLite v7 additive migration, query/backup support; normal history unchanged, no separate message transport. Instrumentation test for persistence added. |
| 26 | UI regression review | Existing approved implementations inspected; visual, accessibility, gesture, biometric, camera, proximity and two-phone checks require Android devices. |

## Field verification and timing

Use an original-signing-key upgrade build (never uninstall an existing data-bearing app to install a different signing certificate). Install identical versions on two test phones. Record 10 incoming and 10 outgoing audio/video calls each on direct Wi-Fi, relay and mobile networks, before and after. Record acceptance-to-immediate-UI, room/socket setup, identity verification, peer creation, SDP creation, ICE/DTLS state, first observed audio RTP and first decoded remote video using **More → Diagnostics**. The millisecond events are monotonic relative to call start; the first inbound audio statistic is observed at sampling time, not an acoustic end-to-end measurement. No live baseline or physical phones were available in this workspace. Do not substitute simulated timings.

Repeat the matrix in CALL_RELIABILITY_VERIFICATION.md. Especially verify camera toggles, orientation and chat open/close at 360p, 480p, 720p, 1080p, 1440p; compare visible framing, capture FPS and delivered FPS. For media, test groups larger than one page and navigation older/newer outside groups, pause on back/exit and playback end. Validate the v6→v7 database upgrade with old text/media/call history and encrypted backup round-trip before any production upgrade. Confirm that both clients save call messages, receipts and attachments in the same main conversation; start a new call and ensure its panel is empty. Test message bursts, keyboard and upload progress with anchor and while intentionally reading older messages. 

VPS work remains read-only until explicitly approved: actual coturn per-allocation bandwidth, CPU, UDP/TCP relay routes, allocations and packet drops; Caddy and Together connection/restart logs and resource limits. No production configuration or deployment was changed.

## Actual local results

- Android JVM unit suite: 108 passed, zero failures/errors/skips, including viewport geometry, call-session identifier agreement, session filtering, bottom anchor, previous call recovery and quality policies.
- Backend unittest suite: 49 passed, including abrupt signaling reconnect and prior authorization checks.
- SQLite smoke test using source-derived schema: old rows retained after adding the call-session column and index; session filter and same-timestamp media keyset ordering passed. This is not an Android database migration test.
- ARM64 debug APK assembled and its signature verified; Android instrumentation APK assembled, including updated camera/autoplay, controls, message preview and persistence tests. No emulator or physical device was attached, so instrumentation execution remains outstanding.
- The new APK uses the same signing certificate as the immediately preceding call-recovery debug APK, but not the older original debug APK. An installed APK signed with that older certificate needs an original-key signed upgrade. Do not uninstall to force installation.
- The SQLite schema is additive v7. Rollback to a v6 app may reject a v7 database; preserve encrypted backups and use a compatible forward migration or tested restore rather than downgrading against live data.
