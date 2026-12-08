# ScreenMirror – Biến tablet thành màn hình phụ của điện thoại

Hai app Android dùng chung một mạng Wi-Fi:

| Module | Cài lên | Việc làm |
|---|---|---|
| `sender` | **Điện thoại** | Quay màn hình (MediaProjection) → nén H.264 (MediaCodec) → phát qua TCP. Nhận thao tác chạm và phát lại bằng AccessibilityService |
| `receiver` | **Tablet** | Tìm điện thoại qua mDNS (NSD) → giải mã H.264 → hiển thị toàn màn hình. Gửi thao tác chạm về điện thoại |
| `common` | (thư viện) | Giao thức truyền tin dùng chung |

```
[Điện thoại]                                         [Tablet]
MediaProjection → VirtualDisplay
  → MediaCodec encoder (H.264) ──── TCP :27183 ───▶  MediaCodec decoder → SurfaceView
AccessibilityService.dispatchGesture ◀── touch ────  OnTouchListener
```

## Build

Yêu cầu: Android Studio (Ladybug trở lên), JDK 17, Android SDK 35.

1. Mở thư mục này bằng Android Studio → đợi Gradle sync.
2. Chọn cấu hình `sender` → Run trên điện thoại.
3. Chọn cấu hình `receiver` → Run trên tablet.

Hoặc dùng dòng lệnh: `./gradlew :sender:assembleDebug :receiver:assembleDebug`

## Sử dụng

1. Điện thoại và tablet vào **cùng một mạng Wi-Fi**.
2. Trên điện thoại, mở **ScreenMirror Phát** → *Bắt đầu chia sẻ màn hình* → đồng ý quay màn hình.
3. (Tuỳ chọn) Bấm *Mở cài đặt Trợ năng* và bật **ScreenMirror** để tablet điều khiển được điện thoại.
4. Trên tablet, mở **ScreenMirror Nhận** → chọn điện thoại trong danh sách, hoặc nhập IP hiện trên điện thoại.
5. Bấm nút Back trên tablet để ngắt kết nối.

## Giao thức (`common/Protocol.kt`)

- Điện thoại → tablet: `MAGIC, width, height`, sau đó lặp lại `flags, ptsUs, size, bytes` (gói H.264; `flags` bit 0 = SPS/PPS, bit 1 = keyframe).
- Tablet → điện thoại: `MSG_TOUCH, action, x, y` (x, y chuẩn hoá 0..1).

## Giới hạn của bản MVP

- **Chỉ phản chiếu (mirror)**, chưa mở rộng màn hình (extend). Muốn chạy app riêng trên tablet thì phải tạo VirtualDisplay độc lập và mở app lên đó, việc này cần quyền shell (Shizuku/ADB) hoặc root.
- Xoay điện thoại thì chưa tự cập nhật kích thước video (phải dừng rồi chia sẻ lại).
- Cử chỉ được gom lại và phát khi nhấc tay: chạm, giữ và vuốt dùng được; kéo thời gian thực và đa điểm thì chưa.
- Kết nối chưa mã hoá và chưa ghép đôi, chỉ nên dùng trong mạng tin cậy.
- App đặt `FLAG_SECURE` (ngân hàng, Netflix…) sẽ hiện màn đen.
- Từ Android 14, phải đồng ý quay màn hình mỗi lần bắt đầu.

## Lộ trình

- [ ] Tự xử lý khi xoay màn hình (gửi lại handshake + tạo lại encoder)
- [ ] Kéo thời gian thực (`StrokeDescription.continueStroke`) và đa điểm
- [ ] Ghép đôi bằng mã QR / PIN, mã hoá TLS
- [ ] Chỉnh bitrate/độ phân giải, hỗ trợ H.265
- [ ] Truyền âm thanh (AudioPlaybackCapture, Android 10+)
- [ ] Chế độ màn hình mở rộng qua Shizuku
