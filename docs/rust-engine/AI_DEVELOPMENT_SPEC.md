# NextTV Hybrid Engine – AI Development Specification

> **本文档是给 AI 模型 / 开发者直接阅读并据此实现代码的完整规格。**  
> 请严格遵守模块边界、接口定义、时序与验收标准，不要擅自更改架构。

**目标：** 在现有 NextTV（Kotlin + Media3/Compose）基础上，引入 **Rust 核心播放引擎**，实现：
- 起播更快
- 性能消耗更低
- 片源兼容性更好

**技术路线：** Kotlin（UI + 业务） + Rust（核心播放链路） + 系统 MediaCodec（硬解）

---

## 1. 架构总览

```
┌─────────────────────────────────────────────────────────────┐
│                    Android / Kotlin 层                       │
│  Compose for TV UI · 遥控器 · 订阅/EPG · PlayerViewModel     │
│  NativeEngine.kt (JNI) · PlayerEngine.kt (StateFlow 封装)    │
└──────────────────────────┬──────────────────────────────────┘
                           │ JNI (C ABI)
┌──────────────────────────▼──────────────────────────────────┐
│                   Rust 播放引擎 (nexttv_engine)               │
│  protocol → demux → bitstream → clock/sync → decoder_bridge  │
│  session (世代计数) · stats · event queue                     │
└──────────────────────────┬──────────────────────────────────┘
                           │
                    MediaCodec (HW) → Surface
```

**职责边界（必须遵守）：**
- 网络栈：优先使用 Android 系统能力（证书、代理、HttpURLConnection/OkHttp 也可在 Kotlin 侧拉流后喂给 Rust）
- 视频解码：只走系统 MediaCodec，默认强制硬件解码
- 上屏：Surface / ANativeWindow，零拷贝
- Rust：协议识别、解封装、关键帧定位、起播策略、与 MediaCodec 的桥接、统计与事件

---

## 2. Rust 模块划分

```
rust_engine/src/
├── lib.rs              # 入口、日志初始化、模块导出
├── api.rs              # 稳定 C ABI（给 JNI 用）
├── jni_bridge.rs       # Android JNI 入口（target_os=android）
├── session.rs          # 播放会话 + 世代计数 + 状态机
├── error.rs            # EngineError
├── stats.rs            # PlayerStats / StartupTimings
├── protocol/           # 拉流与协议识别
│   ├── mod.rs
│   └── http_ts.rs
├── demux/              # 解封装（最关键路径）
│   ├── mod.rs
│   └── ts.rs
├── bitstream/          # Annex-B/AVCC、参数集、关键帧检测辅助
├── clock/              # 直播时钟与短时变速
└── decoder/            # MediaCodec 桥接
```

**模块职责简述：**
- `protocol`：URL/探测识别，产出字节流
- `demux`：字节流 → Video/Audio Access Unit，尽早发现第一关键帧
- `bitstream`：NAL 处理、参数集缓存与插入
- `clock`：主时钟、起播阶段允许 0.9x~1.0x
- `decoder`：Surface 管理、MediaCodec configure/start/queue
- `session`：一次播放一个 Session，generation 防止快速换台乱序
- `api` / `jni_bridge`：对外稳定接口

---

## 3. 与 Android 层接口（C ABI + JNI）

### 3.1 已有控制接口

```c
uint64_t nexttv_player_create();
int      nexttv_player_prepare(uint64_t handle, const char* url);
int      nexttv_player_play(uint64_t handle);
int      nexttv_player_pause(uint64_t handle);
int      nexttv_player_stop(uint64_t handle);
void     nexttv_player_release(uint64_t handle);
int      nexttv_player_set_surface(uint64_t handle, void* surface); // ANativeWindow* 或 jobject
uint8_t  nexttv_player_get_state(uint64_t handle);
int      nexttv_player_get_stats(uint64_t handle, CPlayerStats* out);
int      nexttv_player_get_timings(uint64_t handle, CStartupTimings* out);
```

Kotlin 对应：`com.nexttv.engine.NativeEngine`（见现有代码）。

### 3.2 事件机制（必须实现）

**方案：Rust 事件队列 + Kotlin 主动 poll（Phase 1 唯一方案）**

```c
typedef struct {
    int32_t type;          // 见下方枚举
    int32_t i1, i2, i3, i4;
    int64_t l1;
} CEvent;

// 返回写入的事件数量
int nexttv_player_poll_events(uint64_t handle, CEvent* out, int max_count);
```

