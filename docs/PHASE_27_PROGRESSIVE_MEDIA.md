# Phase 27 — progressive media

## Implementation

- Reserve all selected album rows and stable slot identifiers in a single local transaction before encrypting any attachment. Preparation runs in the application scope with two workers, independent of closing the draft screen. SQLite v8 adds a private pending-source URI; prepared rows clear it. An interrupted preparation can retry if Android still permits access to the selected URI.
- Authenticate the album identifier, position and expected count in each existing encrypted attachment descriptor. The receiver can render a group as soon as one descriptor arrives, with stable waiting slots for the others. Local placeholder descriptors never leave the device or open as media.
- Stage each attachment with the existing per-part authenticated encryption, publish its immutable descriptor once the first encrypted part is accepted, then continue that attachment's upload. Existing servers that reject early publication with HTTP 409 still deliver individual completed files; the server change is required for true early receiver metadata delivery.
- Run at most two upload lanes and two download lanes, sort smaller uploads/downloads first, and serialize large uploads to avoid two maximum-sized incomplete files filling the server queue. A failed file does not abort another file in its batch. Retain encrypted parts on interruption and resume from the server's acknowledged part count.
- Sender cancel/retry states are independent, with authenticated media-state events for the recipient. Completed media stays available; no whole-group delete/reset. Queued cancellation before a descriptor has been published remains a local state until that attachment is retried.
- The group viewer and fullscreen viewer observe updated descriptors; the latter retries incomplete incoming parts at a bounded frequency. Per-tile progress and actions replace the group-wide cancel control.
- During active calls or Watch Together playback, new transfers use a single lane and a shared part pacing budget reduces bulk traffic. This is application-level pacing, not measured network QoS.
- Full media content is opened only after all encrypted parts and the final content hash verify. Progressive video playback before full download was intentionally not enabled: the existing format verifies the complete file hash before exposing content. A separately reviewed authenticated random-access format would be required to safely offer early playback.

## Verification and deployment

The Python server regression exercises early metadata, rejection before the first part, legacy complete-only behavior, independent completion of a small file while another remains incomplete, missing-part behavior, and authentication/cleanup. Android tests cover album ordering, reserve/cancel/retry, and interrupted upload expectations. Physical-device instrumentation still must be run.

The full receiver feature requires deploying the updated backend to the VPS with approval. This is a backwards-compatible protocol change; no server schema migration is needed. The local Android database migration is additive, but a rollback to an older Android version may not support v8. Preserve a tested backup. Never uninstall a data-bearing application to force a signature mismatch.

Outstanding field checks: multiple mixed groups at the maximum attachment size, storage pressure, process death and URI grant lifetime, metered-network auto-download policy, cancellation while a recipient is downloading, and simultaneous call/Watch Together throughput and thermal impact. No actual VPS changes were made in this work.

Actual local verification: all 109 Android unit tests and 49 server tests passed. The Android instrumentation APK compiled, including the new reservation, mid-upload cancellation/retry and idle-lane scheduling tests; no physical device was available to run them. A source-derived SQLite v7→v8 migration and independent reservation/cancellation smoke test passed. The new ARM64 APK signature matches the previous camera/player update.
