package com.nexttv.engine

import android.util.Log
import android.view.Surface
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class PlayerEngine {

    enum class State {
        Idle, Connecting, Buffering, Playing, Paused, Error, Stopped, NativeUnavailable
    }

    data class Stats(
        val bitrateKbps: Int = 0,
        val fps: Float = 0f,
        val width: Int = 0,
        val height: Int = 0,
        val bufferMs: Int = 0,
        val isHardware: Boolean = false
    )

    data class StartupTimings(
        val connectMs: Int = 0,
        val firstKeyframeMs: Int = 0,
        val decoderInitMs: Int = 0,
        val firstFrameMs: Int = 0
    )

    private var handle: Long = 0L

    private val _state = MutableStateFlow(
        if (NativeEngine.isLoaded) State.Idle else State.NativeUnavailable
    )
    val state: StateFlow<State> = _state.asStateFlow()

    private val _stats = MutableStateFlow(Stats())
    val stats: StateFlow<Stats> = _stats.asStateFlow()

    val isNativeAvailable: Boolean get() = NativeEngine.isLoaded
    val isActive: Boolean get() = handle != 0L

    fun create() {
        if (!NativeEngine.isLoaded) {
            _state.value = State.NativeUnavailable
            Log.w(TAG, "create() but native library not loaded")
            return
        }
        if (handle != 0L) return
        handle = NativeEngine.createSafe()
        _state.value = if (handle != 0L) State.Idle else State.Error
        Log.i(TAG, "create() handle=$handle")
    }

    fun prepare(url: String) {
        ensureCreated()
        if (handle == 0L) return
        val ret = NativeEngine.prepareSafe(handle, url)
        _state.value = if (ret == 0) State.Connecting else State.Error
        Log.i(TAG, "prepare($url) → $ret")
    }

    fun play() {
        ensureCreated()
        if (handle == 0L) return
        val ret = NativeEngine.playSafe(handle)
        if (ret == 0) _state.value = State.Playing
        Log.i(TAG, "play() → $ret")
    }

    fun pause() {
        if (handle == 0L) return
        if (NativeEngine.pauseSafe(handle) == 0) _state.value = State.Paused
    }

    fun stop() {
        if (handle == 0L) return
        NativeEngine.stopSafe(handle)
        _state.value = State.Stopped
    }

    fun setSurface(surface: Surface?) {
        if (handle == 0L) return
        val ret = NativeEngine.setSurfaceSafe(handle, surface)
        Log.i(TAG, "setSurface → $ret")
    }

    fun release() {
        if (handle == 0L) return
        NativeEngine.releaseSafe(handle)
        handle = 0L
        _state.value = State.Idle
        Log.i(TAG, "release()")
    }

    fun refreshStats() {
        if (handle == 0L || !NativeEngine.isLoaded) return
        val arr = IntArray(6)
        if (NativeEngine.nativeGetStats(handle, arr) == 0) {
            _stats.value = Stats(
                bitrateKbps = arr[0],
                fps = arr[1] / 100f,
                width = arr[2],
                height = arr[3],
                bufferMs = arr[4],
                isHardware = arr[5] == 1
            )
        }
    }

    fun getTimings(): StartupTimings {
        if (handle == 0L || !NativeEngine.isLoaded) return StartupTimings()
        val arr = IntArray(4)
        return if (NativeEngine.nativeGetTimings(handle, arr) == 0) {
            StartupTimings(arr[0], arr[1], arr[2], arr[3])
        } else StartupTimings()
    }

    private fun ensureCreated() {
        if (handle == 0L) create()
    }

    companion object {
        private const val TAG = "PlayerEngine"
    }
}
