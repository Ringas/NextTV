//! Demux layer – the most critical part for startup speed & compatibility.
//!
//! Responsibility:
//! - Parse TS / FLV / fMP4
//! - Extract video/audio access units
//! - Locate first decodable keyframe as early as possible
//! - Handle common broken streams (no IDR, open GOP, bad timestamps...)

pub mod ts;
// pub mod flv;

use crate::error::Result;

#[derive(Debug, Clone)]
pub struct VideoPacket {
    pub data: Vec<u8>,          // Annex-B or length-prefixed NALUs
    pub pts_us: i64,
    pub dts_us: i64,
    pub is_keyframe: bool,
    pub width: u32,
    pub height: u32,
}

#[derive(Debug, Clone)]
pub struct AudioPacket {
    pub data: Vec<u8>,
    pub pts_us: i64,
    pub sample_rate: u32,
    pub channels: u8,
}

pub enum MediaPacket {
    Video(VideoPacket),
    Audio(AudioPacket),
    // Subtitle future
}

pub trait Demuxer: Send {
    /// Feed raw bytes from protocol
    fn push(&mut self, data: &[u8]) -> Result<()>;

    /// Pop next complete packet (or None if need more data)
    fn pop(&mut self) -> Result<Option<MediaPacket>>;

    /// Called when first keyframe is found – critical for fast start
    fn on_first_keyframe(&mut self) {}
}