# 红果要翻转 · HONGGUO Flip

LSPosed 模块，让**红果免费短剧**（`com.phoenix.read`）横屏播放时随设备方向**自由左右翻转**——
即使系统"自动旋转"处于锁定状态也能翻。

- **包名**：`io.github.dunxuan.hongguoorientationfix`
- **版本**：2.0.0（versionCode 12）· 283 行
- **Scope**：`com.phoenix.read`（staticScope）
- **API**：libxposed 101 / 102（基于 [libxposed/example](https://github.com/libxposed/example) 模板）
- **诊断日志 tag**：`HongguoFlip`

## 实现（v2.0.0）

真机三组对照（锁定态 `USER_ROTATION_LOCKED`）证明：红果 manifest 的
`userLandscape(11)` 受旋转锁限制不转，而 `sensorLandscape(6)` **不受限制、能正常转**
——抖音就是靠 `6` 翻的。所以模块只做一件事：**把 `11` 归一到 `6`**。

1. `ShortSeriesLandActivity.onCreate` 下发一次 `SENSOR_LANDSCAPE(6)`
   （manifest 的 11 是系统直接套用的，不走 `setRequestedOrientation`，hook 拦不到）；
2. hook `Activity.setRequestedOrientation`：横屏页的 `0`/`8`/`11` 归一到 `6`，
   非横屏页的 `0`/`8` 也改写成 `6`；
3. 旋转判定与执行全部交给系统 —— 与抖音同路径，动画、手感一致，无额外延迟。

**零副作用**：不注册传感器、不写系统设置、不影响其他 App。

> 1.x 版本的固定方向注入、四层防抖、SDK 传感器复用均已删除，详见主 README 第 11 节。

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

## 灵敏度与防抖（v1.1.0，修复 issue #1）

1.0.0 的方向判定是**固定 ±45° 硬边界 + 单帧采样即切换**：角度一旦跨过 45°/135°，
立刻下发固定方向请求，手抖或持机微动就会来回翻转。

v1.1.0 把判定抽到 `OrientationDebouncer`，四层防抖：

| 参数 | 默认 | 作用 |
|---|---|---|
| `SMOOTH` | 0.30 | 圆周低通滤波，抑制传感器噪声与手抖 |
| `ENTER_DEG` | 28° | 距 90°/270° 中心不超过该角才"进入"该横屏方向（原 45°） |
| `EXIT_DEG` | 55° | 偏离当前方向中心超过该角才允许离开（迟滞，必须 > ENTER_DEG） |
| `HOLD_MS` | 400ms | 候选方向需连续保持的时长 |
| `LOCKOUT_MS` | 800ms | 翻转后冷却，避开系统旋转期间的读数跳变 |

效果：**小幅晃动不再触发翻转，需明确转动约 0.5~0.8 秒**；判定纯 Java、无 Android 依赖，
可离线自测：

```powershell
javac -encoding UTF-8 -d out app/src/main/java/io/github/dunxuan/hongguoorientationfix/OrientationDebouncer.java tools/DebounceSelfCheck.java
java -cp out io.github.dunxuan.hongguoorientationfix.DebounceSelfCheck
# ALL PASS
```

想更灵敏：把 `ENTER_DEG` 调回 40、`HOLD_MS` 调到 250；想更钝：`ENTER_DEG` 24、`HOLD_MS` 600。

## 传感器来源（v1.1.1）

不再默认自己开一份传感器，而是**优先复用 videoshop SDK 自带的那一个**：

- SDK 里 `ScreenOrientationHelper`（混淆名如 `Lib8/c`）持有 `OrientationEventListener` 子类，
  由 `VideoContext.onEngineInitPlay → startTrackOrientation` 全局 `enable()`；
- 模块 hook 它的 `onOrientationChanged(int)` 取原始角度，喂给 `OrientationDebouncer`；
- 2.5s 内收不到采样（未 enable / 无传感器）则回退到模块自持的 `SENSOR_DELAY_UI` 监听。

类名与字段名会被混淆，运行时反射解析，不写死：

```
FullScreenOperator.screenOrientationHelper
  → 该类型中"拥有 OrientationEventListener 子类字段"的那个
  → 该字段类型（OrientationEventListener 子类）
  → hook onOrientationChanged(int)
```

注意：复用的只是**传感器采样**，判定窗口仍是模块自己的（SDK 原生 ±9° 太窄，横屏手持
角度常在 70°~110°，直接用会大量不响应）。SDK 采样为 `SENSOR_DELAY_NORMAL`（约 200ms/帧），
因此 `forSdkSensor()` 用更快的收敛参数：`SMOOTH 0.50 / ENTER 22° / EXIT 45° / HOLD 200ms / LOCKOUT 600ms`。

## 系统优先（v1.2.0）

v1.2.0 起默认**不抢系统的活**：

| 系统"自动旋转" | 模块行为 |
|---|---|
| 开启（`accelerometer_rotation=1`） | 完全不介入：横屏页设 `SENSOR_LANDSCAPE(6)` 后交给系统，不注册传感器、不注入固定方向。行为与抖音/原生一致 |
| 关闭（`USER_ROTATION_LOCKED`） | 接管：复用 SDK 传感器 → 四层防抖 → 下发固定方向 `0/8` |

判断在 `attachListener` 里做，读 `Settings.System.accelerometer_rotation`。
日志会写明走哪条路：

```
system auto-rotate ON -> hand over to system (no takeover)
system auto-rotate OFF (or forced) -> takeover via fixed orientation
```

想恢复"无条件接管"（旧行为），把 `ModuleMain.FORCE_TAKEOVER` 改成 `true` 重编译。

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