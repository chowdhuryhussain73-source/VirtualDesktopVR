package com.vdvr.client.decode

import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaFormat
import android.view.Surface

/**
 * Zero-copy hardware H.264 decoder (MediaCodec -> SurfaceTexture -> GL_TEXTURE_EXTERNAL_OES).
 * Ready for both future native C++ AMD AMF host and FFmpeg H.264 streams.
 */
class HardwareVideoDecoder {

    private var codec: MediaCodec? = null
    private val bufferInfo = MediaCodec.BufferInfo()

    @Volatile
    var isRunning = false
        private set

    fun start(surface: Surface, width: Int, height: Int): Boolean {
        stop()
        return try {
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                setInteger(MediaFormat.KEY_PRIORITY, 0)
            }
            val c = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            c.configure(format, surface, null, 0)
            c.start()
            codec = c
            isRunning = true
            true
        } catch (_: Throwable) {
            stop()
            false
        }
    }

    fun feedAccessUnit(data: ByteArray, ptsUs: Long, isKeyframe: Boolean) {
        val c = codec ?: return
        if (!isRunning) return
        try {
            val inIdx = c.dequeueInputBuffer(4_000L)
            if (inIdx >= 0) {
                val buf = c.getInputBuffer(inIdx)
                buf?.clear()
                buf?.put(data)
                val flags = if (isKeyframe) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                c.queueInputBuffer(inIdx, 0, data.size, ptsUs, flags)
            }
            // Drain immediately to minimize glass-to-glass latency
            var outIdx = c.dequeueOutputBuffer(bufferInfo, 0L)
            while (outIdx >= 0) {
                c.releaseOutputBuffer(outIdx, true)
                outIdx = c.dequeueOutputBuffer(bufferInfo, 0L)
            }
        } catch (_: Throwable) {
        }
    }

    fun stop() {
        isRunning = false
        try {
            codec?.stop()
        } catch (_: Throwable) {
        }
        try {
            codec?.release()
        } catch (_: Throwable) {
        }
        codec = null
    }

    companion object {
        fun maxSupportedAvcSize(): Pair<Int, Int> {
            return try {
                val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
                for (info in list.codecInfos) {
                    if (info.isEncoder) continue
                    if (info.supportedTypes.none { it.equals(MediaFormat.MIMETYPE_VIDEO_AVC, ignoreCase = true) }) continue
                    val caps = info.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).videoCapabilities ?: continue
                    val w = caps.supportedWidths.upper
                    val h = caps.supportedHeights.upper
                    if (w >= 3840 && h >= 2160) return 3840 to 2160
                    if (w >= 2560 && h >= 1440) return 2560 to 1440
                }
                1920 to 1080
            } catch (_: Throwable) {
                1920 to 1080
            }
        }
    }
}
