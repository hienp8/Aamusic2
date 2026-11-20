# AA Music (Web / React)

Trình phát nhạc hiện đại viết lại bằng React, TypeScript, Tailwind CSS, Web Audio API và Express (giữ nguyên toàn bộ tính năng và giao diện của AA Music).

## Tính năng chính

- **Đang phát (`NowPlayingScreen`)**: Nền chuyển sắc theo màu chủ đạo của ảnh bìa, nút phát `PlayOrb` vòng neon xoay, vuốt ngang ảnh bìa để chuyển bài, chạm để mở lời bài hát đồng bộ (`LRC`).
- **Lời bài hát đồng bộ & Hiệu chỉnh độ lệch**: Tự động cuộn theo mốc thời gian, hỗ trợ lời đa dòng (chữ Hán + pinyin nghiêng + dịch tiếng Việt), chạm dòng để tua, chỉnh lệch `±0.5s / ±1s / ±2s` và lưu trực tiếp vào mốc thời gian LRC.
- **Thư viện (`LibraryScreen`)**: 7 tab (`Bài hát`, `Thư mục`, `Yêu thích`, `Playlist`, `Album`, `Nghệ sĩ`, `Radio`), tìm kiếm tức thời, cuộn nhanh theo bảng chữ cái A-Z, nhập file/thư mục nhạc (`.mp3`, `.flac`, `.m4a`, `.wav`, `.ogg`, `.lrc`) lưu bền vững trong IndexedDB, menu bài hát (`⋮`), ẩn/xoá bài, mini player.
- **Âm thanh (`EqScreen`)**: Bộ xử lý Web Audio API thời gian thực gồm Equalizer 10 dải (`31Hz–16kHz`), 9 preset, Bass booster, Preamp, Limiter chống vỡ tiếng, mở rộng âm trường stereo và tăng âm lượng.
- **Kiểm tra & Sửa Tag (`ScanScreen` & `TagEditorModal`)**: Đọc/ghi tag ID3v2.3 (`TIT2`, `TPE1`, `TALB`, `USLT`, `APIC`), tải file MP3 đã gắn tag, quét toàn thư viện tìm bài thiếu thông tin, đề xuất tự động từ iTunes Search API, LRCLIB, Kugeci, Lyricsify và dịch + phiên âm pinyin tiếng Trung qua DeepSeek API.
- **Hàng đợi (`QueueScreen`) & Cài đặt (`SettingsScreen`)**: Quản lý hàng đợi theo đúng thứ tự phát/ngẫu nhiên, cấu hình Radio online, giao diện Lời toàn màn hình / mô phỏng khung cắt HUD Wyn.

## Chạy ứng dụng

```bash
npm install
npm run dev
```

Ứng dụng chạy trên cổng `3000` (`http://0.0.0.0:3000`).
