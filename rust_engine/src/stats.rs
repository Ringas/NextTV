use std::time::Duration;

/// Real-time playback statistics (exposed to Android info panel)
#[derive(Debug, Clone, Default)]
pub struct PlayerStats {
    pub bitrate_kbps: u32,
    pub fps: f32,
    pub width: u32,
    pub height: u32,
    pub buffer_ms: u32,
    pub packet_loss: f32,
    pub decoder_name: String,      // e.g. "MediaCodec-H.265" or "Software"
    pub is_hardware: bool,
    pub dropped_frames: u64,
}

/// Detailed startup timing for debugging / optimization
#[derive(Debug, Clone, Default)]
pub struct StartupTimings {
    pub connect_ms: u32,           // from prepare to first byte
    pub first_keyframe_ms: u32,    // time to find first keyframe
    pub decoder_init_ms: u32,
    pub first_frame_ms: u32,       // total from prepare to first rendered frame
    pub total_from_touch_ms: u32,  // if using connect-on-touch
}

impl StartupTimings {
    pub fn record_connect(&mut self, d: Duration) {
        self.connect_ms = d.as_millis() as u32;
    }

    pub fn record_keyframe(&mut self, d: Duration) {
        self.first_keyframe_ms = d.as_millis() as u32;
    }

    pub fn record_first_frame(&mut self, d: Duration) {
        self.first_frame_ms = d.as_millis() as u32;
    }
}