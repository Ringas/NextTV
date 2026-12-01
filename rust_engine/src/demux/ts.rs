//! MPEG-TS demuxer (simplified skeleton)
//! Real implementation needs PAT/PMT parsing, PES reassembly, PCR, etc.

use super::{Demuxer, MediaPacket, VideoPacket};
use crate::error::{EngineError, Result};

pub struct TsDemuxer {
    buffer: Vec<u8>,
    first_keyframe_found: bool,
    // pid tables, continuity counters, etc. would go here
}

impl TsDemuxer {
    pub fn new() -> Self {
        Self {
            buffer: Vec::with_capacity(256 * 1024),
            first_keyframe_found: false,
        }
    }
}

impl Demuxer for TsDemuxer {
    fn push(&mut self, data: &[u8]) -> Result<()> {
        self.buffer.extend_from_slice(data);

        // TODO: real TS packet parsing (188-byte packets, sync 0x47)
        // For skeleton we just keep the data

        if self.buffer.len() > 2 * 1024 * 1024 {
            // Prevent unbounded growth on bad streams
            self.buffer.drain(..self.buffer.len() / 2);
        }
        Ok(())
    }

    fn pop(&mut self) -> Result<Option<MediaPacket>> {
        // Placeholder: in real code extract complete PES → NALUs
        // and return VideoPacket when a keyframe or P-frame is ready.

        if !self.first_keyframe_found && self.buffer.len() > 10000 {
            // Simulate finding first keyframe quickly
            self.first_keyframe_found = true;
            self.on_first_keyframe();

            let pkt = VideoPacket {
                data: self.buffer[..1024].to_vec(), // fake
                pts_us: 0,
                dts_us: 0,
                is_keyframe: true,
                width: 1920,
                height: 1080,
            };
            return Ok(Some(MediaPacket::Video(pkt)));
        }

        Ok(None)
    }

    fn on_first_keyframe(&mut self) {
        log::info!("TsDemuxer: first keyframe found – ready for fast start");
    }
}