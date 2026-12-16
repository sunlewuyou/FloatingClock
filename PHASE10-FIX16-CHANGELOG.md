# Phase 10 fix16 — timing diagnostics precision and wait-loop refinement

## Scope
- Built directly on the supplied phase10-fix15 source package.
- Focuses on scheduled-click timing diagnostics and wait-loop behavior only. The overlay, PiP, coordinate picker, Tencent time-source calibration, alarm lead, wake lock duration, and 1ms gesture stroke were retained.

## Changes
- Added monotonic nanosecond timestamps for alarm delivery, service entry, precision-wait thread start, entry into the final 2ms window, gesture dispatch invocation, and gesture callback completion.
- `派发` and `手势回调` now report two decimal places in milliseconds. This improves diagnostic resolution; it does not mean the Android gesture API or physical touch is accurate to 0.01ms.
- Added `等待线程启动` and `精度窗口` measurements to distinguish foreground-service startup from worker scheduling and final-window wakeup behavior.
- Added `回调耗时`, measured from dispatch invocation to gesture callback completion. It is gesture processing/callback latency, not physical touchscreen latency.
- Reworked the wait loop to use bounded parks of up to 5ms outside the final 2ms, then bounded 100µs parks inside the final window. It remains off the main thread and does not busy-spin.
- The target remains based on the original `elapsedRealtime` target converted to nanoseconds. No change was made to the 300ms pre-wake lead or target moment.
- Version advanced to 0.5.4. Existing GitHub Actions release workflow was retained unchanged.

## Expected diagnostic shape
`手势执行完成；派发+0.35ms；预唤醒-270.12ms；服务启动+14.28ms；等待线程启动+1.15ms；精度窗口-1.92ms；手势回调+21.40ms；回调耗时+21.05ms`

## Interpretation
- `派发`: call time of `AccessibilityService.dispatchGesture()` relative to the target, measured with `elapsedRealtimeNanos()`.
- `预唤醒`: alarm receiver entry relative to the target.
- `服务启动`: service entry relative to alarm receiver entry.
- `等待线程启动`: precision worker start relative to service entry.
- `精度窗口`: first observation of the final 2ms window relative to target. This may be absent if the thread wakes after the target.
- `手势回调`: gesture callback completion relative to target.
- `回调耗时`: elapsed time from gesture dispatch invocation to callback completion.

These values are software timestamps. They do not measure the physical touchscreen event. Android remains non-real-time; sub-millisecond display precision is not a sub-millisecond accuracy guarantee.

## Verification status
- Static regression guards are run with `python3 tool/phase10_regression_checks.py`.
- Manifest XML and workflow YAML are parsed separately.
- This environment does not provide Flutter / Android SDK build tooling. Kotlin compilation, `flutter analyze`, `flutter test`, Release APK build, and real-device timing tests remain to be confirmed by GitHub Actions and device testing. No successful CI or physical-device result is claimed here.
