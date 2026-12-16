# Phase 11 — 0.6.0

## Goals
- Preserve the Phase 10 fix19 timing, calibration, overlay, PiP, coordinate-picker and screen-on behavior.
- Remove the redundant deprecated screen-bright WakeLock from the task notification service. The visible floating overlay remains the sole display keep-awake mechanism through `FLAG_KEEP_SCREEN_ON`; the task foreground service remains for its persistent notification and lifecycle visibility.
- Introduce a unified Material 3 theme with system light/dark mode, consistent cards, inputs, buttons, app bars and spacing.
- Prioritize synchronization of the selected time source, then synchronize secondary sources in bounded pairs; preserve serialized sync rounds and the existing 60-second cadence.
- Improve home and scheduled-task page spacing and section-heading consistency without changing task controls or native interaction paths.

## Deliberately unchanged
- 300 ms prewake lead, elapsedRealtime target conversion, nanosecond precision wait, LockSupport park strategy and dispatchGesture path.
- 60-second time-source synchronization cadence, source-offset calibration and alarm rebase threshold.
- Floating overlay start/stop state synchronization, PiP behavior, coordinate mapping and picker behavior.
- The task notification foreground service and Android 14 special-use service declaration.

## Validation
- Static source regression checks and archive integrity are required before release.
- Flutter analyze, Flutter tests, Android release build and Android 14 device testing must still be run in GitHub Actions / on-device; static checks are not a substitute.
