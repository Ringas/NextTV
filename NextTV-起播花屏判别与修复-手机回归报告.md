# NextTV 起播花屏：判别实验 → 根因 → 修复 → 手机回归

- 版本：1.4.16（r15 诊断包，versionCode 12199999）
- 设备：OnePlus 3T（`29d395e2`，arm64-v8a，Android 9，1920×1080@60Hz，ExoPlayer 1.9.4，渲染 SurfaceView）
- 源：`http://192.168.9.115:8787/live.m3u`（网关 `192.168.9.115:1905`）
- 方法：设备端 `screenrecord` 录屏 + Mac 侧抽帧（10/15/30 fps）+ 诊断串 + logcat，按时间戳三点对齐

---

## 一、判别实验：先分清「是不是真的块状花屏」

A 组 = 关「换台保留画面」，B 组 = 打分辨率路径最危险的点。共 12 组样本（5 次 HD 换台、3 次 HD、1 次 4K 单切、1 次 4K 连切、1 次 8K→720p，外加复测）。

| 样本 | 场景 | 结果 |
|---|---|---|
| A1–A5 | 720/1080 换台，保留画面关 | 5/5 无块状花屏；但旧 player 未释放，Surface 最后一帧不动（A 组没真正隔离「双播放器叠加」） |
| B1–B3 | 720p 换台，保留画面开 | 过渡处一帧硬切，干净 |
| K1 | CCTV4K(#19) 单切 | 首帧 5231 ms，期间保留帧在屏，接上时是硬切 |
| K2 | 017→019→020 连切 | 无块状花屏 |
| K3 | 8K→720p（020→009） | 过渡处 1 帧几何可疑（内容对、缩放/裁切错） |
| T1–T3 | 1080 / 4K / 4K→1080 | 见第三节 |

**结论：在这台手机 + 这条源上，块状/马赛克式花屏 12 组样本一次都没复现。**
真正稳定复现的是两类形态问题，人眼都容易叫成「花屏」：

1. **旧的整帧画面压在新画面之上淡出** → 双影/发花 180 ms；
2. **4K→低分辨率的头 1–3 帧几何错乱**（写进 4K 缓冲的 720p 码流）→ 拉伸/裁切错位，随后自愈。

![A 组换台逐帧](https://aka.doubaocdn.com/s/NoVjzW3JFa)
![720p 换台硬切](https://aka.doubaocdn.com/s/sF3bPO4PzG)

---

## 二、改前的两条代码级根因

### 根因 1：`resetVideoSize()` / `releaseLayer()` 是从没被调用过的死代码
`AspectRatioVideoLayout` 只有一个 layer，每次换台走
`prepareLayer(hideUntilFrame=false)` → `configure(...)` → `attachPlayer(player)`，
缓冲尺寸要等 `AndroidView.update` 里 `if (rendered) layer.setVideoSize(...)` —— 也就是**首帧之后**才钉。
于是 4K(#19) 把 holder 钉成 3840×2160 后，下一台 720p 的码流先写进这块 4K 缓冲，首帧之后才改回来 → 中间 1–3 帧就是「起播花屏/几何错位，随后自愈」。
该函数原本就是为这个场景写的，注释也写着 must reset before attach。

### 根因 2：保留位图是 180 ms 淡出叠加，不是硬切
`PlayerScreen` 的 `LaunchedEffect(engine.tuneSerial, engine.rendered, keepFrame, reduceMotion)` 在首帧后 `withFrameNanos{}` 两次，然后 `frameOpacity.animateTo(0f, tween(180, LinearOutSlowInEasing))`，而保留位图是**全屏 Image 叠在 SurfaceView 之上**。
新画面出来后有约 180 ms 是「上一台的一帧」压在新画面之上渐隐 —— 人眼就是两张图重影/发花。

---

## 三、本轮落地的 3 处修复（均在 r15）

1. `AspectRatioVideoLayout.prepareLayer()` 首行新增 `resetVideoSize()`：换代先还尺寸，4K→720p 不再把 720p 码流写进 4K 缓冲。
2. `PlayerScreen`：保留位图由 180 ms `animateTo(0f)` 改为 `frameOpacity.snapTo(0f)` 硬切，重影来源消失（过渡卡 `revealOpacity` 仍是 140 ms 淡出，未动）。
3. `PlayerScreen`：有保留帧时多盖 48 ms 再揭幕（`if (retained.bitmap != null && keepFrame) delay(48)`），把硬解开头约 3 帧脏输出藏在全屏不透明位图后面；代价 50 ms，且只在有保留帧时发生。

上一轮遗留（本轮确认已在包里）：`GatewayQuota.WARM_START_MAX_OCCUPANCY=2`、`WARM_RETRY_DELAY_MILLIS=1_500L`、`PlaybackPreloader.WarmOutcome` + noquota 1.5 s 重试。

构建：`./gradlew testDebugUnitTest packageNextTvRelease` → BUILD SUCCESSFUL；debug 证书重签后装 `29d395e2`，`versionName=1.4.16`。

---

## 四、回归（画面 + 日志互证）

测试节奏受网关限速约束（9 s 窗口只放行 5 个不同频道；打满会进入「暂停解析」冷却约 75 s），所以按「一轮 ≤3 跳、每跳 ≥10 s」跑。

| # | 落台 | 诊断串关键字段 | 逐帧结论 |
|---|---|---|---|
| T1 | CCTV15音乐#16 | `1920x1080 firstFrameMs=554 fbMs=36` | 过渡干净，无重影 |
| T2 | CCTV16奥林匹克#17 | `3840x2160 ff=831 fb=41` | 3.23 s 一帧硬切、无重影、几何满屏正确 |
| T3 | CCTV17农业农村#18 | `1920x1080 ff=663 fb=58` | 3.00 s 一帧硬切、720p 满屏正确（**4K→1080p 缓冲回退场景通过**） |

![4K 首帧揭幕](https://aka.doubaocdn.com/s/UW9EiJmR7f)
![4K→1080p 回退](https://aka.doubaocdn.com/s/e7KbrV4XKC)

限速触发时的样子（`failures=CCTV8电视剧[1] FIRST_FRAME_NO_DATA | CCTV9纪录[1] FIRST_BYTE_DEAD`、`video=0x0`、`firstFrameMs=0`）已确认是网关侧限速，不是本轮回归；等 75 s 后单跳立即恢复。回归时一旦看到这两个 failure 就停手冷却，不再当代码问题排查。

---

## 五、顺带查清：广东卫视回放为什么播不了

设备端事实：广东卫视节目单里**没有任何「回放」标记**，过往节目只有时间 + 标题（对比 CCTV3 同一面板：16:57 综艺喜乐汇 有「回放」标记）。

![CCTV3 有回放入口](https://aka.doubaocdn.com/s/0OEDhiHM9a)
![广东卫视 无回放入口](https://aka.doubaocdn.com/s/QXh0afY62K)

源侧 curl 实证（广播地址 `192.168.9.115:1905`）：

1. 源里广东卫视两条线路都是 `catchup="none"`：
   - `relay/ysp-gdws.m3u8`（1920×1080，17.80 MB/s）
   - `proxy/gdtv-43.m3u8`（1280×720，2.12 MB/s）
   `catchup="none"` → App 侧 `supportsReplay=false` → 不出回放入口，这是正确行为，不是丢功能。
2. 硬凑一个回放地址，1080p 线路也是坏的：
   `GET /relay/ysp-gdws.m3u8?playbackbegin=20261204180000&playbackend=20261204183000`
   → **HTTP 200，body 是纯文本**：`广东卫视链接请求失败：主、备用 CDN 均不可用（清单 HTTP 403），30 秒内暂停向官方请求`
   （HTTP 200 + 非播放列表，是「卡住/格式有误」这类现象的典型来源）
3. 720p 线路则忽略 timeshift 参数，直接返回直播清单 → 就算播起来也是直播，不是回放。
4. 同一时刻广东卫视**直播**也 403 冷却：`广东卫视链接请求失败：官方 CDN 刚回 403（疑似限流），冷却中，20 秒后再向官方请求`。

结论：**广东卫视回放不可用是源/网关侧的能力与故障（catchup=none + 回放清单 403），不是 r15 的回归，App 端已经没有可修的位置。**
要恢复，只有两条路：让网关给广东卫视下发 `catchup="append"`/`default` 且回放清单能取到；或换一条带 catchup 的广东卫视线路。

（本轮回放路径的点击回归没跑完：节目单焦点每次都自动落在「正在直播」那条上，`NextTVWarm tune … replay=false` 可证 —— 点中的是直播条目，不是回放条目。回放失败时的行为在代码里是明确的：先在本台其余线路重试，全部失败给「回放暂不可用，可在快捷菜单中返回直播」，不会静默停在黑屏。）

---

## 六、仍未闭环

1. **块状花屏的真实设备证据还没拿到**：本机 + 本源复现不出来。若你在电视（TCL MT5879，仍装 1.4.13）上见到的是马赛克块，需要在电视上装 r15 再取一次证 —— 那条路径（qcom HEVC / MT5879 首帧脏输出）目前只有 48 ms 遮罩这一层缓解，且 4K 无保留位图时不生效。
2. 全部改动未 commit / 未 push；`v1.4.16` tag 未建。
3. 电视 `192.168.9.110:5555` 仍是 1.4.13，r10–r15 都未装。
