package com.nexttv.core.tv

import androidx.media3.common.PlaybackException
import com.nexttv.net.StreamHttpStatusException
import java.net.UnknownHostException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackFailureTest {
    @Test
    fun resolvesHttpStatusFromNestedCause() {
        val error = IllegalStateException(StreamHttpStatusException(403))
        assertEquals("线路拒绝访问（HTTP 403）", playbackFailureMessage(error))
    }

    @Test
    fun usesSpecificNetworkCauseBeforeGenericPlayerCode() {
        val error = IllegalStateException("Source error", UnknownHostException("Internal host"))
        assertEquals(
            "无法解析播放源域名",
            playbackFailureMessage(error, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED),
        )
    }

    @Test
    fun fallsBackToChineseWithoutExposingRawErrorMessage() {
        val error = IllegalStateException("Raw error")
        assertEquals("播放时发生未知错误", playbackFailureMessage(error, PlaybackException.ERROR_CODE_UNSPECIFIED))
        assertEquals("无法打开播放源", playbackFailureMessage(error))
    }

    @Test
    fun deviceUnsupportedContainerAndCodecAreDefinitive() {
        val codes = listOf(
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        )
        codes.forEach { code ->
            assertTrue("error code $code", isUnsupportedDeviceErrorCode(code))
        }
        assertFalse(isUnsupportedDeviceErrorCode(PlaybackException.ERROR_CODE_TIMEOUT))
        assertTrue(isDefinitiveRouteFailure(UnsupportedPlaybackProtocol()))
        assertFalse(isDefinitiveRouteFailure(IllegalStateException("temporary")))
    }

    /**
     * 连接层不通要单列：重试同一个地址没有意义（实测白等 8 秒才报「无法连接到播放源」），
     * 所以它该放行跳台；但它不该把线路拉进隐藏组——网关可能只是拒了一下。
     */
    @Test
    fun unreachableRouteIsItsOwnClass() {
        assertTrue(isUnreachableRoute(java.net.ConnectException("refused")))
        assertTrue(isUnreachableRoute(UnknownHostException("no such host")))
        assertTrue(isUnreachableRoute(java.net.NoRouteToHostException("unreachable")))
        // 藏在几层包装里也要认出来，Media3 会套两层以上。
        assertTrue(isUnreachableRoute(IllegalStateException("wrap", java.io.IOException(java.net.ConnectException("refused")))))
        // 读超时可能是上游只是慢，不能当不可达，否则一条能播的线会被判成死的。
        assertFalse(isUnreachableRoute(java.net.SocketTimeoutException("read timed out")))
        assertFalse(isUnreachableRoute(IllegalStateException("temporary")))
        // 和「判死」分开：连接被拒不是判死依据。
        assertFalse(isDefinitiveRouteFailure(java.net.ConnectException("refused")))
    }
}
