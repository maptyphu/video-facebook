# Video Facebook Downloader

Ứng dụng Android native (Kotlin, Gradle Kotlin DSL, minSdk 26, targetSdk 35) giúp nhận link chia sẻ từ Facebook Reels hoặc trình duyệt, trích xuất nguồn video bằng Hidden WebView chạy ngầm và phát toàn màn hình tối giản với Jetpack Media3 ExoPlayer.

## Tính năng chính
- **Nhận link chia sẻ (`Intent.ACTION_SEND`, `text/plain`)** và hỗ trợ dán link trực tiếp trong ứng dụng.
- **Trích xuất video nền (Hidden WebView)** với `javaScriptEnabled = true` và User-Agent di động để lấy `<video src>` / nguồn phát trực tiếp.
- **Trình phát toàn màn hình (Media3 ExoPlayer)**:
  - Nhấn giữ: phát tốc độ `2.0x` (hiển thị chỉ báo `2.0x`), nhả tay tự động về `1.0x`.
  - Nhấp đúp nửa trái / nửa phải: tua lùi / tới theo mức cài đặt (`10s`, `15s`, `20s`), hỗ trợ cộng dồn khi nhấp đúp liên tiếp.
- **Quản lý danh sách & tiến độ (Room Database)**: lưu link gốc, URL video, ngày thêm, tổng thời lượng, vị trí đang xem dở (tự động `seekTo` khi mở lại), sắp xếp Mới nhất / Cũ nhất, xóa thủ công hoặc tự động xóa khi xem xong.
- **Tải video offline (`DownloadManager`)**: lưu vào `Movies/ReelsOnly` và phát lại offline.
- **GitHub Actions CI/CD**: tự động build `./gradlew assembleDebug` với JDK 17 và đính kèm `reels-only.apk` vào GitHub Releases.
