#!/usr/bin/env python3
"""Static guards for Phase 10 regressions; not a Flutter/Android test substitute."""
from pathlib import Path
ROOT = Path(__file__).resolve().parents[1]
checks = [
    ("native close button marks service stopped before broadcast", "android/app/src/main/kotlin/io/github/amchii/floatingclock/FloatingClockService.kt", "running = false\n            handler.removeCallbacks(updateRunnable)\n            removeOverlay()\n            notifyOverlayStopped()"),
    ("native stop broadcast is package-scoped and emitted once", "android/app/src/main/kotlin/io/github/amchii/floatingclock/FloatingClockService.kt", "if (stopNotificationSent) return\n        stopNotificationSent = true\n        sendBroadcast(Intent(\"io.github.amchii.floatingclock.OVERLAY_STOPPED\").setPackage(packageName))"),
    ("single shared MethodChannel dispatcher exists", "lib/services/platform_method_dispatcher.dart", "static const MethodChannel channel = MethodChannel('floating_clock');"),
    ("dispatcher installs only one native callback handler", "lib/services/platform_method_dispatcher.dart", "channel.setMethodCallHandler(_dispatch);"),
    ("dispatcher snapshots listeners and protects individual callbacks", "lib/services/platform_method_dispatcher.dart", "List<PlatformCallHandler>.of(_listeners.values)"),
    ("home registers native callback through dispatcher", "lib/pages/home_page.dart", "PlatformMethodDispatcher.register(this, _handlePlatformCall)"),
    ("home unregisters its listener without clearing shared handler", "lib/pages/home_page.dart", "_removePlatformListener?.call();"),
    ("scheduled route registers native callback through dispatcher", "lib/pages/scheduled_task_page.dart", "PlatformMethodDispatcher.register(this, _handleNativeCall)"),
    ("scheduled route unregisters only its own listener", "lib/pages/scheduled_task_page.dart", "_removePlatformListener?.call();"),
    ("scheduled task time-source refresh queries actual native service state", "lib/pages/home_page.dart", "nativeRunning = await _channel.invokeMethod<bool>('isOverlayRunning') ?? false;"),
    ("scheduled task refresh only updates an already-running native overlay", "lib/pages/home_page.dart", "if (nativeRunning) {\n          unawaited(_updateOverlayForSelected());\n        }"),
    ("PiP surface switches before native transition", "lib/pages/home_page.dart", "setState(() => _isInPiP = true);"),
    ("PiP clock timer stays active while paused", "lib/pages/home_page.dart", "if (!_isInPiP) {\n        _uiTimer?.cancel();\n        _uiTimer = null;"),
    ("crosshair draws both axes on one clipped Canvas", "android/app/src/main/kotlin/io/github/amchii/floatingclock/CoordinatePickerService.kt", "canvas.drawLine(0f, localY, width.toFloat(), localY, paint)\n        canvas.drawLine(localX, 0f, localX, height.toFloat(), paint)"),
    ("crosshair transform uses screen and window origin", "android/app/src/main/kotlin/io/github/amchii/floatingclock/CoordinatePickerService.kt", "screenToWindowLocal(screenX.toInt(), screenY.toInt(), originX.toInt(), originY.toInt())"),
    ("alarm receiver records delivery timestamp before service startup", "android/app/src/main/kotlin/io/github/amchii/floatingclock/ScheduledClickReceiver.kt", "putLong(\"alarmReceivedElapsedRealtime\", SystemClock.elapsedRealtime())"),
    ("task alarm is scheduled 300ms early without changing target elapsed time", "android/app/src/main/kotlin/io/github/amchii/floatingclock/MainActivity.kt", "targetElapsed - PREWAKE_LEAD_MS"),
    ("boot restore uses the same early-wake lead", "android/app/src/main/kotlin/io/github/amchii/floatingclock/ScheduledClickBootReceiver.kt", "targetElapsed - PREWAKE_LEAD_MS"),
    ("precision wait runs off the main thread", "android/app/src/main/kotlin/io/github/amchii/floatingclock/ScheduledClickExecutionService.kt", "Thread({"),
    ("precision wait uses coarse bounded parks and a tighter final window", "android/app/src/main/kotlin/io/github/amchii/floatingclock/ScheduledClickExecutionService.kt", "minOf(remainingNanos - PRECISION_WINDOW_NANOS, COARSE_PARK_MAX_NANOS)"),
    ("dispatch path uses monotonic nanosecond target timing", "android/app/src/main/kotlin/io/github/amchii/floatingclock/ScheduledClickExecutionService.kt", "val remainingNanos = targetElapsedNanos - nowNanos"),
    ("receiver captures nanosecond alarm-delivery timestamp", "android/app/src/main/kotlin/io/github/amchii/floatingclock/ScheduledClickReceiver.kt", "putLong(\"alarmReceivedElapsedRealtimeNanos\", SystemClock.elapsedRealtimeNanos())"),
    ("diagnostics expose wait-thread start and precision-window timing", "android/app/src/main/kotlin/io/github/amchii/floatingclock/ScheduledClickExecutionService.kt", "等待线程启动${value(waitThreadDelayNanos)}ms；精度窗口${value(precisionWindowDelayNanos)}ms"),
    ("dispatch and gesture callback diagnostics retain sub-millisecond precision", "android/app/src/main/kotlin/io/github/amchii/floatingclock/ScheduledClickExecutionService.kt", "String.format(Locale.US, \"%+.2f\", millis)"),
    ("duplicate service starts are ignored", "android/app/src/main/kotlin/io/github/amchii/floatingclock/ScheduledClickExecutionService.kt", "if (executionStarted) return START_NOT_STICKY"),
    ("screen geometry is validated again immediately before dispatch", "android/app/src/main/kotlin/io/github/amchii/floatingclock/ScheduledClickExecutionService.kt", "if (!isDisplayValid(x, y, savedWidth, savedHeight, savedDensity, savedRotation))"),
    ("on-device status reports prewake service wait-thread precision-window dispatch and callback delays", "android/app/src/main/kotlin/io/github/amchii/floatingclock/ScheduledClickExecutionService.kt", "派发${value(dispatchErrorNanos)}ms；预唤醒${value(alarmDelayNanos)}ms；服务启动${value(serviceDelayNanos)}ms"),
    ("task page exposes phone-copyable diagnostics", "lib/pages/scheduled_task_page.dart", "TextButton.icon(\n                onPressed: _copyTaskDiagnostics"),
    ("scheduled task stores the original selected time-source target", "android/app/src/main/kotlin/io/github/amchii/floatingclock/MainActivity.kt", '.putLong("targetSourceEpochMs", targetSourceEpoch)'),
    ("scheduled task persists the exact time-source identity", "android/app/src/main/kotlin/io/github/amchii/floatingclock/MainActivity.kt", '.putString("sourceHost", sourceHost).putInt("sourceType", sourceType)'),
    ("home periodic synchronization refreshes the active scheduled task", "lib/pages/home_page.dart", "await _updateActiveScheduledTaskOffset(refreshedOffsets);"),
    ("selected time source is synchronized before secondary sources", "lib/pages/home_page.dart", "final selectedOffset = await _queryOffsetForSource(selected);"),
    ("secondary time sources use bounded pairs", "lib/pages/home_page.dart", "remaining.skip(index).take(2).toList()"),
    ("scheduled target resync reuses the existing 60-second source sync cycle", "lib/pages/home_page.dart", "Timer.periodic(const Duration(seconds: 60), (_) => _syncAllServers());"),
    ("scheduled task receives source host and type from the selected source", "lib/pages/home_page.dart", "sourceHost: source.host,\n                  sourceType: source.type.index,"),
    ("scheduled task time source is matched by type and host", "lib/pages/home_page.dart", "refreshedOffsets[_scheduledSourceKey(type, host)]"),
    ("native resync recalculates target wall time from source epoch and fresh offset", "android/app/src/main/kotlin/io/github/amchii/floatingclock/MainActivity.kt", "val newTargetSystemEpoch = sourceTargetEpoch - newOffset"),
    ("native resync converts the corrected target back to monotonic elapsed time", "android/app/src/main/kotlin/io/github/amchii/floatingclock/MainActivity.kt", "val newTargetElapsed = nowElapsed + delayMillis"),
    ("native resync ignores sub-three-millisecond offset jitter", "android/app/src/main/kotlin/io/github/amchii/floatingclock/MainActivity.kt", "kotlin.math.abs(newOffset - oldOffset) >= MIN_OFFSET_REBASE_MS"),
    ("native resync refuses to move a target after alarm delivery", "android/app/src/main/kotlin/io/github/amchii/floatingclock/MainActivity.kt", 'prefs.getLong("alarmReceivedElapsedRealtime", 0L) > 0L'),
    ("alarm receiver records delivery marker before execution service startup", "android/app/src/main/kotlin/io/github/amchii/floatingclock/ScheduledClickReceiver.kt", '.putLong("alarmReceivedEpochMs", System.currentTimeMillis())\n            .apply()'),
    ("task diagnostics expose last sync time and latest measured offset", "lib/pages/scheduled_task_page.dart", "'最近测得偏移：${_lastQueriedOffsetMillis}ms'"),
    ("native task state exposes source resync metadata", "android/app/src/main/kotlin/io/github/amchii/floatingclock/MainActivity.kt", '"lastQueriedSourceOffsetMillis" to prefs.getLong("lastQueriedSourceOffsetMillis"'),
    ("screen-on foreground service starts when the task is created", "android/app/src/main/kotlin/io/github/amchii/floatingclock/MainActivity.kt", "startForegroundService(keepAwakeIntent)"),
    ("visible floating overlay applies Android-supported FLAG_KEEP_SCREEN_ON while task is active", "android/app/src/main/kotlin/io/github/amchii/floatingclock/FloatingClockService.kt", "windowFlags = windowFlags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON"),
    ("overlay keep-screen flag is updated through WindowManager", "android/app/src/main/kotlin/io/github/amchii/floatingclock/FloatingClockService.kt", "windowManager.updateViewLayout(view, params)"),
    ("overlay close is blocked while a scheduled task needs the visible keep-screen window", "android/app/src/main/kotlin/io/github/amchii/floatingclock/FloatingClockService.kt", "定时点击任务运行中，请先取消或等待任务完成"),
    ("task creation requires the visible overlay keep-screen surface", "android/app/src/main/kotlin/io/github/amchii/floatingclock/MainActivity.kt", "OVERLAY_NOT_RUNNING"),
    ("home cannot stop the visible keep-screen overlay while task is active", "android/app/src/main/kotlin/io/github/amchii/floatingclock/MainActivity.kt", "TASK_REQUIRES_OVERLAY"),
    ("task diagnostics expose actual overlay keep-screen state", "android/app/src/main/kotlin/io/github/amchii/floatingclock/MainActivity.kt", '"overlayScreenOnFlagApplied" to prefs.getBoolean'),
    ("task notification service does not use deprecated screen wake locks", "android/app/src/main/kotlin/io/github/amchii/floatingclock/ScheduledTaskKeepAwakeService.kt", "屏幕常亮由可见悬浮窗窗口标志负责"),
    ("task completion releases the screen-on service", "android/app/src/main/kotlin/io/github/amchii/floatingclock/ScheduledClickExecutionService.kt", "stopService(Intent(this, ScheduledTaskKeepAwakeService::class.java))"),
    ("task cancellation releases the screen-on service", "android/app/src/main/kotlin/io/github/amchii/floatingclock/MainActivity.kt", "stopService(Intent(this, ScheduledTaskKeepAwakeService::class.java))"),
    ("Android manifest registers the screen-on foreground service", "android/app/src/main/AndroidManifest.xml", 'android:name=".ScheduledTaskKeepAwakeService"'),
    ("screen-on service declares Android 14 special-use subtype", "android/app/src/main/AndroidManifest.xml", "用户主动运行定时点击任务期间保持屏幕点亮"),
]
failures = []
keep_awake_source = (ROOT / "android/app/src/main/kotlin/io/github/amchii/floatingclock/ScheduledTaskKeepAwakeService.kt").read_text(encoding="utf8")
if "SCREEN_BRIGHT_WAKE_LOCK" in keep_awake_source or "PowerManager" in keep_awake_source:
    failures.append("task notification service still owns a redundant screen WakeLock")
