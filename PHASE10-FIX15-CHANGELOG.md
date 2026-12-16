# Phase 10 fix15 — early service preparation and monotonic precision wait

## Scope
- Built on the supplied phase10-fix14 source archive.
- Focuses only on scheduled-click timing and execution safety. Floating overlay, PiP, coordinate picker, Tencent time-source calibration, and the 1ms gesture stroke configuration were not intentionally changed.

## Changes
- The exact elapsed-realtime wakeup alarm is now scheduled 300ms before the stored target. The target epoch and target elapsed-realtime values remain unchanged; this is an early service wake, not an early click.
- The reboot restore path applies the same 300ms pre-wake rule.
- The foreground execution service starts early, validates the saved display geometry, acquires the existing partial WakeLock, and waits against `SystemClock.elapsedRealtime()`.
- The final wait runs on a dedicated worker thread, using bounded `LockSupport.parkNanos` intervals (up to 1ms, tightening to 100µs in the final 2ms). It does not block the main thread and does not use an unbounded busy-spin.
- The worker rechecks task activity and screen geometry immediately before dispatch. The AccessibilityService gesture API is invoked directly from the worker to avoid an additional main-queue hop.
- Duplicate service start commands are ignored so one scheduled task cannot create two wait threads / two gestures within the same service instance.
- The foreground notification now describes preparation while the early-wake service is waiting.
- Diagnostic wording changes `闹钟` to `预唤醒`, since its timestamp is expected to be about 300ms before target. `派发` remains the gesture-dispatch API invocation offset from target; `手势回调` remains callback completion offset, not a physical touchscreen measurement.
- Version advanced to 0.5.3. Existing release workflow is retained unchanged.

## Expected diagnostic shape
`手势执行完成；派发+Xms；预唤醒-300ms；服务启动+Yms；手势回调+Zms`

The pre-wake measurement is expected to be negative. The goal is to move alarm delivery and service startup latency ahead of the target. Android scheduling, OEM power management, and accessibility dispatch remain non-real-time; this does not guarantee an exact physical touch at the target millisecond.

## Verification status
- Static source regression checks are run with `python3 tool/phase10_regression_checks.py`.
- Manifest XML and workflow YAML are parsed separately.
- This editing environment does not have Flutter / Android SDK build tooling; Kotlin compilation, `flutter analyze`, `flutter test`, Release APK build, and real-device timing tests must be confirmed by GitHub Actions and device testing. No successful CI or physical-device result is claimed here.
