# 红果要翻转 · HONGGUO Flip

LSPosed 模块，让**红果免费短剧**（`com.phoenix.read`）横屏播放时随设备方向**自由左右翻转**——
即使系统"自动旋转"处于锁定状态也能翻。

- **包名**：`io.github.dunxuan.hongguoorientationfix`
- **版本**：2.0.0（versionCode 12）· `ModuleMain.java` 283 行
- **Scope**：`com.phoenix.read`（staticScope）
- **API**：libxposed 101 / 102（基于 [libxposed/example](https://github.com/libxposed/example) 模板）
- **诊断日志 tag**：`HongguoFlip`

## 根因

红果短剧横屏页 `ShortSeriesLandActivity` 在 manifest 里声明的是
`android:screenOrientation="userLandscape"`（`SCREEN_ORIENTATION_USER_LANDSCAPE` = **11**）。

系统"自动旋转"关闭时窗口处于 `USER_ROTATION_LOCKED` 状态，此时 **`USER_*` 家族的方向值受旋转锁限制，
不响应传感器**，画面永远停在进入时的方向。

真机三组对照（Redmi Note 12 Turbo / Android 15，`USER_ROTATION_LOCKED` + `accelerometer_rotation=0`）：

| 方向值 | 含义 | 锁定态能否左右翻 |
|---|---|---|
| `11` | `USER_LANDSCAPE`（红果 manifest 原值） | ❌ 不转 |
| `6` | `SENSOR_LANDSCAPE` | ✅ 能转 |
| `0` / `8` | `LANDSCAPE` / `REVERSE_LANDSCAPE` | ✅ 能转 |

**结论：只有 `USER_*` 家族受旋转锁限制，`SENSOR_*` 不受。**

对照证据：抖音横屏页 `LandscapeFeedActivity` 的 manifest 声明正是
`screenOrientation=6`（sensorLandscape）——这就是它在锁定态能翻的全部原因，没有第二套机制。

> ⚠️ 本项目 1.x 曾断言"锁定态下所有传感器类方向一律不启用"，据此自研了固定方向注入 +
> 四层防抖 + SDK 传感器复用（709 行）。该结论被上述对照实验推翻，1.x 方案全部删除。

## 实现（v2.0.0）

只做两件事，把 `11` 归一到 `6`，旋转判定与执行全部交给系统：

1. **`ShortSeriesLandActivity.onCreate` 下发一次 `SENSOR_LANDSCAPE(6)`**
   manifest 的方向值是系统创建 Activity 时直接套用的，**不经过** `setRequestedOrientation`，
   hook 那个方法拦不到，必须显式覆盖一次；
2. **hook `Activity.setRequestedOrientation`**
   横屏页的 `0` / `8` / `11` 一律归一到 `6`（防播放器 SDK 把方向钉死在某一侧）；
   非横屏页的 `0` / `8` 也改写成 `6`（防其它页面锁死方向）。

**零副作用**：不注册传感器、不读不写任何系统设置、不影响其他 App。
与抖音走同一条系统路径，动画与手感一致，无额外判定延迟。

## 机型兼容性

`6` 在锁定态可转这一结论**只在一台机器上验证**：

| 机型 | 系统 | 内核 | 结果 |
|---|---|---|---|
| Redmi Note 12 Turbo `23049RAD8C` | MIUI/HyperOS `AQ3A.250226.002`（Android 15） | `5.10.236-android12-9-00003-gfb24cf99ad97-ab14313284` | ✅ 能翻 |

AOSP 语义上 `SENSOR_LANDSCAPE` 属于 sensor 家族，理应不受 `USER_ROTATION_LOCKED` 限制；
但各家 ROM 的 `WindowManager` / `DisplayRotation` 实现存在差异，**不排除部分机型仍不翻**。

**若你的机型不翻**，请附机型、系统版本、`adb logcat -s HongguoFlip` 输出开 issue。
可回退的方案是 1.5.1 的固定方向注入（横屏页生命周期内自读传感器角度、下发 `0`/`8`）：
能翻，但切换更慢（需四层防抖把间隔拉到 0.8~2.5s），代码量约 2.5 倍。

## 已知限制

翻转瞬间约 200~300ms 的顿感是系统 180° 显示旋转动画（SurfaceFlinger 层）。
注入路径与纯系统路径实测一致，App 层无解；抖音同样有。

## 构建

```powershell
./gradlew assembleRelease
# 产物：app/build/outputs/apk/release/app-release.apk
```

版本号在 `app/build.gradle.kts`（`versionCode` / `versionName`）。
`minifyEnabled=true`，R8 会混淆类名并把 `META-INF/xposed/java_init.list` 一起改写
（靠 `-adaptresourcefilecontents`），所以**验证功能要在 dex 里搜日志文案，不要搜类名**。

### 签名

发布版用固定密钥签名（`keystore/debug.keystore`，已 `.gitignore` 排除，随工作区备份）：

```
Signer #1 certificate DN: C=US, O=Android, CN=Android Debug
Signer #1 certificate SHA-256 digest: 4e35212b3b5f85b87c56c520199b7776f753efce75ff248a14280d4559990263
```

核对下载到的 APK 是否为官方产物：

```powershell
apksigner verify --print-certs <下载的 apk>
```

沿用的是 `libxposed/example` 模板默认的 `signingConfigs["debug"]`——原先是机器级
`~/.android/debug.keystore`，换机或重装 SDK 会重新生成、导致签名漂移（已装用户无法覆盖升级）。
现把同一把密钥复制进工程并显式配置，签名不变且可复现。证书有效期至 **2056-09-19**。
keystore 缺失时构建回退到 AGP 默认 debug 配置（签名会变，仅供本地验证）。

## 安装与验证

> 模块**无界面**：没有启动 Activity、没有桌面图标，安装后仅在 LSPosed 模块列表中显示。

1. 安装 APK → LSPosed 启用「红果要翻转」（作用域默认已含红果）
2. 强行停止红果免费短剧（或重启手机）
3. 进入短剧横屏全屏，左右转动设备验证翻转

```powershell
adb logcat -s HongguoFlip
```

预期关键日志：

```
onModuleLoaded process=com.phoenix.read ... api=102
framework hook OK: setRequestedOrientation
land hook OK: onCreate @ ...ShortSeriesLandActivity
land onCreate -> SENSOR_LANDSCAPE(6)
setRequestedOrientation(6) from ...
```

- 不需要打开系统"自动旋转"（本模块意义所在）。
- 日志完全空白 → 模块未加载：检查 LSPosed 版本（≥API 101）、模块启用、作用域、强停应用。

## 版本线

| 版本 | 内容 | 结果 |
|---|---|---|
| 1.0.0 | 自持传感器 + 固定方向注入（±45° 硬边界） | 能翻，但手抖即来回翻 |
| 1.1.0 ~ 1.1.2 | 四层防抖（滤波/迟滞/保持/冷却） | 修复 issue #1 |
| 1.2.0 ~ 1.5.1 | 系统优先 + 复用 SDK 传感器 | 能翻，绕远路 |
| 1.6.0-sysonly | 只设 `6`、零注入 | ✅ 锁定态能翻 |
| 1.6.1-manifest11 | 保持 manifest `11` | ❌ 不翻（确认 11 是元凶） |
| **2.0.0** | **`11` → `6` 归一，283 行** | **当前版** |

## 发布

- 模块仓库：https://github.com/Xposed-Modules-Repo/io.github.dunxuan.hongguoorientationfix
- 源码仓库：https://github.com/dunxuan/io.github.dunxuan.hongguoorientationfix
- License：Apache-2.0（沿用 libxposed/example 模板许可）

红果 APK 版权归北京笔墨留香科技有限公司 / 抖音集团，样本仅用于个人设备上的兼容性分析。