**事件 type：**
- 0: None
- 1: FirstFrameRendered   (i1 = cost_ms)
- 2: VideoSizeChanged     (i1 = width, i2 = height)
- 3: StateChanged         (i1 = new state)
- 4: Error                (i1 = code, i2 = is_fatal)
- 5: BufferingStart
- 6: BufferingEnd

Kotlin 侧建议 16~33ms 轮询一次，或挂在 Choreographer。

### 3.3 错误码（稳定，不可随意改）

| Code | 含义 | Fatal |
|------|------|-------|
| 0 | OK | - |
| -1 | InvalidHandle / Released | Yes |
| -2 | InvalidUrl | Yes |
| -3 | UnsupportedProtocol | Yes |
| -4 | NetworkError | 可恢复 |
| -5 | DemuxError | 可恢复 |
| -6 | NoHardwareDecoder | Yes |
| -7 | SurfaceNotSet | Yes |
| -8 | DecoderError | 可恢复/Fatal |
| -9 | Timeout | 可恢复 |
| -10 | Internal | Yes |

### 3.4 Stats / Timings 字段

**CPlayerStats：** bitrate_kbps, fps, width, height, buffer_ms, is_hardware, decoder_name[64]

**CStartupTimings：** connect_ms, first_keyframe_ms, decoder_init_ms, first_frame_ms

`first_frame_ms` 是核心优化指标。

---

## 4. MediaCodec 对接时序（必须遵守）

```
Kotlin setSurface → Rust 保存 ANativeWindow
Kotlin prepare(url) → Rust 拉流 + demux
Rust 获得 SPS/PPS（或 VPS）+ 第一关键帧
    → MediaCodec configure(CSD + Surface)
    → MediaCodec start
    → queueInputBuffer(第一关键帧)
    → 收到输出 → 推送 FirstFrameRendered 事件
Kotlin poll 到事件 → 更新 UI / 信息面板
```

规则：
- 无 Surface 不得 configure
- 默认只创建硬件解码器，失败立即报 -6，禁止自动软解视频
- 换台必须正确 release 旧解码器，并用新 generation 作废旧回调

---

## 5. 第一关键帧策略（伪代码）

```
on_video_access_unit(au):
    if first_frame_already_sent:
        queue_normally(au)
        return

    if not has_parameter_sets:
        cache_parameter_sets(au)
        return

    if is_keyframe(au):          # H.264 IDR / H.265 IRAP
        ensure_parameter_sets_inserted(au)
        send_to_decoder(au)
        mark_first_keyframe()
        record_timing(first_keyframe)
        // 之后正常送帧
    else:
        drop(au)                 # 起播前丢弃非关键帧

若等待关键帧超过 max_wait_keyframe_ms (建议 2000ms)：
    上报 Timeout 或可恢复错误，允许上层重试/切线
```

起播阶段允许短暂 0.9x 变速追缓冲，追上后恢复 1.0x。

---

## 6. Phase 1 范围与验收标准

**必须做：**
- HTTP/HTTPS 裸 TS
- 基础 HLS（m3u8 + TS 分片）尽量完成
- H.264 / H.265 + AAC，硬解
- create / prepare / play / pause / stop / release / setSurface
- 事件：FirstFrameRendered、StateChanged、Error
- Stats + StartupTimings
- 信息面板能显示是否硬解与 first_frame_ms

**Phase 1 不做：**
- RTMP / RTSP / 组播
- 回看 seek、多音轨、EPG、自动多线路、软解视频

**验收（全部满足才算完成）：**
1. 真机 loadLibrary 成功，有 JNI_OnLoad 日志
2. HTTP-TS 源 prepare → play 能出画
3. 信息面板显示 first_frame_ms 且 is_hardware == true
4. 连续快速换台 10 次不崩溃、无严重泄漏
5. 无 Surface 或无硬解时返回明确错误码，不闪退、不偷偷软解
6. 中端盒子上起播体感明显快于默认 ExoPlayer（目标 < 1s，理想 < 0.5s）

---

## 7. 现有代码位置（本分支已添加）

```
rust_engine/                 # Rust 核心骨架
app/src/main/java/com/nexttv/engine/
    NativeEngine.kt          # JNI 声明 + 安全加载
    PlayerEngine.kt          # 高层封装 + StateFlow
app/src/main/java/com/nexttv/engine/ (PlayerEngine) / core.tv (existing)
    PlayerViewModel.kt
docs/
    AI_DEVELOPMENT_SPEC.md   # 本文档
    ARCHITECTURE.md
    BUILD_ANDROID.md
    NEXT_STEPS.md
```

