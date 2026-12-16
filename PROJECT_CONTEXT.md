# Amusic (AA Music HUD) — Tài liệu ngữ cảnh & Tổng hợp cập nhật

Thư mục dự án: `F:\Lập trình\Aamusic2`  
Package Android: `com.hud.amusic` | Repo GitHub: `https://github.com/hienp8/Aamusic2`

---

## 1. Kiến trúc tổng thể
- **Frontend (Web / Capacitor UI):** React 19 + TypeScript + Vite 6 + Tailwind CSS v4 (`src/`)
  - Quản lý trạng thái phát nhạc, đồng bộ Android Auto & chụp màn hình HUD: `src/context/MusicContext.tsx`
  - Cấu hình & giao diện Cài đặt (có mục **Nâng cao** cho Android Auto): `src/components/SettingsScreen.tsx`
  - Kiểu dữ liệu & lưu trữ cấu hình cục bộ: `src/types.ts`, `src/lib/db.ts`
  - Bridge Capacitor sang Android native: `src/lib/nativeAuto.ts`, `src/lib/nativeCapture.ts`, `src/lib/nativeMusic.ts`
- **Android Native (`android/app/src/main/java/com/hud/amusic/`):**
  - `MusicService.java`: `MediaBrowserServiceCompat` + Foreground Media Notification (Now Bar trên One UI / Android) + quản lý sự kiện kết nối/ngắt Android Auto (`onConnectionChanged`).
  - `AutoBridge.java`: Kho trạng thái đồng bộ giữa JS và native + lưu/khôi phục cấu hình vào `SharedPreferences` + cache `originalCoverBitmap` & JPEG `wynArt`.
  - `HudTelemetryHub.java`: Điều phối render ảnh bìa HUD cho **Cách 1** (`share_overlay`) và gửi sự kiện `telemetryStatus` về UI.
  - `TrafficShareManager.java`: Kết nối Binder AIDL (`IWazeModData` / `IWazeModListener`) tới **Waze Mod** (`com.waze`) và **Wyn Mod** (`com.wynauto.wyn`), tự mở app khi kết nối AA và `am force-stop` khi ngắt.
  - `AdasA500sManager.java`: Kết nối Wi-Fi/RTSP tới camera hành trình **70mai A500S**, phát hiện xe phía trước bằng `assets/vehicle_detector.tflite` + MediaPipe ObjectDetector và tính khoảng cách an toàn theo Luật VN.
  - `HudOverlayRenderer.java`: Ghép dữ liệu giao thông + ADAS lên nền **ảnh bìa gốc của bài hát**, tự căn trong vùng an toàn để không bị che/cắt ở cả chế độ `1:1` đầy đủ lẫn khi thông báo làm ảnh bìa co còn `1/2`.
  - `HudCaptureManager.java`: Chế độ **Cách 2** (`screen_capture`) — chụp app tốc độ (`Datmap`, `Vietmap`...) qua Root Virtual Display / Root screencap / Accessibility / MediaProjection để thay thế hoàn toàn ảnh bìa.
  - `WynArtProvider.java`: `ContentProvider` trả ảnh JPEG `sq` (1:1) và `band` (2:1) trực tiếp từ RAM cho Android Auto.

---

## 2. Những tính năng & bản sửa lỗi đã hoàn thiện

### A. Tách riêng 2 chế độ ảnh bìa Android Auto (chọn 1 trong 2)
Trong **Cài đặt → Nâng cao (Android Auto, HUD tốc độ & Camera AI)** (`aaHudMode` trong `AppSettings`):
1. **Tắt (`off`):** Android Auto chỉ hiển thị ảnh bìa gốc bình thường.
2. **Cách 1 — Dữ liệu chia sẻ + Ảnh bìa gốc (`share_overlay`):**
   - Giữ nguyên ảnh bìa gốc của bài hát đang phát, chỉ ghép thêm thông tin tốc độ, giới hạn tốc độ, biển báo/camera từ **Waze Mod / Wyn Mod** (và khoảng cách AI **70mai A500S** nếu bật).
   - Không mở và không chụp màn hình app tốc độ (`screenCapture` dừng hoàn toàn).
3. **Cách 2 — Chụp app tốc độ thay ảnh bìa (`screen_capture`):**
   - Chụp màn hình app tốc độ đã chọn (`capPkg`) để thay thế hoàn toàn ảnh bìa.
   - Đã bỏ lớp đè dữ liệu Waze/Wyn khỏi `HudCaptureManager.buildFramePayload()` để không đè chữ lên ảnh chụp app tốc độ.

