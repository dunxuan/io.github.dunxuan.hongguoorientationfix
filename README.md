# 红果要翻转 · HONGGUO Flip

LSPosed 模块，让**红果免费短剧**（`com.phoenix.read`）横屏播放时随设备方向**自由左右翻转**——
即使系统"自动旋转"处于锁定状态也能翻。

- **包名**：`io.github.dunxuan.hongguoorientationfix`
- **版本**：1.0.0（versionCode 1）
- **Scope**：`com.phoenix.read`（staticScope）
- **API**：libxposed 101 / 102（基于 [libxposed/example](https://github.com/libxposed/example) 模板）
- **诊断日志 tag**：`HongguoFlip`

## 问题与根因

红果横屏看剧时画面永远停在进入时的方向，转动设备毫无反应。真机（小米 / HyperOS +
LSPosed 2.2.1）系统日志定位的根因：

```
WindowManager: request=SCREEN_ORIENTATION_SENSOR_LANDSCAPE
               sensor=ROTATION_0,true  user=ROTATION_0,USER_ROTATION_LOCKED
```

**系统"自动旋转"锁定（`USER_ROTATION_LOCKED`）时，Android 对所有传感器类方向模式
（`SENSOR_LANDSCAPE`、`USER_LANDSCAPE`、Manifest 的 `userLandscape` 等）一律不启用
旋转传感器监听**，方向永远保持进入时的 `lastRotation`。原版 App 的声明与"改写为
sensorLandscape"的方案在此状态下全部无效。

突破点：**固定方向请求（`LANDSCAPE` / `REVERSE_LANDSCAPE`）不受旋转锁限制**，
系统会忠实执行。

## 修复（零副作用，不改任何系统设置）

1. 在短剧横屏页 `ShortSeriesLandActivity` 注册模块自持的 `OrientationEventListener`
   （与系统旋转锁无关）：设备顶部朝**左** → 下发 `LANDSCAPE(0)`，
   顶部朝**右** → 下发 `REVERSE_LANDSCAPE(8)`；
2. hook `Activity.setRequestedOrientation` 与播放器 SDK 漏斗
   `FullScreenOperator.requestOrientation`：横屏页之外的固定横屏请求改写为
   `SENSOR_LANDSCAPE(6)`；
3. 全量诊断日志：每次方向请求的参数、宿主、调用栈与 SDK 决策值全程可查。

方向监听仅存在于红果横屏页内，退出即注销；不影响其他 App 与系统设置。

## 构建

```powershell
./gradlew assembleRelease
# 产物：app/build/outputs/apk/release/app-release.apk
```

版本号在 `app/build.gradle.kts`（`versionCode` / `versionName`）。

## 安装与验证

> 模块**无界面**：没有启动 Activity、没有桌面图标，安装后仅在 LSPosed 模块列表中显示。

1. 安装 APK → LSPosed 启用「红果要翻转」（作用域默认已含红果）
2. 强行停止红果免费短剧（或重启手机）
3. 进入短剧横屏全屏，左右转动设备验证翻转

```
adb logcat -s HongguoFlip
```

预期关键日志：

```
onModuleLoaded process=com.phoenix.read ... api=102
framework hook OK / sdk hook OK / land hook OK: onCreate...
land onCreate -> SENSOR_LANDSCAPE(6) + attach listener
listener attached @ ShortSeriesLandActivity
listener: device top-right -> REVERSE_LANDSCAPE(8) cur=...   ← 转到向右
listener: device top-left -> LANDSCAPE(0) cur=...             ← 转回向左
```

- 不需要打开系统"自动旋转"（本模块意义所在）。
- 日志完全空白 → 模块未加载：检查 LSPosed 版本（≥API 101）、模块启用、作用域、强停应用。

## 发布

- 模块仓库：https://github.com/Xposed-Modules-Repo/io.github.dunxuan.hongguoorientationfix
- 源码仓库：https://github.com/dunxuan/io.github.dunxuan.hongguoorientationfix
- License：Apache-2.0（沿用 libxposed/example 模板许可）