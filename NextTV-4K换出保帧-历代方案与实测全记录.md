# NextTV 4K HLG 换出保帧 — 历代方案与实测全记录

- 记录范围：r11.1 → r19g（2026-12-03 ~ 2026-12-05）
- 本文已并入 8 份分轮报告（r11.1 / r11.3 / r12 / r13 / r14 / r16 / r18 / 起播花屏）中**与「换台保留上一画面」直接相关**的部分；来源对照见第 8 节。
- 目标：4K HLG（CCTV4K / CCTV8K，BT.2020 + HLG + 10bit）**换出**到 SDR 台时，屏幕保留上一台真实画面，
  直到新台首帧顶上，中间不出现石墨色过渡卡、不出现黑场。
- 目标未达成。当前版本 **1.4.25** 已回退到「可靠换台优先」：4K 换出仍走石墨过渡卡，但不再卡死。
- 本文只写实际实现过并上机测过的方案，以及每条方案被否的**直接证据**。未做过的方案单列在第 6 节末尾。

---

## 0. 结论先行

| # | 方案 | 版本 | 结果 |
|---|------|------|------|
| 0 | 冻结用 `pause()` 而不是 `stop()` | r11.1 / 1.4.14 | ✅ 成立，**后续所有保帧方案的地基**；但只在「Surface 里留得住帧」的路径上有效 |
| 0b | 保留位图：180 ms 淡出 → 硬切 + 48 ms 盖脏帧 + `resetVideoSize()` | r15 / 1.4.16 | ✅ 成立；修掉「双影发花」「4K→720p 头 1~3 帧几何错乱」两类被误叫成花屏的形态 |
| 1 | HDR 抓帧做遮罩（方案 A） | r16 / 1.4.16 | ❌ 电视上 HLG 层像素读不回来，遮罩恒黑（手机可读出，是误判源） |
| 2 | 双可见 surface + bringToFront | 12-02 六个 commit（3d2ac44 等） | ❌ 旧层压住新层，新 player 不画 →「每隔一台卡在旧画面」 |
| 3 | 首帧前把窗口切到 HDR 显示模式 | r18 / 1.4.18 | ⚠️ 8bit 全达标，10bit 仍闪一帧黑 |
| 4 | 离屏预解码 · ImageReader | r19 / 1.4.19 | ❌ 解码器拒绝该输出面（DECODER_INIT_FAILED） |
| 5 | 离屏预解码 · ImageReader + 自动放弃兜底 | r19b / 1.4.20 | ⚠️ 兜底生效，但 4K 与 720p 都失败，等于没保帧 |
| 6 | 离屏预解码 · SurfaceTexture | r19c / 1.4.21 | ⚠️ 720p 偶发成功，1080p/4K 仍 -22；成功时也见到石墨卡 |
| 7 | 离屏预解码 · 16×16 真实 SurfaceView | r19e / 1.4.24 | ⚠️ 单次数字换台可成功；**方向键连按必现卡在旧画面** |
| 8 | 关闭离屏预解码（当前） | r19g / 1.4.25 | ✅ 换台恢复可靠；❌ 4K 换出仍丢帧→石墨卡 |

一句话读法：**冻结留帧（方案 0）能解决「换台变黑」，解决不了「HDR 直通下 buffer 被丢」**；
后面 1~7 条全是在试图绕开「buffer 被丢」，全部在这台电视上失败。

---

## 1. 设备、源与验证手段

- 电视：TCL `192.168.9.110:5555`，`tcl_mt5879_cn`，Android 11，MT5879（4×A55），armeabi-v7a。
- 手机（历代分轮验证机）：OnePlus 3T `29d395e2`，Android 9，arm64-v8a，1920×1080@60Hz，ExoPlayer 1.9.4，渲染 SurfaceView。
- 订阅源：`http://192.168.9.115:8787/live.m3u`；网关 `192.168.9.115:1905`（9 s 窗口、5 个不同频道额度）。
- 4K 源：`/relay/ysp-cctv4k.m3u8`（`BANDWIDTH=40000000`，主清单无 CODECS/VIDEO-RANGE）。
- 关键频道编号（C 方案，只给可见台编号）：
  `001 CCTV1`、`008 CCTV7`、`017 CCTV16`、`018 CCTV17`、`019 CCTV4K`、`020 CCTV8K`、`021 CGTN`。

### 1.1 截图这条路在 4K 上是废的（后面所有误判都源于此）

| 手段 | 4K HLG 在播时（电视 MT5879） | 手机上 |
|------|--------------------------|--------|
| `adb exec-out screencap -p` | 视频区**恒黑**，HUD 正常（文件 52 KB，`w1_4k.png`） | 正常可读 |
| `screenrecord` | 同上，视频区黑 | 正常可读（本报告多数逐帧结论来自手机录屏） |
| `PixelCopy`（应用内抓 SurfaceView） | `W/NextTVFrame: copy hdr=true transfer=7 ... result=black` | `result=success`，27~82 ms |

因此：**「截图是黑」≠「屏幕是黑」**。判断 4K 保帧是否成立，电视侧只能靠用户肉眼 + 结构日志，
不能拿截图当证据。这一条必须写死在验收流程里。

### 1.2 证据分级（哪类结论在哪台机器上可证）

| 结论类型 | 手机 OnePlus 3T | 电视 TCL MT5879 |
|---|---|---|
| 保帧是否成立（SDR / 8bit / 1080p / 720p） | ✅ 截图 + 帧差可证 | ✅ 截图可证 |
| 4K HLG 换出保帧是否成立 | ⚠️ 只能证「遮罩链路」，不能证面板那一下 | ❌ 截图恒黑，只能人眼 + 日志 |
| 面板 BT.709 ↔ BT.2020/HLG 切换是否整屏熄灭 | ❌ 手机无 HDR 面板（`hasHDRDisplay=0`） | 只有人眼能判 |
| 双影 / 几何错乱 / 块状马赛克 | ✅ 逐帧可读 | ⚠️ 4K 段不可读 |

