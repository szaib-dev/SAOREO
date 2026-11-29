# Security hardening status

Branch: `security/phase-1-backend`. This is a work-in-progress branch, not a production release.

## Repository changes

| Phase | Commit | Scope | Verification |
| --- | --- | --- | --- |
| 1 | `4dbe301` | Backend resource limits, request validation and paired room revocation | Python suite passed |
| 2 | `ea83a7a` | Local call consent, context-bound signaling, notification authorization and paired call termination | Python suite passed; Android tests pending |
| 3 | `5e95d8f` | Ten-minute pairing invitations and Keystore-backed bearer credential storage | Python suite passed; migration instrumentation pending |
| 4 | `e72dbf8` | Local downloader proxy authentication | Android tests and extractor compatibility pending |
| 5 | `ac12954` | Removed tracked crash log and expanded ignore rules | Git validation passed |

The current Python suite contains 48 passing tests. Android Gradle 8.13 could not be downloaded in the workspace. No APK has been built. No production host was contacted.

## Follow-up hardening

- Together stream playback now validates the source URL and uses the existing HTTPS-only public DNS and bounded redirect policy through Media3's OkHttp data source. Room uploads and relays use the authenticated client with redirects disabled. Public stream sources are restricted to standard HTTPS ports.
- Together JSON response bodies are bounded before conversion to strings; oversized WebSocket text is rejected before parsing. The WebSocket library still receives complete frames before the application callback, so these limits do not establish a transport-level memory bound against a malicious server.
- Saved game tickets, including room and TURN credentials, are protected by the existing Android Keystore-backed AES-GCM key. A valid legacy ticket is migrated on restore; a corrupted protected ticket is not restored through plaintext fallback.
- Deployment no longer exports server credentials to a plaintext local file. The environment file is created under a restrictive umask and existing permissions are tightened. The deployment script has not been run.

Verification: 48 backend tests passed before (3.383 s) and after (3.454 s) the follow-up. These are suite runtimes, not performance benchmarks. Python deployment-script syntax and Git diff checks passed. Android tests and APK build were attempted again, but the Gradle distribution download was blocked by network access. Newly added Android regression tests remain unexecuted. The 1440p/24 FPS profile and 8 Mbps cap were not changed; actual call performance, memory, battery, latency and playback measurements require controlled device tests.

The audited checkout does not contain a completed Double Ratchet or encrypted database migration, strict two-device proof-of-possession enrollment, or encrypted room video relay. A fully compromised VPS is therefore outside the verified confidentiality and authentication guarantees. Existing authenticated WebRTC signaling is useful, but device trust and call lifecycle must still be verified independently. Endpoint compromise, malicious application updates, traffic metadata, and denial of service remain realistic limitations even after completing end-to-end encryption. Dependency and full-history secret scanning require a properly provisioned scanner and up-to-date vulnerability data.

## Outstanding work

- Complete call consent and peer verification on physical devices; assess TURN session renewal, revocation and resource limits.
- Introduce a maintained ratcheting protocol, stable device identity with proof of possession, transactional encrypted-state storage, encrypted database migration and authenticated message control events. Preserve the existing identity and all historical data during migration.
- Add independently verifiable pairing confirmation. The shortened server invitation lifetime is not a replacement for peer verification.
- Design and validate authenticated media encryption across the relay and legacy upload protocols, including random access and seeking. Do not treat existing media transport as end-to-end encrypted.
- Verify authenticated proxy compatibility across extractor and FFmpeg clients; complete dependency, Android component, Git history content and local media audits. Removing a crash log from the current tree does not remove historical copies.
- Complete Android unit and instrumentation tests, APK assembly, migration tests and real-device performance checks. Review production Caddy, coturn, SSH and systemd configuration with explicit authorization.

## Release and rollback prerequisites

Do not deploy this branch until the outstanding tests and security reviews are complete. The new call signaling context and local call authorization require compatible updated clients and server. The credential migration retains the original bearer value but removes its legacy plaintext preference on success; downgrading to a version that cannot read protected credentials requires a tested recovery path. Back up the pairing database and preserve a known-good Android build before any migration. Stage and test the server and both Android clients away from production, including pairing and historical chat recovery. Any rollback must preserve database backups and avoid restoring previously revoked credentials. No production changes are authorized by this document.
