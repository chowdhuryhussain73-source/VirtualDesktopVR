package com.vdvr.client.net

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import com.vdvr.client.decode.HardwareVideoDecoder
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

data class StreamConfig(
    val mode: String,
    val codec: String,
    val atlasW: Int,
    val atlasH: Int,
    val monitors: Int,
    val fps: Int
)

data class CursorState(
    val monitorIdx: Int = 0,
    val visible: Boolean = false,
    val xNorm: Float = 0.5f,
    val yNorm: Float = 0.5f
)

data class StreamTelemetry(
    val fps: Float = 0f,
    val kbps: Float = 0f,
    val rttMs: Long = 0L,
    val codec: String = "-",
    val monitors: Int = 1,
    val status: String = "Disconnected"
)

/**
 * TCP framed client implementing PROTOCOL.md (12-byte big-endian header).
 */
class StreamClient(
    private val onConnected: () -> Unit,
    private val onDisconnected: (String) -> Unit,
    private val onConfig: (StreamConfig) -> Unit,
    private val onJpegFrame: (Bitmap) -> Unit,
    private val onH264Frame: (ByteArray, Long, Boolean) -> Unit,
    private val onCursor: (CursorState) -> Unit,
    private val onTelemetry: (StreamTelemetry) -> Unit
) {

    private val executor = Executors.newCachedThreadPool()
    private val running = AtomicBoolean(false)

    @Volatile
    private var socket: Socket? = null

    @Volatile
    private var outStream: DataOutputStream? = null

    @Volatile
    private var currentConfig = StreamConfig("single", "jpeg", 1920, 1080, 1, 30)

    @Volatile
    private var latestRttMs: Long = 0L

    fun connect(host: String, port: Int, pin: String) {
        disconnect()
        running.set(true)
        executor.execute {
            try {
                val s = Socket()
                s.tcpNoDelay = true
                s.connect(InetSocketAddress(host, port), 5000)
                socket = s
                val input = DataInputStream(BufferedInputStream(s.getInputStream(), 256 * 1024))
                val output = DataOutputStream(s.getOutputStream())
                outStream = output

                // Send CLIENT_HELLO with device decoder capability
                val (maxW, maxH) = HardwareVideoDecoder.maxSupportedAvcSize()
                val hello = JSONObject().apply {
                    put("codec", "auto")
                    put("maxW", maxW)
                    put("maxH", maxH)
                    put("pin", pin)
                }.toString().toByteArray(Charsets.UTF_8)
                sendFrame(output, MSG_CLIENT_HELLO, hello)

                onConnected()
                startPingLoop()

                var frames = 0
                var bytes = 0L
                var statStart = SystemClock.elapsedRealtime()

                val bmpOpts = BitmapFactory.Options().apply {
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }

                while (running.get()) {
                    val msgType = input.readUnsignedByte()
                    val flags = input.readUnsignedByte()
                    input.readUnsignedShort() // reserved
                    val length = input.readInt()
                    val ptsMs = input.readInt().toLong() and 0xFFFFFFFFL

                    if (length < 0 || length > 16 * 1024 * 1024) break
                    val payload = ByteArray(length)
                    if (length > 0) input.readFully(payload)

                    when (msgType) {
                        MSG_CONFIG -> {
                            val j = JSONObject(String(payload, Charsets.UTF_8))
                            currentConfig = StreamConfig(
                                mode = j.optString("mode", "single"),
                                codec = j.optString("codec", "jpeg"),
                                atlasW = j.optInt("atlasW", 1920),
                                atlasH = j.optInt("atlasH", 1080),
                                monitors = j.optInt("monitors", 1),
                                fps = j.optInt("fps", 30)
                            )
                            onConfig(currentConfig)
                        }
                        MSG_JPEG_FRAME -> {
                            val bmp = BitmapFactory.decodeByteArray(payload, 0, payload.size, bmpOpts)
                            if (bmp != null) {
                                onJpegFrame(bmp)
                                frames++
                                bytes += payload.size + 12
                            }
                        }
                        MSG_H264_NAL -> {
                            val isKey = (flags and 0x01) != 0
                            onH264Frame(payload, ptsMs * 1000L, isKey)
                            frames++
                            bytes += payload.size + 12
                        }
                        MSG_CURSOR -> {
                            if (payload.size >= 8) {
                                val mon = payload[0].toInt() and 0xFF
                                val vis = (payload[1].toInt() and 0xFF) != 0
                                val xn = (((payload[2].toInt() and 0xFF) shl 8) or (payload[3].toInt() and 0xFF)) / 65535f
                                val yn = (((payload[4].toInt() and 0xFF) shl 8) or (payload[5].toInt() and 0xFF)) / 65535f
                                onCursor(CursorState(mon, vis, xn, yn))
                            }
                        }
                        MSG_PONG -> {
                            if (payload.size == 8) {
                                var sentMs = 0L
                                for (i in 0 until 8) {
                                    sentMs = (sentMs shl 8) or (payload[i].toLong() and 0xFFL)
                                }
                                latestRttMs = (SystemClock.elapsedRealtime() - sentMs).coerceAtLeast(0L)
                            }
                        }
                        MSG_AUTH_ERROR -> {
                            val msg = String(payload, Charsets.UTF_8)
                            disconnectInternal("Auth failed: $msg")
                            return@execute
                        }
                    }

                    val now = SystemClock.elapsedRealtime()
                    val elapsed = now - statStart
                    if (elapsed >= 1000L) {
                        val fps = frames * 1000f / elapsed
                        val kbps = (bytes / 1024f) * 1000f / elapsed
                        onTelemetry(
                            StreamTelemetry(
                                fps = fps,
                                kbps = kbps,
                                rttMs = latestRttMs,
                                codec = currentConfig.codec.uppercase(),
                                monitors = currentConfig.monitors,
                                status = "Connected"
                            )
                        )
                        frames = 0
                        bytes = 0L
                        statStart = now
                    }
                }
                disconnectInternal("Connection closed")
            } catch (t: Throwable) {
                disconnectInternal(t.message ?: "Unable to connect")
            }
        }
    }

    private fun startPingLoop() {
        executor.execute {
            val buf = ByteArray(8)
            while (running.get()) {
                val os = outStream ?: break
                val now = SystemClock.elapsedRealtime()
                for (i in 7 downTo 0) {
                    buf[i] = ((now ushr ((7 - i) * 8)) and 0xFFL).toByte()
                }
                try {
                    synchronized(os) {
                        sendFrame(os, MSG_PING, buf)
                    }
                } catch (_: Throwable) {
                    break
                }
                try {
                    Thread.sleep(1500L)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
    }

    private fun sendFrame(os: DataOutputStream, type: Int, payload: ByteArray) {
        os.writeByte(type)
        os.writeByte(0)
        os.writeShort(0)
        os.writeInt(payload.size)
        os.writeInt(0)
        if (payload.isNotEmpty()) os.write(payload)
        os.flush()
    }

    fun disconnect() {
        running.set(false)
        try {
            socket?.close()
        } catch (_: Throwable) {
        }
        socket = null
        outStream = null
    }

    private fun disconnectInternal(reason: String) {
        val wasRunning = running.getAndSet(false)
        try {
            socket?.close()
        } catch (_: Throwable) {
        }
        socket = null
        outStream = null
        if (wasRunning) onDisconnected(reason)
    }

    fun release() {
        disconnect()
        executor.shutdownNow()
    }

    companion object {
        private const val MSG_CONFIG = 0x01
        private const val MSG_H264_NAL = 0x02
        private const val MSG_JPEG_FRAME = 0x03
        private const val MSG_CURSOR = 0x04
        private const val MSG_CLIENT_HELLO = 0x05
        private const val MSG_PING = 0x07
        private const val MSG_PONG = 0x08
        private const val MSG_AUTH_ERROR = 0x09
    }
}
