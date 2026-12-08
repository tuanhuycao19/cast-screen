package dev.screenmirror.sender

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.content.IntentCompat
import dev.screenmirror.common.Handshake
import dev.screenmirror.common.NetUtils
import dev.screenmirror.common.Protocol
import dev.screenmirror.common.TouchEvent
import dev.screenmirror.common.VideoPacket
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread
import kotlin.math.max
import kotlin.math.min

/**
 * Foreground service: quay màn hình bằng MediaProjection, nén H.264 và phát qua TCP
 * cho tablet đang kết nối. Mỗi lần chỉ phục vụ một tablet.
 */
class ScreenCaptureService : Service() {

    companion object {
        private const val TAG = "ScreenCapture"
        const val ACTION_START = "dev.screenmirror.START"
        const val ACTION_STOP = "dev.screenmirror.STOP"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_DATA = "data"

        private const val CHANNEL_ID = "capture"
        private const val NOTIFICATION_ID = 1
        private const val MAX_SIDE = 1920
        private const val BIT_RATE = 8_000_000
        private const val FRAME_RATE = 60

        private val _status = MutableStateFlow("Chưa chia sẻ")
        val status: StateFlow<String> = _status
        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running
    }

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var serverSocket: ServerSocket? = null
    @Volatile private var clientSocket: Socket? = null
    @Volatile private var stopped = false
    private var nsdListener: NsdManager.RegistrationListener? = null
    private var width = 0
    private var height = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> stopSelf()
            ACTION_START -> if (projection == null) start(intent)
        }
        return START_NOT_STICKY
    }

    private fun start(intent: Intent) {
        // Android 14+: phải vào foreground (type mediaProjection) TRƯỚC khi lấy MediaProjection.
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
        val data = IntentCompat.getParcelableExtra(intent, EXTRA_DATA, Intent::class.java)
        val mp = data?.let { getSystemService(MediaProjectionManager::class.java).getMediaProjection(resultCode, it) }
        if (mp == null) {
            _status.value = "Không lấy được quyền quay màn hình"
            stopSelf()
            return
        }
        // Android 14+ bắt buộc đăng ký callback trước khi tạo VirtualDisplay.
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() = stopSelf()
        }, Handler(Looper.getMainLooper()))
        projection = mp

        computeVideoSize()
        // Tạo VirtualDisplay MỘT lần (Android 14 không cho tạo lại); mỗi tablet mới chỉ đổi Surface.
        virtualDisplay = mp.createVirtualDisplay(
            "ScreenMirror", width, height, resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, null, null, null,
        )
        _running.value = true
        thread(name = "mirror-server") { serverLoop() }
    }

    /** Thu nhỏ để cạnh dài nhất ≤ MAX_SIDE, làm tròn về bội số 16 cho bộ mã hoá. */
    private fun computeVideoSize() {
        val m = realScreenMetrics()
        val scale = min(1f, MAX_SIDE.toFloat() / max(m.widthPixels, m.heightPixels))
        width = (m.widthPixels * scale).toInt() / 16 * 16
        height = (m.heightPixels * scale).toInt() / 16 * 16
    }

    private fun serverLoop() {
        try {
            val ss = ServerSocket(Protocol.PORT)
            serverSocket = ss
            registerNsd()
            while (!stopped) {
                _status.value = "Đang chờ tablet • ${NetUtils.localIpv4() ?: "không có Wi-Fi"}:${Protocol.PORT}"
                val socket = ss.accept()
                clientSocket = socket
                serveClient(socket)
                clientSocket = null
            }
        } catch (e: IOException) {
            if (!stopped) {
                Log.e(TAG, "Server lỗi", e)
                _status.value = "Lỗi: ${e.message}"
            }
        }
    }

    private fun serveClient(socket: Socket) {
        socket.tcpNoDelay = true
        _status.value = "Đang phát tới ${socket.inetAddress.hostAddress}"
        val out = DataOutputStream(BufferedOutputStream(socket.getOutputStream(), 64 * 1024))
        val input = DataInputStream(BufferedInputStream(socket.getInputStream()))

        val encoder = createEncoder()
        val inputSurface = encoder.createInputSurface()
        encoder.start()
        virtualDisplay?.surface = inputSurface

        // Luồng nhận thao tác chạm từ tablet.
        thread(name = "mirror-control") {
            try {
                while (true) {
                    val event = TouchEvent.read(input)
                    // Nếu người dùng chưa bật dịch vụ Trợ năng thì bỏ qua thao tác.
                    ControlAccessibilityService.instance?.onRemoteTouch(event)
                }
            } catch (_: IOException) {
            } finally {
                runCatching { socket.close() }
            }
        }

        try {
            Handshake(width, height).write(out)
            val info = MediaCodec.BufferInfo()
            while (!stopped && !socket.isClosed) {
                val index = encoder.dequeueOutputBuffer(info, 100_000)
                if (index < 0) continue
                if (info.size > 0) {
                    val buffer = encoder.getOutputBuffer(index)!!
                    buffer.position(info.offset)
                    buffer.limit(info.offset + info.size)
                    var flags = 0
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) flags = flags or Protocol.FLAG_CONFIG
                    if (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0) flags = flags or Protocol.FLAG_KEY_FRAME
                    VideoPacket.write(out, flags, info.presentationTimeUs, buffer)
                }
                encoder.releaseOutputBuffer(index, false)
            }
        } catch (e: Exception) {
            Log.i(TAG, "Tablet ngắt kết nối: ${e.message}")
        } finally {
            runCatching { virtualDisplay?.surface = null }
            runCatching { encoder.stop() }
            encoder.release()
            inputSurface.release()
            runCatching { socket.close() }
        }
    }

    private fun createEncoder(): MediaCodec {
        val format = MediaFormat.createVideoFormat(Protocol.MIME, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE)
            setInteger(MediaFormat.KEY_FRAME_RATE, FRAME_RATE)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            // Màn hình đứng yên vẫn gửi khung hình định kỳ (đơn vị µs).
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000L)
            setInteger(MediaFormat.KEY_PRIORITY, 0) // realtime
        }
        return MediaCodec.createEncoderByType(Protocol.MIME).apply {
            configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        }
    }

    private fun registerNsd() {
        val info = NsdServiceInfo().apply {
            serviceName = "ScreenMirror ${Build.MODEL}"
            serviceType = Protocol.SERVICE_TYPE
            port = Protocol.PORT
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {}
            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                Log.w(TAG, "Đăng ký NSD thất bại: $errorCode")
            }
            override fun onServiceUnregistered(info: NsdServiceInfo) {}
            override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) {}
        }
        nsdListener = listener
        getSystemService(NsdManager::class.java).registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
    }

    private fun buildNotification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Chia sẻ màn hình", NotificationManager.IMPORTANCE_LOW))
        val stopIntent = PendingIntent.getService(
            this, 0, Intent(this, ScreenCaptureService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_slideshow)
            .setContentTitle("Đang chia sẻ màn hình sang tablet")
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Dừng", stopIntent).build())
            .build()
    }

    override fun onDestroy() {
        stopped = true
        nsdListener?.let { runCatching { getSystemService(NsdManager::class.java).unregisterService(it) } }
        runCatching { serverSocket?.close() }
        runCatching { clientSocket?.close() }
        virtualDisplay?.release()
        virtualDisplay = null
        projection?.stop()
        projection = null
        _running.value = false
        _status.value = "Đã dừng"
        super.onDestroy()
    }
}
