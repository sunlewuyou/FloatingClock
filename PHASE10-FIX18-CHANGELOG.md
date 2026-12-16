# Phase 10 - Fix 18

## Android 14: prevent the display from turning off while a scheduled task is pending

- Root cause in fix17: the click execution foreground service was only started by the alarm receiver about 300ms before the target. Its `PARTIAL_WAKE_LOCK` protected CPU execution only and did not keep the display on during the waiting period.
- Add `ScheduledTaskKeepAwakeService`, a dedicated Android foreground service started immediately after the user creates a scheduled task. It holds `SCREEN_BRIGHT_WAKE_LOCK` for the full pending period, so switching to another app no longer allows the normal screen timeout to turn the display off.
- The keep-awake service uses the existing `FOREGROUND_SERVICE` / `FOREGROUND_SERVICE_SPECIAL_USE` permission model and declares its own Android 14 special-use subtype. Its persistent notification identifies the active screen-on protection.
- Stop the keep-awake service on task completion, cancellation, task-creation failure, or service destruction. `START_STICKY` allows Android to recreate it while the task remains active if the process is reclaimed.
- Keep the original exact alarm, 300ms prewake, time-source recalibration, monotonic nanosecond wait, and gesture dispatch path unchanged. The existing short `PARTIAL_WAKE_LOCK` in the execution service remains limited to the final execution window.
- This deliberately keeps the display at full brightness while waiting and therefore increases battery consumption. The user should cancel the task if it is no longer needed. Manually pressing the power button remains a user override; this feature is intended to prevent automatic timeout, not prevent deliberate screen locking.

## Version

- App version: `0.5.6`

## Validation status

- Static regression guards, Android manifest XML parsing, workflow YAML parsing, and ZIP integrity checks are required and recorded for this source package.
- Flutter analyze, Flutter tests, Kotlin/Android compilation, and Release APK creation still require GitHub Actions. They are not claimed as locally successful.
