package dev.screenmirror.common

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.NetworkInterface
import java.nio.ByteBuffer

/**
 * Giao thức TCP đơn giản giữa điện thoại (sender, làm server) và tablet (receiver, làm client).
 *
 * Server → client:
 *   Handshake:   int MAGIC, int width, int height
 *   VideoPacket: int flags, long ptsUs, int size, byte[size]   (lặp lại)
 *
 * Client → server:
 *   TouchEvent:  byte MSG_TOUCH, byte action, float x, float y  (x, y chuẩn hoá 0..1)
 */
object Protocol {
    const val PORT = 27183
    const val SERVICE_TYPE = "_screenmirror._tcp"
    const val MAGIC = 0x534D5231 // "SMR1"
    const val MIME = "video/avc"

    const val FLAG_CONFIG = 1
    const val FLAG_KEY_FRAME = 2
    const val MAX_PACKET_SIZE = 16 * 1024 * 1024

    const val MSG_TOUCH: Byte = 1
    const val TOUCH_DOWN: Byte = 0
    const val TOUCH_MOVE: Byte = 1
    const val TOUCH_UP: Byte = 2
}

data class Handshake(val width: Int, val height: Int) {
    fun write(out: DataOutputStream) {
        out.writeInt(Protocol.MAGIC)
        out.writeInt(width)
        out.writeInt(height)
        out.flush()
    }

    companion object {
        fun read(input: DataInputStream): Handshake {
            if (input.readInt() != Protocol.MAGIC) throw IOException("Thiết bị kia không chạy ScreenMirror")
            return Handshake(input.readInt(), input.readInt())
        }
    }
}

class VideoPacket(val flags: Int, val ptsUs: Long, val data: ByteArray) {
    companion object {
        /** Ghi phần còn lại (position..limit) của [buffer]. */
        fun write(out: DataOutputStream, flags: Int, ptsUs: Long, buffer: ByteBuffer) {
            val bytes = ByteArray(buffer.remaining())
            buffer.get(bytes)
            out.writeInt(flags)
            out.writeLong(ptsUs)
            out.writeInt(bytes.size)
            out.write(bytes)
            out.flush()
        }

        fun read(input: DataInputStream): VideoPacket {
            val flags = input.readInt()
            val pts = input.readLong()
            val size = input.readInt()
            if (size < 0 || size > Protocol.MAX_PACKET_SIZE) throw IOException("Gói tin không hợp lệ: $size byte")
            val data = ByteArray(size)
            input.readFully(data)
            return VideoPacket(flags, pts, data)
        }
    }
}

data class TouchEvent(val action: Byte, val x: Float, val y: Float) {
    fun write(out: DataOutputStream) {
        out.writeByte(Protocol.MSG_TOUCH.toInt())
        out.writeByte(action.toInt())
        out.writeFloat(x)
        out.writeFloat(y)
        out.flush()
    }

    companion object {
        fun read(input: DataInputStream): TouchEvent {
            val type = input.readByte()
            if (type != Protocol.MSG_TOUCH) throw IOException("Loại tin nhắn không rõ: $type")
            return TouchEvent(input.readByte(), input.readFloat(), input.readFloat())
        }
    }
}

object NetUtils {
    /** Địa chỉ IPv4 trong mạng LAN của máy (vd 192.168.1.23), hoặc null. */
    fun localIpv4(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .firstOrNull { it.isSiteLocalAddress }
            ?.hostAddress
    }.getOrNull()
}
