# NextTV r12（1.4.15）自动跳台 3+2 与频道编号 C 方案 —— 手机互证报告

- 设备：OnePlus 3T（`29d395e2`，Android 9，arm64-v8a，IP 192.168.9.118）
- 包：`NextTV-1.4.15-r12-debug.apk`（3,171,265 B，debug 重签，已覆盖安装）
- 单测：**442 项全绿**（`testDebugUnitTest`），`adb logcat -b crash` 中 `com.nexttv` **0 条**
- 证据方式：截图 + `NextTVSwitch` 日志 + `dumpsys activity` 诊断串（三重互证，不依赖单一来源）

---

## 一、本轮改了什么

### 1. 自动跳台改为「3 快跳 + 2 巡航」（总上限 5）

| 位置 | 改动 |
|---|---|
| `AutoRecoveryPolicy.kt` | `HOP_TOTAL_LIMIT=5`、`HOP_FAST_LIMIT=3`、`HOP_CRUISE_DELAY_MILLIS=2500`、`HopPhase{FAST,WAIT,CRUISE,NONE}`、`hopPhase()`、`hopSubtitle()`（"正在寻找可用频道 N/5"）；删除 `canHop`/`channelHopLimit`/`searchPaused`/source-skip 旁路 |
| `GatewayQuota.kt` | `HOP_LIMIT=5`；`hopWait(key,now,reserveUserSlot)`：0=放行、>0=等、-1=放弃；快跳阶段 ceiling 取 `LIMIT-1`（永远留一条给用户） |
| `PlaybackSession.kt` | `beginFailover()`（按 phase 分派）、`nextFailoverTarget()`、`giveUpFailover()`；跳台期间 `error="";loading=false`，不弹红卡、不退回首页 |

### 2. 顺带修掉的两个真问题

**(a) 跳台请求没有占住网关额度（真 bug）**
`hopWait` 原来只往 `hopTimes` 记一笔，却没往 `entries` 里加条目 —— 诊断串一直显示 `gate=1/5`，实际已经发了 5 条。修完之后 3 次跳台后 `gate=4/5`，第 4 跳需要等窗口滑动（实测 8600 ms 计算值），用户那一下仍立即放行。**这是"给用户留一条"能成立的前提。**

**(b) 1.2 s 首字节判死会误杀健康频道（真 bug）**
现场实测：连切时同一条链路上"旧画面 + 上下台预热 + 新请求"在抢带宽，健康频道的首字节也能超过 1.2 s，于是被 `FIRST_BYTE_DEAD` 判死并**静默切到下一台**（用户按 N 落到 N+1）。

改法两层：
1. `FIRST_BYTE_DEADLINE_MILLIS` 1200 → **2000**，`NO_PROGRESS_DEADLINE_MILLIS` 2000 → **3000**；
2. `watch()` 里加 **grace**：命中严格判死后先不跳台，原地放宽到常规预算（4 s 零字节 / 12 s 无帧），只有真的"一点字节都没有"才跳；且超时**不再记为线路确定性失效**（避免把好线路标死）。

### 3. 频道编号改为 C 方案（编号=位置）

`ChannelRepository.applyChannels()` 删掉整套 `channelNumbersJson` 继承表，改为 `mapIndexed { i, c -> c.copy(number = i + 1) }`，并把 `prefs.channelNumbersJson` 重置为 `{}`；只在配置变更（增删/停用/排序/刷新）时重排，**不随健康度变化重排**（避免同台在一次会话里 #23/#97/#19）。

### 4. 过渡卡不再显示「000」

`UhdTuneCard` 的号码位对 `number == 0`（隐藏组）直接不渲染 —— 改前实测出现过 `000 / CCTV2财经`。

---

## 二、手机实测结果

### ① 编号 = 位置（001 起、不继承旧号）

首页连号渲染，`共 63 个频道`：

