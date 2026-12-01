//! NextTV Rust Playback Engine
//!
//! Core goals: fast startup, low CPU/memory, high source compatibility.
//! Video path: Network → Demux → MediaCodec (HW) → Surface (zero-copy)

pub mod api;
pub mod protocol;
pub mod demux;
pub mod bitstream;
pub mod clock;
pub mod decoder;
pub mod session;
pub mod stats;
pub mod error;

#[cfg(target_os = "android")]
pub mod jni_bridge;

pub use error::EngineError;
pub use session::{PlayerSession, PlaybackState};
pub use stats::PlayerStats;

use std::sync::Once;

static INIT: Once = Once::new();

/// Initialize logging. Safe to call multiple times.
#[no_mangle]
pub extern "C" fn nexttv_engine_init_logger() {
    INIT.call_once(|| {
        #[cfg(target_os = "android")]
        {
            android_logger::init_once(
                android_logger::Config::default()
                    .with_max_level(log::LevelFilter::Debug)
                    .with_tag("NextTV-Engine"),
            );
        }
        #[cfg(not(target_os = "android"))]
        {
            // Desktop / CI: just print to stderr
            eprintln!("[NextTV-Engine] initialized (non-Android build)");
        }
        log::info!("NextTV Rust Engine initialized");
    });
}