这条分级是 r16 那次误判的直接教训：手机 5 次 HLG 抓帧全 `success`、无黑帧，据此报告「已通过」，
到电视上 `result=black` —— **手机能出图，证明不了电视能出图**。

### 1.3 可用的客观证据（结构日志）

```bash
adb -s 192.168.9.110:5555 logcat -d -v time | grep -E "NextTVSwitch|NextTVFrame"
# 关键行：defer attach / defer cancelled / tracks video / tune-phase / card-state / attach visible
adb -s 192.168.9.110:5555 shell dumpsys activity com.nexttv | grep -o "coverCard[^}]*"
adb -s 192.168.9.110:5555 shell dumpsys activity com.nexttv | grep -o "playback=.*"   # 含 ct=hlg bit=10
```

> 注意：`proguard-rules.pro` 会剥掉 `Log.v/d/i`，诊断日志必须写 `Log.w`，否则 release 包里看不到。
> 这一条踩过两次（r18 第一版 `window colorMode=` 一行在电视上根本不存在，不是没生效，是看不见）。

### 1.4 换台按键的正确姿势（本轮踩过坑）

- 数字键 = `7 + 数字`（0→7，1→8，9→16）。
- **多位数必须一次连发**：`adb shell input keyevent 8 16`（=「19」）。
  逐个 `keyevent` 中间加 `sleep` 会被当成「1」然后「9」，落到 001/009，历史上多次因此测错台。

---

## 2. 方案逐条记录

### 方案 0 · r11.1「冻结用 pause() 不用 stop()」（成立，保帧的地基）

**背景**：原始实现对换台冻结调 `player.stop()`。`stop()` 释放 MediaCodec，**Surface 立刻被擦成黑**。
于是 4K 换台时：屏幕先变纯黑 → `beforeRetune` 抓到的「上一帧」也是一张全黑位图 →
`videoTransitionNeedsCard()` 判定「没有任何画面」→ 再盖上「正在切换」过渡卡。三层叠加。

修前实拍（r11 早期，长按过程中黑场 + 过渡卡 + 两层文字叠压）：`https://aka.doubaocdn.com/s/c1NvykwIo8`

**改法**：`freezeForZap()` 用 `pause()`。解码器还在、最后一帧还在 Surface 上；
同时缓冲打满后加载器不再向网关取片 —— 「留帧」与「停止取片」两个目标同时满足。

**实测（手机 OnePlus 3T，截图 + 信息栏对照）**：

| 时刻 | 画面 | 信息栏 | 证据 |
|---|---|---|---|
| 4K→8K 切出 +0.55 s | CCTV4K 山景（真实保留帧） | CCTV8K超高清 · 0 B/s | `acdPTXsZVb` |
| +3.5 s | CCTV8K 中秋晚会（真 8K 3840×2160） | CCTV8K超高清 · 11.3 MB/s | 同上 |

12 台逐台 DOWN（4 s/台）扫描：12/12 均有画面；其中 3 台在 4 s 观察窗内仍 `video=0x0`
（上游首包慢），屏幕保留的是**上一台的真实画面**，不是黑屏、不是过渡卡。

**关键区分（后来源头）**：这一条在手机上成立，是因为手机把 HLG 由系统 tone-map 成 SDR 上屏，
Surface 里躺的是 SDR 帧，`pause()` 之后 buffer 还在。
电视上 HLG 走 HDR 直通，解码器解绑 / dataspace 回切时 buffer 被丢 —— 这就是为什么
**当前 1.4.25 的 SDR / 8bit / 1080p / 720p 保帧是这条机制在撑着，而 4K HLG 换出仍然掉石墨卡**（见根因 4、6）。

**遗留（当时记为 P2）**：过渡卡基本不再触发，只剩「一张画面都没有」时的兜底（冷启动直接进 4K、跨进程恢复）。

---

### 方案 0b · 保留位图的合成方式（r15 起，「人眼叫花屏」的两类形态）

这条不属于「4K HLG 换出」，但它是**保留画面本身的显示质量**，也是后续所有「保留帧」方案的公共底座，
且历史上被反复误当成「解码花屏」报障，必须写进来。

**修前两个代码级根因**：

