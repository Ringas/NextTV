/**
 * Thin JNI glue between Kotlin and the Rust C ABI.
 *
 * Build this together with libnexttv_engine.so (or let the Rust cdylib
 * export the JNI symbols directly if preferred).
 */

#include <jni.h>
#include <android/native_window_jni.h>
#include <android/log.h>

#define LOG_TAG "NextTV-JNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

// Rust C ABI (from api.rs)
extern "C" {
    long nexttv_player_create();
    int  nexttv_player_prepare(long handle, const char* url);
    int  nexttv_player_play(long handle);
    int  nexttv_player_pause(long handle);
    int  nexttv_player_stop(long handle);
    void nexttv_player_release(long handle);
    int  nexttv_player_set_surface(long handle, void* surface);
    unsigned char nexttv_player_get_state(long handle);
    int  nexttv_player_get_stats(long handle, void* out);
    int  nexttv_player_get_timings(long handle, void* out);
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_nexttv_engine_NativeEngine_nativeCreate(JNIEnv*, jclass) {
    return nexttv_player_create();
}

extern "C" JNIEXPORT jint JNICALL
Java_com_nexttv_engine_NativeEngine_nativePrepare(JNIEnv* env, jclass, jlong handle, jstring url) {
    const char* c_url = env->GetStringUTFChars(url, nullptr);
    int ret = nexttv_player_prepare(handle, c_url);
    env->ReleaseStringUTFChars(url, c_url);
    return ret;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_nexttv_engine_NativeEngine_nativePlay(JNIEnv*, jclass, jlong handle) {
    return nexttv_player_play(handle);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_nexttv_engine_NativeEngine_nativePause(JNIEnv*, jclass, jlong handle) {
    return nexttv_player_pause(handle);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_nexttv_engine_NativeEngine_nativeStop(JNIEnv*, jclass, jlong handle) {
    return nexttv_player_stop(handle);
}

extern "C" JNIEXPORT void JNICALL
Java_com_nexttv_engine_NativeEngine_nativeRelease(JNIEnv*, jclass, jlong handle) {
    nexttv_player_release(handle);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_nexttv_engine_NativeEngine_nativeSetSurface(JNIEnv* env, jclass, jlong handle, jobject surface) {
    if (surface == nullptr) {
        return nexttv_player_set_surface(handle, nullptr);
    }
    ANativeWindow* window = ANativeWindow_fromSurface(env, surface);
    // Note: ownership and release of ANativeWindow must be handled carefully in production
    return nexttv_player_set_surface(handle, window);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_nexttv_engine_NativeEngine_nativeGetState(JNIEnv*, jclass, jlong handle) {
    return nexttv_player_get_state(handle);
}

// Simplified stats – production code should use a proper struct matching CPlayerStats
extern "C" JNIEXPORT jint JNICALL
Java_com_nexttv_engine_NativeEngine_nativeGetStats(JNIEnv* env, jclass, jlong handle, jintArray out) {
    // Placeholder: real implementation would call nexttv_player_get_stats and copy fields
    jint* arr = env->GetIntArrayElements(out, nullptr);
    if (arr) {
        arr[0] = 0; // bitrate
        arr[1] = 0; // fps*100
        arr[2] = 0; // width
        arr[3] = 0; // height
        arr[4] = 0; // buffer
        arr[5] = 1; // is_hardware
        env->ReleaseIntArrayElements(out, arr, 0);
    }
    return 0;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_nexttv_engine_NativeEngine_nativeGetTimings(JNIEnv* env, jclass, jlong handle, jintArray out) {
    jint* arr = env->GetIntArrayElements(out, nullptr);
    if (arr) {
        arr[0] = 0;
        arr[1] = 0;
        arr[2] = 0;
        arr[3] = 0;
        env->ReleaseIntArrayElements(out, arr, 0);
    }
    return 0;
}