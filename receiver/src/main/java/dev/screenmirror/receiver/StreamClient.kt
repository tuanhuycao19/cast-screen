package dev.screenmirror.receiver

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface
import dev.screenmirror.common.Handshake
import dev.screenmirror.common.Protocol
import dev.screenmirror.common.TouchEvent
import dev.screenmirror.common.VideoPacket
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors

/**
 * Kết nối tới điện thoại, giải mã H.264 rồi vẽ thẳng lên [Surface], đồng thời gửi thao tác chạm.
 * Gọi [start] khi Surface sẵn sàng, [stop] khi Surface bị huỷ, [release] khi không dùng nữa.
 */
class StreamClient {
    private val main = Handler(Looper.getMainLooper())
    private val sender = Executors.newSingleThreadExecutor()
    @Volatile private var session: Session? = null

    fun start(
        host: String,
        surface: Surface,
        onVideoSize: (width: Int, height: Int) -> Unit,
        onClosed: (error: String?) -> Unit,
    ) {
        stop()
        session = Session(host, surface, onVideoSize, onClosed).also { it.start() }
    }

    fun stop() {
        session?.let {
            it.close()
            runCatching { it.join(1000) }
        }
        session = null
    }

    fun release() {
        stop()
        sender.shutdown()
    }

    fun sendTouch(action: Byte, x: Float, y: Float) {
        val s = session ?: return
        sender.execute { s.send(TouchEvent(action, x, y)) }
    }

    private inner class Session(
        private val host: String,
        private val surface: Surface,
        private val onVideoSize: (Int, Int) -> Unit,
        private val onClosed: (String?) -> Unit,
    ) : Thread("mirror-stream") {
        @Volatile private var closed = false
        @Volatile private var socket: Socket? = null
        @Volatile private var out: DataOutputStream? = null

        fun close() {
            closed = true
            runCatching { socket?.close() }
        }

        fun send(event: TouchEvent) {
            val o = out ?: return
            runCatching { synchronized(o) { event.write(o) } }
        }

        override fun run() {
            var decoder: MediaCodec? = null
            var error: String? = null
            try {
                val sock = Socket().also { socket = it }
                sock.tcpNoDelay = true
                sock.connect(InetSocketAddress(host, Protocol.PORT), 5000)
                if (closed) return
                out = DataOutputStream(BufferedOutputStream(sock.getOutputStream()))
                val input = DataInputStream(BufferedInputStream(sock.getInputStream(), 256 * 1024))

                val hs = Handshake.read(input)
                main.post { if (!closed) onVideoSize(hs.width, hs.height) }

                val dec = MediaCodec.createDecoderByType(Protocol.MIME).also { decoder = it }
                val format = MediaFormat.createVideoFormat(Protocol.MIME, hs.width, hs.height).apply {
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, hs.width * hs.height)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                        dec.codecInfo.getCapabilitiesForType(Protocol.MIME)
                            .isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency)
                    ) {
                        setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                    }
                }
                dec.configure(format, surface, null, 0)
                dec.start()

                val info = MediaCodec.BufferInfo()
                while (!closed) {
                    val packet = VideoPacket.read(input)
                    var index: Int
                    do {
                        drainOutput(dec, info)
                        index = dec.dequeueInputBuffer(10_000)
                    } while (index < 0 && !closed)
                    if (index < 0) break

                    val buffer = dec.getInputBuffer(index)!!
                    buffer.clear()
                    buffer.put(packet.data)
                    val flags = if (packet.flags and Protocol.FLAG_CONFIG != 0) MediaCodec.BUFFER_FLAG_CODEC_CONFIG else 0
                    dec.queueInputBuffer(index, 0, packet.data.size, packet.ptsUs, flags)
                    drainOutput(dec, info)
                }
            } catch (e: Exception) {
                if (!closed) {
                    Log.w("StreamClient", "Mất kết nối", e)
                    error = e.message ?: e.javaClass.simpleName
                }
            } finally {
                runCatching { decoder?.stop() }
                runCatching { decoder?.release() }
                runCatching { socket?.close() }
                out = null
                if (!closed) {
                    closed = true
                    main.post { onClosed(error) }
                }
            }
        }

        /** Đưa mọi khung hình đã giải mã lên màn hình ngay (không đợi theo pts → độ trễ thấp nhất). */
        private fun drainOutput(dec: MediaCodec, info: MediaCodec.BufferInfo) {
            while (true) {
                val index = dec.dequeueOutputBuffer(info, 0)
                when {
                    index >= 0 -> dec.releaseOutputBuffer(index, true)
                    index == MediaCodec.INFO_TRY_AGAIN_LATER -> return
                    // INFO_OUTPUT_FORMAT_CHANGED / BUFFERS_CHANGED: lặp tiếp.
                }
            }
        }
    }
}
