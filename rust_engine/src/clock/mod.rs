//! Simple clock & sync for live streams.
//! Live priority: low latency > perfect A/V sync.

use std::time::{Duration, Instant};

pub struct PlaybackClock {
    start: Instant,
    base_pts_us: i64,
    playback_rate: f64,     // 1.0 normal, 0.92 for catch-up
}

impl PlaybackClock {
    pub fn new() -> Self {
        Self {
            start: Instant::now(),
            base_pts_us: 0,
            playback_rate: 1.0,
        }
    }

    pub fn set_rate(&mut self, rate: f64) {
        self.playback_rate = rate.clamp(0.5, 2.0);
    }

    pub fn reset(&mut self, pts_us: i64) {
        self.start = Instant::now();
        self.base_pts_us = pts_us;
        self.playback_rate = 1.0;
    }

    /// Returns how late/early a packet is (positive = late)
    pub fn latency_us(&self, pts_us: i64) -> i64 {
        let elapsed_us = self.start.elapsed().as_micros() as i64;
        let expected = self.base_pts_us + (elapsed_us as f64 * self.playback_rate) as i64;
        pts_us - expected
    }
}