1. `resetVideoSize()` / `releaseLayer()` 是**从没被调用过的死代码**。
   `AspectRatioVideoLayout` 只有一个 layer，每次换台走
   `prepareLayer(hideUntilFrame=false)` → `configure(...)` → `attachPlayer(player)`，
   缓冲尺寸要等 `AndroidView.update` 里 `if (rendered) layer.setVideoSize(...)` —— 也就是**首帧之后**才钉。
   于是 4K(#19) 把 holder 钉成 3840×2160，下一台 720p 的码流先写进这块 4K 缓冲，首帧后才改回来
   → 中间 1~3 帧拉伸/裁切错位，随后自愈。人眼读作「花屏」。
2. 保留位图是 **180 ms 淡出叠加**，不是硬切：`frameOpacity.animateTo(0f, tween(180, LinearOutSlowInEasing))`，
   而位图是**全屏 Image 叠在 SurfaceView 之上** → 新画面出来后有约 180 ms 是「上一台的一帧」压在新画面上渐隐，
   人眼就是两张图重影 / 发花。

**三处修复（r15）**：

1. `AspectRatioVideoLayout.prepareLayer()` 首行 `resetVideoSize()`：换代先还尺寸，4K→720p 不再把 720p 码流写进 4K 缓冲。
2. 保留位图 `animateTo(0f)` → `frameOpacity.snapTo(0f)`，**硬切**；过渡卡 `revealOpacity` 的 140 ms 淡出未动。
3. 有保留帧时多盖 **48 ms** 再揭幕（`if (retained.bitmap != null && keepFrame) delay(48)`），
   把硬解开头约 3 帧脏输出藏在全屏不透明位图后面。代价 50 ms，且只在有保留帧时发生。

**实测（手机逐帧，10/15/30 fps 抽帧）**：12 组样本里**块状马赛克一次都没复现**，
实际存在的是上述两类形态。修复后：720p 换台过渡一帧硬切、干净（`sF3bPO4PzG`，f=3.03 s）；
4K 揭幕一帧硬切、几何满屏正确（`UW9EiJmR7f`，f=3.23 s）；
4K→1080p 回退 720p 满屏正确（`e7KbrV4XKC`，f=3.00 s）。
仍未闭环：8K→720p 过渡处 1 帧几何可疑（内容对、缩放/裁切错），随后自愈。

**遮罩时长演进**（都是同一块保留位图，只是盖多久）：
`48 ms`（r15，盖硬解脏帧）→ `120 ms`（r16，HDR 时盖面板切模式那 100~300 ms）→
`160 ms`（r18，判据从 `targetHdrTransfer>0` 换成 `targetHdrHint>0` 后收紧）。

---

### 方案 1 · r16「HDR 抓帧遮罩」（已否，但细节必须留）

**思路**：换台瞬间把可见 SurfaceView 的当前帧抓成 Bitmap，用这张位图盖住过渡期。
手机 4K→4K 实测首帧要 3.4 s（`firstFrameMs≈5000`，40 Mbps 4K 拉流本身慢），这 3.4 s 全靠这张位图撑。

**实现**：

- `RetainedVideoFrame.capture()` 新增 `hdrTransfer` / `hdrFallback`：HDR 时目标位图 `Config.RGBA_F16` + BT.2020 色彩空间，
  抓完用 `Canvas` 降到 `ARGB_8888`（GPU 色调映射）再上屏，不把 F16 直接交给 Compose。
- 色彩空间**不能**直接引用 `ColorSpace.Named.BT2020_HLG`：降级链 `BT2020_HLG → BT2020_PQ → BT2020 → EXTENDED_SRGB`，
  按名字反射取值（`Named.valueOf(name)`）。
- `PlaybackSession.previousHdrTransfer`：只在 `routeChanged` 时更新，供 `beforeRetune` 判断要不要抓 HDR 帧；
  诊断串新增 `ct=hlg|pq|sdr`、`bit=10`。
- 若上一路是 4K 但清单没有色彩信息：先按 8bit 拷，**拷成黑的自动回退成 HLG 再拷一次**（逻辑存在，本源未触发）。

**顺带修掉的 P0**：第一次装 r16 按 4K 台**进程直接崩溃**
`java.lang.NoSuchFieldError: No field BT2020_HLG of type Landroid/graphics/ColorSpace$Named`。
两层原因：`BT2020_HLG` / `BT2020_PQ` 是 **API 29 才加的枚举字段**（手机是 Android 9，`compileSdk 35` 编得过、运行期没有）；
且 `runCatching` 挡不住——**R8 把枚举常量初始化提到了 try 之外**，`NoSuchFieldError` 是 Error 不是 Exception，直接打穿主线程。

**手机实测（全部 `success`，无黑帧）**：

```
18:52:49.597  copy hdr=true  transfer=7  82ms result=success 960x540   ← CCTV4K → CCTV16（HLG→HLG）
18:54:19.292  copy hdr=true  transfer=7  33ms result=success 960x540   ← CCTV16 → 湖南卫视（离开 HDR）
18:54:54.092  copy hdr=false transfer=0  47ms result=success 960x540   ← 湖南卫视 → 苏州4K（4K SDR 走 8bit）
18:55:36.963  copy hdr=false transfer=0  32ms result=success 960x540   ← 苏州4K → CCTV4K（进 HDR，遮罩由上一台 SDR 帧提供）
18:56:00.664  copy hdr=false transfer=0  27ms result=success 960x540   ← 湖南卫视 → CCTV4K（同上）
```

帧亮度曲线（`screenrecord` 10 fps，`signalstats.YAVG`，判据：出现黑场必有一帧 `YAVG→0~20`）：
HLG→HLG 最小 79.5、HLG→SDR 最小 86.9、SDR→SDR 最小 95.3，**黑帧 0**。
画面证据：切换中 OSD 已显示目标 `015`、画面仍是上一台 CCTV4K 真实内容（`ifskCuwSL5`）；
新台首帧顶上无黑场、无重影、几何满屏（`RRNGNG2sVe`）。

**电视实测（否证）**：`copy hdr=true transfer=7 260ms result=black`；
4K 在播时 `screencap` 也是 52 KB「视频区黑 + HUD 正常」。

**结论**：MT5879 的 HDR 层不允许应用侧读回像素。方案 A 在本机不成立，已移除。
**手机上的 success 只能证明遮罩链路成立，证明不了电视面板那一下被盖住**（手机 `hasHDRDisplay=0`）。

---

### 方案 2 · 双可见 surface + bringToFront（已否，且造成回归）

**思路**：两个 SurfaceView 叠着，旧的一直显示上一帧，新的解出新台后再切 z 序。

**实现**（12-02，6 个 commit）：`59c65e6` 双 surface 保 4K 帧 → `7b0a60c` 绑定真实新 surface →
`c880000` 4K keep-frame 不空白 → `703ba1a` 挂住旧解码器做 handoff → `8e6001c` 修旧层不释放 →
`3d2ac44` 换台不再释放仍在上屏的保留层。刻意不用 `GONE`（注释写明 INVISIBLE 的 SurfaceView 不上报 surface）。

**实测**：旧层压在上面，新 player 永远不画 → **「每隔一个台就卡在上一台画面」**。
另有持续花屏伴生。这批 commit 后来整体回退。

**结论**：在 SurfaceView 体系里靠 `bringToFront()` 控制 z 序不可靠，这条路径被永久否掉。

---

### 方案 3 · r17 / r18「首帧前把窗口切到 HDR 显示模式」

**思路**：黑闪的那一帧来自「面板/窗口 dataspace 从 BT.2020+HLG 切回 BT.709」。
在首帧到达之前就切模式，让模式切换发生在遮罩下面。

**实现**：

- `PlaybackSession` 新增 `pendingHdrTransfer` + `targetHdrHint`（首帧之前就能拿到目标色域）。
- **关键修正**：原判据挂在 `onDownstreamFormatChanged`，实测这条 HLS 4K 流在首帧之前根本不会回调 HLG
  （`hdr hint` 一条都不打），等于没武装。改到 `onTracksChanged` 读视频轨 format 的 `colorInfo.colorTransfer`
  —— 这一步在解码之前就有值：

```
W/NextTVSwitch: tracks video 3840x2160 transfer=7 ch=CCTV4K超高清#19
W/NextTVSwitch: window colorMode=2 hdr=true rendered=false     ← 首帧之前
```

- `PlayerScreen`：目标 HDR → `window.colorMode = COLOR_MODE_HDR`；
  目标非 HDR 时**必须等 `engine.rendered` 才退回** `COLOR_MODE_DEFAULT`（避免退回动作把旧画面清掉）。
- `holdMs`：`350 ms` → `160 ms`（只用来盖硬解第一帧偏脏的几帧）。

**实测时序（电视，同进程单次运行）**：

| 场景 | 轨道告知 HLG | 窗口切 HDR | 首帧 | 提前量 |
|---|---|---|---|---|
| 020 CGTN法语 → 019 CCTV4K（第 1 次） | 22:55:38.700 `3840x2160 transfer=7` | 22:55:38.711 `colorMode=2 rendered=false` | 22:55:39.520（frameMs=2408） | **809 ms** |
| 020 → 019（第 2 次） | 22:55:52.557 | 22:55:52.572 | 22:55:53.537（frameMs=1433） | **965 ms** |
| 冷启动直接进 019（连拍 6 张制造 CPU 抢占） | 22:57:23.195 | 22:57:23.210 | 22:57:23.734（frameMs=1764） | **524 ms** |
| 019 → 020 回落 | `transfer=3` | 22:55:49.992 `colorMode=0 rendered=true` | 22:55:49.956 | 退默认在出画之后 **+36 ms**（符合设计，不会清掉旧画面） |

`dumpsys window windows` 确认窗口级声明已生效：`mAttrs={… colorMode=COLOR_MODE_HDR`。

**结果**：
- 4K SDR · BT.709 · 8bit：**上一台画面一直在，直到新台首帧顶上，无黑闪**（达标）。
- 4K HLG · BT.2020 · 10bit：有上一台画面 → 闪一下黑 → 出新台（**未达标**）。

**结论**：窗口侧已经做到能做的，剩下的黑来自「surface 自己丢帧」，不是窗口模式问题。
判定分叉只剩一条：MT5879 面板「BT.709 → BT.2020/HLG」那一下是**只清视频层**（遮罩是 Compose 独立图层，不受影响 → 看不到黑闪），
还是**整屏物理熄灭**（连 UI 一起 → 遮罩也黑 → 仍闪）。

**这条当时列出的两条备选路**（一直没做，也没被你否掉）：
1. **窗口常开 HDR**：SDR 频道也走 HDR 窗口，dataspace 全程不变 → 彻底不闪，但 SDR 频道可能偏色/偏亮，需逐台看。
2. **解码器侧 tone-map 成 SDR 输出**：dataspace 全程 BT.709，旧帧能一路顶到新首帧（4K 8bit 就是这么做到的），
   代价是 10bit 的高动态被压掉。

---

### 方案 4~7 · r19 系列「离屏预解码 + 首帧后接管」

**总体思路**：换台时一次都不碰可见 SurfaceView（不 attach、不 detach、不切 dataspace），
旧 4K 帧留在屏上；新 player 先解码到一块**离屏输出面**，拿到首帧后再接管可见层。

#### 4.1 r19 / 1.4.19 · ImageReader（否）

`ImageReader.newInstance(3840, 2160, PixelFormat.PRIVATE, 2)`。日志：
`defer attach gen=3 ok=true` 之后 `ERROR_CODE_DECODER_INIT_FAILED`（4K HEVC 与 720p AVC 都出现）。
**MTK 解码器不接受 ImageReader 的 PRIVATE buffer（没带 video usage）。**

#### 4.2 r19b / 1.4.20 · 加「离屏失败自动放弃推迟」（兜底成立）

`onPlayerError` 里识别 `DECODER_INIT_FAILED / DECODER_QUERY_FAILED` → `cancelDefer()` + `rearmSameSource()`，
不记失败、不跳台。日志出现 `defer cancelled: ERROR_CODE_DECODER_INIT_FAILED ch=CCTV2财经#2`，
随后在可见面上重试成功（`frameMs=1555`）。**兜底机制确认可用，但保帧没有发生。**

#### 4.3 r19c / 1.4.21 · SurfaceTexture（部分可用）

`SurfaceTexture(false)` + `setDefaultBufferSize(3840,2160)`。4K→001 出现
`defer attach gen=3 ok=true` → `tracks video 1280x720` → `tune-phase frameMs=1300`，
**没有** `defer cancelled`。但同一时段截图 `/tmp/c1.png` 仍是石墨卡「001 / CCTV1综合 / 正在切换」。
`dumpsys` 诊断：`coverCard=true`、`visible=false`。

#### 4.4 r19d / 1.4.22 · 只加诊断日志（暴露真因）

`card-state keep=… def=… prevHdr=… rendered=… cancel=… surfFrame=…` 每帧一条。关键发现：
- 4K→CGTN（1080p AVC）时 `defer cancelled: ERROR_CODE_DECODER_INIT_FAILED`，`cancel=true` 之后 `def=false`，
  石墨卡**必然**出现 —— 这张卡不是「盖住旧画面」，而是「旧画面已经没了，只能给卡」。
- 底层报错原文：

```
E/MediaCodec: nativeWindowConnect returned an error: Invalid argument (-22)
E/SurfaceUtils: Failed to connect to surface 0xb41b8408, err -22
E/BufferQueueProducer: [SurfaceView - com.nexttv/…PhoneLauncher#0] connect: already connected (cur=3 req=3)
```

#### 4.5 r19e / 1.4.23 · 换成 16×16 真实 SurfaceView（仍 -22，且发现重复绑定）

把离屏面换成真实 SurfaceView（16×16，加在大画面层下面，被旧帧遮住）。
仍然 `-22`。日志显示 `defer attach` 在**同一个 gen 上被调用了两次**（10.897 / 11.210），
第二次 `setVideoSurface` 让 ExoPlayer 把刚连上的解码器拆了重建，第二次 `nativeWindowConnect` 直接撞
`already connected`。

#### 4.6 r19f / 1.4.24 · 同 gen 去重（单次换台可用，方向键必炸）

加 `deferGen` 去重后，4K→001 出现干净的
`defer attach gen=16 ok=true size=surfaceview keepOld=true`，无 `defer cancelled`，也不再见石墨卡。

**但方向键换台 100% 复现**：下一台被 4K 保留画面永久遮住，一直不出画。
根因（用户实测 + 代码对照）：方向键连按走的是「连按重定向 / reuse」分支，
**同一个 player 实例被复用**，不会走 `detach/attach`；而该实例此刻还挂在 16×16 离屏面上，
可见层再也没有被重新挂载 → 永远停在旧帧。数字键是新建 player 的另一条分支，所以只测数字键看不出来。

#### 4.7 r19g / 1.4.25 · 关闭离屏预解码（当前版本）

`PlayerScreen.kt`：`val deferHdrHandoff=false`（代码保留，默认关闭）。
实测方向键 019 → 020 → 021：`tracks video 1920x1080 ch=CGTN#21`、`tune-phase frameMs=5496`，
画面 CGTN 正常出画（截图 1.7 MB，草场 + CGTN 台标 + 字幕齐全），不再卡死。
代价：4K 换出回到石墨过渡卡。

---

## 3. 根因归纳（六条，都有实测支撑）

1. **HLG 层不可读像素**：`screencap / screenrecord / PixelCopy` 三路全黑。
   ⇒ 任何「抓帧再画」的方案在本机不成立。
2. **MT5879 解码器只认上屏 surface**：ImageReader(PRIVATE) / SurfaceTexture / 16×16 SurfaceView
   三种离屏面都在 `nativeWindowConnect` 被拒（`-22` 或 `DECODER_INIT_FAILED`）。
   ⇒ 「新 player 先在离屏面解出首帧」这条路在本机不可靠。
3. **中途切输出面接不住**：即使离屏面偶尔连上，首帧后把同一 player 切到可见 SurfaceView，
   新 codec 拿不到画面，可见层停在最后一帧（reuse 分支尤其必现）。
   ⇒ 一旦启用离屏预解码，必须有「失败即重挂可见层」的强制兜底，否则就是卡死。
4. **SDR 能留帧、HDR 不能**：SDR 台在旧 player 释放后 buffer 仍留在 surface 上；
   HLG 台在解码器解绑 / dataspace 回切时 buffer 被丢，所以「旧画面保不住」只在 4K 出现。
5. **`stop()` 会擦黑 surface**（r11.1 已修）：任何「释放解码器」的冻结手段都会让保留帧当场消失。
   `pause()` 是唯一能同时满足「留帧」与「停止向网关取片」的手段 —— 但它只能保住**还没被丢掉的** buffer，
   保不住第 4 条那种「解码器解绑时被丢」的 buffer。
6. **手机可保帧 ≠ 电视可保帧**：手机上 HLG 被系统 tone-map 成 SDR 上屏，Surface 里是 SDR 帧；
   电视上 HLG 走 HDR 直通。同一段代码在两边结论可以完全相反 —— r16 就是栽在这里。

---

## 4. 当前版本状态（1.4.25）

- `deferHdrHandoff=false`：离屏预解码代码保留但关闭，换台可靠性优先。
- 4K HLG 换出：仍会掉石墨过渡卡（约 0.6~1.2 s），不卡死、不静默、不误跳。
- 4K SDR / 8bit、1080p、720p 换台：保帧正常（上一台画面留到首帧顶上），
  机制就是方案 0 的 `pause()` + 方案 0b 的硬切 + 48 ms 盖脏帧。
- 遮罩现值：`holdMs=160 ms`（r18 起），保留位图 `snapTo(0f)` 硬切，`prepareLayer()` 首行 `resetVideoSize()`。
- 窗口 HDR：首帧前 `colorMode=2` 已生效（提前 524~965 ms），目标非 HDR 时等 `rendered` 才退回。
- 已验证：方向键 019→020→021 出画正常；数字键直呼正常；`hop` 自动跳台逻辑未受影响。

## 5. 与保帧间接相关、但会改变观感的旁支改动（r12 / r13 / r14）

这些不是保帧方案本身，但会直接决定「保留画面能不能撑到首帧」，记在这里避免重复踩。

| 项 | 版本 | 内容 | 与保帧的关系 |
|---|---|---|---|
| 首字节判死 1.2 s → 2 s + grace | r12 | 命中严格判死后先不跳台，原地放宽到 4 s 零字节 / 12 s 无帧；超时不再记为线路确定性失效 | 连切时旧画面 + 上下台预热 + 新请求抢同一条带宽，健康频道首字节也会 >1.2 s，被误判死并**静默切到下一台**（用户按 N 落到 N+1）—— 等于把「保留画面 + 落台」的因果打断 |
| 过渡卡不渲染 `number == 0` | r12 | `UhdTuneCard` 对隐藏组直接不画号码位 | 改前 4K 换出卡上出现过「000 / CCTV2财经」 |
| 判死 2 s → 3 s，且首字节从 302 之后算 | r14 | 同源实测：网关 302 只要 5~11 ms，`curl -L` 到可解码数据 1.21 s 起，抖动到几十秒；CCTV7 曾 `firstFrameMs=41346` 被判死并跳台 | 误判死同样会打断保帧窗口；顺带把预热 `noquota` 重试 8 s → 1.5 s、落台出首帧立即唤醒一次 |
| 编号改可见台连续 1..N | r13 | 隐藏台 `number=0` 不占号 | 过渡卡号码与首页一致（001 CCTV1 / 002 CCTV2 …），不再 001/003/004 空洞 |
| 跳台链内强制 tight | r13 | 原来每台都走一遍 grace（4 s 零字节 → 12 s 无帧），5 跳要 47 s；链内改 2 s 严格判 | 同一份死源 5 跳 47 s → 29 s，冻结/保帧窗口时长直接决定体感 |
| 暂停胶囊复用原「已暂停」样式 | r11.3 | 与保帧无关（同一块胶囊常驻、高度与「继续播放」一致 112 px） | **未并入本文**，仅登记来源 |

## 6. 还没做 / 待决策的三条路

| 选项 | 内容 | 风险 |
|------|------|------|
| A | 离屏预解码 + **硬看门狗**：1.6 s 内可见层无新画面就销毁离屏面、重挂可见层、重试当前线路 | 低；失败时「一帧黑 + 一次重试延迟」，但绝不卡死 |
| B | **双 surface 重做**：新 player 一开始就绑在「新层」，全程不切 surface，靠新层先透明、首帧后盖住旧层 | 中高；当年「每隔一台卡住」的根因就是中途切 surface，逻辑上不同，但必须重跑全量压测 |
| C | 接受现状：4K 换出用石墨卡 | 无风险；观感不达标 |

另有一条一直挂着、从未表态的**第 4 路**：窗口常开 HDR（见方案 3 末尾第 1 条）。
它不属于「保帧」，是「让闪黑不发生」，理论上最彻底，代价是 SDR 频道可能偏色。

若选 A 或 B，**必测矩阵**（本轮教训）：
1) 方向键连按换出 4K（reuse 分支）；2) 长按连续换台跨 4K 段；
3) 数字键直达；4) 4K→4K、4K→8K、4K→1080p、4K→720p 四种目标分辨率；
5) 4K 换出后立刻再按返回/侧栏；6) 每个场景截图 + `NextTVSwitch` 日志双证，
且 4K 段不得用「截图为黑」当结论。

