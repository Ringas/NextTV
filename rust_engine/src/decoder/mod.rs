//! Decoder bridge – talks to Android MediaCodec via JNI.
//!
//! Real implementation will:
//! 1. Receive ANativeWindow / Surface from Java
//! 2. Create MediaCodec decoder (prefer hardware)
//! 3. Configure with CSD (SPS/PPS)
//! 4. Queue input buffers, release output to Surface

use crate::error::{EngineError, Result};
use std::os::raw::c_void;

pub struct MediaCodecBridge {
    surface: Option<*mut c_void>,
    // In real code: MediaCodec jobject, input/output buffers, etc.
    configured: bool,
}

impl MediaCodecBridge {
    pub fn new() -> Self {
        Self {
            surface: None,
            configured: false,
        }
    }

    pub fn set_surface(&mut self, surface: *mut c_void) {
        self.surface = if surface.is_null() { None } else { Some(surface) };
    }

    pub fn configure_h264(&mut self, _sps: &[u8], _pps: &[u8], _width: u32, _height: u32) -> Result<()> {
        if self.surface.is_none() {
            return Err(EngineError::SurfaceNotSet);
        }
        // TODO: JNI call to create & configure MediaCodec
        // Prefer "video/avc" with hardware flag
        self.configured = true;
        log::info!("MediaCodec configured for H.264 (hardware preferred)");
        Ok(())
    }

    pub fn configure_h265(&mut self, _vps: &[u8], _sps: &[u8], _pps: &[u8], _width: u32, _height: u32) -> Result<()> {
        if self.surface.is_none() {
            return Err(EngineError::SurfaceNotSet);
        }
        self.configured = true;
        log::info!("MediaCodec configured for H.265 (hardware preferred)");
        Ok(())
    }

    pub fn queue_video(&mut self, _data: &[u8], _pts_us: i64, _is_keyframe: bool) -> Result<()> {
        if !self.configured {
            return Err(EngineError::Decoder("not configured".into()));
        }
        // TODO: queueInputBuffer
        Ok(())
    }

    pub fn release(&mut self) {
        self.configured = false;
        self.surface = None;
    }
}

// Safety: surface pointer is only used on the thread that owns the MediaCodec
unsafe impl Send for MediaCodecBridge {}