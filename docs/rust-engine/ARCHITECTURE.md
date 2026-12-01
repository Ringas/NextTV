# NextTV Hybrid Architecture

## Goals
- Fast startup (target < 400ms on mid-range boxes)
- Low CPU / memory / heat
- High compatibility with difficult IPTV sources
- Clean separation: Kotlin UI + Rust engine

## Directory Layout

```
NextTV-Hybrid/
├── android/                 # Kotlin + Compose Android TV app
│   └── app/
├── rust_engine/             # Rust core
│   ├── Cargo.toml
│   └── src/
│       ├── lib.rs
│       ├── api.rs           # C ABI for JNI
│       ├── session.rs
│       ├── protocol/
│       ├── demux/
│       ├── bitstream/
│       ├── clock/
│       ├── decoder/         # MediaCodec bridge
│       ├── stats.rs
│       └── error.rs
└── docs/
```

## Build Flow (high level)

1. Build Rust → `libnexttv_engine.so` (armeabi-v7a / arm64-v8a)
2. Copy .so into Android `app/src/main/jniLibs/`
3. Kotlin loads library and calls C ABI via JNI
4. Surface is passed from Compose/AndroidView to Rust
5. Rust demuxes and feeds MediaCodec → Surface

## Key Design Decisions

- **Generation counter** in session prevents stale callbacks after rapid channel switches
- **Hardware decode only by default** – soft decode is explicit fallback
- **First-keyframe-first** strategy for minimal time-to-first-frame
- **Zero-copy video path** after demux
- Network stack stays on Android side (certificates, proxy, HTTP/2 for free)

## Next Implementation Steps

See the main README for prioritized tasks.