---

## 7. 本轮过程复盘（必须记住的教训）

- 上一轮我报告「已在真机验证」，实际只覆盖了**数字键**换台这一条分支；
  方向键连按的 reuse 分支没测，而它在复用 player 时正好绕过了所有 attach 逻辑，
  于是「卡在 4K 保留画面」被漏掉。**换台类改动，路径覆盖比次数重要。**
- r16 在手机上「验证通过」就报了结论，电视上直接否证。**手机能出图 ≠ 电视能出图**，
  涉及 HDR / 面板 / dataspace 的改动，必须拿到目标机器的证据才算数。
- 4K 场景不能用截图证明「有没有画面」，只能靠结构日志 + 用户肉眼。
- 同一 gen 重复 `setVideoSurface` 会让 ExoPlayer 拆解码器重建，必须去重。
- 诊断日志一律 `Log.w`，release 包才留得住（踩过两次）。

## 8. 来源报告索引（本文由这 8 份分轮报告合并而成）

| 来源报告 | 并入位置 | 并入了什么 |
|---|---|---|
| `NextTV-r11.1-修复与验证报告.md` | 方案 0 | `stop()`→`pause()` 的根因与 4K→8K 保帧实拍、12 台逐台扫描、过渡卡兜底边界 |
| `NextTV-r11.3-暂停胶囊复用原样式与验证.md` | 第 5 节 | 与保帧无关，仅登记（暂停胶囊 112 px 等高） |
| `NextTV-r12-3加2跳台与C方案编号-手机互证报告.md` | 第 5 节 | 判死 1.2→2 s + grace、过渡卡不显示 000 |
| `NextTV-r13-A′BC-手机互证报告.md` | 第 5 节 | 编号 1..N 无空洞、跳台链 tight 后 47 s→29 s |
| `NextTV-live源验证-r14诊断-手机报告.md` | 第 5 节、1.3 | 判死 3 s 且 302 后算、预热 1.5 s 重试、诊断日志 `Log.w` 教训 |
| `NextTV-r16-HDR保留画面报告.md` | 方案 1、1.2 | HDR 抓帧细节（F16→ARGB_8888、色彩空间降级链、P0 `NoSuchFieldError`）、手机 success 与电视 black 的分裂 |
| `NextTV-r18-HDR提前切模式与旧渲染器隔离-电视验证.md` | 方案 3 | `onTracksChanged` 判据修正、524~965 ms 提前量、回退 +36 ms、两条备选路 |
| `NextTV-起播花屏判别与修复-手机回归报告.md` | 方案 0b、1.2 | `resetVideoSize()` 死代码、180 ms 淡出→硬切、48 ms 盖脏帧、12 组样本无块状马赛克 |

