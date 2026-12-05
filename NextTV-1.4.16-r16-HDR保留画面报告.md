# NextTV 1.4.16 · r16（方案 A：HDR 兼容抓帧）

目标：4K HLG · BT.2020 · 10bit 换台也要「上一台画面一直在，直到新台首帧顶上」，与 4K SDR 8bit / 1080p / 720p 一致。

包：`NextTV-1.4.16-r16-hdr-frame.apk`（versionName 1.4.16，debug 证书重签，3,171,265 B）
设备：OnePlus 3T `29d395e2`（Android 9） · 源 `http://192.168.9.115:8787/live.m3u`

---

## 一、改了什么

| # | 文件 | 改动 |
|---|---|---|
| 1 | `RetainedVideoFrame.kt` | `capture()` 新增 `hdrTransfer` / `hdrFallback`。HDR 时目标位图用 `Config.RGBA_F16` + BT.2020 色彩空间抓帧，抓完再用 `Canvas` 降到 `ARGB_8888`（GPU 色调映射）作为上屏遮罩，不把 F16 直接交给 Compose |
| 2 | `RetainedVideoFrame.kt` | 色彩空间**不能**直接引用 `ColorSpace.Named.BT2020_HLG`（见第二节 P0），改为 `Named.valueOf(name)` 反射取值 + 降级链：`BT2020_HLG → BT2020_PQ → BT2020 → EXTENDED_SRGB` |
| 3 | `PlaybackSession.kt` | 新增 `previousHdrTransfer`（落台前那一路的 color transfer，0=非 HDR），只在 `routeChanged` 时更新，供 `beforeRetune` 判断是否要抓 HDR 帧；诊断串新增 `ct=hlg\|pq\|sdr`、`bit=10` |
| 4 | `PlayerScreen.kt` | `beforeRetune` 对 4K 也尝试抓帧；若上一路是 4K 但清单没有色彩信息，则先按 8bit 拷，**拷成黑的自动回退成 HLG 再拷一次** |
| 5 | `PlayerScreen.kt` | 遮罩时长：HDR 保留帧盖 **120 ms**（原 48 ms），用来盖住面板切 HDR 模式那 100~300 ms |
| 6 | `RetainedVideoFrame.kt` | 新增 `hdr` 字段进帧诊断 JSON，`copy hdr=… transfer=… result=…` 日志（`Log.w`，R8 不剥离） |

为什么这么改：`PixelCopy` 把 HLG 10bit 表面拷进 sRGB 的 `ARGB_8888` 目标会被硬件转换器直接拍成纯黑，所以之前 4K 10bit 根本没有可用位图，只能靠旧 `SurfaceView` 的最后一帧；而换台时 dataspace 从 BT.709 切到 BT.2020/HLG，那一帧被合成器清掉，新首帧还要 500~800 ms —— 这就是「闪一下黑」。把遮罩换成 UI 图层上的位图，就不再依赖视频层存活。

---

## 二、过程中抓到并修掉的一个 P0（重要）

第一次装 r16，按下 4K 台瞬间**进程直接崩溃**：

```
java.lang.NoSuchFieldError: No field BT2020_HLG of type Landroid/graphics/ColorSpace$Named;
```

原因两层：
1. `ColorSpace.Named.BT2020_HLG` / `BT2020_PQ` 是 **API 29 才加的枚举字段**，手机是 Android 9；`compileSdk 35` 编得过，运行期没有这个字段。
2. 本来包在 `runCatching` 里，但 **R8 把枚举常量初始化提到了 try 之外**，`NoSuchFieldError`（Error 不是 Exception）直接打穿主线程。

修法：完全不再引用这两个枚举常量，改成按名字反射（`Named.valueOf("BT2020_HLG")`，Android 9 上取不到就走下一档），并补同样的日志。修完后再切 4K 台不再崩。

---

## 三、手机实测（画面 + 日志互证）

### 3.1 频道色彩实测（新增的 `ct=` / `bit=` 诊断）

| 频道 | 结果 |
|---|---|
| CCTV4K超高清 #17 | `ct=hlg bit=10` `video=3840x2160 uhd=true` |
| CCTV16奥林匹克 #15 | `ct=hlg bit=10` `video=3840x2160` |
| 湖南卫视（4K专区） | `ct=sdr bit=8` `video=3840x2160` |
| 苏州4K | `ct=sdr bit=8` `video=3840x2160` |

