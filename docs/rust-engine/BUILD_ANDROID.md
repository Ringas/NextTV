# 构建 Android 可用的 libnexttv_engine.so

## 1. 环境要求

- Rust 1.75+（推荐 1.80+）
- Android NDK r25c 或更新
- `cargo-ndk`（推荐）

```bash
# 安装 Rust 目标
rustup target add aarch64-linux-android armv7-linux-androideabi

# 安装 cargo-ndk
cargo install cargo-ndk
```

## 2. 设置 NDK

```bash
export ANDROID_NDK_HOME=/path/to/Android/Sdk/ndk/26.x.x   # 改成你的实际路径
# 或
export NDK_HOME=...
```

## 3. 一键构建并复制到 Android 工程

```bash
cd rust_engine
./build.sh
```

成功后会生成：

```
app/src/main/jniLibs/
├── arm64-v8a/libnexttv_engine.so
└── armeabi-v7a/libnexttv_engine.so
```

## 4. Android 工程最小配置

### build.gradle.kts (app 级) 关键注意点

```kotlin
android {
    defaultConfig {
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    // 如果不用 CMake，只使用预编译 .so，不需要 externalNativeBuild
    sourceSets {
        getByName("main") {
            jniLibs.srcDirs("src/main/jniLibs")
        }
    }
}
```

### 验证 so 能被加载

在任意 Activity / Application 里：

```kotlin
try {
    System.loadLibrary("nexttv_engine")
    Log.i("NextTV", "Native library loaded successfully")
} catch (e: UnsatisfiedLinkError) {
    Log.e("NextTV", "Failed to load native library", e)
}
```

或直接使用已有的 `NativeEngine` / `PlayerEngine`，它们在 `init` 时会尝试 load。

## 5. 常见问题

| 问题 | 处理 |
|------|------|
| `UnsatisfiedLinkError: dlopen failed` | 检查 abi 是否匹配（64 位设备用 arm64-v8a） |
| 找不到 `JNI_OnLoad` / native 方法 | 确认包名是 `com.nexttv.engine.NativeEngine`，方法名完全一致 |
| 链接错误 / undefined symbol | 用 `cargo ndk` 重新编译，不要混用不同 NDK 版本的产物 |
| 桌面 `cargo check` 失败 | 正常，android_logger / jni 只在 Android 目标下启用 |

## 6. 推荐验证顺序

1. `./build.sh` 成功产出两个 .so
2. Android Studio 同步工程，Run 到真机/模拟器
3. logcat 过滤 `NextTV` / `NextTV-Engine`，看到 “JNI_OnLoad” 和 “Native library loaded”
4. 调用 `PlayerEngine().create()` 不再崩溃

完成以上四步，A 阶段（交叉编译 + JNI 可加载）就达成了。
