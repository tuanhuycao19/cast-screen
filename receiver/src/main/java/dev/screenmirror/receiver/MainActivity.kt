package dev.screenmirror.receiver

import android.annotation.SuppressLint
import android.net.nsd.NsdServiceInfo
import android.os.Bundle
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import dev.screenmirror.common.Protocol

class MainActivity : ComponentActivity() {

    private lateinit var browser: NsdBrowser

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        browser = NsdBrowser(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        setContent {
            MaterialTheme {
                var host by rememberSaveable { mutableStateOf<String?>(null) }
                var message by rememberSaveable { mutableStateOf<String?>(null) }

                val current = host
                SideEffect { applyImmersiveMode(current != null) }
                if (current == null) {
                    ConnectScreen(
                        browser = browser,
                        message = message,
                        onConnect = { host = it; message = null },
                        onMessage = { message = it },
                    )
                } else {
                    MirrorScreen(current) { error ->
                        host = null
                        message = error?.let { "Mất kết nối: $it" }
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        browser.start()
    }

    override fun onStop() {
        browser.stop()
        super.onStop()
    }

    private fun applyImmersiveMode(enabled: Boolean) {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        if (enabled) {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }
}

@Composable
private fun ConnectScreen(
    browser: NsdBrowser,
    message: String?,
    onConnect: (String) -> Unit,
    onMessage: (String) -> Unit,
) {
    val services by browser.services.collectAsState()
    var manualIp by rememberSaveable { mutableStateOf("") }

    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("ScreenMirror – Tablet", style = MaterialTheme.typography.headlineSmall)
            message?.let { Text(it, color = MaterialTheme.colorScheme.error) }

            Text("Điện thoại tìm thấy trong mạng Wi-Fi", style = MaterialTheme.typography.titleMedium)
            if (services.isEmpty()) {
                Text("Đang tìm… Hãy bấm \"Bắt đầu chia sẻ\" trên điện thoại.")
            }
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(services, key = { it.serviceName }) { info: NsdServiceInfo ->
                    Card(
                        Modifier.fillMaxWidth().clickable {
                            browser.resolve(info) { ip ->
                                if (ip != null) onConnect(ip) else onMessage("Không lấy được địa chỉ của ${info.serviceName}")
                            }
                        },
                    ) {
                        Text(info.serviceName, Modifier.padding(16.dp))
                    }
                }
            }

            Text("Hoặc nhập IP hiện trên điện thoại", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = manualIp,
                    onValueChange = { manualIp = it.trim() },
                    label = { Text("VD: 192.168.1.23") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Button(onClick = { onConnect(manualIp) }, enabled = manualIp.isNotEmpty()) { Text("Kết nối") }
            }
        }
    }
}

@SuppressLint("ClickableViewAccessibility")
@Composable
private fun MirrorScreen(host: String, onExit: (error: String?) -> Unit) {
    val client = remember { StreamClient() }
    var ratio by remember { mutableStateOf(9f / 16f) }

    DisposableEffect(Unit) { onDispose { client.release() } }
    BackHandler { onExit(null) }

    Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        AndroidView(
            modifier = Modifier.aspectRatio(ratio),
            factory = { context ->
                SurfaceView(context).apply {
                    holder.addCallback(object : SurfaceHolder.Callback {
                        override fun surfaceCreated(holder: SurfaceHolder) {
                            client.start(
                                host, holder.surface,
                                onVideoSize = { w, h -> ratio = w.toFloat() / h },
                                onClosed = onExit,
                            )
                        }
                        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}
                        override fun surfaceDestroyed(holder: SurfaceHolder) = client.stop()
                    })
                    setOnTouchListener { view, event ->
                        val action = when (event.actionMasked) {
                            MotionEvent.ACTION_DOWN -> Protocol.TOUCH_DOWN
                            MotionEvent.ACTION_MOVE -> Protocol.TOUCH_MOVE
                            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> Protocol.TOUCH_UP
                            else -> return@setOnTouchListener true
                        }
                        client.sendTouch(action, event.x / view.width, event.y / view.height)
                        true
                    }
                }
            },
        )
    }
}
