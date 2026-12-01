package com.nexttv.engine

import android.util.Log
import android.view.Surface
import androidx.annotation.Keep

/**
 * JNI bridge to the Rust playback engine (libnexttv_engine.so)
 */
@Keep
object NativeEngine {

    private const val TAG = "NativeEngine"
    @Volatile
    var isLoaded: Boolean = false
        private set

    init {
        try {
            System.loadLibrary("nexttv_engine")
            isLoaded = true
            Log.i(TAG, "libnexttv_engine.so loaded successfully")
        } catch (e: UnsatisfiedLinkError) {
            isLoaded = false
            Log.e(TAG, "Failed to load libnexttv_engine.so – native calls will be no-ops", e)
        }
    }

    @JvmStatic external fun nativeCreate(): Long
    @JvmStatic external fun nativePrepare(handle: Long, url: String): Int
    @JvmStatic external fun nativePlay(handle: Long): Int
    @JvmStatic external fun nativePause(handle: Long): Int
    @JvmStatic external fun nativeStop(handle: Long): Int
    @JvmStatic external fun nativeRelease(handle: Long)
    @JvmStatic external fun nativeSetSurface(handle: Long, surface: Surface?): Int
    @JvmStatic external fun nativeGetState(handle: Long): Int
    @JvmStatic external fun nativeGetStats(handle: Long, out: IntArray): Int
    @JvmStatic external fun nativeGetTimings(handle: Long, out: IntArray): Int

    fun createSafe(): Long {
        if (!isLoaded) return 0L
        return try { nativeCreate() } catch (e: Throwable) {
            Log.e(TAG, "nativeCreate failed", e); 0L
        }
    }

    fun prepareSafe(handle: Long, url: String): Int {
        if (!isLoaded || handle == 0L) return -1
        return try { nativePrepare(handle, url) } catch (e: Throwable) {
            Log.e(TAG, "nativePrepare failed", e); -1
        }
    }

    fun playSafe(handle: Long): Int {
        if (!isLoaded || handle == 0L) return -1
        return try { nativePlay(handle) } catch (e: Throwable) {
            Log.e(TAG, "nativePlay failed", e); -1
        }
    }

    fun pauseSafe(handle: Long): Int {
        if (!isLoaded || handle == 0L) return -1
        return try { nativePause(handle) } catch (e: Throwable) { -1 }
    }

    fun stopSafe(handle: Long): Int {
        if (!isLoaded || handle == 0L) return -1
        return try { nativeStop(handle) } catch (e: Throwable) { -1 }
    }

    fun releaseSafe(handle: Long) {
        if (!isLoaded || handle == 0L) return
        try { nativeRelease(handle) } catch (e: Throwable) {
            Log.e(TAG, "nativeRelease failed", e)
        }
    }

    fun setSurfaceSafe(handle: Long, surface: Surface?): Int {
        if (!isLoaded || handle == 0L) return -1
        return try { nativeSetSurface(handle, surface) } catch (e: Throwable) {
            Log.e(TAG, "nativeSetSurface failed", e); -1
        }
    }
}
