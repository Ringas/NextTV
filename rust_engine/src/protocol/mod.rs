//! Protocol handling: HTTP-TS, HLS, FLV, RTMP, RTSP, Multicast...
//! 
//! This module only does network I/O and format detection.
//! Actual demux is done in the demux module.

pub mod http_ts;
// pub mod hls;
// pub mod flv;
// pub mod rtsp;

use crate::error::{EngineError, Result};

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ProtocolKind {
    HttpTs,
    Hls,
    HttpFlv,
    Rtmp,
    Rtsp,
    UdpMulticast,
    Unknown,
}

/// Detect protocol from URL and optional first bytes
pub fn detect_protocol(url: &str, probe: Option<&[u8]>) -> ProtocolKind {
    let lower = url.to_lowercase();

    if lower.starts_with("udp://") || lower.starts_with("rtp://") {
        return ProtocolKind::UdpMulticast;
    }
    if lower.starts_with("rtsp://") || lower.starts_with("rtsps://") {
        return ProtocolKind::Rtsp;
    }
    if lower.starts_with("rtmp://") || lower.starts_with("rtmps://") {
        return ProtocolKind::Rtmp;
    }
    if lower.contains(".m3u8") || lower.contains("m3u8?") {
        return ProtocolKind::Hls;
    }
    if lower.contains(".flv") {
        return ProtocolKind::HttpFlv;
    }

    // Probe first bytes if available
    if let Some(data) = probe {
        if data.len() >= 4 {
            // MPEG-TS sync byte 0x47
            if data[0] == 0x47 {
                return ProtocolKind::HttpTs;
            }
            // FLV signature "FLV"
            if data.starts_with(b"FLV") {
                return ProtocolKind::HttpFlv;
            }
        }
    }

    // Default fallback for http(s)
    if lower.starts_with("http://") || lower.starts_with("https://") {
        return ProtocolKind::HttpTs;
    }

    ProtocolKind::Unknown
}

pub trait ProtocolHandler: Send {
    fn open(&mut self, url: &str) -> Result<()>;
    fn read(&mut self, buf: &mut [u8]) -> Result<usize>;
    fn close(&mut self);
}