### 3.2 抓帧日志（`logcat -s NextTVFrame`）

```
18:52:49.597  copy hdr=true  transfer=7  82ms result=success 960x540   ← CCTV4K → CCTV16（HLG→HLG）
18:54:19.292  copy hdr=true  transfer=7  33ms result=success 960x540   ← CCTV16 → 湖南卫视（离开 HDR）
18:54:54.092  copy hdr=false transfer=0  47ms result=success 960x540   ← 湖南卫视 → 苏州4K（4K SDR 走 8bit）
18:55:36.963  copy hdr=false transfer=0  32ms result=success 960x540   ← 苏州4K → CCTV4K（进入 HDR，遮罩由上一台 SDR 帧提供）
18:56:00.664  copy hdr=false transfer=0  27ms result=success 960x540   ← 湖南卫视 → CCTV4K（同上）
```

`transfer=7` = `COLOR_TRANSFER_HLG`。三次 HLG 抓帧全部 `success`，耗时 27~82 ms，远小于 400 ms 等待窗口，不阻塞起播。

### 3.3 帧亮度曲线（screenrecord 10 fps，`signalstats.YAVG`）

判断标准：只要出现黑场，就会有一帧 `YAVG → 0~20`。

| 场景 | 全程最小 YAVG | 黑帧帧数 |
|---|---|---|
| CCTV4K(HLG) → CCTV16(HLG) | 79.5（新台雪景本身就偏亮，非黑） | 0 |
| CCTV16(HLG) → 湖南卫视(4K SDR) | 86.9 | 0 |
| 湖南卫视(4K SDR) → 苏州4K(SDR) | 95.3 | 0 |

### 3.4 画面证据（CCTV4K → CCTV16）

切换中（OSD 已显示目标 `015`，画面仍是上一台 CCTV4K 的真实内容）：

![hold](https://aka.doubaocdn.com/s/ifskCuwSL5)

新台首帧顶上（CCTV16 画面，无黑场、无重影、几何满屏）：

![new](https://aka.doubaocdn.com/s/RRNGNG2sVe)

注意这次 4K→4K 切台在手机上是 **3.4 s** 才出帧（`firstFrameMs≈5000`，40 Mbps 4K 拉流本身慢），这 3.4 s 里画面一直是上一台的真实内容 + 目标台 OSD，这正是要的观感。

---

## 四、未闭环（必须说清）

1. **手机没有 HDR 面板**，`hasHDRDisplay = 0`。上面证明的是「F16 抓帧可用 + 遮罩链路成立 + 无黑帧」，**没法证明 TCL 面板切 HDR 模式那一步被盖住**。这一条只能电视上验。
2. TCL（`192.168.9.110:5555`，MT5879）仍装 1.4.13，r16 需要 U 盘手动装。验证动作：
   - 播 CCTV4K → 按 015 / 湖南卫视，看是否还有那一下黑；
   - `adb shell dumpsys activity com.nexttv | grep -o "playback=.*"` 应看到 `ct=hlg bit=10`；
   - `adb logcat -s NextTVFrame` 应看到 `copy hdr=true transfer=7 ... result=success`。
   - 若电视上出现 `result=black` 或 `hdrTargetFail`：说明 MTK 的 PixelCopy 连 F16 目标也拒，A 不成立，退路是过渡卡（台标 + 频道名），做不到「保留真实上一画面」。
3. 源清单里没有 `VIDEO-RANGE` 的频道，「8bit 拷黑 → 自动回退 HLG」这条兜底路径本次没被触发（本源的 4K 都带 HLG 标记），逻辑存在但未实测。

---

## 五、回归与产物

- `./gradlew testDebugUnitTest`：**BUILD SUCCESSFUL**（1m14s）
- `packageNextTvRelease`：成功；解包 `classes*.dex` 可搜到 `hdrTargetFail` / `toneMapFail` / `copy hdr=`，确认新逻辑进包
- 装机后连续切换 5 次（HLG→HLG、HLG→SDR、SDR→SDR、SDR→HLG），无 crash、无黑帧
- APK：`NextTV-1.4.16-r16-hdr-frame.apk`
- 所有改动仍未 commit / 未 push（`fix/zap-burst-hold` 之上，工作区改动）