构建：见 `docs/BUILD_ANDROID.md` 与 `rust_engine/build.sh`。

---

## 8. 给后续 AI 的开发指令（建议原文使用）

```
你正在实现 NextTV 的 Rust 播放引擎。
严格遵循 docs/AI_DEVELOPMENT_SPEC.md。
不要更改模块划分和已有 C ABI 函数签名。
一次只实现一个小模块（例如仅完善 demux/ts.rs 的关键帧检测，或仅实现 poll_events）。
所有新增代码必须能与现有 session/api/jni_bridge 对接。
Phase 1 只做 HTTP-TS + 硬解出画，禁止自动软解视频。
完成后说明如何验证对应验收项。
```

---

## 9. 推荐实现顺序

1. 交叉编译产出 .so，真机成功 load（已基本具备）
2. 实现 poll_events + 基础事件
3. HTTP-TS 拉流（可先 Kotlin OkHttp 拉数据再 feed 给 Rust demux）
4. TS demux + 第一关键帧检测
5. MediaCodec configure + 送帧 + FirstFrameRendered
6. 信息面板与起播耗时展示
7. 稳定性（换台、release、错误码）

按此顺序推进，每一步都可独立验收。

---

## 10. 换台预热（邻台预加载）策略

### 10.1 结论

Rust 引擎与「换台预热」**不是互斥关系**。  
Rust 负责把**单路**点播/换台起播做短；预热负责在换台前再省掉一部分建连与等关键帧的时间。

引擎变快后，预热的**边际收益下降**，在低配设备上成本更明显，因此：

- **不要删除**现有预热能力与设置项  
- **弱化默认**：走 Rust 主路径时，预热默认关闭或最多「仅下一台」  
- **保留「换台保留上一画面」**（成本低、体感好，与预热分开）

### 10.2 与引擎的分工

| 手段 | 解决的问题 | 成本 |
|------|------------|------|
| Rust 短链路 + 关键帧出画 + 硬解 + 按下/焦点即连 | 当前台从点到出画的延迟 | 单路 CPU/内存 |
| 邻台预热（预连 / 轻预缓冲） | 连续上/下键换台时的额外等待 | 额外带宽、连接、缓冲、发热 |
| 换台保留上一画面 | 黑屏体感 | 几乎可忽略 |

### 10.3 产品与默认值策略

设置项保持与现网一致的可选项（示例）：

- 关闭  
- 仅下一台  
- 上一台 / 下一台（上下台）

**推荐默认值：**

| 播放路径 | 推荐默认预热 | 说明 |
|----------|--------------|------|
| Media3（当前默认） | 可维持现有默认，或「仅下一台」 | 起播偏慢时预热仍有明显收益 |
| Rust（未来可选主路径） | **关闭**，或最多「仅下一台」 | 单路已快时避免双路拉流拖垮低配盒 |
| 低内存 / 用户曾开启「省电/低配」类选项 | 强制视为关闭预热 | 自动降级 |

### 10.4 实现约束（Rust 路径若做预热）

1. **轻预热优先**：最多建连 + 读到第一关键帧级别，禁止对邻台做与正播同级的长缓冲。  
2. **并发上限**：同时预热路数 ≤ 1（默认）；低配或内存压力下为 0。  
3. **生命周期**：快速连续换台时取消过期预热会话，必须使用 session generation，避免旧流回调污染当前台。  
4. **与正播隔离**：预热失败不得影响当前播放；不得因预热占用解码器导致正播卡顿（邻台预热默认不占硬解，或仅在空闲时使用）。  
5. **可观测**：调试信息中区分「正播 first_frame_ms」与「预热是否命中」，便于确认预热是否仍有收益。

### 10.5 何时可以把默认预热关掉

在 **Rust 路径** 上同时满足时可把默认改为「关闭」（设置项仍保留）：

- 中端盒子上单路 `first_frame_ms` 已明显优于旧 Media3 默认配置  
- 已实现按下即连或焦点即连  
- 开启「上下台预热」在低配机上出现可复现的卡顿或发热反馈  

**禁止**：在未达到上述条件前，以「上了 Rust」为由删除预热功能代码。

### 10.6 给实现者的一句话

> Rust 替代的是「靠重预加载弥补起播慢」的必要性，而不是否定邻台轻预热。  
> 默认可关、策略可配，功能保留。