else:
    print("PASS: task notification service leaves screen-on ownership to visible overlay window")
for label, relative, expected in checks:
    if expected not in (ROOT / relative).read_text(encoding="utf8"):
        failures.append(label)
    else:
        print(f"PASS: {label}")

for relative in ("lib/pages/home_page.dart", "lib/pages/scheduled_task_page.dart"):
    source = (ROOT / relative).read_text(encoding="utf8")
    if "setMethodCallHandler(" in source:
        failures.append(f"page still directly owns MethodChannel handler: {relative}")
    else:
        print(f"PASS: no page overwrites shared MethodChannel handler ({relative})")

picker = (ROOT / "android/app/src/main/kotlin/io/github/amchii/floatingclock/CoordinatePickerService.kt").read_text(encoding="utf8")
if "horizontalLp.topMargin" in picker or "verticalLp.leftMargin" in picker:
    failures.append("crosshair still uses margin positioning")
else:
    print("PASS: crosshair is not positioned with margins")
workflow_dir = ROOT / ".github/workflows"
workflow_names = sorted([p.name for p in workflow_dir.glob("*.yml")] + [p.name for p in workflow_dir.glob("*.yaml")])
if workflow_names != ["release.yml"]:
    failures.append(f"workflow files are not exactly release.yml: {workflow_names}")
else:
    print("PASS: release.yml is the only workflow")
if failures:
    print("FAILED static guards:")
    for failure in failures:
        print(" -", failure)
    raise SystemExit(1)
print("All source guards passed (static only; no Flutter/Android build).")
