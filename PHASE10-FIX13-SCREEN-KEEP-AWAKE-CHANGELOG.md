# Phase 10 Fix13 — Screen keep-awake only

## Baseline and scope

- Based directly on the original `FloatingClock-optimize-phase10-fix13.zip` source, not the Phase 1 diagnostic package.
- Adds only screen keep-awake lifecycle management for a scheduled task.
- Does not include Phase 1 `ScheduledClickTiming` diagnostic logs.
- Does not change click timing calculations, target-time conversion, AlarmManager scheduling semantics, accessibility gesture dispatch, coordinate conversion, floating-window lifecycle, or PiP behavior.

## Behavior

- After the exact alarm has been scheduled successfully, a dedicated foreground service acquires a screen-level dim wake lock for the task waiting/execution interval.
- The display may dim, but normal automatic screen-off is prevented while the lock is held. Acquiring the lock can wake the display; it does not dismiss keyguard or bypass device authentication.
- The lock is released on task completion/failure, manual cancellation, executor startup failure, or service destruction.
- Repeated start commands reuse the held lock.
- A pending task restored after reboot attempts to restore the keep-awake service as well.
- If task setup fails, the alarm is cancelled and the keep-awake service is stopped.

## Power/platform notes

Keeping the display awake increases battery consumption. The implementation uses `SCREEN_DIM_WAKE_LOCK` rather than forcing maximum brightness. Android/OEM background and foreground-service policies can affect behavior; verify on the target device. The feature uses existing `WAKE_LOCK`, foreground-service, and `specialUse` declarations; no new permission was added.

## Validation

Static regression checks, manifest XML parsing, workflow YAML parsing, archive integrity, and SHA256 verification are run for this package. Full Flutter analysis/tests, Android APK compilation, and real-device behavior are not claimed unless separately reported.