## 9. 产物对照（本轮 APK）

| 文件 | versionName | 说明 |
|------|-------------|------|
| `NextTV-1.4.19-r19-hdrbridge.apk` | 1.4.19 | ImageReader 离屏面 |
| `NextTV-1.4.20-r19b-hdrbridge.apk` | 1.4.20 | 加离屏失败兜底 |
| `NextTV-1.4.21-r19c-texbridge.apk` | 1.4.21 | SurfaceTexture 离屏面 |
| `NextTV-1.4.22-r19d-diag.apk` | 1.4.22 | 加 card-state 诊断 |
| `NextTV-1.4.24-r19e-svbridge.apk` | **1.4.23**（文件名与实际版本不一致） | 16×16 SurfaceView 离屏面 |
| `NextTV-1.4.24-r19f-svbridge.apk` | 1.4.24 | 同 gen 去重 |
| `NextTV-1.4.25-r19g-stable.apk` | 1.4.25 | 关闭离屏预解码（当前装机） |

> 装机通道备注：`adb install -r` 会被 TCL 校验拦（`INSTALL_FAILED_VERIFICATION_FAILURE`），
> 必须走媒体中心 U 盘手动安装；装完用 `dumpsys package com.nexttv | grep versionName` 确认，
> `versionCode` 固定 12299999 无法区分版本。

