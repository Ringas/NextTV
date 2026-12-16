# NextTV 迁移说明（A101 快照）

## 这是什么

这是一份**可直接构建的完整源码快照**，不是 git 仓库克隆。它对应电视上最后验证过的 A101 包。

- 基线提交：`ef3640b`（GitHub main，2025-12-02）；4K 相关对照提交：`04d6854`（1.4.60，2025-12-11）
- 已排除：`build/`、`.gradle/`、`.kotlin/`、`local.properties`、`*.apk`、签名文件
- 同目录另附 `NextTV-git-history.bundle`：GitHub 的完整历史与全部分支，可用
  `git clone NextTV-git-history.bundle NextTV` 取出

## 构建

```bash
export JAVA_HOME=/path/to/jdk17      # 需要 JDK 17
cd NextTV
./gradlew :app:assembleRelease -x lintVitalAnalyzeRelease -x lintVitalRelease -x lintRelease
```

产物：`app/build/outputs/apk/release/app-release-unsigned.apk`

签名（debug keystore 便于装机测试）：

```bash
apksigner sign --ks ~/.android/debug.keystore --ks-pass pass:android \
  --key-pass pass:android --ks-key-alias androiddebugkey \
  --out NextTV.apk app/build/outputs/apk/release/app-release-unsigned.apk
```

`local.properties` 需要自行创建，内容为 `sdk.dir=<Android SDK 路径>`。

## 这份快照相对基线做过什么（4K 播放相关，按版本顺序）

| 版本 | 改动 | 目的 |
| --- | --- | --- |
| A97 | `NextTvRenderersFactory` 不再包装 `VideoRendererEventListener` | 之前包装只转发 `onDroppedFrames`，把 `onRenderedFirstFrame`/`onVideoSizeChanged`/`onVideoDecoderInitialized` 全吞掉，导致所有台 30 秒后被首帧看门狗误杀 |
| A98 | 8K 不再预判死，`onVideoSizeChanged` 只打日志 | 先让它尝试出画 |
| A99 | `RouteHealth.markProbeFailure` 对 UHD 线路只记 `SUSPECT` | 4K/8K 只有一条线路，一次 probe 失败就被永久隐藏 |
| A100 | 4K 解码输出塌陷自愈 `guardUhdVideoStall()` | 3 秒内丢 40 帧以上判定厂商通路塌陷，原地重建播放器（4K 不降软解） |
| A101 | 音频 sink 退回 1.4.60 写法；删除播放路径上的 PixelCopy 探黑 | 这两处是 1.4.60 没有的，作用于所有分辨率 |

## 关键规则（改代码前请先读）

- 4K 只允许硬解，禁止自动降软解；手动切换除外（`DecoderCompatibility.uhdSoftwareAllowed`）。
- 4K 播放期间不预热、不做深度预热（37 Mbps 流会和播放抢同一条链路）。
- 不要在播放路径上对硬件视频层做 PixelCopy：TCL 的视频层被读一次就会退出厂商 overlay
  （日志中表现为 `Wrapper_Video_MISVP_Close` + `GRM ReleaseAllResource`），之后解码器只交
  约 10 fps，渲染端成串丢帧。
- 后台探测要低并发、小批量，不要阻塞播放。

## 4K 现场诊断日志里该看什么

- `[QIB]V` / `[ROB]V` 速率：进解满帧率、出解只有 9–10/s 即为厂商通路塌陷。
- `ZapFps dropped=...`：每 1.2 s 丢 50 帧是塌陷特征。
- `NextTvDropGuard`：自愈是否触发。
- `Wrapper_Video_MISVP_Close` / `GRM ReleaseAllResource`：视频窗口被拆。