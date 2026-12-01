//! Real JNI entry points used by Kotlin NativeEngine.
//! Only compiled when target_os = "android".

use jni::objects::{JClass, JObject, JString};
use jni::sys::{jint, jlong, jobject};
use jni::JNIEnv;
use std::ffi::c_void;

use crate::api::{
    nexttv_player_create, nexttv_player_get_state, nexttv_player_get_stats,
    nexttv_player_get_timings, nexttv_player_pause, nexttv_player_play,
    nexttv_player_prepare, nexttv_player_release, nexttv_player_set_surface,
    nexttv_player_stop, CPlayerStats, CStartupTimings,
};

/// JNI_OnLoad – called when System.loadLibrary succeeds
#[no_mangle]
pub extern "system" fn JNI_OnLoad(
    vm: *mut jni::sys::JavaVM,
    _reserved: *mut c_void,
) -> jint {
    crate::nexttv_engine_init_logger();
    log::info!("JNI_OnLoad: NextTV engine loaded");

    // We can cache the JavaVM here if needed later for callbacks
    let _ = vm;
    jni::sys::JNI_VERSION_1_6
}

#[no_mangle]
pub extern "system" fn Java_com_nexttv_engine_NativeEngine_nativeCreate(
    _env: JNIEnv,
    _class: JClass,
) -> jlong {
    nexttv_player_create() as jlong
}

#[no_mangle]
pub extern "system" fn Java_com_nexttv_engine_NativeEngine_nativePrepare<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
    url: JString<'local>,
) -> jint {
    let url_str: String = match env.get_string(&url) {
        Ok(s) => s.into(),
        Err(_) => return -1,
    };
    // Use the C ABI which takes *const c_char
    let c_string = std::ffi::CString::new(url_str).unwrap_or_default();
    nexttv_player_prepare(handle as u64, c_string.as_ptr())
}

#[no_mangle]
pub extern "system" fn Java_com_nexttv_engine_NativeEngine_nativePlay(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jint {
    nexttv_player_play(handle as u64)
}

#[no_mangle]
pub extern "system" fn Java_com_nexttv_engine_NativeEngine_nativePause(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jint {
    nexttv_player_pause(handle as u64)
}

#[no_mangle]
pub extern "system" fn Java_com_nexttv_engine_NativeEngine_nativeStop(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jint {
    nexttv_player_stop(handle as u64)
}

#[no_mangle]
pub extern "system" fn Java_com_nexttv_engine_NativeEngine_nativeRelease(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    nexttv_player_release(handle as u64);
}

#[no_mangle]
pub extern "system" fn Java_com_nexttv_engine_NativeEngine_nativeSetSurface(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    surface: JObject,
) -> jint {
    if surface.is_null() {
        return nexttv_player_set_surface(handle as u64, std::ptr::null_mut());
    }

    // Convert Android Surface to ANativeWindow*
    // We need the ANativeWindow_fromSurface function from android native
    // For the skeleton we just pass the raw jobject pointer; real code should use:
    //   let window = unsafe { ANativeWindow_fromSurface(env.get_raw(), surface.into_raw()) };
    let raw = surface.into_raw() as *mut c_void;
    nexttv_player_set_surface(handle as u64, raw)
}

#[no_mangle]
pub extern "system" fn Java_com_nexttv_engine_NativeEngine_nativeGetState(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jint {
    nexttv_player_get_state(handle as u64) as jint
}

#[no_mangle]
pub extern "system" fn Java_com_nexttv_engine_NativeEngine_nativeGetStats(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    out: jni::objects::JIntArray,
) -> jint {
    let mut stats = CPlayerStats {
        bitrate_kbps: 0,
        fps: 0.0,
        width: 0,
        height: 0,
        buffer_ms: 0,
        is_hardware: 0,
        decoder_name: [0; 64],
    };

    let ret = nexttv_player_get_stats(handle as u64, &mut stats);
    if ret != 0 {
        return ret;
    }

    let values = [
        stats.bitrate_kbps as i32,
        (stats.fps * 100.0) as i32,
        stats.width as i32,
        stats.height as i32,
        stats.buffer_ms as i32,
        stats.is_hardware as i32,
    ];

    if let Err(e) = env.set_int_array_region(&out, 0, &values) {
        log::error!("Failed to write stats array: {:?}", e);
        return -1;
    }
    0
}

#[no_mangle]
pub extern "system" fn Java_com_nexttv_engine_NativeEngine_nativeGetTimings(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    out: jni::objects::JIntArray,
) -> jint {
    let mut timings = CStartupTimings {
        connect_ms: 0,
        first_keyframe_ms: 0,
        decoder_init_ms: 0,
        first_frame_ms: 0,
    };

    let ret = nexttv_player_get_timings(handle as u64, &mut timings);
    if ret != 0 {
        return ret;
    }

    let values = [
        timings.connect_ms as i32,
        timings.first_keyframe_ms as i32,
        timings.decoder_init_ms as i32,
        timings.first_frame_ms as i32,
    ];

    if let Err(e) = env.set_int_array_region(&out, 0, &values) {
        log::error!("Failed to write timings array: {:?}", e);
        return -1;
    }
    0
}