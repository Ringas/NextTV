# NextTV r13（1.4.16）A′ + B + C 落地与手机互证

设备：OnePlus 3T `29d395e2`（Android 9，1920×1080）
包：`NextTV-1.4.16-r13-debug.apk`（debug 重签，覆盖安装）
单测：**446 项全绿**（新增 4 条，见下）
崩溃：`logcat -b crash` 中 `com.nexttv` **0 条**

---

## 一、这一版到底改了什么

### A′｜让预热抢在判死之前，并让跳台直接吃预热

| 改动 | 位置 | 原来 | 现在 |
|---|---|---|---|
| 落台后预热静默 | `GatewayQuota.WARM_QUIET_AFTER_TUNE_MILLIS` | 2.5 s | **0.4 s** |
| 跳台候选排序 | `PlaybackSession.nextFailoverTarget` | 只排除“确认死”的台 | **预热就绪的台排第一** |
| 跳台线路选择 | `PlaybackSession.beginFailover` | 只按 `preferredRoute` | **优先用已预热那条线路**（同 key，0 新增额度） |
| 手动换台取预热 | `attemptPrepared` | 只按本次 route 取 | route 不匹配时回退取**同频道已预热线路** |

关键点：`warm` 与 `hop` 用的是同一个 key（`channel.id`），`reserveWarm` / `hopWait` / `reserveForeground` 都对同 key 直接返回 0。所以「跳到一个已经预热过的台」**不占新额度**，还能直接 `take` 到预加载源。

### B｜跳台期间硬关预热与快检

`GatewayQuota.setFailoverActive(true/false)`：`reserveWarm` / `reserveBackground` 在跳台期间**直接返回 false**（不是减半）。
目的不是省额度，是**防止续命**——跳台在等窗口滑动时如果又插一条预热进来，4 s 的等待会变成 9 s。
清理点：首帧、放弃跳台、用户按键、退到后台、release。

### C｜启动快扫不再抢第一次落台的额度

- `RouteHealthProbe.STARTUP_DELAY_MS`：3 s → **10 s**
- 快扫额外要求 `GatewayQuota.windowQuiet()`（窗口里一条都没有才允许开始）

### 附带修掉的一个体感问题

跳台链里每一台原本都会走一遍「先放宽」的 grace（4 s 零字节 → 12 s 无帧），导致每跳 ~9.5 s，5 跳要 47 s。
现在 `escalated = failoverHops > 0` 且链内强制 `tight=true`：**只有用户亲手落的第一台值得多等一轮**，跳台链里的后续台按 2 s 严格判死。

### 编号

`ChannelPresentationPolicy.build()`：隐藏台 `number=0`，正常台**按可见列表连续编 1..N**（不再出现 001 / 003 / 004 的空洞）。

---

## 二、手机实测（画面 + 诊断串 + 日志，三重互证）

### 1. 编号连续，隐藏台不再占位

首页 `001 CCTV1综合 / 002 CCTV2财经 / 003 CCTV3综艺`，`共 58 个频道`。

> 截图 `r13-01-home.png`

### 2. 冷启动不再和第一次落台抢额度

进播放页瞬间的诊断串：

```
channel=CCTV1综合#1 ... gate=gate=1/5 fg=1 warm=0 bg=0
```

改前同一时刻是 `fg=0 bg=2`（启动快扫 3 s 就发了两条）。现在窗口里只有用户自己那一条。

### 3. 跳台链：3 快跳 + 2 巡航跑满，全程 `wait=0`

```
16:25:40 hop#1 FAST CCTV1综合#1      -> CCTV4中文国际#2  wait=0ms reason=等待首帧或缓冲超时（上游 4 秒无数据）
16:25:47 hop#2 FAST CCTV4中文国际#2  -> CCTV5体育#3      wait=0ms reason=线路无响应（2 秒无首字节）
16:25:52 hop#3 FAST CCTV5体育#3      -> CCTV5+体育赛事#4 wait=0ms reason=线路无响应（2 秒无首字节）
16:25:58 hop#4 CRUISE CCTV5+体育赛事#4 -> CCTV6电影#5    wait=0ms reason=线路无响应（2 秒无首字节）
16:26:03 hop#5 CRUISE CCTV6电影#5    -> CCTV7国防军事#6  wait=0ms reason=线路无响应（2 秒无首字节）
16:26:09 failover-giveup hops=5 tried=5 fused=true
```

- 5 跳**全部 `wait=0`**，没有一次因为额度而排队。
- 3 次 FAST → 第 3 跳后进入 WAIT → 停手 2.5 s 后转 CRUISE，与设计一致。
- 全程诊断串 `fo=1 warm=0 bg=0`：**B 生效**，跳台期间预热/快检一条都没发。
- 全程 `gate` 最多 2/5，从未撞到上限。

### 4. HUD 跟着跳台连续变化、不消失

- hop#2 落点 `004 CCTV5+体育赛事`，台标、节目名「实况录像-2026年世界举重锦标赛 5」、右下时钟 `16:28` 同时在位。
  > 截图 `r13-02-hop4.png`
- hop#5 时信息栏显示 `006 CCTV7国防军事` + 节目名「潜行者29/37」+ 副标题 **「正在寻找可用频道 5/5」**，号码与首页列表完全对应。
  > 截图 `r13-03-hop5.png`

### 5. 阶梯耗时：47 s → 29 s

同一份死源、同样的 5 跳：

| | 第 1 跳 → giveup |
|---|---|
| 改前（每台都放宽） | 16:19:56 → 16:20:43，**47 s** |
| 改后（链内 2 s 严格判） | 16:25:40 → 16:26:09，**29 s** |

### 6. 普通换台没有被拖慢

CDN 短暂恢复期间抓到的正常换台：

```
firstFrameMs=816  (gate=2/5)
firstFrameMs=591  (gate=2/5)
```

与 r12 的 0.4–1.0 s 同一档，**没有因为预热提前、跳台闸门而变慢**。

---

## 三、没能验证的一项（如实说明）

**「跳到已预热台 → 命中 → gate 不增、起播 0.4 s」这一条今天拿不到正样本。**

原因不是代码，是上游：本次测试期间该订阅 6 台里 4 台不可播（Mac 直连也 403/超时），
邻居预热必然失败，`hits=0 / readyHits=0 / misses=24`，构造不出“命中”。
机制层面已由单测覆盖（同 key 复用、跳台期间硬关、预热 1 s 内可发），
但**端到端命中样本要等上游稳定后再补一次**：落台 → 4 s 后 `readyIds` 非空 → 按下一台 → 期望 `hits=1` 且 `gate` 不增。

---

## 四、新增单测

| 用例 | 断言 |
|---|---|
| `warmStartsInsideTheFirstSecond` | 落台 1 s 内预热必须能发出（抢在 2 s 判死前） |
| `failoverBlocksWarmAndBackgroundCompletely` | 跳台期间 warm/bg 全拒，前台与跳台不受影响 |
| `windowIsQuietOnlyWhenNothingIsHeld` | 启动快扫的前置条件 |
| `hiddenChannelsAreRenumberedWithoutGaps` | 隐藏台为 0，可见台连续 1..N |

---

## 五、结论

- A′ / B / C 三项均已落地并有手机证据；跳台链 5 跳全部即时（`wait=0`），HUD 全程跟随，普通换台 591–816 ms 无回退。
- 唯一未闭环的是“预热命中”的正样本，受上游可用性限制，需补测一次。
- 改动仍未 commit / 未 push。
