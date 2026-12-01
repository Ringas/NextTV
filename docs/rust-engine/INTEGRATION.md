# Rust Engine 与现有 NextTV 工程的集成说明

## 目录落位

| 内容 | 路径 |
|------|------|
| Rust 引擎源码 | `rust_engine/`（仓库根目录） |
| 构建脚本 | `rust_engine/build.sh` → 产出到 `app/src/main/jniLibs/` |
| Kotlin JNI 封装 | `app/src/main/java/com/nexttv/engine/NativeEngine.kt` |
| Kotlin 高层封装 | `app/src/main/java/com/nexttv/engine/PlayerEngine.kt` |
| 可选 C++ JNI 胶水 | `app/src/main/cpp/nexttv_jni.cpp`（若不用 Rust 直接导出 JNI 可忽略） |
| 规格与文档 | `docs/rust-engine/` |

现有播放逻辑仍在 `com.nexttv.core.tv`（PlaybackSession、PlayerScreen、PlaybackPreloader 等）。  
Rust 引擎作为**可选/并行**通路引入，Phase 1 不替换 Media3 主路径。

## 推荐接入方式（不破坏现有行为）

1. 继续默认使用现有 Media3 播放。
2. 增加设置项或调试开关：`useRustEngine`（默认 false）。
3. 在 `PlaybackSession` / 播放入口根据开关选择：
   - `false` → 现有 ExoPlayer/Media3 路径
   - `true` → `PlayerEngine`（Rust）路径
4. 信息面板可同时展示 Rust 的 `StartupTimings` 与是否硬解，便于对比。

## 构建 so

```bash
export ANDROID_NDK_HOME=/path/to/ndk
cd rust_engine
./build.sh
# 生成：
#   app/src/main/jniLibs/arm64-v8a/libnexttv_engine.so
#   app/src/main/jniLibs/armeabi-v7a/libnexttv_engine.so
```

`app/build.gradle.kts` 中确认 `jniLibs` 会被打包（默认 `src/main/jniLibs` 即可）。

## 包名

Kotlin 侧统一使用：`com.nexttv.engine`  
与现有 `com.nexttv.core.tv` 并存，避免大规模改名。

## 下一步

详见 `AI_DEVELOPMENT_SPEC.md` 与 `NEXT_STEPS.md`。  
AI / 开发者应优先完成：loadLibrary 成功 → HTTP-TS 出画 → 信息面板展示 first_frame_ms。

---

## 换台预热与 Rust 引擎

完整策略见 `AI_DEVELOPMENT_SPEC.md` 第 10 节。此处为与现有 `PlaybackPreloader` / 设置项衔接的要点。

### 原则

- **保留**现有换台预热设置与实现，不要删除。  
- **保留**「换台保留上一画面」（与预热无关，建议始终可用）。  
- Rust 作为主路径后：预热**默认关闭或仅下一台**；Media3 路径可维持现有默认。  
- 低配 / 内存紧张时自动关闭预热。

### 与现有代码的关系

- 现网预热逻辑在 `com.nexttv.core.tv`（如 `PlaybackPreloader`、换台策略相关类）。  
- 引入 `useRustEngine`（或等价开关）后：
  - Media3：可继续走现有 Preloader 策略。  
  - Rust：优先依赖单路起播速度；若开启预热，只做**轻预热**（预连 / 到关键帧为止），并严格限制并发与生命周期（generation）。  
- 预热失败不得影响正播；正播与预热会话必须隔离。

### 产品默认值建议

| 路径 | 预热默认 |
|------|----------|
| Media3 | 保持现有或「仅下一台」 |
| Rust | 关闭，或最多「仅下一台」 |

用户仍可在设置中手动打开更激进的预热。
