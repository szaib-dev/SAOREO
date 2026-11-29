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

## Outstanding work

- Complete call consent and peer verification on physical devices; assess TURN session renewal, revocation and resource limits.
- Introduce a maintained ratcheting protocol, stable device identity with proof of possession, transactional encrypted-state storage, encrypted database migration and authenticated message control events. Preserve the existing identity and all historical data during migration.
- Add independently verifiable pairing confirmation. The shortened server invitation lifetime is not a replacement for peer verification.
- Design and validate authenticated media encryption across the relay and legacy upload protocols, including random access and seeking. Do not treat existing media transport as end-to-end encrypted.
- Verify authenticated proxy compatibility across extractor and FFmpeg clients; complete dependency, Android component, Git history content and local media audits. Removing a crash log from the current tree does not remove historical copies.
- Complete Android unit and instrumentation tests, APK assembly, migration tests and real-device performance checks. Review production Caddy, coturn, SSH and systemd configuration with explicit authorization.

## Release and rollback prerequisites

Do not deploy this branch until the outstanding tests and security reviews are complete. The new call signaling context and local call authorization require compatible updated clients and server. The credential migration retains the original bearer value but removes its legacy plaintext preference on success; downgrading to a version that cannot read protected credentials requires a tested recovery path. Back up the pairing database and preserve a known-good Android build before any migration. Stage and test the server and both Android clients away from production, including pairing and historical chat recovery. Any rollback must preserve database backups and avoid restoring previously revoked credentials. No production changes are authorized by this document.
