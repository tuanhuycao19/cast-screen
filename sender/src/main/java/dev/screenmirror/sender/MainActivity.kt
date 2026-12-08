package dev.screenmirror.sender

import android.Manifest
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import dev.screenmirror.common.NetUtils
import dev.screenmirror.common.Protocol

class MainActivity : ComponentActivity() {

    private val accessibilityEnabled = mutableStateOf(false)

    private val captureLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode == RESULT_OK && data != null) {
            val intent = Intent(this, ScreenCaptureService::class.java)
                .setAction(ScreenCaptureService.ACTION_START)
                .putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, result.resultCode)
                .putExtra(ScreenCaptureService.EXTRA_DATA, data)
            ContextCompat.startForegroundService(this, intent)
        }
    }

    private val notificationLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { requestCapture() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(Modifier.fillMaxSize()) {
                    SenderScreen(
                        accessibilityEnabled = accessibilityEnabled.value,
                        onStart = ::startSharing,
                        onStop = {
                            startService(Intent(this, ScreenCaptureService::class.java)
                                .setAction(ScreenCaptureService.ACTION_STOP))
                        },
                        onOpenAccessibility = {
                            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        },
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        accessibilityEnabled.value = ControlAccessibilityService.instance != null
    }

    private fun startSharing() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            requestCapture()
        }
    }

    private fun requestCapture() {
        val mpm = getSystemService(MediaProjectionManager::class.java)
        captureLauncher.launch(mpm.createScreenCaptureIntent())
    }
}

@Composable
private fun SenderScreen(
    accessibilityEnabled: Boolean,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onOpenAccessibility: () -> Unit,
) {
    val running by ScreenCaptureService.running.collectAsState()
    val status by ScreenCaptureService.status.collectAsState()

    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("ScreenMirror – Điện thoại", style = MaterialTheme.typography.headlineSmall)

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Trạng thái", style = MaterialTheme.typography.labelLarge)
                Text(status)
                Text("IP: ${NetUtils.localIpv4() ?: "chưa kết nối Wi-Fi"}  •  Cổng: ${Protocol.PORT}")
            }
        }

        if (running) {
            Button(onClick = onStop, Modifier.fillMaxWidth()) { Text("Dừng chia sẻ") }
        } else {
            Button(onClick = onStart, Modifier.fillMaxWidth()) { Text("Bắt đầu chia sẻ màn hình") }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Điều khiển từ tablet", style = MaterialTheme.typography.labelLarge)
                Text(
                    if (accessibilityEnabled) "Đã bật – tablet có thể chạm/vuốt điều khiển điện thoại."
                    else "Chưa bật. Vào Trợ năng → Ứng dụng đã tải xuống → ScreenMirror để bật."
                )
                OutlinedButton(onClick = onOpenAccessibility) { Text("Mở cài đặt Trợ năng") }
            }
        }

        Text(
            "Điện thoại và tablet phải dùng chung một mạng Wi-Fi.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}