## 2026-12-05 11:00–11:45 · r23b/r24 实验：4K HLG → 4K HLG 的物理边界

设备：TCL MT5879（Android 11，4×A55）。开关：`debug.nexttv.uhdhandoff`(0/1/2)、`debug.nexttv.watchdog`(ms)。

### 三条候选路径真机对照（毫秒级日志 + 屏幕连拍 + SurfaceFlinger 层 buffer）

| 模式 | 做法 | 现象 | 首帧 |
|---|---|---|---|
| 0 | 双槽 + 释放旧解码器（1.4.28/29 形状） | 解码器 start/configure/输出格式变化都正常，**30 s 零帧**，`rendered=false` | 不出画 |
| 1（默认）| 释放旧解码器 + 同一 layer 就地复用（跳过 `prepareLayer`，避免 `resetVideoSize()` 丢已排队 buffer） | 新台正常出画、石墨过渡卡被抑制；放掉旧 player 后旧 4K buffer 约 0.7 s 被逐出 | **2.17–2.59 s**，期间 ~1.5–2.2 s 黑场 |
| 2 | 不释放旧解码器，让 GRM 抢占 | `allocateBuffers` 卡 ~5.05 s，旧 `OMX.MS.AVC.Decoder` 被踢死（0x80001013），新 HEVC 也起不来 | 长时间无帧 |

