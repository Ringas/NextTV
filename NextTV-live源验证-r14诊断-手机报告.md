# 用 live.m3u（192.168.9.115:8787）验证 r13 / r14 诊断包

设备：OnePlus 3T `29d395e2`｜包：1.4.16（r13 正式 + r14 带 `NextTVWarm` 诊断日志）
订阅：`http://192.168.9.115:8787/live.m3u`（79 条原始条目 → App 显示 62 个可见台）

---

## 一、通过的项（画面 + 诊断串 + 日志）

| 项 | 证据 |
|---|---|
| 编号连续无空洞 | 首页 `共 62 个频道`，`001 CCTV2财经 / 002 CCTV3综艺 / 003 CCTV4中文国际`，002/003 不再是隐藏台占位 |
| EPG 正常 | 每张卡带当前节目名与时间（16:00 正点财经 / 15:22 全民畅舞-32 / 16:26 兵自风中来第7集） |
| 冷启动不抢额度（C） | 启动后 8 s 内 `playback=idle`，`NextTVNet/NextTVWarm` 无任何请求；进播放页瞬间 `gate=1/5` |
| 跳台即时不排队 | 5 跳日志全部 `wait=0ms`：`hop#1 CCTV1#1 -> CCTV2#2`、`#2 -> CCTV3#3`、`#3 -> CCTV4#4`、`#4 CRUISE -> CCTV5#5`、`#5 CRUISE -> CCTV6#6`，随后 `failover-giveup hops=5` |
| 落台能播 | 最终落到 `CCTV7国防军事`，`video=1280x720`，画面为《潜行者》，HUD 台标/节目名/时钟齐全 |
| 普通换台没有因为闸门变慢 | `firstFrameMs=1398 / fbMs=808`、`firstFrameMs=511 / fbMs=90`（两次正常换台） |
| 无崩溃 | `logcat -b crash` 中 `com.nexttv` 0 条 |

---

## 二、这次带日志后新查到的两件事

### 1. 预热确实在跑，但被预算卡死（A′ 的收益拿不到）

r14 新增 `NextTVWarm` 日志，第一次把预热链路照亮：

```
16:56:16.772 NextTVWarm: warm-start ch=CCTV7国防军事#7 slot=0 deep=true route=0
16:56:16.780 NextTVWarm: warm-skip  ch=CCTV8电视剧#8   slot=0 deep=false route=0 reason=noquota
16:56:16.788 NextTVWarm: warm-skip  ch=CCTV9纪录#9     slot=0 deep=false route=0 reason=noquota
```

结论：
- 「落台即预热下一台」这条路是真在跑（`warm-start`），不是没实现。
- 但 `WARM_LIMIT = 2` 一满，后续候选全部走 `warm-skip reason=noquota`（设计如此，不排队）。
- 真正的问题在跳台链之后：5 跳把窗口占满，落台时 `entries.size` 接近 5，预热要等 key 过期（最长 9 s）才能发；而 `warm()` 一轮失败后要等 `refreshIntervalMillis`（8 s）才重试。于是用户下一次换台时，预热往往还没起来 → `hits=0 / readyHits=0`。

### 2. 2 s 首字节判死，在这条源上会把健康台判死

同一条源，同一时刻，三条通道的真实数据：

| 观测点 | 结果 |
|---|---|
| Mac `curl` 网关 `/1905/<id>` | 302，**5 ms** |
| 手机 `curl` 网关 `/1905/<id>` | 302，**11 ms** |
| 手机 `curl -L`（含 302 → CDN 主清单） | 200，**1.21 s** |
| 手机 `curl -6` 到 CDN | 6 s 超时，`conn=0` |
| 手机手动取子清单 | **403**，`{"exit":{"reason":24,"retcode":403}}`（CDN 侧会话/频率限制） |

也就是说：从按键到「拿到可解码数据」的真实链路在这条源上要 0.8–1.2 s 起步，抖动时到几十秒；而 App 的严格判死是 **2 s 无首字节**。CCTV7 这次 `firstFrameMs=41346 / fbMs=40786`（40.8 s 才首字节），却被判成「线路无响应」并触发下一跳——用户感知就是「卡住、乱跳」。

---

## 三、归因

- 编号、HUD、跳台即时、闸门记账、无崩溃：**代码侧正常**，这条源上也成立。
- 「看起来卡住 / 起播忽快忽慢」：**上游 CDN 侧限制**（403 reason 24、IPv6 不通、TTFB 0.8 s~40 s），不是本轮改动引入。
- 但有一处**代码侧仍然不成熟**：用 2 s 判死 + 8 s 预热重试周期，遇到这种上游，会把「能播但慢」的台判死并丢掉预热窗口。

---

## 四、建议的两处收口（待确认后动手）

1. **判死阈值**：`FIRST_BYTE_DEADLINE_MILLIS` 2 s → 3 s，并且「首字节」以 302 之后的首个响应字节为准（网关 302 本身就是字节，不该算进 2 s）。代价：单跳最坏 +1 s，5 跳链 29 s → 约 34 s。
2. **预热唤醒**：`warm()` 因 `noquota` 失败时，重试间隔从 8 s 降到 1.5 s（最多重试到窗口释放）；`failover` 结束（首帧）时立即 `warmJob` 唤醒一次，而不是等周期。

这两条都属于「让 A′ 真正有机会命中」，不改变闸门上限。

---

## 五、附录：本轮新增的诊断日志

- `NextTVWarm: tune ch=<名>#<号> idx=<线路> replay=<bool> cached=<bool> pool=<线路/ready/failed|none> ready=<就绪数> entries=<池内数> refRoute=<该台预热线路>`
- `NextTVWarm: warm-start ch=... slot= deep= route=`
- `NextTVWarm: warm-ok ch=... slot= deep= route=`
- `NextTVWarm: warm-skip ch=... slot= deep= route= reason=noquota`

注意：R8 会剥掉 `Log.d`，这些日志用 `Log.w` 才留得住（本轮踩过，第一版诊断包日志全被优化掉）。
