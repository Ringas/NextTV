# Next TV

[![Build signed APK](https://github.com/Ringas/NextTV/actions/workflows/signed-apk.yml/badge.svg)](https://github.com/Ringas/NextTV/actions/workflows/signed-apk.yml)
![Platform](https://img.shields.io/badge/平台-Android%206.0%2B-3DDC84?logo=android&logoColor=white)
![Language](https://img.shields.io/badge/Kotlin-2.1-A97BFF?logo=kotlin&logoColor=white)
![Player](https://img.shields.io/badge/播放器-Media3%20%2B%20Rust%20引擎(实验)-4285F4)
![License](https://img.shields.io/badge/许可-GPL--3.0--only-blue)

> **当前分支：`feature/rust-playback-engine`**  
> 在保持现有 Media3 主播放路径不变的前提下，引入 **Kotlin UI + Rust 核心播放引擎** 的实验性通路，目标是更快起播、更低资源占用、更好的硬解优先与片源兼容。  
> **Rust 引擎目前为骨架阶段，默认不启用，不影响现有功能。**

**换台快、出错自愈、对刁钻播放源格外宽容。** Next TV 是一款为 Android TV 与电视盒子深度打磨的 IPTV 播放器。导入你自己的 M3U 订阅，即可用遥控器选台、按分类浏览、收藏频道，并查看节目单与回看。

> **Next TV 不内置任何频道、订阅或直播源，也不提供内容。** 请准备你有权使用的播放源并遵守当地法律。设备需运行 **Android 6.0（API 23）或更高版本**。一个 APK，没有账号、没有广告、没有统计 SDK。

---

## 本分支相对 main 的变化

| 项目 | 说明 |
|------|------|
| 现有 Media3 播放 | **保持不变**，仍是默认路径 |
| 新增 `rust_engine/` | Rust 播放引擎骨架（协议 / demux / session / MediaCodec 桥 / JNI） |
| 新增 `com.nexttv.engine` | `NativeEngine`（JNI）+ `PlayerEngine`（Kotlin 封装） |
| 文档 | `docs/rust-engine/`（含给 AI/开发者的完整规格） |
| 默认行为 | 与 main 一致；Rust 通路需后续接线与开关后才可选用 |

**设计原则：** 视频路径尽量短（网络 → demux → MediaCodec 硬解 → Surface），强制硬解优先、关键帧尽早出画、session 世代计数防止快速换台乱序。

---

## 目录

- [为什么选择 Next TV](#why)
- [快速开始](#start)
- [遥控器操作](#remote)
- [功能与设置](#settings)
- [本分支：Rust 引擎](#rust-engine)
- [架构与实现](#architecture)
- [自行构建](#build)
- [已知限制](#limits)
- [隐私与安全](#privacy)
- [参与贡献](#contributing)
- [许可](#license)

---

<a id="why"></a>

## 为什么选择 Next TV

- **为遥控器而生。** 焦点导航、数字选台、长按快捷菜单、返回键层级都按电视交互设计；支持深浅色主题、列表/网格布局与减弱动效。
- **换台快。** 可预加载相邻频道（下一台 / 上一台 / 上下台），换台时保留上一画面直到新画面出现，减少黑屏等待。
- **失败能自愈。** 单条线路出错会按「线路 → 其他频道 → 视频软解 → 音频降级」等顺序尝试；断网后可等待恢复并自动重连。
- **节目单与回看。** 读取订阅自带的 XMLTV，也可自定义；支持回看时间轴与拖动定位。
- **多订阅合一。** 不同订阅中的同一频道可合并为多线路互备，并汇总节目单。
- **兼容刁钻源。** 可配置 User-Agent / Referer，支持软件解码降级与 MP2 等音频软解。
- **手机扫码添加订阅。** 避免在电视上用遥控器输入长地址。

---

<a id="start"></a>

## 快速开始

### 1. 安装

从 [GitHub Releases](https://github.com/Ringas/NextTV/releases) 下载带 `-signed.apk` 的安装包，传到电视或盒子安装（或 `adb install -r`）。

CI 会在 push 时产出 Alpha 包；正式包需在 Actions 中手动触发。自行编译见 [自行构建](#build)。

> 推荐 Android 9+、2 GB 内存以上。低配盒子建议关闭「频道预览」与「换台预加载」。

### 2. 添加订阅

- 频道首页 → **添加订阅**
- 或 **设置 → 订阅与节目单 → 管理订阅 → 添加订阅**
- 或使用添加订阅对话框中的 **扫码**（同一局域网）

支持 M3U / M3U8 / TXT，以及常见的 `tvg-*`、`group-title`、catchup 与 `#EXTVLCOPT` 头信息。

### 3. 节目单与回看（可选）

订阅自带的 XMLTV 会自动使用；也可在设置中填写自定义节目单地址。回看能力同时依赖节目单与播放源是否支持 catchup。

---

<a id="remote"></a>

## 遥控器操作

| 操作 | 效果 |
|------|------|
| 首页方向键、确认键 | 浏览分类与频道，确认播放 |
| 首页长按频道卡片 | 添加 / 取消收藏 |
| 直播时上/下或频道键 | 切换上/下一个频道 |
| 直播时输入频道编号 | 约 1.6 秒后跳转 |
| 播放时短按确认 | 打开频道侧栏 |
| 播放时长按确认或菜单键 | 快捷菜单（线路、音轨、画面、收藏、解码等） |
| 播放时左/右 | 直播切线路；回看时跳播 |
| 返回键 | 先关浮层，再退出播放 |

---

<a id="settings"></a>

## 功能与设置

设置分为：**订阅与节目单**、**播放**、**频道与外观**、**高级**、**关于**。

播放相关常用项包括：开始页面、换台预加载、换台保留画面、时间显示等。低配设备建议关闭预加载与频道预览。

完整说明与 main 分支一致，以应用内设置页为准。

---

<a id="rust-engine"></a>

## 本分支：Rust 引擎（实验中）

### 目标

在不破坏现有 Media3 体验的前提下，探索：

- 更快的起播（按下即连、关键帧优先出画）
- 更低的 CPU/内存占用
- 硬解优先、失败明确提示（不偷偷软解视频）
- 对 HTTP-TS 等直播源更好的控制力

### 目录结构

```
rust_engine/                          # Rust 核心（仓库根目录）
  src/api.rs | session.rs | demux/ | protocol/ | decoder/ | jni_bridge.rs
  build.sh                            # 交叉编译并复制到 jniLibs
app/src/main/java/com/nexttv/engine/
  NativeEngine.kt                     # JNI + 安全 loadLibrary
  PlayerEngine.kt                     # StateFlow 封装
app/src/main/cpp/nexttv_jni.cpp       # 可选 C++ 胶水
app/src/main/jniLibs/                 # 构建产出 .so（本地构建，默认不提交）
docs/rust-engine/
  AI_DEVELOPMENT_SPEC.md              # 给 AI/开发者的完整实现规格（必读）
  INTEGRATION.md                      # 与现有工程如何衔接
  BUILD_ANDROID.md                    # NDK / cargo-ndk 构建步骤
  ARCHITECTURE.md | NEXT_STEPS.md
```

### 当前状态（务必读清）

| 能力 | 状态 |
|------|------|
| 模块划分与 C ABI / JNI 骨架 | 已有 |
| 真机 `System.loadLibrary("nexttv_engine")` | 需本地用 NDK 编译 so 后验证 |
| HTTP-TS 真实拉流与 demux | 未完成（骨架） |
| MediaCodec 完整送帧出画 | 未完成（骨架） |
| 与 `PlaybackSession` 的开关接线 | 未做（默认仍走 Media3） |
| 替换默认播放器 | **否** |

Phase 1 验收标准与接口约定见：  
**[docs/rust-engine/AI_DEVELOPMENT_SPEC.md](docs/rust-engine/AI_DEVELOPMENT_SPEC.md)**

### 构建 Rust 库（开发者）

```bash
# 依赖：Android NDK、rustup target、cargo-ndk
rustup target add aarch64-linux-android armv7-linux-androideabi
cargo install cargo-ndk
export ANDROID_NDK_HOME=/path/to/ndk

cd rust_engine
./build.sh
# 产出：
#   app/src/main/jniLibs/arm64-v8a/libnexttv_engine.so
#   app/src/main/jniLibs/armeabi-v7a/libnexttv_engine.so
```

详细步骤与排错： [docs/rust-engine/BUILD_ANDROID.md](docs/rust-engine/BUILD_ANDROID.md)

### 换台预热策略（与 Rust 的关系）

Rust 引擎把**单路起播**做快之后，邻台预热仍可能有收益（慢开流、长 GOP、连续上下键），但边际收益变小，低配上成本更高。

**本分支约定：**

- **不删除**换台预热功能与设置项。  
- **保留**「换台保留上一画面」（成本低，与预热分开）。  
- 使用 **Media3** 时：预热可维持现有默认（或「仅下一台」）。  
- 使用 **Rust** 作为主路径时：预热**默认关闭**，或最多默认「仅下一台」；低配自动关闭。  
- 若 Rust 路径实现预热：只做轻预热（预连 / 到关键帧），限制并发，用 session 世代防止快速换台乱序；预热失败不影响正播。

详见 [docs/rust-engine/AI_DEVELOPMENT_SPEC.md](docs/rust-engine/AI_DEVELOPMENT_SPEC.md) 第 10 节。

### 接入建议

- 默认继续使用现有 Media3 路径。
- 后续可增加调试开关（如 `useRustEngine`），在播放入口二选一，便于 A/B 对比起播耗时与是否硬解。
- 集成说明： [docs/rust-engine/INTEGRATION.md](docs/rust-engine/INTEGRATION.md)

---

<a id="architecture"></a>

## 架构与实现

**主路径（默认）：** Kotlin + Jetpack Compose for TV + Media3/ExoPlayer，播放会话、预加载、自愈、EPG/回看等均在 `com.nexttv.core.tv` 等包中。

**本分支实验路径：**

```
Compose / ViewModel
    → com.nexttv.engine.PlayerEngine
    → JNI
    → Rust nexttv_engine (demux / 起播策略)
    → MediaCodec (硬解) → Surface
```

现有预加载、换台保留画面、多线路自愈等能力仍由主路径负责；Rust 引擎先聚焦「单路起播与硬解效率」。

---

<a id="build"></a>

## 自行构建

### 应用（与 main 相同）

- Android Studio / JDK 与项目要求以仓库配置为准。
- 签名与版本号见 `version.properties`、`.signing/` 及 CI 工作流。
- 常规：打开工程 → Sync → 选 app 运行或打包。

### 同时启用 Rust 引擎开发

1. 按上文编译并产出 `libnexttv_engine.so` 到 `app/src/main/jniLibs/`。
2. 安装到设备后，logcat 过滤 `NextTV-Engine` / `NativeEngine`，确认 `JNI_OnLoad` 与 load 成功。
3. 再按 `AI_DEVELOPMENT_SPEC.md` 推进 demux 与出画。

未放置 `.so` 时，`NativeEngine.isLoaded == false`，应用应仍可按 Media3 路径正常使用。

---

<a id="limits"></a>

## 已知限制

- 本分支 **Rust 引擎不能播放真实直播**，仅具备接口与模块骨架。
- 未实现 RTMP/RTSP/组播、回看 seek、多音轨等（见规格 Phase 1 范围）。
- 主功能限制与 main 一致（依赖播放源与设备硬解能力等）。

---

<a id="privacy"></a>

## 隐私与安全

- 无账号、无广告、无统计 SDK。
- 订阅与节目单在本地处理；请仅添加你有权使用的源。
- 敏感字段按现有实现加密存储。

---

<a id="contributing"></a>

## 参与贡献

- 主功能问题与 PR：仍针对可工作的 Media3 路径，避免在本分支混入无关大改。
- Rust 引擎相关：请先阅读 `docs/rust-engine/AI_DEVELOPMENT_SPEC.md`，按模块小步提交，并说明如何验证验收项。
- 许可证为 GPL-3.0-only，贡献需兼容该许可。

---

<a id="license"></a>

## 许可

[GPL-3.0-only](LICENSE)

---

**相关链接**

- 规格（AI/开发必读）：[docs/rust-engine/AI_DEVELOPMENT_SPEC.md](docs/rust-engine/AI_DEVELOPMENT_SPEC.md)
- 集成说明：[docs/rust-engine/INTEGRATION.md](docs/rust-engine/INTEGRATION.md)
- 构建 so：[docs/rust-engine/BUILD_ANDROID.md](docs/rust-engine/BUILD_ANDROID.md)
- 开 PR：https://github.com/Ringas/NextTV/pull/new/feature/rust-playback-engine
