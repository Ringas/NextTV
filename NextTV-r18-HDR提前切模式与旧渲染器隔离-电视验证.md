# NextTV r18（1.4.18）两处改动 · TCL MT5879 电视验证

- 设备：TCL MT5879（`192.168.9.110:5555`，Android 11，armeabi-v7a）
- 包：`NextTV-1.4.18-r18b-trackhdr.apk`（2,492,055 B，versionName 1.4.18 / versionCode 12299999，debug 证书 `6b9cb75a…`）
- 装机：22:54:14（`dumpsys package com.nexttv` = 1.4.18，lastUpdateTime 22:54:14）
- 源：`http://192.168.9.115:8787/live.m3u`（101 个频道，网关 9 s / 5 频道窗口）

---

## 一、改动内容

### 1）旧渲染器拆解噪声不再算作当前换台失败
`PlaybackSession.onPlayerError` 开头新增分支：错误里带的 rendererFormat 若等于「上一次已出画格式」，且当前这一路还没 ready / 没出画，判为被换下去那台的余波：

- 打 `W/NextTVSwitch: stale renderer error ignored (…) fmt=… rearm=N`
- 不记失败、不跳台、不占网关额度
- 同一条媒体源原地重新 `prepare()`（一次换台最多 2 次），由 `rearmSameSource()` 负责
- `tune()` 换线时清零 `staleRendererRearms`；出画时清空 `paintedFormatKey`

### 2）HDR 模式不再赌固定 350 ms，改为「首帧之前先把窗口切到 HDR」
`PlayerScreen`：

- 新增 `LaunchedEffect(engine.targetHdrHint, engine.rendered, engine.tuneSerial)`：目标 HDR → `window.colorMode = COLOR_MODE_HDR`；目标非 HDR 时**必须等 `engine.rendered` 才退回** `COLOR_MODE_DEFAULT`（避免退回动作把旧画面清掉）
- `holdMs` 由 `targetHdrTransfer>0 → 350 ms` 改为 `targetHdrHint>0 → 160 ms`（只用来盖住硬解第一帧偏脏的几帧）

`PlaybackSession`：

- 新增 `pendingHdrTransfer` + `targetHdrHint`（首帧之前就能拿到目标色域）
- **关键修正**：原判据挂在 `onDownstreamFormatChanged`，实测这条 HLS 4K 流在首帧之前根本不会回调 HLG（`hdr hint` 一条都不打），等于没武装。改为在 `onTracksChanged` 里取视频轨 format 的 `colorInfo.colorTransfer`——这一步在解码之前就有值：

```
W/NextTVSwitch: tracks video 3840x2160 transfer=7 ch=CCTV4K超高清#19
W/NextTVSwitch: window colorMode=2 hdr=true rendered=false     ← 首帧之前
```

（Media3 常量：`COLOR_TRANSFER_SDR=3`、`COLOR_TRANSFER_ST2084=6`、`COLOR_TRANSFER_HLG=7`）

### 3）诊断日志从 Log.i 改成 Log.w
`app/proguard-rules.pro` 里有 `-assumenosideeffects class android.util.Log { v/d/i }`，release 包把 `Log.i` 整条剥掉。所以第一版 r18 的 `window colorMode=` 一行在电视上是不存在的——不是没生效，是看不见。本轮把 `tune-phase` / `window colorMode` / `tracks video` 全部改成 `Log.w`，Release 可见。

---

## 二、实测时序（logcat 时间戳，同一进程单次运行）

| 场景 | 轨道告知 HLG | 窗口切 HDR | 首帧 | 提前量 |
|---|---|---|---|---|
| 020 CGTN法语 → 019 CCTV4K（第 1 次） | 22:55:38.700 `3840x2160 transfer=7` | 22:55:38.711 `colorMode=2 rendered=false` | 22:55:39.520（frameMs=2408） | **809 ms** |
| 020 → 019（第 2 次） | 22:55:52.557 | 22:55:52.572 | 22:55:53.537（frameMs=1433） | **965 ms** |
| 冷启动直接进 019（同时连拍 6 张截图制造 CPU 抢占） | 22:57:23.195 | 22:57:23.210 | 22:57:23.734（frameMs=1764） | **524 ms** |
| 019 → 020 回落 | `transfer=3` | 22:55:49.992 `colorMode=0 rendered=true` | 22:55:49.956 | 退默认在出画之后 +36 ms（符合设计） |

配合 `dumpsys window windows`：

```
Window{… com.nexttv/com.nexttv.core.tv.PhoneLauncher}
mAttrs={… colorMode=COLOR_MODE_HDR
```

即 TCL 侧确实接受并生效了窗口级 HDR 声明。

画面侧（截图）：
- `v5_sw.png`：按 019 后 +0.5 s，屏幕仍是上一台 CGTN法语 的真实帧（遮罩在位）
- `v6_4k.png`：+9.5 s，CGTN法语 1080P HUD（该次已被后续按键切回，非 4K 状态）
- `load_2.png`：冷启动进 019 的加载态「019 CCTV4K超高清 / 正在切换」（没有上一台可保留）

> HLG 层在 MT5879 上抓不到图：`W/NextTVFrame: copy hdr=true transfer=7 260ms result=black`，screencap / screenrecord / PixelCopy 三路全黑。所以「4K HLG 出画后有没有黑闪」**无法用截图作证**，只能靠时序 + 人眼/拍屏。

---

## 三、结论

1. **改动 1（旧渲染器隔离）**：本轮三种 4K 冷/热启动（含连拍 6 张人为抢占 CPU）**均未再触发** `Codec report error 0x80001013` / `Decoder failed: OMX.MS.AVC.Decoder`，也没有出现 20 s 黑屏。保护分支没有被走到，属"无事件负样本"——不能宣称已被证否，只能说没有回归。
2. **改动 2（提前切 HDR）**：原来那版等于没生效（判据挂错回调 + 日志被剥）。改到 `onTracksChanged` 后，三次实测窗口都在**首帧前 0.5–1.0 s** 进入 HDR，此时上一台遮罩仍未撤。
3. **回退路径**：4K → SDR 时窗口回到 `COLOR_MODE_DEFAULT` 发生在 SDR 首帧之后 36 ms，不会清掉旧画面。

## 四、4K 10bit 能不能做到换台不闪黑

**在不动显示管线的前提下，能做到的最好状态就是现在这样：模式切换藏在遮罩下面。** 逻辑上人眼应该看不到黑闪，但这取决于 MT5879 面板「BT.709 → BT.2020/HLG」那一下是不是整屏物理熄灭：

- 只清视频层 → 我们的遮罩是 Compose 位图（独立图层），不受影响 → **看不到黑闪**
- 整屏熄灭（连 UI 层一起） → 遮罩也一起黑 → 仍会闪一下黑

这条只能由你的眼睛判定。如果还闪，剩下两条路：

1. **窗口常开 HDR**（SDR 频道也走 HDR 窗口，dataspace 全程不变）——彻底不闪，但 SDR 频道可能偏色/偏亮，需要逐台看；
2. **解码器侧 tone-map 成 SDR 输出**——dataspace 全程 BT.709，旧帧能一路顶到新首帧（4K 8bit 就是这么做到的），代价是 10bit 的高动态被压掉。
