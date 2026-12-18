# Next TV

[![Build signed APK](https://github.com/Ringas/NextTV/actions/workflows/signed-apk.yml/badge.svg)](https://github.com/Ringas/NextTV/actions/workflows/signed-apk.yml)
![Platform](https://img.shields.io/badge/最低版本-Android%206.0%20%2F%20API%2023-3DDC84?logo=android\&logoColor=white)
![Language](https://img.shields.io/badge/Kotlin-2.1-A97BFF?logo=kotlin\&logoColor=white)
![Player](https://img.shields.io/badge/播放器-Media3%201.9-4285F4)
![License](https://img.shields.io/badge/许可-GPL--3.0--only-blue)

![Next TV 主视觉](docs/screenshots/hero-banner.webp)

**换台快、出错自愈、对刁钻播放源格外宽容。** Next TV 是一款为 Android TV 与电视盒子深度打磨的 IPTV 播放器：导入你自己的 M3U 订阅，就能用遥控器选台、按分类浏览、收藏频道，并查看节目单与回看。一个 APK，没有账号、没有广告、没有统计 SDK。

它把力气花在别人容易忽略的地方：

- **换台快，4K 不黑闪。** 相邻频道预加载 + 按分辨率提前准备视频尺寸，新画面就位才切换；4K 频道不再因为解码器重建而黑屏、花屏。
- **播放自己会恢复。** 线路 → 其他频道 → 视频软解 → 音频降级，多级兜底；死线路几秒内自动隐藏，恢复后又快速切回；断网时留在播放页等网络回来。
- **多订阅互为备份。** 同一频道的各来源线路合并成一张卡，节目单汇总去重；号码永久稳定，换源、改名、刷新都不会打乱你的数字键习惯。
- **糟糕的源也毁不掉列表。** 导入有统一时间与体积预算，更新失败一律回退缓存，不会清空已有频道。

---

<a id="requirements"></a>

## 运行环境

| 项目 | 要求 |
| --- | --- |
| 系统版本 | **最低 Android 6.0（API 23）**；推荐 Android 9.0（API 28）及以上 |
| 目标版本 | 适配 Android 15（targetSdk 35） |
| 设备形态 | Android TV、电视盒子、投影；也兼容手机 / 平板横屏 |
| CPU 架构 | `arm64-v8a`（主流电视与盒子）、`armeabi-v7a`；不提供 x86 包 |
| 内存 | 2 GB 起；低配盒子建议关掉「频道预览」与「换台预加载」 |
| 输入方式 | 遥控器为主，兼容键盘、鼠标与触屏 |
| 网络 | 能访问你的订阅服务即可；播放源需支持 `http` / `https` 直连 |

> **Next TV 不内置任何频道、订阅或直播源，也不提供内容。** 请准备你有权使用的播放源并遵守当地法律。

---

<a id="screens"></a>

## 界面一览

| 频道首页 | 频道分类 |
| --- | --- |
| ![频道首页](docs/screenshots/shot-home.webp) | ![频道分类](docs/screenshots/shot-category.webp) |
| 台标、频道号、当前节目一屏可见，选中即播 | 按分类筛选，各分类频道数一目了然 |

| 播放信息栏与快捷操作 | 频道与节目单 |
| --- | --- |
| ![播放信息栏](docs/screenshots/shot-player.webp) | ![频道与节目单](docs/screenshots/shot-sidebar.webp) |
| 码率、线路、音轨、画质与当前节目同屏 | 播放中按确认打开侧栏，右键展开节目单 |

| 播放详情（诊断） | 设置 |
| --- | --- |
| ![播放详情](docs/screenshots/shot-detail.webp) | ![设置](docs/screenshots/shot-settings.webp) |
| 分辨率、码率、解码、音视频参数与卡顿次数 | 六类设置，右侧直接显示当前档位 |

---

<a id="start"></a>

## 快速开始

### 1. 安装

从 [GitHub Releases](https://github.com/Ringas/NextTV/releases) 下载带 `-signed.apk` 的安装包，拷到电视或盒子，用设备文件管理器安装，也可以 `adb install -r`。

正式包命名形如 `Next-TV-1.4.26-signed.apk`。每次 push 会自动产出 Alpha 预发布包（`Next-TV-1.4.26-Alpha.N-signed.apk`，dev 分支带 `dev-` 前缀）；正式包只在 Actions 里手动触发。上传前工作流会校验签名证书 SHA-256 与版本号，不匹配直接失败。自行编译见[自行构建](#build)。

### 2. 添加订阅

三种入口，任选其一：

- **频道首页** → 选 **添加订阅**；
- **设置 → 订阅 → 管理订阅 → 添加订阅**；
- **扫码**：在添加订阅对话框里显示二维码，用手机扫描后在浏览器输入地址（仅同一局域网，5 分钟内有效、只能提交一次）。

粘贴 **M3U / M3U8 / TXT** 订阅地址并确认。支持 `#EXTINF` 的 `tvg-id`、`tvg-name`、`tvg-logo`、`tvg-chno`、`group-title`、`catchup` 系列属性，以及 `#EXTVLCOPT` 里的 `http-user-agent` / `http-referrer`；也兼容「频道名,地址」的 TXT 列表。加载完成后选中频道按 **确认键** 即可播放。

导入结果会分项告知：成功几个源、合并去重多少条、跳过几个不支持协议的条目，不会因为个别坏条目整体失败。

### 3. 节目单与回看（可选）

订阅若提供节目单地址（`url-tvg` / `x-tvg-url` / `tvg-url`），应用会自动使用；也可以在 **设置 → 订阅 → 节目单来源** 填自己的 XMLTV 地址，自定义来源优先。开启频道合并后，同一频道在各订阅中的节目单会汇总、去重并按时间排列。

回看支持 `append` / `default` / `shift` 三类 catchup 模板，占位符按北京时间展开（如 `${(b)yyyyMMddHHmmss}`、`{utc}`、`{utcend}`、`{lutc}`、`{duration}`、`{start}`、`{end}`）。**回看能不能用，同时取决于节目单和播放源是否支持。**

---

<a id="remote"></a>

## 遥控器操作

| 操作 | 效果 |
| --- | --- |
| 首页方向键、确认键 | 浏览分类与卡片，确认即播放 |
| 首页长按频道卡片 | 添加 / 取消收藏 |
| 顶部「频道 / 收藏 / 设置」 | 三个页签，左右键切换，返回键回到上一页签 |
| 直播时按上、下或频道键 | 切换上一个 / 下一个频道 |
| 按住上、下键不放 | 连续滚台，松手才真正落台；期间信息栏常显 |
| 直播时输入频道编号 | 约 1.6 秒后跳到对应全局编号的频道；编号不存在时落到最接近的一台 |
| 播放时短按确认 | 打开频道侧栏继续浏览；按右键展开节目单 |
| 播放时长按确认，或按菜单键 | 快捷菜单：线路、音轨、画幅、收藏、解码方式、详情、主页（回看时多一项「返回直播」） |
| 播放时按左、右 | 直播时切换当前频道的线路；回看时向前 / 向后跳播 |
| 返回键 | 先关弹窗 / 侧栏；无浮层时再按一次退出播放、回到频道页 |
| 鼠标 / 触屏 | 支持点击、长按、滚轮与滑动；回看时可拖拽跳播 |

播放页的 **详情** 会把当前会话摊开给你看：分辨率与原始尺寸、实时码率、硬解还是软解、视频编码与画面比例、音频格式与声道、缓冲水位、卡顿次数，外加一条诊断信息（起播耗时、线路序号）。**诊断里的地址默认已隐藏**，可以直接截图发出去。

---

<a id="settings"></a>

## 功能与设置

设置分六类：**订阅**、**频道**、**外观**、**播放**、**高级**、**关于**。每行右侧显示当前档位，底部一行说明这一项到底会改变什么。

### 订阅

- **管理订阅**：添加、编辑、启停或删除订阅，查看每个源的频道数、去重与协议过滤结果；「重新拉取」只更新订阅列表。
- **节目单来源**：默认「订阅自带」；填了自定义 XMLTV 地址后优先使用。
- **更新订阅**：重新下载所有已启用的订阅及其节目单，**失败时保留缓存**。
- **自动更新**：分别设置「启动时更新订阅」与「自动更新节目单」，都在后台进行，不阻塞进入页面。

### 频道

- **频道合并**：同一条流、同一 `tvg-id`、同一台名的频道始终合成一张卡，卡内保留各来源线路，旧收藏继续有效。这个开关只决定要不要再合并**名称相近**的频道：
  - **关闭**：不做相似合并；
  - **标准**：名称相近且画质相同的频道合成一张卡（相似度 ≥ 0.75）；
  - **宽松**：更激进地合并（相似度 ≥ 0.60），可能误并相邻频道。

  4K / 8K 按实测分辨率单独成卡，画质不同的一律不合并；不可用的多线路频道会被隔离到隐藏分组。默认关闭。
- **频道布局**：列表 / 网格；**频道预览**：停稳后静音预览可见频道（操作时暂停）。预览走独立的小额度，不抢占正在播放的带宽。

### 外观

![外观设置](docs/screenshots/shot-appearance.webp)

- **界面主题**：深色 / 浅色，应用于首页、设置与播放器浮层。
- **界面字号**：按百分比调整文字大小，布局随之适配。
- **列表台标**：控制播放时频道侧栏的台标，隐藏后侧栏自动收窄。
- **动态效果**：「减弱」会关闭胶囊回弹、焦点渐变与换台渐变，但保留滚轮、触控及其惯性。

### 播放

- **开始页面**：「主页」打开频道首页；「直播」直接播放上次观看的频道，找不到时播放第一个频道。
- **换台预加载**：关闭 / 下一台 / 上一台 / 上下台。「上下台」会同时预热两侧，网络与内存开销更大。
- **时间显示**：播放器右上角时间可选隐藏 / 始终显示 / 每小时 / 每半小时。

> **画面比例**不在设置页，在播放时的快捷菜单「画幅」里：原始 / 填充 / 裁剪 / 4:3 / 16:9 / 2.35:1 六档，新线路默认智能适配。

### 高级 · 请求参数

- **请求参数**：仅当订阅服务要求时设置 **User-Agent** 与 **Referer**（默认内置 TV 端 UA），对订阅、节目单与播放统一生效。优先级：线路头 > 订阅头 > 全局 UA / Referer。
- **仅 HTTPS**：拒绝 `http://` 的订阅、节目单与播放地址，并拒绝 HTTPS → HTTP 重定向。默认关闭，以兼容大量未加密的 IPTV 源。
- **清除缓存**：删除频道、节目单、播放源备份与台标缓存；不动订阅、收藏与设置。

### 关于

- **应用版本 / 设备信息**：版本号、设备名称、设备型号、系统版本、设备架构与当前窗口分辨率，反馈问题时请一并提供。

---

<a id="troubleshoot"></a>

## 故障排查

| 看到的情况 | 可以怎么做 |
| --- | --- |
| 提示「网络已断开，正在等待网络恢复…」 | 检查网络。重新联网后留在播放页，应用会重试当前线路。 |
| 一直在「正在连接」或自动换台 | 应用先试当前频道各条线路；用尽后沿频道列表继续找可播放的频道。 |
| 某条线路被隐藏了 | 线路健康探测会在几秒内隔离失效线路，并定期重试、恢复可用的线路；也可在快捷菜单手动切「线路」。 |
| 某个频道反复失败 | 在快捷菜单切「线路」，或打开「详情」看失败原因与首帧耗时拆分。需要特定 UA / Referer 时到 **设置 → 高级 → 请求参数** 填写。 |
| 有画面没声音 | 快捷菜单 →「解码方式」切软件解码，或切换音轨；MP2 音轨已内置软解兜底。 |
| 4K 频道黑屏 | 先等 2–3 秒：4K 首次起播要准备 4K 视频尺寸，反复换台会重建解码器。仍黑屏时切一条线路，或打开「详情」看是否给出明确原因。 |
| 有频道，但没有节目单或回看 | 检查 `tvg-id` 与 XMLTV `channel id` 是否一致；回看需要源提供 catchup 模板且服务端支持。 |
| 换台慢、盒子卡顿 | 关掉「换台预加载」「频道预览」「动态效果」，低内存设备收益最明显。 |
| 数字键跳台没反应 | 首页需连续输入后停顿约 1.6 秒；编号不存在时会落到最接近的一台。 |
| 扫码页面打不开 | 手机与电视需在同一局域网；二维码 5 分钟内有效且只能提交一次；企业网络可能拦截设备互访。 |
| 订阅很多，更新失败 | 单个源失败会回退到上次缓存；可稍后重试「更新订阅」。 |

反馈问题时请提供**设备型号、Android 版本、应用版本与「最近失败原因」**。分享截图或日志前请遮住订阅地址里的账号、密码或令牌。最近一次崩溃会写入应用私有目录的 `last-crash.txt`（已脱敏），可用 `adb shell run-as com.nexttv.rb cat files/last-crash.txt` 导出。

---

<a id="architecture"></a>

## 架构与开发

面向想构建、排查或贡献代码的人，简要说明关键取舍。

### 技术栈

| 类别 | 选型 |
| --- | --- |
| 语言 / 构建 | Kotlin 2.1.21 · Gradle 8.11.1 · JDK 17 |
| UI | Jetpack Compose for TV（`tv-material` 1.1.0） |
| 播放 | AndroidX Media3 1.9.4（ExoPlayer / HLS） |
| 音频 | JLayer 1.0.1.4（MP2 / L1 / L2 软解，自定义 Media3 Renderer） |
| 其他 | Coroutines 1.10.2 · ZXing 3.5.3（二维码，本地渲染）· desugar_jdk_libs |
| 存储 | SharedPreferences + `AtomicFile` JSON 缓存 + Android Keystore 加密 |
| SDK | minSdk 23 · compileSdk / targetSdk 35 · ABI `arm64-v8a` / `armeabi-v7a` |

### 分层与数据流

代码分四块，数据层不依赖 UI，UI 单向消费数据层的可观察状态：

- **数据层（`core/data`）**：M3U / XMLTV 解析、订阅仓库、缓存、导入预算、跨源频道与节目单合并、回看、线路健康与密钥存储。
- **导入预算（`core/io`）**：一条单调截止时间贯穿下载、解压与解析，横切所有外部数据。
- **TV 界面与播放（`core/tv`）**：首页、设置、播放器、播放会话、预加载、解码策略与焦点导航。
- **通用 UI（`core/ui`）**：台标两级缓存、二维码、时间标签等复用组件。

一条订阅的处理链路：`SubscriptionTransport`（UA / Referer、8 MB 上限、gzip）→ `M3uParser`（流式解析、2 万频道上限、稳定 ID）→ 精确合并 + 可选相似合并 → `ChannelRepository`（永久号码、收藏迁移、原子缓存）；节目单走 `XmltvFeedReader`（±31 天窗口、别名归一化）→ `EpgRepository`（多源缓存、优先级解析）。

### 几处关键设计

1. **世代隔离**：每次调谐独占播放器、监听器与任务组，用递增 `tuneSerial` 丢弃迟到回调，旧线路的超时或错误不会污染新会话。
2. **统一恢复预算**：线路轮换、跨频道尝试、解码降级共享同一份额度，额度即当前等待首帧的超时（默认 12 秒，4K 抬到 15 秒）；正常播放与主动暂停不消耗额度，稳定播放 30 秒后才清空失败记录。
3. **导入预算**：单个截止时间约束下载、解压、解析全过程，超时由 watchdog 关闭阻塞读取；体积、节点数、字段长度分层设限。
4. **稳定身份与号码**：频道 ID 由订阅来源与频道身份生成 SHA-256 摘要，刷新、改名或顺序变动后收藏与观看位置不丢；号码一经分配永久保留，合并卡继承成员中的最小号码，数字键查找支持就近落台。
5. **跨源精确合并 + 相似三档**：先按流地址 / `tvg-id` / 名称做无损精确合并，再按可选阈值（标准 0.75、宽松 0.60）合并相似频道；画质按实测分辨率分卡，4K / 8K 不与低画质频道混并。
6. **线路健康**：持续记录线路失败与延迟，几秒内隔离失效线路并定期探测恢复；隐藏的线路不会从列表消失，只是不参与自动选路。探测走低并发、小批量，不阻塞当前播放。
7. **解码能力探测**：按 codec 能力而非名称判断可否硬解；真机 UHD 保持硬件优先，遇到不支持的声道、位深或分辨率会明确降级或给出可读原因。
8. **4K 尺寸预钉**：4K 频道在绑定播放器之前就把视频尺寸钉成 3840×2160，解码器首次绑定的就是 4K 缓冲，避免「先小后大」引发的重建黑屏；45/50/60fps 频道按需对齐显示模式，减少 3:2 抖动。
9. **长按滚台与信息栏**：按住上/下连续滚动时不落台，信息栏常显；松手落台、新画面出画后信息栏再延时收起，避免信息栏与画面抢刷新。
10. **敏感信息加密与脱敏**：订阅 / EPG 地址、Referer 等经 Keystore AES-GCM 加密存入 SharedPreferences，旧版明文在启动时迁移；播放详情与崩溃日志默认隐藏地址。

> Baseline / Startup Profile 已入库（`:baselineprofile` 模块），release 开启 R8 与资源压缩；默认构建不重新生成 Profile。

---

<a id="build"></a>

## 自行构建

**环境**：JDK 17、Android SDK Platform 35 / Build-Tools 35.0.0，用 `ANDROID_HOME` 或 `local.properties` 指定 SDK。

```sh
git clone https://github.com/Ringas/NextTV.git && cd NextTV
bash ./gradlew :app:assembleDebug        # 调试包
```

**发布**：把 [`signing.properties.example`](signing.properties.example) 复制为 `.signing/signing.properties` 并填入本地 PKCS12 信息（密钥库不入库），然后：

```sh
bash ./gradlew :app:packageNextTvRelease
```

版本号集中在 [`version.properties`](version.properties)，每个 `releaseNumber` 独占 10 万个 versionCode 区间：正式版 = `releaseNumber × 100000 + 99999`，Alpha = `releaseNumber × 100000 + run`。因此同一版本内正式包可覆盖 Alpha，升号后新 Alpha 又高于上一版正式包。发布任务会校验 `releaseNumber` 恰好比 `lastPublishedReleaseNumber` 大 1，防止跳号。没有签名配置时 `assembleRelease` 仍能构建，产物为未签名 APK。

### 自动构建与发布

仓库内置 GitHub Actions 工作流（[`.github/workflows/signed-apk.yml`](.github/workflows/signed-apk.yml)）：

- push 与面向 `main` / `dev` 的 PR 都会跑 `test` / `lint` 并编译设备测试 APK，通过后才能进入签名与发布；
- 只有 `main` / `dev` 分支接触签名 Secrets，签名 job 绑定 `release-signing` Environment（可配置 required reviewers）；
- push 产出 Alpha 预发布包，正式包只能通过 `workflow_dispatch` 选择 `build_type=formal` 手动触发；发布后自动创建版本推进 PR；
- 构建后校验 APK 证书 SHA-256 与 versionName / versionCode 一致性，不匹配即失败。

Fork 仓库需在 `release-signing` Environment（或仓库 Secrets）配置 `NEXTTV_KEYSTORE_BASE64` 与 `NEXTTV_SIGNING_PROPERTIES_BASE64`，且证书指纹需与工作流声明一致。

---

<a id="limits"></a>

## 已知限制

- 播放引擎只支持 `http` / `https`，不支持 `rtsp`、`rtp`、`udp`、`rtmp`；导入时会直接跳过这类条目并在源信息里计数。
- 回看受播放源服务端能力限制；`default` 仅在无自定义模板时使用内置占位符。
- 节目单最多 16 个来源；订阅刷新按源隔离、默认 3 路并发，极慢的源仍可能拖长整批。
- 首页暂无搜索入口（数据层已具备按名称 / 分类 / 编号筛选能力）；不支持录制、时移、多屏同播与家长锁。
- 界面文案以简体中文硬编码为主，尚未完成全量 `strings.xml` 抽取与英文翻译；关键台标已补无障碍描述。
- 只发 ARM 包，x86 模拟器需自行改 ABI 过滤后构建；键盘鼠标可用，但焦点与快捷键以遥控器为主设计。

---

<a id="privacy"></a>

## 隐私与安全

- 显式申请的权限只有 `INTERNET` 与 `ACCESS_NETWORK_STATE`（`WAKE_LOCK` 由 Media3 引入）；无统计、无广告、无账号、无远程配置，`allowBackup=false`。
- 订阅、节目单、收藏、解码器历史只存本机应用私有目录；订阅 / EPG 地址与 Referer 用 Keystore AES-256-GCM 加密，崩溃日志会移除 URL userinfo、query 与常见 token 参数。
- 扫码输入是临时局域网页面，5 分钟失效、一次性提交，校验 Host / Origin / Content-Type 并配 CSP 与 `no-store`，不读取也不展示已有订阅。
- 因 IPTV 源大量使用明文 HTTP，应用默认允许明文流量；可在「设置 → 高级」开启「仅 HTTPS」，此后订阅、节目单与播放地址只接受 HTTPS，并拒绝 HTTPS → HTTP 重定向。

---

<a id="contributing"></a>

## 参与贡献

欢迎 Issue 与 Pull Request。提交前请：

1. 跑通 `bash ./gradlew :app:assembleDebug :app:testReleaseUnitTest`；
2. 涉及播放 / 输入 / 焦点的改动尽量在真机验证并附设备型号（不同电视与盒子的解码、显示模式差异很大）；
3. 保持现有分层：解析与策略放 `core/data`、`core/io`，UI 与播放放 `core/tv`；
4. 新增文件保留 `SPDX-License-Identifier: GPL-3.0-only` 头。

Issue 请包含设备型号、Android 版本、应用版本、复现步骤与「最近失败原因」，相关截图请遮住订阅地址与凭据。

---

<a id="license"></a>

## 许可

Next TV 采用 [GNU GPL v3 only](LICENSE)。第三方组件遵循各自许可：AndroidX / Media3 / ZXing 为 Apache-2.0，JLayer 为 LGPL；分发 APK 时请同时遵守上述许可与 GPL 的源码提供义务。

本项目不提供、不托管、不分发任何频道或订阅内容，仅为播放客户端；使用者需自行确保所用播放源合法，并对自己的使用行为负责。