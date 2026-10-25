# 红果横屏翻转修复 · Hongguo Orientation Fix

LSPosed 模块，修复**红果免费短剧**（`com.phoenix.read`）横屏播放时锁定单一横屏方向、
无法随设备自动在"向左横屏 / 向右横屏"之间翻转的问题。

> 也收录于官方仓库：https://modules.lsposed.org （`io.github.dunxuan.hongguoorientationfix`）

## 问题与根因

在红果短剧横屏全屏播放时，无论怎么转动设备，画面始终停留在进入时的横屏方向。
经真机（小米 / HyperOS + LSPosed 2.2.1）逆向与系统日志分析，根因是：

```
WindowManager: request=SCREEN_ORIENTATION_SENSOR_LANDSCAPE
               sensor=ROTATION_0,true  user=ROTATION_0,USER_ROTATION_LOCKED
```

**系统"自动旋转"处于锁定状态（`USER_ROTATION_LOCKED`）时，Android 对所有
"传感器类"方向模式（`SENSOR_LANDSCAPE` / `USER_LANDSCAPE` / Manifest 的
`userLandscape` 等）一律不启用旋转传感器监听**，屏幕方向永远保持进入时的
`lastRotation`。原版 App 的声明与任何"改写为 sensorLandscape"的方案在此状态下均无效。

而**固定方向请求（`LANDSCAPE` / `REVERSE_LANDSCAPE`）不受旋转锁限制**，
系统会忠实执行——这是本模块的突破点。

## 修复方案（零副作用）

不修改任何系统设置、不影响其他 App：

1. **自持传感器监听**：在短剧横屏页 `ShortSeriesLandActivity` 生命周期内注册
   `OrientationEventListener`（与系统旋转锁无关），检测到：
   - 设备顶部朝**左**（270°±45）→ 下发 `LANDSCAPE(0)`
   - 设备顶部朝**右**（90°±45）→ 下发 `REVERSE_LANDSCAPE(8)`
2. **全链路改写兜底**：hook `Activity.setRequestedOrientation` 与播放器 SDK 漏斗
   `FullScreenOperator.requestOrientation`，横屏页之外的固定横屏请求改写为
   `SENSOR_LANDSCAPE(6)`；
3. **全量诊断日志**：每次方向请求的参数、宿主、调用栈与 SDK 决策值全程可查。

## 要求

- 已 root，安装支持 **libxposed API ≥ 101** 的 LSPosed（实测 LSPosed 2.2.1 / API 102）
- 目标应用：红果免费短剧 `com.phoenix.read`（默认作用域已内置）

## 安装

1. 安装 APK（LSPosed 管理器 → 模块 → 启用「红果横屏翻转修复」）
2. 强行停止红果免费短剧（或重启手机）
3. 打开红果 → 短剧横屏全屏 → 左右转动手机验证翻转

## 验证日志

```
adb logcat -s HongguoOrientationFix
```

或 LSPosed 管理器 → 日志页。预期关键输出：

```
onModuleLoaded process=com.phoenix.read framework=LSPosed/x.x.x api=10x
framework hook OK: Activity.setRequestedOrientation
sdk hook OK: requestOrientation / getTargetOrientation
land hook OK: onCreate / onStart / onDestroy
land onCreate -> SENSOR_LANDSCAPE(6) + attach listener @ ShortSeriesLandActivity
listener attached @ ShortSeriesLandActivity
listener: device top-right -> REVERSE_LANDSCAPE(8) cur=...   ← 转到向右横屏
listener: device top-left -> LANDSCAPE(0) cur=...             ← 转回向左横屏
```

## 常见问题

- **需要打开系统"自动旋转"吗？** 不需要——这正是本模块的意义：系统旋转锁关闭时也能翻转。
  （如果你打开自动旋转，红果自身的 `userLandscape` 声明即可双向翻转，无需本模块。）
- **会影响其他 App / 其他页面吗？** 不会。方向监听仅存在于红果的横屏页；
  其他页面只做 0/8→6 的改写（同样是允许翻转的方向）。
- **不生效怎么办？** 看 logcat 是否有 `hook OK` 行；空白说明模块未加载
  （检查 LSPosed 版本/API、模块启用、作用域、强停应用）。

## 构建

见 [module/](module/)（基于 [libxposed/example](https://github.com/libxposed/example) 模板）：

```powershell
./gradlew assembleRelease
# 或使用本地 Gradle：gradle -p . assembleRelease
```

版本号在 `app/build.gradle.kts` 的 `versionCode` / `versionName`。

## 诊断与排障

发布仓库的 README：https://modules.lsposed.org/module/io.github.dunxuan.hongguoorientationfix
源码仓库 Issues：https://github.com/dunxuan/hongguo-orientation-fix/issues

## License

Apache-2.0（沿用 libxposed/example 模板许可）。红果 APK 样本仅用于个人设备上的
兼容性分析，版权归原作者所有。
