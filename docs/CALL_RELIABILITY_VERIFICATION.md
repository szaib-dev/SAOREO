# Call reliability verification

## Changes

- Camera callbacks and a seven-second frame watchdog trigger automatic recovery only for a locally enabled camera during an active call. Recovery releases the old camera on a worker thread, preserves the selected lens, and retries with bounded delay. A failed QHD capture is retried at FHD. Explicit camera-off, call end, screen sharing and revoked camera permission prevent automatic activation.
- Video RTP counter deltas distinguish encoding stalls, received-but-not-decoded data, inbound silence and decoded frames not reaching the track sink. Recovery requests use the existing authenticated call signaling. A video sender refresh detaches and reattaches only the existing video track, not audio. This is a best-effort native pipeline refresh, not proof of a hardware encoder or decoder reset.
- A paused adaptive video sender can probe at its lowest video tier when network conditions allow, rather than staying indefinitely paused on a stale low estimate. Capture resolution changes retain the feasible adaptive profile. WebRTC congestion control and the maximum 1440p/24 fps, 8 Mbps envelope remain in place.
- ICE recovery stops when media is healthy. A verified partner's recovery request can still initiate a bounded ICE restart. Temporary signaling loss does not itself disable the remote video tile. Explicit room removal/revocation still ends the call.
- Local diagnostics retain up to 80 events: camera failures/restarts, ICE and peer states, signaling timeout/close/error classes, quality transitions, route, bitrate estimates, RTT, loss, video flow stalls, sender refresh and call termination. No SDP, authentication credentials, addresses, names, media contents or raw exceptions are stored. Diagnostics are app-private and are not sent to the VPS.

## Field test matrix (requires two physical Android devices)

Use both phones on the previous known build first and repeat using this build under equivalent conditions. Do not clear app data or unpair merely to install a test build. If signatures differ, use separate test devices.

| Scenario | Evidence / pass criterion |
| --- | --- |
| Strong Wi-Fi / direct route, maximum mode | Compare negotiated codec, capture/send/receive resolution, FPS, bitrate, RTT, audio gaps, CPU and thermal behavior. QHD is conditional on hardware and bandwidth. |
| Force relay or use networks where direct ICE is unavailable | Compare relay vs direct, UDP vs TCP, available bitrate, packet loss, RTT and outgoing/incoming quality. |
| Brief Wi-Fi interruption and Wi-Fi/mobile handoff | Observe ICE states, time to video recovery, uninterrupted or recovered audio and unchanged call identity. |
| Signaling-only outage in isolated test environment | Healthy media continues; signaling reconnects and video controls work once restored. |
| Controlled packet loss/latency/bandwidth on test network | Record actual degraded quality and recovery times; no forced bitrate, repeated camera toggles or permanent pause. |
| Camera capture failure, switching lenses, background/foreground | Confirm local consent remains required and camera recovery happens without toggling; explicit camera-off and call end win. |
| Decoder or renderer stalls | Inspect decoder/track diagnostics, verify a refresh restores visible moving video rather than simply clearing a warning. |
| 60-minute call and overnight call | Check freezes, resource use, battery, relay allocation lifetime and credential expiry; no unexplained disconnection. |
| Video alongside screen sharing / Watch Together | Confirm audio continuity, screen-sharing consent, synchronized playback and restoration after sharing. |

Open **More → Video quality → Show diagnostics** on both devices while an issue is active. Record the simultaneous snapshots and recent events. No private call content is needed. Capture performance baselines and measurements rather than interpreting a successful build or unit test as a field result.

## VPS checks (read-only first)

The repository deployment template includes coturn per-allocation and aggregate bandwidth limits, one relay thread and a 35% CPU quota. Also inspect backend CPU quota, memory pressure, service restarts, socket errors, packet drops, Caddy WebSocket proxy behavior, TURN allocation errors and credential expiration. These are candidates, not verified live bottlenecks. Check actual installed configuration and aggregate counters without printing secrets, tokens, client addresses or raw SDP. Compare a direct call and a relayed call at the same time on the same test devices. Do not change service configuration, firewall, rate limits or production deployment without approval.
