# NextTV 4K HLG 换出保帧 — 历代方案与实测全记录

- 记录范围：r11 → r19g（2026-11-28 ~ 2026-12-05）
- 目标：4K HLG（CCTV4K / CCTV8K，BT.2020 + HLG + 10bit）**换出**到 SDR 台时，屏幕保留上一台真实画面，
  直到新台首帧顶上，中间不出现石墨色过渡卡、不出现黑场。
- 目标未达成。当前版本 **1.4.25** 已回退到「可靠换台优先」：4K 换出仍走石墨过渡卡，但不再卡死。
- 本文只写实际实现过并上机测过的方案，以及每条方案被否的**直接证据**。未做过的方案单列在末尾。

---

## 0. 结论先行

| # | 方案 | 版本 | 结果 |
|---|------|------|------|
| 1 | HDR 抓帧做遮罩（方案 A） | r16 / 1.4.16 | ❌ HLG 层像素读不回来，遮罩恒黑 |
| 2 | 双可见 surface + bringToFront | 12-02 六个 commit（3d2ac44 等） | ❌ 旧层压住新层，新 player 不画 →「每隔一台卡在旧画面」 |
| 3 | 首帧前把窗口切到 HDR 显示模式 | r18 / 1.4.18 | ⚠️ 8bit 全达标，10bit 仍闪一帧黑 |
| 4 | 离屏预解码 · ImageReader | r19 / 1.4.19 | ❌ 解码器拒绝该输出面（DECODER_INIT_FAILED） |
| 5 | 离屏预解码 · ImageReader + 自动放弃兜底 | r19b / 1.4.20 | ⚠️ 兜底生效，但 4K 与 720p 都失败，等于没保帧 |
| 6 | 离屏预解码 · SurfaceTexture | r19c / 1.4.21 | ⚠️ 720p 偶发成功，1080p/4K 仍 -22；成功时也见到石墨卡 |
| 7 | 离屏预解码 · 16×16 真实 SurfaceView | r19e / 1.4.24 | ⚠️ 单次数字换台可成功；**方向键连按必现卡在旧画面** |
| 8 | 关闭离屏预解码（当前） | r19g / 1.4.25 | ✅ 换台恢复可靠；❌ 4K 换出仍丢帧→石墨卡 |

---

## 1. 设备、源与验证手段

- 电视：TCL `192.168.9.110:5555`，`tcl_mt5879_cn`，Android 11，MT5879（4×A55），armeabi-v7a。
- 订阅源：`http://192.168.9.115:8787/live.m3u`；网关 `192.168.9.115:1905`（9 s 窗口、5 个不同频道额度）。
- 4K 源：`/relay/ysp-cctv4k.m3u8`（`BANDWIDTH=40000000`，主清单无 CODECS/VIDEO-RANGE）。
- 关键频道编号（C 方案，只给可见台编号）：
  `001 CCTV1`、`008 CCTV7`、`017 CCTV16`、`018 CCTV17`、`019 CCTV4K`、`020 CCTV8K`、`021 CGTN`。

### 1.1 截图这条路在 4K 上是废的（后面所有误判都源于此）

| 手段 | 4K HLG 在播时结果 |
|------|------------------|
| `adb exec-out screencap -p` | 视频区**恒黑**，HUD 正常（文件 52 KB，`w1_4k.png`） |
| `screenrecord` | 同上，视频区黑 |
| `PixelCopy`（应用内抓 SurfaceView） | `W/NextTVFrame: copy hdr=true transfer=7 ... result=black` |

因此：**「截图是黑」≠「屏幕是黑」**。判断 4K 保帧是否成立，只能靠用户肉眼 + 结构日志，
不能拿截图当证据。这一条必须写死在验收流程里。

### 1.2 可用的客观证据（结构日志）

```bash
adb -s 192.168.9.110:5555 logcat -d -v time | grep -E "NextTVSwitch|NextTVFrame"
# 关键行：defer attach / defer cancelled / tracks video / tune-phase / card-state / attach visible
adb -s 192.168.9.110:5555 shell dumpsys activity com.nexttv | grep -o "coverCard[^}]*"
```

> 注意：`proguard-rules.pro` 会剥掉 `Log.v/d/i`，诊断日志必须写 `Log.w`，否则 release 包里看不到。

### 1.3 换台按键的正确姿势（本轮踩过坑）

