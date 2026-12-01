use crate::error::{EngineError, Result};
use crate::stats::{PlayerStats, StartupTimings};
use parking_lot::RwLock;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::Arc;
use std::time::Instant;

/// Playback state machine
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(u8)]
pub enum PlaybackState {
    Idle = 0,
    Connecting = 1,
    Buffering = 2,
    Playing = 3,
    Paused = 4,
    Error = 5,
    Stopped = 6,
}

/// One independent playback session.
/// Design: generation counter prevents late callbacks from old sessions.
pub struct PlayerSession {
    pub id: u64,
    generation: AtomicU64,
    state: RwLock<PlaybackState>,
    released: AtomicBool,
    start_time: Instant,
    timings: RwLock<StartupTimings>,
    stats: RwLock<PlayerStats>,
    url: RwLock<Option<String>>,
    // In real implementation these would hold:
    // - protocol handle
    // - demuxer
    // - decoder bridge
    // - clock
}

static SESSION_COUNTER: AtomicU64 = AtomicU64::new(1);

impl PlayerSession {
    pub fn new() -> Arc<Self> {
        let id = SESSION_COUNTER.fetch_add(1, Ordering::Relaxed);
        Arc::new(Self {
            id,
            generation: AtomicU64::new(1),
            state: RwLock::new(PlaybackState::Idle),
            released: AtomicBool::new(false),
            start_time: Instant::now(),
            timings: RwLock::new(StartupTimings::default()),
            stats: RwLock::new(PlayerStats::default()),
            url: RwLock::new(None),
        })
    }

    pub fn generation(&self) -> u64 {
        self.generation.load(Ordering::Acquire)
    }

    pub fn bump_generation(&self) -> u64 {
        self.generation.fetch_add(1, Ordering::AcqRel) + 1
    }

    pub fn state(&self) -> PlaybackState {
        *self.state.read()
    }

    pub fn set_state(&self, new_state: PlaybackState) {
        *self.state.write() = new_state;
    }

    pub fn is_released(&self) -> bool {
        self.released.load(Ordering::Acquire)
    }

    pub fn prepare(&self, url: &str) -> Result<()> {
        if self.is_released() {
            return Err(EngineError::SessionReleased);
        }

        let gen = self.bump_generation();
        self.set_state(PlaybackState::Connecting);
        *self.url.write() = Some(url.to_string());
        *self.timings.write() = StartupTimings::default();

        log::info!("[Session {}] prepare gen={} url={}", self.id, gen, url);

        // TODO: real implementation
        // 1. protocol::open(url)
        // 2. demux start
        // 3. find first keyframe → notify FirstFrame

        Ok(())
    }

    pub fn play(&self) -> Result<()> {
        if self.is_released() {
            return Err(EngineError::SessionReleased);
        }
        self.set_state(PlaybackState::Playing);
        log::info!("[Session {}] play", self.id);
        Ok(())
    }

    pub fn pause(&self) -> Result<()> {
        if self.is_released() {
            return Err(EngineError::SessionReleased);
        }
        self.set_state(PlaybackState::Paused);
        Ok(())
    }

    pub fn stop(&self) -> Result<()> {
        self.bump_generation(); // invalidate in-flight work
        self.set_state(PlaybackState::Stopped);
        *self.url.write() = None;
        Ok(())
    }

    pub fn release(&self) {
        self.bump_generation();
        self.released.store(true, Ordering::Release);
        self.set_state(PlaybackState::Stopped);
        log::info!("[Session {}] released", self.id);
    }

    pub fn stats(&self) -> PlayerStats {
        self.stats.read().clone()
    }

    pub fn timings(&self) -> StartupTimings {
        self.timings.read().clone()
    }

    pub fn update_stats<F>(&self, f: F)
    where
        F: FnOnce(&mut PlayerStats),
    {
        f(&mut self.stats.write());
    }
}