### B. Tự động mở & thoát app theo kết nối Android Auto
- `AutoBridge.StateSnapshot`, `AndroidAutoPlugin.syncPlayback` và `MusicService.triggerAutoHudOnConnect()` lưu và đọc `aaHudMode`, `trafficMode`, `adasEnabled`.
- **Khi kết nối Android Auto:**
  - Nếu đang ở **Cách 1 (`share_overlay`)**: `TrafficShareManager.ensureAppsLaunchedForAuto()` tự whitelist nền và mở app dữ liệu đã chọn (`Waze Mod` / `Wyn Mod`, hoặc app phù hợp trong chế độ `Tự động`), đồng thời khôi phục kết nối 70mai A500S nếu đã bật.
  - Nếu đang ở **Cách 2 (`screen_capture`)**: `HudCaptureManager.startFromServiceAuto()` tự mở và chụp `capPkg`.
- **Khi ngắt kết nối Android Auto (hoặc dừng service):**
  - `MusicService.stopAutoHudAndTrafficApps()` tự động unbind, dừng A500S (`stopForDisconnect()`), chạy `am force-stop` các app dữ liệu Waze/Wyn đã mở và `stopAndKillTargetApp()` cho app tốc độ.

### C. Căn chỉnh thông tin trên ảnh bìa tránh bị che & cắt khi có thông báo (co 1/2)
- `HudOverlayRenderer.drawOverlayOnBitmap()` đặt toàn bộ thẻ HUD vào vùng an toàn:
  - Ảnh vuông **1:1 (`640×640`)**: `x = 6%..94%`, `y = 30%..70%` (nằm gọn trong dải giữa `25%..75%`). Tránh được góc bo tròn, thanh điều khiển phía dưới và giữ nguyên 100% nội dung ngay cả khi thông báo cắt ảnh bìa xuống **1/2 chiều cao**.
  - Ảnh ngang **2:1 (`640×320`)**: `x = 5.5%..94.5%`, `y = 11%..89%`.
- Tự đo độ rộng để co cỡ chữ (`fitTextSize`) và tự chia **2 dòng** khi có biển cảnh báo/camera hoặc **1 dòng** gọn ở giữa khi chỉ có tốc độ/ADAS.

### D. Ổn định thanh Now Bar khi phát nhạc nền trên điện thoại
- `MusicService.java` giữ trạng thái Foreground Media liên tục khi tạm dừng hoặc chuyển bài ngắn (`keepAlive`), chỉ `stopForegroundSafe(true)` khi thực sự dừng hẳn hoặc ngắt Android Auto; đồng thời chỉ bật `useWyn` khi thực sự dùng chế độ AA/HUD/chạy thử.

### E. Build APK trên GitHub Actions & cài bằng KingInstaller
- File workflow: `.github/workflows/build.yml`
  - Chạy `npm run lint` (`tsc --noEmit`), `npm run build` (`vite build`), `npx cap sync android` và `./gradlew assembleRelease`.
  - Do hạn mức **Actions Artifacts (500 MB)** dễ bị đầy, workflow đã chuyển sang upload `out/Amusic.apk` trực tiếp lên **GitHub Releases (`latest`)** và tự dọn artifact cũ (`retention-days: 1`, `continue-on-error: true`).
  - Link tải Release: `https://github.com/hienp8/Aamusic2/releases/download/latest/Amusic.apk`
- **Lưu ý cài bằng KingInstaller (Root):** Phải đảm bảo file tải về tên là `Amusic.apk` (không để trùng thành `Amusic (1).apk`, vì dấu `(` khiến shell Root của KingInstaller báo lỗi `/system/bin/sh: syntax error: unexpected '('`).

### F. Chạy Amusic trên PC (`http://localhost:3000`)
- Đã sửa lỗi `Windows Script Host Code: 80070002` do thiếu ngoặc kép quanh đường dẫn `C:\Program Files\nodejs\node.exe` trong các script VBS tại `C:\Users\Windows\AppData\Local\AmusicPC\` và `Startup\Amusic-Server.vbs`.

---

## 3. Lệnh kiểm tra & Build
```bash
# Kiểm tra TypeScript
npm run lint

# Build web bundle (dist/)
npm run build

# Đồng bộ sang Android (Capacitor)
npm run cap:sync
```

> Lưu ý: Máy Windows hiện tại chưa cài JDK/Gradle cục bộ — mọi bản APK phát hành được biên dịch trên **GitHub Actions** sau khi Commit & Push lên nhánh `main`.
