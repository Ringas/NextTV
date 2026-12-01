//! Public C ABI for Android JNI / uniFFI
//! 
//! Keep this layer thin and stable.

use crate::session::{PlayerSession, PlaybackState};
use crate::stats::{PlayerStats, StartupTimings};
use crate::error::EngineError;
use once_cell::sync::Lazy;
use parking_lot::Mutex;
use std::collections::HashMap;
use std::sync::Arc;
use std::ffi::{c_char, CStr, CString};
use std::os::raw::c_void;

/// Opaque handle returned to Java/Kotlin
pub type PlayerHandle = u64;

static PLAYERS: Lazy<Mutex<HashMap<PlayerHandle, Arc<PlayerSession>>>> =
    Lazy::new(|| Mutex::new(HashMap::new()));

static NEXT_HANDLE: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(1);

fn get_player(handle: PlayerHandle) -> Result<Arc<PlayerSession>, EngineError> {
    PLAYERS
        .lock()
        .get(&handle)
        .cloned()
        .ok_or(EngineError::SessionReleased)
}

// ---------------------------------------------------------------------------
// C ABI
// ---------------------------------------------------------------------------

/// Create a new player session. Returns handle (>0) or 0 on failure.
#[no_mangle]
pub extern "C" fn nexttv_player_create() -> PlayerHandle {
    crate::nexttv_engine_init_logger();

    let session = PlayerSession::new();
    let handle = NEXT_HANDLE.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
    PLAYERS.lock().insert(handle, session);
    log::info!("Created player handle={}", handle);
    handle
}

/// Prepare (start connecting). url must be valid UTF-8 C string.
#[no_mangle]
pub extern "C" fn nexttv_player_prepare(handle: PlayerHandle, url: *const c_char) -> i32 {
    if url.is_null() {
        return -1;
    }
    let url_str = unsafe { CStr::from_ptr(url) }.to_string_lossy();

    match get_player(handle) {
        Ok(player) => match player.prepare(&url_str) {
            Ok(()) => 0,
            Err(e) => {
                log::error!("prepare failed: {}", e);
                -2
            }
        },
        Err(_) => -3,
    }
}

#[no_mangle]
pub extern "C" fn nexttv_player_play(handle: PlayerHandle) -> i32 {
    match get_player(handle) {
        Ok(p) => p.play().map(|_| 0).unwrap_or(-1),
        Err(_) => -1,
    }
}

#[no_mangle]
pub extern "C" fn nexttv_player_pause(handle: PlayerHandle) -> i32 {
    match get_player(handle) {
        Ok(p) => p.pause().map(|_| 0).unwrap_or(-1),
        Err(_) => -1,
    }
}

#[no_mangle]
pub extern "C" fn nexttv_player_stop(handle: PlayerHandle) -> i32 {
    match get_player(handle) {
        Ok(p) => p.stop().map(|_| 0).unwrap_or(-1),
        Err(_) => -1,
    }
}

#[no_mangle]
pub extern "C" fn nexttv_player_release(handle: PlayerHandle) {
    if let Some(player) = PLAYERS.lock().remove(&handle) {
        player.release();
        log::info!("Released player handle={}", handle);
    }
}

/// Get current state as u8 (see PlaybackState)
#[no_mangle]
pub extern "C" fn nexttv_player_get_state(handle: PlayerHandle) -> u8 {
    get_player(handle)
        .map(|p| p.state() as u8)
        .unwrap_or(PlaybackState::Error as u8)
}

/// Set Android Surface (passed as raw pointer from JNI)
/// In real code this will be ANativeWindow* or jobject Surface
#[no_mangle]
pub extern "C" fn nexttv_player_set_surface(
    handle: PlayerHandle,
    surface: *mut c_void,
) -> i32 {
    if surface.is_null() {
        log::warn!("set_surface received null");
        return -1;
    }
    match get_player(handle) {
        Ok(_player) => {
            // TODO: store surface / ANativeWindow and configure MediaCodec
            log::info!("Surface set for handle={}", handle);
            0
        }
        Err(_) => -1,
    }
}

// ---------------------------------------------------------------------------
// Stats helpers (simplified – real version would fill structs via out-params)
// ---------------------------------------------------------------------------

#[repr(C)]
pub struct CPlayerStats {
    pub bitrate_kbps: u32,
    pub fps: f32,
    pub width: u32,
    pub height: u32,
    pub buffer_ms: u32,
    pub is_hardware: u8,
    pub decoder_name: [u8; 64],
}

#[no_mangle]
pub extern "C" fn nexttv_player_get_stats(
    handle: PlayerHandle,
    out: *mut CPlayerStats,
) -> i32 {
    if out.is_null() {
        return -1;
    }
    match get_player(handle) {
        Ok(player) => {
            let stats = player.stats();
            unsafe {
                (*out).bitrate_kbps = stats.bitrate_kbps;
                (*out).fps = stats.fps;
                (*out).width = stats.width;
                (*out).height = stats.height;
                (*out).buffer_ms = stats.buffer_ms;
                (*out).is_hardware = stats.is_hardware as u8;

                let name = stats.decoder_name.as_bytes();
                let len = name.len().min(63);
                (*out).decoder_name[..len].copy_from_slice(&name[..len]);
                (*out).decoder_name[len] = 0;
            }
            0
        }
        Err(_) => -1,
    }
}

#[repr(C)]
pub struct CStartupTimings {
    pub connect_ms: u32,
    pub first_keyframe_ms: u32,
    pub decoder_init_ms: u32,
    pub first_frame_ms: u32,
}

#[no_mangle]
pub extern "C" fn nexttv_player_get_timings(
    handle: PlayerHandle,
    out: *mut CStartupTimings,
) -> i32 {
    if out.is_null() {
        return -1;
    }
    match get_player(handle) {
        Ok(player) => {
            let t = player.timings();
            unsafe {
                (*out).connect_ms = t.connect_ms;
                (*out).first_keyframe_ms = t.first_keyframe_ms;
                (*out).decoder_init_ms = t.decoder_init_ms;
                (*out).first_frame_ms = t.first_frame_ms;
            }
            0
        }
        Err(_) => -1,
    }
}