### 结论
MT5879 只有**一个 UHD 硬解块 + 一块 UHD 视频面**。「保帧」要求旧解码器/旧面继续占用，「出画」要求唯一 UHD 块交给新解码器 —— 二者互斥。因此 4K HLG → 4K HLG **在本芯片上不可能既保帧又出画**；可争取的最优形态是「无石墨卡 + ~1.5–2.2 s 黑场 + 新台 ~2.2 s 顶上」。4K HLG → 1080/720 保帧（1.4.26 基线）不受影响。

### 本轮顺带修掉的两个真 bug（已在 r24 落地）
1. **看门狗强制让位不彻底**：`4K → 1080` 时 1.6 s 看门狗把 incoming 抬到 overlay，但 outgoing 层仍挂 overlay，MT5879 上两块 video 面同时要 overlay → 新台 6 s 仍纯黑。改为先 `outgoing.releaseLayer()` 再 reveal。
2. **4K 之后进 1080 的看门狗太短**：首帧实测 2.1–2.6 s，1.6 s 会先撤掉上一台 4K。改为 `上一台 HDR → 3.5 s`、`incoming 4K → 7 s`、其他 1.6 s。

### r24 回归（画面 + 日志双证）
- 019 CCTV4K → 020 CCTV8K：`frameMs=2592`，无过渡卡（截图仅 HUD），黑场后新台出画。
- 020 CCTV8K → 021 CGTN（修复点）：`dual bind → frameMs=2174 → dual reveal`，看门狗未触发，CGTN 正常出画（截图 1.8 MB 实画面），不再卡死。
- 021→022→024→025 1080 连切：`1914 / 1233 / 1013 ms`，无跳台、无卡死。
- 019 → 017 CCTV16（4K 进台）：`2505 ms`；017 → 018（4K→1080）：`1134 ms`。

---

## r26–r29（1.4.33 → 1.4.36）：普清连切频闪的根因与 4K 邻居预热的实测

### r26（1.4.33 alldual）——SDR→SDR 不再走单槽
`dualHandoff` 去掉「上一台必须是 HDR」的限制：SDR→SDR 若走单槽，必然 `prepareLayer()/resetVideoSize()`，会把承载上一台最后一帧的 Surface 掉一次 buffer，观感就是「闪一下」。改成双槽后 6 次普清换台 `dual bind/reveal`、逐帧暗帧 0、`frameMs` 825–1264 ms。

### r27（1.4.34 deepuhd）——「只预取不预解码」实验开关
`deepWarmAllowed()` 加 `debug.nexttv.deepuhd`（默认 0，仅实验）。当时测出的关键事实不是深度预热，而是**电视上的「换台预加载」被设成了「关闭」**：

| 配置（019→020，4K HLG→4K HLG） | frameMs | pullMs |
|---|---|---|
| 预加载=关闭（用户当时的状态） | 2361 / 2333 | 1797 / 1768 |
| 预加载=上下台，4K 邻居仅浅预热（默认） | **922 / 998 / 1091 / 1130** | 399–552 |
| 预加载=上下台，`deepuhd=1` 强制深预热 | 1021 / 1130 / 1091 | 457–541 |

结论：**深预热（预取分片）相对浅预热没有任何收益**（差异落在噪声内），收益全部来自「预加载开启」——路由与 playlist 提前解析，首字节从 ~250 ms 起来、pull 从 4.8 s 掉到 0.4–0.6 s。所以不必为 4K 开深预热，也就不会和当前 40 Mbps 流抢带宽。

### r28（1.4.35 revealorder）——交接不再动 Z 序
原 reveal：`incoming.setMediaOverlay(true) → revealLayer → 3 vsync → outgoing.releaseLayer() → incoming.setMediaOverlay(false)`。最后一次 Z 序回退 + `bringToFront()` 会让 SurfaceView 重新挂载 surface，丢掉刚合成的 buffer。改为「先撤旧层、再露新层」，新层已经在下面且已画好首帧；`revealLayer(skipBringToFront=true)`；`showRetained()` 不再先 `setMediaOverlay(false)`（避免每次装订两次 Z 序切换）。

### r29（1.4.36 nopflash）——保留层只选「真的有画面」的那块
连切时 `activeSlot` 指向的层可能刚 bind、还没出首帧（空 buffer）。把它当保留层 = 把石墨底露出来。新增 `painted` 标记（`prepareLayer`/`releaseLayer` 清零，`revealLayer` 置位），bind 时保留层改为「有画面的那一块」，新播放器绑到另一块。

20 连切（1.2 s 间隔，1280×720@16.4 fps，736 帧）逐帧统计：

