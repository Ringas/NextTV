// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil

/**
 * Playback can start before Media3 has ever queried the codec list. That first
 * query is a binder + MediaCodecList pass and sits directly on the tune path.
 * Warm the common live formats once the home screen is already idle, never on
 * the first frame and never on the playback looper.
 */
internal object CodecWarmup {
 @OptIn(UnstableApi::class)
 fun warm() {
  for (mime in listOf("video/avc", "video/hevc", "audio/mp4a-latm", "audio/mpeg")) {
   runCatching { MediaCodecUtil.warmDecoderInfoCache(mime, false, false) }
  }
 }
}