- 数字键 = `7 + 数字`（0→7，1→8，9→16）。
- **多位数必须一次连发**：`adb shell input keyevent 8 16`（=「19」）。
  逐个 `keyevent` 中间加 `sleep` 会被当成「1」然后「9」，落到 001/009，历史上多次因此测错台。

---

## 2. 方案逐条记录

### 方案 1 · r16「HDR 抓帧遮罩」（已否）

**思路**：换台瞬间把可见 SurfaceView 的当前帧抓成 Bitmap，用这张位图盖住过渡期。

**实现**：`RetainedVideoFrame` + `PixelCopy`，HDR 走 `PixelCopy.request` 的 HDR 分支；
顺带修掉 `NoSuchFieldError BT2020_HLG`（P0）。

**实测**：`copy hdr=true transfer=7 ... result=black`，抓到的位图全黑；
4K 在播时 `screencap` 也是 52 KB「视频区黑 + HUD 正常」。
手机端（SDR 渲染路径）该方案能出图，所以当时在手机上「验证通过」，到电视上失效。

**结论**：MT5879 的 HDR 层不允许应用侧读回像素。方案 A 在本机不成立，已移除。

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

**思路**：黑闪的一帧来自「面板/窗口 dataspace 从 BT.2020+HLG 切回 BT.709」。
在首帧到达之前就切模式，让模式切换发生在遮罩下面。

**实现**：`onDownstreamFormatChanged` 里读 `colorInfo.colorTransfer`，提前写 `pendingHdrTransfer`，
窗口提前 `colorMode=2`；r18 追加「旧渲染器拆解噪声不计入失败」与「落台前切 HDR」。

**实测**（r18b 时序）：窗口切 HDR 比首帧早 500~965 ms，确实生效。
- 4K SDR · BT.709 · 8bit：**上一台画面一直在，直到新台首帧顶上，无黑闪**（达标）。
- 4K HLG · BT.2020 · 10bit：有上一台画面 → 闪一下黑 → 出新台（**未达标**）。

**结论**：窗口侧已经做到能做的，剩下的黑来自「surface 自己丢帧」，不是窗口模式问题。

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

## 3. 根因归纳（四条，都有实测支撑）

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

---

## 4. 当前版本状态（1.4.25）

- `deferHdrHandoff=false`：离屏预解码代码保留但关闭，换台可靠性优先。
- 4K HLG 换出：仍会掉石墨过渡卡（约 0.6~1.2 s），不卡死、不静默、不误跳。
- 8bit / 1080p / 720p 换台：保帧正常（上一台画面留到首帧顶上）。
- 已验证：方向键 019→020→021 出画正常；数字键直呼正常；`hop` 自动跳台逻辑未受影响。

## 5. 还没做 / 待决策的三条路

| 选项 | 内容 | 风险 |
|------|------|------|
| A | 离屏预解码 + **硬看门狗**：1.6 s 内可见层无新画面就销毁离屏面、重挂可见层、重试当前线路 | 低；失败时「一帧黑 + 一次重试延迟」，但绝不卡死 |
| B | **双 surface 重做**：新 player 一开始就绑在「新层」，全程不切 surface，靠新层先透明、首帧后盖住旧层 | 中高；当年「每隔一台卡住」的根因就是中途切 surface，逻辑上不同，但必须重跑全量压测 |
| C | 接受现状：4K 换出用石墨卡 | 无风险；观感不达标 |

若选 A 或 B，**必测矩阵**（本轮教训）：
1) 方向键连按换出 4K（reuse 分支）；2) 长按连续换台跨 4K 段；
3) 数字键直达；4) 4K→4K、4K→8K、4K→1080p、4K→720p 四种目标分辨率；
5) 4K 换出后立刻再按返回/侧栏；6) 每个场景截图 + `NextTVSwitch` 日志双证，
且 4K 段不得用「截图为黑」当结论。

---

## 6. 本轮过程复盘（必须记住的教训）

- 上一轮我报告「已在真机验证」，实际只覆盖了**数字键**换台这一条分支；
  方向键连按的 reuse 分支没测，而它在复用 player 时正好绕过了所有 attach 逻辑，
  于是「卡在 4K 保留画面」被漏掉。**换台类改动，路径覆盖比次数重要。**
- 4K 场景不能用截图证明「有没有画面」，只能靠结构日志 + 用户肉眼。
- 同一 gen 重复 `setVideoSurface` 会让 ExoPlayer 拆解码器重建，必须去重。
- 诊断日志一律 `Log.w`，release 包才留得住。

## 7. 产物对照（本轮 APK）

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
