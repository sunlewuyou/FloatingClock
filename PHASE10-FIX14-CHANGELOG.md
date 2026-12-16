# Phase 10 fix14 — scheduled click timing diagnostics and early-alarm guard

## Scope
- Preserve the existing Android exact-alarm + foreground execution service + accessibility gesture architecture.
- No click-duration tuning, no polling loop, and no Flutter-side timing loop were introduced.

## Changes
- `ScheduledClickReceiver` records the alarm-receiver elapsed-realtime and wall-clock timestamps immediately on entry, before starting the execution service.
- `ScheduledClickExecutionService` records service entry, gesture dispatch, and gesture callback timestamps using monotonic time for latency calculations.
- The visible task status now includes four independently useful measurements: alarm delivery offset from target, service-start delay after alarm delivery, dispatch offset from target, and gesture callback offset from target.
- If Android delivers the alarm slightly early, the service waits asynchronously using the main Handler and a short partial WakeLock instead of busy-spinning the main thread.
- The monotonic target-time check is repeated immediately before dispatch; the gesture is never intentionally dispatched before the stored target elapsed-realtime.
- Display geometry and rotation are checked both before the guard wait and immediately before dispatch.
- Existing success/failure behavior and callback timeout handling are retained. The callback measurement is explicitly labeled as a gesture callback, not as the physical touchscreen event time.
- The task page uses selectable status text and adds a phone-friendly “复制诊断信息” action, so the result can be pasted into a chat without a computer, ADB, or logcat.
- Static regression guards now cover the new diagnostic timestamps and early-alarm guard.

## On-device diagnostics
After a task finishes, the existing `状态` line displays a breakdown similar to:

`手势执行完成；派发+8ms；闹钟+3ms；服务启动+2ms；手势回调+14ms`

Interpretation:
- `闹钟`: alarm receiver entry relative to target time.
- `服务启动`: execution service entry relative to alarm receiver entry.
- `派发`: call to Android accessibility gesture dispatch relative to target time.
- `手势回调`: completion/cancellation callback relative to target time. This is not a direct measurement of the physical touchscreen event.

## Verification
- `python3 tool/phase10_regression_checks.py`: static guards pass.
- Android manifest XML and GitHub Actions workflow YAML parse successfully.
- Android manifest / workflow parsing and Kotlin compilation still require CI; Flutter and Android SDK are not installed in the current editing environment.
- Real-device latency distribution cannot be measured remotely. The user can run several tasks on the phone and read the complete breakdown directly in the task page, without a computer or ADB.
