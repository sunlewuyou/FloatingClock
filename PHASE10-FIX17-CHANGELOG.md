# Phase 10 - Fix 17

## Scope

- Based on the verified source package `FloatingClock-optimize-phase10-fix16.zip`.
- Excludes the single 177.5-second outlier from the normal-sample optimization direction. This revision does not retune the alarm lead, precision window, wait-thread strategy, gesture dispatch path, or callback handling.
- Preserves the 300ms prewake and the existing monotonic nanosecond precision wait.

## Time-source synchronization while a task is pending

- Persist the original selected time-source target epoch and the source identity (type + host), instead of retaining only a one-time local-wall-clock conversion.
- Reuse the existing 60-second time-source synchronization cycle to refresh the pending task's exact source. The task target is recalculated as `sourceTargetEpoch - latestOffset`, then mapped to `elapsedRealtime` and the exact alarm is re-armed.
- On returning to the foreground, request an immediate time-source sync; in-flight sync requests are serialized so resume refreshes are not silently lost.
- Keep the last successfully applied calibration when the selected source fails to synchronize.
- Ignore offset changes smaller than 3ms to avoid repeatedly resetting exact alarms for ordinary NTP measurement jitter. Diagnostics distinguish the applied offset from the latest measured offset.
- Once the alarm receiver has accepted the alarm, subsequent synchronization cannot move the target underneath the precision-wait/gesture execution path.
- The task page displays the latest synchronization time, count, applied offset, and latest measured offset in copied diagnostics.
- The task page polls native state only for display; network synchronization remains owned by HomePage's existing source-sync loop, so leaving the task page does not stop foreground synchronization.

## Background behavior and limits

- While the app process is active, the existing 60-second source-sync loop can rebase a pending task. When Android backgrounds the app, timer delivery/network execution is not guaranteed; on resume, a fresh sync is requested.
- Between successful syncs, execution continues against `elapsedRealtime`, which is monotonic and is not affected by manual wall-clock changes. This avoids introducing wall-clock jumps into the final precision wait.
- This revision does not add a long-lived foreground service or continuous wake lock solely for periodic network synchronization, avoiding persistent notification/battery cost and additional Android foreground-service policy exposure.

## Version

- App version: `0.5.5`

## Validation status

- Static regression checks and source/config validation are required for this package.
- Flutter analyze, Flutter tests, Kotlin/Android compilation, and Release APK creation must still be verified by GitHub Actions; they are not claimed as locally successful.
