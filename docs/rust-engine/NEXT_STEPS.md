# 下一步具体行动清单

## 1. 环境准备
- 安装 Rust + Android NDK
- `rustup target add aarch64-linux-android armv7-linux-androideabi`
- 配置 `.cargo/config.toml` 指定 NDK linker
- 或使用 `cargo-ndk` 简化交叉编译

## 2. 让 Rust 库能编译
当前骨架在桌面环境可以 `cargo check`，但 android_logger 在非 Android 目标上可能有问题。
可先用 `cfg` 把 android_logger 改成可选，或直接在 Android 目标上编译。

## 3. 打通 JNI
- 把 `nexttv_jni.cpp` 加入 Android 的 CMakeLists / ndk-build
- 或者让 Rust 直接用 `jni` crate 实现 `Java_com_nexttv_...` 函数（更推荐长期方案）
- 确认 `System.loadLibrary("nexttv_engine")` 能成功

## 4. 最小可运行 Demo
- 在 Compose 中放 `AndroidView({ SurfaceView(it) })`
- Surface 创建后调用 `engine.setSurface(surface)`
- 准备一个简单的 HTTP-TS 测试源
- 调用 `prepare` → `play`，观察 logcat 中的 Rust 日志

## 5. 填充核心逻辑（按优先级）
1. 真实 HTTP 拉流（可先在 Kotlin 侧用 OkHttp 拉数据再喂给 Rust demux，降低第一阶段复杂度）
2. TS demux + 第一关键帧检测
3. MediaCodec 配置与送帧
4. 第一帧回调 → Kotlin 更新 UI / 信息面板
5. 起播耗时统计展示

## 6. 性能与兼容性打磨
- 强制硬解 + 失败明确提示
- 无 IDR / 时间戳问题处理
- 换台预热：Rust 路径默认关闭或仅下一台，功能保留；低配自动关闭（见 AI_DEVELOPMENT_SPEC §10）
- 多线路 / 回看接口预留

## 建议的第一周目标
「能在真机上点一个频道 → 看到画面（哪怕只是测试源）→ 信息面板能显示是否硬解和起播耗时」
