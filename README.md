# Next TV

[![Build signed APK](https://github.com/Ringas/NextTV/actions/workflows/signed-apk.yml/badge.svg)](https://github.com/Ringas/NextTV/actions/workflows/signed-apk.yml)
![Platform](https://img.shields.io/badge/平台-Android%206.0%2B-3DDC84?logo=android\&logoColor=white)
![Language](https://img.shields.io/badge/Kotlin-2.1-A97BFF?logo=kotlin\&logoColor=white)
![Player](https://img.shields.io/badge/播放器-Media3%201.9-4285F4)
![Version](https://img.shields.io/badge/版本-1.4.9-orange)
![License](https://img.shields.io/badge/许可-GPL--3.0--only-blue)

**换台快、出错自愈、对刁钻播放源格外宽容。** 导入你自己的 M3U 订阅，就能用遥控器选台、按分类浏览、收藏频道，并查看节目单与回看。

| 频道首页 | 直播播放 |
| --- | --- |
| ![频道首页](docs/screenshots/home.jpg) | ![直播播放](docs/screenshots/player.jpg) |
| 分类、台标、频道号一屏可见，选中即播 | 播放中按确认调出侧栏，边看边换台 |

| 设置 | 频道合并 |
| --- | --- |
| ![设置](docs/screenshots/settings.jpg) | ![频道合并](docs/screenshots/merge-dialog.jpg) |
| 五类设置，右侧直接显示当前档位 | 三档合并策略，一句话说清各自后果 |

它把力气花在别人容易忽略的地方：

- **换台几乎不黑屏**：相邻频道预加载 + 保留上一画面，新画面就位才切换。
- **播放自己会恢复**：线路 → 其他频道 → 视频软解 → 音频降级，多级兜底；断网时留在播放页等网络回来。
- **多订阅互为备份**：不同订阅里的同一频道合并成一张卡、保留各来源线路，节目单汇总去重。
- **糟糕的源也毁不掉列表**：导入有统一时间与体积预算，更新失败一律回退缓存。

> **Next TV 不内置任何频道、订阅或直播源，也不提供内容。** 请准备你有权使用的播放源并遵守当地法律。设备需运行 **Android 6.0（API 23）或更高版本**；遥控器为主，也支持键盘、鼠标与触屏。一个 APK，没有账号、没有广告、没有统计 SDK。

---

## 目录

- [快速开始](#start)
- [遥控器操作](#remote)
- [功能与设置](#settings)
- [故障排查](#troubleshoot)
- [架构与开发](#architecture)
- [自行构建](#build)
- [已知限制](#limits)
- [隐私与安全](#privacy)
- [参与贡献](#contributing)
- [许可](#license)

---

<a id="start"></a>

## 快速开始

### 1. 安装

从 [GitHub Releases](https://github.com/Ringas/NextTV/releases) 下载带 `-signed.apk` 的安装包，拷到电视或盒子，用设备文件管理器安装，也可以 `adb install -r`。

正式包命名形如 `Next-TV-1.4.9-signed.apk`。每次 push 会自动产出 Alpha 预发布包（`Next-TV-1.4.9-Alpha.N-signed.apk`）；正式包只在 Actions 里手动触发。上传前工作流会校验签名证书 SHA-256 与版本号，不匹配直接失败。

> 推荐 Android 9+、2 GB 内存以上。低配盒子建议在设置里关掉「频道预览」与「换台预加载」。

### 2. 添加订阅

三种入口，任选其一：

- **频道首页** → 选 **添加订阅**；
- **设置 → 订阅与节目单 → 管理订阅 → 添加订阅**；
- **扫码**：在添加订阅对话框里显示二维码，用手机扫描后在浏览器输入地址（仅同一局域网，5 分钟内有效、只能提交一次）。

粘贴 **M3U / M3U8 / TXT** 订阅地址并确认。支持 `#EXTINF` 的 `tvg-id`、`tvg-name`、`tvg-logo`、`group-title`、`catchup` 系列属性，以及 `#EXTVLCOPT` 里的 `http-user-agent` / `http-referrer`；也兼容「频道名,地址」的 TXT 列表。加载完成后选中频道按 **确认键** 即可播放。

### 3. 节目单与回看（可选）

订阅若提供节目单地址（`url-tvg` / `x-tvg-url` / `tvg-url`），应用会自动使用；也可以在 **设置 → 订阅与节目单 → 节目单来源** 填自己的 XMLTV 地址，自定义来源优先。开启频道合并后，同一频道在各订阅中的节目单会汇总、去重并按时间排列。

回看支持 `append` / `default` / `shift` 三类 catchup 模板，占位符按北京时间展开（如 `${(b)yyyyMMddHHmmss}`、`{utc}`、`{utcend}`、`{lutc}`、`{duration}`、`{start}`、`{end}`）。**回看能不能用，同时取决于节目单和播放源是否支持。**

---

<a id="remote"></a>

## 遥控器操作

| 操作 | 效果 |
| --- | --- |
| 首页方向键、确认键 | 浏览分类与卡片，确认即播放 |
| 首页长按频道卡片 | 添加 / 取消收藏 |
| 直播时按上、下或频道键 | 切换上一个 / 下一个频道 |
| 直播时输入频道编号 | 约 1.6 秒后跳到对应全局编号的频道 |
| 播放时短按确认 | 打开频道侧栏，继续浏览频道与节目单 |
| 播放时长按确认，或按菜单键 | 快捷菜单：线路、音轨、画面、收藏、解码、详情、主页 |
| 播放时按左、右 | 直播时切换当前频道的线路；回看时向前 / 向后跳播 |
| 返回键 | 先关弹窗 / 侧栏；无浮层时再按一次退出播放、回到频道页 |
| 鼠标 / 触屏 | 支持点击、长按、滚轮与滑动；回看时可拖拽跳播 |

播放页的 **详情** 会显示当前播放信息，以及本次会话里最近一次失败的频道、线路和中文原因（401/403/404、超时、解码失败、协议不支持等）。

---

<a id="settings"></a>

## 功能与设置

设置分五类：**订阅与节目单**、**播放**、**频道与外观**、**高级**、**关于**。每行右侧显示当前档位，底部一行说明这一项到底会改变什么。

### 订阅与节目单

- **管理订阅**：添加、编辑、启停或删除订阅，查看每个源的频道数与最近错误；「重新拉取」只更新订阅列表。
- **节目单来源**：默认「订阅自带」；填了自定义 XMLTV 地址后优先使用。
- **更新订阅**：重新下载所有已启用的订阅及其节目单，**失败时保留缓存**。
- **自动更新**：可分别设置「启动时更新订阅」与「自动更新节目单」，都在后台进行，不阻塞进入页面。

### 播放

- **开始页面**：「主页」打开频道首页；「直播」直接播放上次观看的频道，找不到时播放第一个频道。
- **换台预加载**：关闭 / 下一台 / 上一台 / 上下台。「上下台」会同时预热两侧，网络与内存开销更大。
- **换台保留画面**：切换频道或线路时保留上一画面，直到新画面出现。
- **时间显示**：播放器右上角时间可选隐藏 / 始终显示 / 每小时 / 每半小时。

### 频道与外观

- **频道合并**：同一条流、同一 `tvg-id`、同一台名的频道始终合成一张卡，卡内保留各来源线路，旧收藏继续有效。这个开关只决定要不要再合并**名称相近**的频道：
  - **关闭**：不做相似合并；
  - **标准**：名称相近且画质相同的频道合成一张卡（相似度 ≥ 0.75）；
  - **宽松**：更激进地合并（相似度 ≥ 0.60），可能误并相邻频道。

  4K / 8K 按实测分辨率单独成卡，画质不同的一律不合并。默认关闭。
- **频道布局**：列表 / 网格；**频道预览**：停稳后静音预览可见频道（操作时暂停）。
- **界面主题**：深色 / 浅色；**列表台标**：控制播放时频道侧栏的台标，隐藏后侧栏自动收窄。
- **动态效果**：「减弱」会关闭胶囊回弹、焦点渐变与换台渐变，但保留滚轮、触控及其惯性。

### 高级 · 请求参数

- **请求参数**：仅当订阅服务要求时设置 **User-Agent** 与 **Referer**（默认内置 TV 端 UA），对订阅、节目单与播放统一生效。优先级：线路头 > 订阅头 > 全局 UA / Referer。
- **仅 HTTPS**：拒绝 `http://` 的订阅、节目单与播放地址，并拒绝 HTTPS → HTTP 重定向。默认关闭，以兼容大量未加密的 IPTV 源。
- **清除缓存**：删除频道、节目单、播放源备份与台标缓存；不动订阅、收藏与设置。

### 关于

- **应用版本 / 设备信息**：版本号、设备名称、Android 版本与 ABI，反馈问题时请一并提供。

---

<a id="troubleshoot"></a>

## 故障排查

| 看到的情况 | 可以怎么做 |
| --- | --- |
| 提示「网络已断开，正在等待网络恢复…」 | 检查网络。重新联网后留在播放页，应用会重试当前线路。 |
| 一直在「正在连接」或自动换台 | 应用先试当前频道各条线路；用尽后沿频道列表继续找可播放的频道。 |
| 某个频道反复失败 | 在快捷菜单切「线路」，或打开「详情」看失败原因。需要特定 UA / Referer 时到 **设置 → 高级 → 请求参数** 填写。 |
| 有画面没声音 | 快捷菜单 →「解码」切软件解码，或切换音轨；MP2 音轨已内置软解兜底。 |
| 有频道，但没有节目单或回看 | 检查 `tvg-id` 与 XMLTV `channel id` 是否一致；回看需要源提供 catchup 模板且服务端支持。 |
| 换台慢、盒子卡顿 | 关掉「换台预加载」「频道预览」「换台保留画面」，低内存设备收益最明显。 |
| 数字键跳台没反应 | 首页需连续输入后停顿约 1.6 秒；确认频道号在全局编号内。 |
| 扫码页面打不开 | 手机与电视需在同一局域网；二维码 5 分钟内有效且只能提交一次；企业网络可能拦截设备互访。 |

反馈问题时请提供**设备型号、Android 版本、应用版本与「最近失败原因」**。分享截图或日志前请遮住订阅地址里的账号、密码或令牌。最近一次崩溃会写入应用私有目录的 `last-crash.txt`（已脱敏），可用 `adb shell run-as com.nexttv cat files/last-crash.txt` 导出。

---

<a id="architecture"></a>

## 架构与开发

面向想构建、排查或贡献代码的人，简要说明关键取舍。

### 技术栈

| 类别 | 选型 |
| --- | --- |
| 语言 / 构建 | Kotlin 2.1.21 · Gradle 8.11.1 · AGP 8.7.3 · JDK 17 |
| UI | Jetpack Compose for TV（`tv-material` 1.1.0） |
| 播放 | AndroidX Media3 1.9.4（ExoPlayer / HLS / ui-compose） |
| 音频 | JLayer 1.0.1.4（MP2 / L1 / L2 软解，自定义 Media3 Renderer） |
| 其他 | Coroutines 1.10.2 · ZXing 3.5.3（二维码，本地渲染）· desugar_jdk_libs |
| 存储 | SharedPreferences + `AtomicFile` JSON 缓存 + Android Keystore 加密 |
| SDK | minSdk 23 · compileSdk / targetSdk 35 |

### 分层

代码分四块，数据层不依赖 UI，UI 单向消费数据层的可观察状态：

- **数据层（`core/data`）**：M3U / XMLTV 解析、订阅仓库、缓存、导入预算、跨源频道与节目单合并、回看与密钥存储。
- **导入预算（`core/io`）**：一条单调截止时间贯穿下载、解压与解析，横切所有外部数据。
- **TV 界面与播放（`core/tv`）**：首页、设置、播放器、播放会话与焦点导航。
- **通用 UI（`core/ui`）**：台标两级缓存、二维码、时间标签等复用组件。

一条订阅的处理链路：`SubscriptionTransport`（UA / Referer、8 MB 上限、gzip）→ `M3uParser`（流式解析、2 万频道上限、稳定 ID）→ 同源或可选跨源合并 → `ChannelRepository`（收藏、编号迁移、原子缓存）；节目单走 `XmltvFeedReader`（±31 天窗口、别名归一化）→ `EpgRepository`（多源缓存、优先级解析）。

### 几处关键设计

1. **世代隔离**：每次调谐独占播放器、监听器与任务组，用递增 `tuneSerial` 丢弃迟到回调，旧线路的超时或错误不会污染新会话。
2. **统一恢复预算**：线路轮换、跨频道尝试、解码降级共享一份时间额度（默认每频道 25 秒）；正常播放不消耗额度，稳定播放 30 秒后才清空失败记录。
3. **导入预算**：单个截止时间约束下载、解压、解析全过程，超时由 watchdog 关闭阻塞读取；体积、节点数、字段长度分层设限。
4. **稳定频道 ID**：由订阅来源与频道身份生成 SHA-256 摘要，刷新、改名或顺序变动后收藏与上次观看位置不丢。
5. **解码能力探测**：按 codec 能力而非名称判断可否硬解；模拟器上对 8-bit 4K HEVC 放宽到软解，10-bit 与超 4K 明确拒绝并给出可读原因。
6. **敏感信息加密**：订阅 / EPG 地址、Referer 等经 Keystore AES-GCM 加密存入 SharedPreferences，旧版明文在启动时迁移；崩溃日志脱敏。

### 测试

- **411 个 JVM 单元测试**：覆盖 M3U / XMLTV 解析边界、订阅地址校验、导入预算、回看模板、跨源合并、多源节目单汇总、恢复预算、预加载索引、焦点滚动与解码策略等纯逻辑。
- **设备测试**：覆盖遥控器焦点、返回路径、布局一致性与冷启动性能；CI 只编译不运行，真机验证需本地 `adb shell am instrument`。

```sh
bash ./gradlew :app:testReleaseUnitTest
adb shell am instrument -w com.nexttv.test/com.nexttv.AuditFixInstrumentation
```

> Baseline / Startup Profile 已入库（`:baselineprofile`），release 开启 R8 全模式与资源压缩。

---

<a id="build"></a>

## 自行构建

**环境**：JDK 17、Android SDK Platform 35 / Build-Tools 35.0.0，用 `ANDROID_HOME` 或 `local.properties` 指定 SDK。

```sh
git clone https://github.com/Ringas/NextTV.git && cd NextTV
bash ./gradlew :app:assembleDebug        # 调试包
bash ./gradlew :app:testReleaseUnitTest  # 单元测试
```

**发布**：把 [`signing.properties.example`](signing.properties.example) 复制为 `.signing/signing.properties` 并填入本地 PKCS12 信息（密钥库不入库），然后：

```sh
bash ./gradlew :app:packageNextTvRelease
```

版本号集中在 [`version.properties`](version.properties)，每个 `releaseNumber` 独占 10 万个 versionCode 区间：正式版 = `releaseNumber × 100000 + 99999`，Alpha = `releaseNumber × 100000 + run`。因此同一版本内正式包可覆盖 Alpha，升号后新 Alpha 又高于上一版正式包。发布任务会校验 `releaseNumber` 恰好比 `lastPublishedReleaseNumber` 大 1，防止跳号。没有签名配置时 `assembleRelease` 仍能构建，产物为未签名 APK。

**自动构建**：push 会跑测试与 lint 并产出 Alpha 包；正式包只能在 Actions 里 `workflow_dispatch` 选 `build_type=formal`，仅 `main` 允许，发布后自动创建版本推进 PR。签名 Secrets 只注入 `main`，Fork 需在 `release-signing` Environment 配置 `NEXTTV_KEYSTORE_BASE64` 与 `NEXTTV_SIGNING_PROPERTIES_BASE64`。

---

<a id="limits"></a>

## 已知限制

- 播放引擎只支持 `http` / `https`，不支持 `rtsp`、`rtp`、`udp`、`rtmp`。
- 回看受播放源服务端能力限制；`default` 仅在无自定义模板时使用内置占位符。
- 节目单最多 16 个来源；订阅刷新默认 3 路并发，极慢的源仍可能拖长整批。
- 首页暂无搜索入口；不支持录制、时移、多屏同播与家长锁。
- 界面文案以简体中文硬编码为主，尚未完成全量 `strings.xml` 抽取与英文翻译。

---

<a id="privacy"></a>

## 隐私与安全

- 显式申请的权限只有 `INTERNET` 与 `ACCESS_NETWORK_STATE`（`WAKE_LOCK` 由 Media3 引入）；无统计、无广告、无账号、无远程配置，`allowBackup=false`。
- 订阅、节目单、收藏、解码器历史只存本机应用私有目录；订阅 / EPG 地址与 Referer 用 Keystore AES-256-GCM 加密，崩溃日志会移除 URL userinfo、query 与常见 token 参数。
- 扫码输入是临时局域网页面，5 分钟失效、一次性提交，不读取也不展示已有订阅。
- 因 IPTV 源大量使用明文 HTTP，应用默认允许明文流量；可在「设置 → 高级」开启「仅 HTTPS」，此后并拒绝 HTTPS → HTTP 重定向。

---

<a id="contributing"></a>

## 参与贡献

欢迎 Issue 与 Pull Request。提交前请：

1. 跑通 `bash ./gradlew :app:assembleDebug :app:testReleaseUnitTest`；
2. 涉及播放 / 输入 / 焦点的改动尽量在真机验证并附设备型号；
3. 保持现有分层：解析与策略放 `core/data`、`core/io`，UI 与播放放 `core/tv`，新增纯逻辑补单元测试；
4. 新增文件保留 `SPDX-License-Identifier: GPL-3.0-only` 头。

Issue 请包含设备型号、Android 版本、应用版本、复现步骤与「最近失败原因」，截图请遮住订阅地址与凭据。

---

<a id="license"></a>

## 许可

Next TV 采用 [GNU GPL v3 only](LICENSE)。第三方组件遵循各自许可：AndroidX / Media3 / ZXing 为 Apache-2.0，JLayer 为 LGPL；分发 APK 时请同时遵守上述许可与 GPL 的源码提供义务。

本项目不提供、不托管、不分发任何频道或订阅内容，仅为播放客户端；使用者需自行确保所用播放源合法。