| 版本 | 暗帧（mean<20） |
|---|---|
| r28（1.4.35） | 208 / 642（每次 2~3 帧一闪） |
| r29（1.4.36） | **0 / 736** |

### r29 最终形态（preload=上下台，4K 邻居浅预热）
- 普清 10 连切（3 s 间隔）：`frameMs` 416–755 ms，暗帧 0/845。
- 4K→1080（020→021）：`dual bind → dual reveal`，`frameMs=745`，旧 4K 保留到 reveal，无黑场。
- 4K→4K（019→020）：`frameMs=1253 / 1598`（预热命中时 0.9–1.3 s），黑场 ≈ 首帧时长；单 UHD 解码块，仍是硬边界。
- 1080→4K（022→019）：`dual bind gen=22`，`frameMs=945`，旧台保留到 reveal。

## r30–r37：从「所有分辨率都闪黑」到「单键只走一格」（2026-12-05 手机实测）

### 一、r30/r31：两类闪黑的直接成因（已闭合）
| 版本 | 改动 | 手机实测 |
|---|---|---|
| r30 gapless | reveal 时先给新层提 media-overlay 再撤旧层 | 10 连切出现唯一暗段帧 597–614（≈0.7 s）：PixelCopy 抓的带 alpha 位图叠在本来可用的旧画面上 |
| r31 noscrim | ①`priorPictureAtTune` 为真时完全不画保留位图 ②reveal 回到「先撤旧层再露新层」 | 普清 10 次/3 s = 0/1024 暗帧；20 连切/1 s = 0/784 暗帧；中途截图 HUD 已切新台、画面仍是旧台活画面 |

结论：**第 1 类「先闪黑再出保留帧」= 位图压黑；第 2 类「保留帧在新台出现前闪黑」= 撤旧层与露新层之间 1–2 帧两头都不在屏。**

### 二、r32–r34：4K↔4K 改过渡卡、位图 race、交接意图提前
- `cardTune = targetUhd && previousUhd`：这一路放弃保帧，直接盖石墨过渡卡，出画后淡出（按用户口径）。
- 位图只在 `keepFrame && !priorPictureAtTune && !cardTune` 时才画，堵掉「bind 之后 previousSurface 才异步置真」那一帧的误判。
- `keepSurfaceHandoff` 在 `tuneSerial++` **之前**判定：原来 1080→4K 时 `single bind` 早于 `release retained for →UHD` 一个状态周期，`generation == lastGeneration` 直接 early-return，双槽永远没开，单槽 `prepareLayer/resetVideoSize` 把旧帧清掉。

### 三、r35–r37：真机上「切台慢/跳台/频闪」的三个真因
1. **5xx 被当成坏台**。r34 日志：CCTV11→CCTV10→CCTV9 连续 503，跳台阶梯一路跳到 CCTV8，22 s、跳过 4 个台。同一个 URL 用 curl 单独请求立刻 200 → 503 是「并发太高的临时回执」。
   → 新增 `busy-retry`：5xx/429 原位静默重试（1.2 s、2.4 s），之后才允许跳台。
2. **预热抢观众的额度**。2 条预热 + 1 条落台 + 1 条重试就把 9 s 窗口的 5 条顶满，下一次按键直接吃 503。
   → `WARM_LIMIT 2→1`、`BACKGROUND_BUDGET 2→1`、`WARM_START_MAX_OCCUPANCY 2→1`，并新增 `setTuneInFlight`：换台在飞期间预热一律不申请额度。
3. **单键被并进上一段**。`startsNewBurst` 带 `rendered` 条件，上一跳没出画时即使停手 4–5 s 也继续累加步数，真机实测一次按键落在 +5 台（CCTV12#13 → CCTV17#18）。
   → 判据只看「距上次按键 ≥1 s」，锚点用 `current`（在 attempt() 开头就指向在飞目标），单键只走一格；<1 s 的连按仍然合并。

### 四、看门狗改成两段式（消掉「强制可见」那一段黑）
r34 之前：超时 → 撤旧层 → 把没有 buffer 的新层提上来，必然 0.3–1.0 s 纯黑。
现在：第一段只重挂新层、旧画面（含 media-overlay）原样不动；第二段（再一个 watchdogMs）仍不出画才真正让位，保证不永久卡在旧台。
watchdogMs 同步调整为 5.0 s（UHD）/3.0 s（4K 切出后）/2.4 s（普清）。

### 五、r35/r37 手机实测（OnePlus A3010，`http://192.168.9.115:8787/live.m3u`）
- r35：76 次换台，`frameMs` 中位数 **898 ms**（最小 225 ms，p90 2.4 s，大于 3 s 的只有 5 次，均为 TVB 慢源）。
- r37：CCTV1→CCTV17 共 14 次按键，**每个按键正好 +1 台，0 次跳台、0 次 503**（同一条链在 r34 上会连续 503 并跳过 4 个台）。
- 保帧双证（720P ↔ 4K HLG 双向）：
  - `+0.35 s`：HUD 已显示「湖南卫视 1/1、你好星期六」，画面仍是湖北卫视的「AI进化论」帧 → 旧画面在屏，无黑无卡。
  - `+0.4 s`（4K→720）：HUD 已显示「湖北卫视、长江剧场」，画面仍是湖南卫视 4K 足球 → 反向同样保帧。
- 录屏暗帧：1474 帧 / 9 次换台，`mean<22` 仅 3 帧且都在录制起点的转场；959 帧 / 11 次换台，`mean<22` 的 22 帧经抽帧确认是湖北卫视「虚构」黑场节目内容，不是切换黑场。
- 仍存在：CCTV15#16、CCTV16#17、CCTV4K#19 在这条源上对手机回 503（Mac `curl` 同一 m3u8 与子清单连续 5 次全 200），重试两次后仍会被跳台。下一步验证方向：换台时更早释放旧播放器的会话（保留帧在 SurfaceView 的 buffer 里，不依赖播放器在线），把「暂停的旧播放器 + 新播放器 + 预热」三路并发降到两路。
