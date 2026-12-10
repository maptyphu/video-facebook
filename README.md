# Video Facebook

Ứng dụng Android native (Kotlin, Gradle Kotlin DSL, minSdk 26, targetSdk 35) giúp nhận link chia sẻ từ Facebook hoặc trình duyệt, trích xuất nguồn video bằng Hidden WebView chạy ngầm và phát toàn màn hình tối giản với Jetpack Media3 ExoPlayer.

## Tính năng chính
- **Nhận link chia sẻ (`Intent.ACTION_SEND`, `text/plain`)** và tự động phát khi dán link trong ứng dụng.
- **Trích xuất video nền (Hidden WebView)** với `javaScriptEnabled = true` và User-Agent di động để lấy `<video src>` / nguồn phát trực tiếp và thumbnail.
- **Trình phát toàn màn hình (Media3 ExoPlayer)**:
  - Hỗ trợ Picture-in-Picture (PiP), khóa trẻ em (nằm giữa phía trên), tự động xoay theo tỉ lệ video, chọn tốc độ phát (`0.5x` – `2.0x`) và nhấn giữ `2.0x`.
  - Nhấp đúp nửa trái / nửa phải: tua lùi / tới theo mức cài đặt (`10s`, `15s`, `20s`), cộng dồn khi nhấp đúp liên tiếp.
  - Phát âm thanh trong nền và điều khiển trên thanh thông báo Android (Play/Stop và nút X đóng, có thể bật/tắt trong Cài đặt).
- **Quản lý danh sách & tiến độ (Room Database)**: lưu link gốc, URL video, thumbnail, tên video, ngày thêm, tổng thời lượng, vị trí đang xem dở (`seekTo`), sắp xếp Mới nhất / Cũ nhất, chọn nhiều để xóa link và file đã tải.
- **Tải video offline (`DownloadManager`)**: lưu mặc định tại `sdcard/Download` (có thể đổi thư mục trong Cài đặt).
- **GitHub Actions CI/CD**: tự động build `./gradlew assembleRelease` ký bằng keystore trong GitHub Secrets và đính kèm `video-facebook.apk` vào GitHub Releases.