![首页编号](https://aka.doubaocdn.com/s/48OG4WBNvJ)

> 注意 001 → 003 → 004：**002 是被隐藏的 CCTV2 财经**（隐藏组共 10 台，见下图）。隐藏台保留自己的位次但显示号码 0，所以「全部频道」里会空出一个号。

![隐藏组 10 台](https://aka.doubaocdn.com/s/Lh7dqhwjtg)

### ② 隐藏台（=当前不可播）自动跳台，不弹红卡

点隐藏组里的 CCTV2 财经（全部线路失效）：

```
15:11:17.503 NextTVSwitch: hop#1 FAST CCTV2财经#0 -> CCTV3综艺#3 wait=0ms reason=线路无响应（1 秒无首字节）
```

跳台瞬间的过渡卡（修完「000」之后）：

![过渡卡](https://aka.doubaocdn.com/s/SpTotNN5SR)

落台后 CCTV3 正常出画，`dumpsys` 显示 `channel=CCTV3综艺#3 video=1280x720`、`gate=2/5`（用户 1 条 + 跳台 1 条，记账正确）。

### ③ 跳台阶梯在真机跑起来（FAST 段）

用"让连续多台都拿不到流"的受控方式跑出连续跳台：

```
15:15:34.941 hop#1 FAST CCTV1综合#1   -> CCTV2财经#2   wait=0ms    reason=线路无响应（1 秒无首字节）
15:15:36.790 hop#2 FAST CCTV2财经#2   -> CCTV3综艺#3   wait=4011ms reason=线路无响应（1 秒无首字节）
15:15:43.450 hop#3 FAST CCTV3综艺#3   -> CCTV4中文国际#4 wait=0ms    reason=线路无响应（1 秒无首字节）
```

- 三次都是 `FAST`，第 3 跳后阶段进入 `WAIT`（等用户停手 2.5 s 转巡航），符合 3 快跳的设计；
- `wait=4011ms` 这一条很关键：当时窗口被"启动探活 2 条 + 用户换台 1 条 + 跳台 1 条"占满，第 2 跳必须排队 —— 说明**探活/预热会把快跳额度吃掉**，不是"调个间隔就没事"；
- 整段过程**没有红卡、没有退回首页、没有 crash**，最后落在可播台并正常出画。

落台后画面（CCTV7，`firstFrameMs=1251`、`bufMs=25551`）：

![落台后正常播放](https://aka.doubaocdn.com/s/CVEHuYp7nA)

### ④ 正常换台速度没有回退

| 场景 | 首帧 | 说明 |
|---|---|---|
| 单次换台（干净状态） | 428 ms / 798 ms / 869 ms / 889 ms / 1032 ms / 1060 ms | 与改动前"不到 1 秒起播"一致 |
| 连续 8 台（3 s 间隔） | 每台 0.9–1.3 s | 无额外排队、无跳台（放宽判死 + grace 之后） |
| 隐藏坏台 → 自动跳台落台 | 1060 ms | 用户多等约 4 s（4 s 零数据判死）才换到可播台 |

现行版本下 6 次连切仅 2 次跳台，且两条原因分别是"无法打开播放源"（真死）和"上游 4 秒无数据"（放宽后的判据），不再出现 1.2 s 的误杀。

最终状态（CCTV8K 正常解 4K/8K 画面，无花屏、无 crash）：

![8K 正常](https://aka.doubaocdn.com/s/xBjfT6JC82)

---

## 三、还没解决 / 需要你拍板的

| 级别 | 问题 | 说明 |
|---|---|---|
| **P1** | 编号有空洞 | 隐藏台保留位次（002）但显示 0，所以「全部频道」出现 001/003/004。要么接受"被隐藏的台占位"，要么改成"只对可见台编号"——代价是隐藏状态变化时号码会移位（你之前明确反对的那种漂移）。我按"稳定优先"保留了现状，需要你一句话确认。 |
| **P1** | 快跳额度会被探活/预热吃掉 | 实测 `wait=4011ms`。根因是启动探活 2 条 + 预热 2 条都在同一个 9 s 窗口里。可选：进入播放页即把预热/快检预算临时归零（不改窗口记账），或启动探活延后到首次落台之后。 |
| **P2** | 3+2 的「2 巡航」未在真机跑满 | 要跑满需要 ≥4 台连续不可播，当前源只有 1 台隐藏坏台；巡航段目前只有单测（`hopsAreThreeFastThenTwoCruise`）覆盖。要真机验证需临时加一个全坏的死源（源码里 6 台 404），我已把 `dead.m3u` 备在 `/tmp/srv/dead.m3u`，但 App 内添加订阅需要扫码 token，`adb input text` 打不进那个输入框。 |
| **P2** | 4K 通道起播仍比 1080 慢 | 与本次改动无关（4K 走宽预算 + 软解回退），本次未动。 |

---

## 四、改动清单

```
 M app/src/main/java/com/nexttv/core/tv/AutoRecoveryPolicy.kt      # 3+2 阶梯
 M app/src/main/java/com/nexttv/core/tv/GatewayQuota.kt            # hopWait 占位 + 留一条给用户
 M app/src/main/java/com/nexttv/core/tv/PlaybackSession.kt         # beginFailover / grace / 跳台额度
 M app/src/main/java/com/nexttv/core/tv/FirstFrameWatchdogPolicy.kt# tight 三判据
 M app/src/main/java/com/nexttv/core/tv/PlaybackFailure.kt         # MALFORMED 归类
 M app/src/main/java/com/nexttv/core/tv/UhdTuneCard.kt             # 0 号不渲染
 M app/src/main/java/com/nexttv/core/data/ChannelRepository.kt     # 编号=位置
 M app/src/main/java/com/nexttv/core/data/ChannelPresentationPolicy.kt
 M app/src/test/... (4 个测试文件同步)
 M version.properties                                             # 1.4.15 / 120 / 119
```

> 全部改动**未 commit / 未 push**；`r10` 报告里"广东卫视回放仍会卡"的旧结论已在 r11 系列被实测推翻，本条仍待更正。
