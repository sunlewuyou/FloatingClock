# Phase 10 fix13

## Fixed
- Prevent the Home and Scheduled Task routes from replacing/clearing the same Flutter MethodChannel callback handler. Added a shared dispatcher that keeps one native callback handler installed and routes events to mounted route listeners.
- Home and Scheduled Task listeners unregister only their own callbacks on dispose.
- Removed the redundant Home callback-handler reinstallation after the scheduled-task route returns.
- Scheduled-task time-source refresh now queries actual native service state before updating a running overlay; stale Flutter state cannot start an overlay on page entry.
- Updated phase10 static regression guards to test shared callback dispatch ownership, page-entry side-effect prevention, and native close ordering (the previous guard strings were stale and failed against fix12).

## Verification
- Python static regression guards passed.
- Kotlin coordinate transform smoke test passed (27 edge/center points).
- AndroidManifest XML parse passed.
- release.yml YAML parse passed.
- Flutter analyze, Flutter tests, and Android APK build were not run: Flutter/Android SDK unavailable in this environment.

## Phase 10 fix14 — scheduled click timing and screen wake

- Start the foreground execution service as soon as the user creates a scheduled task; the exact alarm remains as a fallback/recovery trigger rather than the normal service-start path.
- Validate display geometry and accessibility connectivity before the target instant.
- Wait on a dedicated elevated-priority HandlerThread using `elapsedRealtimeNanos()`: coarse park followed by a bounded final 1.5 ms spin, then dispatch the gesture on the main thread.
- Hold a screen-bright wake lock for the active task so the display wakes and does not time out before the click; release it on completion, failure, cancellation, or service destruction.
- Ignore duplicate fallback alarm delivery for the same active target and stop the wait loop on service cancellation.
- The displayed deviation is now formatted to tenths of a millisecond and still measures dispatch-call timing, not physical touch completion or target-app response.

## Verification
- `tool/phase10_regression_checks.py`: passed.
- `AndroidManifest.xml`: XML parse passed; existing `WAKE_LOCK` permission is present.
- Flutter analyze/tests and Android APK build were not run: Flutter SDK, Gradle wrapper, and Android SDK are not available in this environment.
- Real-device timing and screen-on behavior remain to be validated on the target phone; Android scheduling and accessibility gesture delivery are not hard real-time.
