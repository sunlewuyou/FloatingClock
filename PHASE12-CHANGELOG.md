# Phase 12 — v0.7.2

## 本次变更

- 仅完善定时点击“精度窗口”诊断，不调整点击执行算法。
- 当等待线程从精度窗口外一次休眠后醒来时，若目标时间已经到达且此前没有采样，明确记录为“跨过窗口未采样”。
- 已成功采样时继续显示原始时间偏差（毫秒）；其他尚未取得采样的情况显示“未记录”。
- 将采样状态写入任务诊断 SharedPreferences，便于后续排查。
- 版本号从已确认的 0.7.0 按补丁版本递增为 0.7.1；Android versionName/versionCode 由 Flutter Gradle 配置读取 pubspec.yaml，无独立硬编码版本号。

## 明确保持不变

- 300ms 预唤醒策略。
- 最后 2ms 精度等待窗口。
- `LockSupport.parkNanos` 的等待方式及现有等待间隔。
- `dispatchGesture` 调用线程和时机。
- 时间源校准、目标时间换算、屏幕常亮 `FLAG_KEEP_SCREEN_ON`。
- 悬浮窗、画中画、坐标选择及其他页面交互。

## 验证边界

本次源代码静态检查与 ZIP 完整性检查通过；当前环境未执行 Flutter SDK 的 `flutter analyze`、`flutter test` 或 Android Release APK 构建，需由 GitHub Actions 验证。


## v0.7.2 编译修复

- 修复 `ScheduledClickExecutionService.kt` 中 `buildDiagnosticStatus()` 局部函数 `value()` 声明位置晚于首次调用导致的 Kotlin `Unresolved reference` 编译错误。
- 仅调整诊断格式化辅助函数的声明顺序；不改变定时等待、精度窗口采样、手势派发、时间校准或屏幕常亮逻辑。
