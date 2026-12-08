package dev.screenmirror.receiver

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import dev.screenmirror.common.Protocol
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** Tìm các điện thoại đang chia sẻ trong cùng mạng Wi-Fi (mDNS / DNS-SD). */
class NsdBrowser(context: Context) {
    private val nsd = context.getSystemService(NsdManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var listener: NsdManager.DiscoveryListener? = null

    private val _services = MutableStateFlow<List<NsdServiceInfo>>(emptyList())
    val services: StateFlow<List<NsdServiceInfo>> = _services

    fun start() {
        if (listener != null) return
        val l = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) {
                _services.update { list ->
                    if (list.any { it.serviceName == info.serviceName }) list else list + info
                }
            }
            override fun onServiceLost(info: NsdServiceInfo) {
                _services.update { list -> list.filterNot { it.serviceName == info.serviceName } }
            }
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) { listener = null }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
        }
        listener = l
        nsd.discoverServices(Protocol.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, l)
    }

    fun stop() {
        listener?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        listener = null
        _services.value = emptyList()
    }

    /** Lấy địa chỉ IP của dịch vụ; [onResult] chạy trên main thread (null nếu thất bại). */
    @Suppress("DEPRECATION") // resolveService vẫn hoạt động; API mới chỉ có từ Android 14.
    fun resolve(info: NsdServiceInfo, onResult: (String?) -> Unit) {
        nsd.resolveService(info, object : NsdManager.ResolveListener {
            override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                main.post { onResult(null) }
            }
            override fun onServiceResolved(info: NsdServiceInfo) {
                val host = info.host?.hostAddress
                main.post { onResult(host) }
            }
        })
    }
}
