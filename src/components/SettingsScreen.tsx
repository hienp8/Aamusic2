import React, { useRef, useState } from 'react';
import { useMusic } from '../context/MusicContext';
import {
  CSection,
  CheckRow,
  GradBtn,
  IconPower,
  Pill,
  ScreenHeader,
  SoftBtn,
} from './UiPrimitives';

const CropSlider: React.FC<{
  label: string;
  value: number;
  min: number;
  max: number;
  onChange: (v: number) => void;
}> = ({ label, value, min, max, onChange }) => {
  const pct = Math.max(0, Math.min(100, ((value - min) / (max - min)) * 100));
  return (
    <div className="flex items-center gap-3">
      <span className="text-xs text-[#8B93A1] w-20 shrink-0 font-mono-num">
        {label} {value}%
      </span>
      <input
        type="range"
        min={min}
        max={max}
        value={value}
        onChange={(e) => onChange(Number(e.target.value))}
        style={{
          background: `linear-gradient(to right, #FF7A18 ${pct}%, #1E2430 ${pct}%)`,
        }}
        className="flex-1 aa-slider h-1 rounded-full"
      />
    </div>
  );
};

export const SettingsScreen: React.FC = () => {
  const {
    settings,
    updateSettings,
    setScreen,
    setLockLyricsOpen,
    importFiles,
    capPreviewUrl,
    capArtUrl,
    capDiag,
    triggerMockCapture,
    stopCapture,
    quitApp,
  } = useMusic();

  const [streamsText, setStreamsText] = useState(settings.streams);
  const [streamSavedMsg, setStreamSavedMsg] = useState('');
  const [rootMsg, setRootMsg] = useState('');
  const [pickingApp, setPickingApp] = useState(false);

  const fileInputRef = useRef<HTMLInputElement>(null);
  const folderInputRef = useRef<HTMLInputElement>(null);
  const screenshotInputRef = useRef<HTMLInputElement>(null);

  const setWynPreset = () => {
    updateSettings({
      capX: 26,
      capY: 14,
      capS: 72,
      capRx: 26,
      capRy: 23,
      capRw: 70,
    });
  };

  return (
    <div className="w-full h-full flex flex-col max-w-5xl mx-auto">
      <ScreenHeader title="Cài đặt" onBack={() => setScreen(0)} />

      <input
        ref={fileInputRef}
        type="file"
        multiple
        accept="audio/*,.mp3,.flac,.m4a,.wav,.ogg,.lrc"
        className="hidden"
        onChange={(e) => {
          if (e.target.files) void importFiles(e.target.files);
          e.target.value = '';
        }}
      />
      <input
        ref={folderInputRef}
        type="file"
        multiple
        // @ts-expect-error webkitdirectory
        webkitdirectory=""
        className="hidden"
        onChange={(e) => {
          if (e.target.files) void importFiles(e.target.files);
          e.target.value = '';
        }}
      />
      <input
        ref={screenshotInputRef}
        type="file"
        accept="image/*"
        className="hidden"
        onChange={(e) => {
          const f = e.target.files?.[0];
          if (f) {
            const url = URL.createObjectURL(f);
            triggerMockCapture(url);
          }
          e.target.value = '';
        }}
      />

      <div className="flex-1 overflow-y-auto px-4 py-2 flex flex-col gap-2.5 pb-10">
        <CSection title="Android Auto, thông báo, màn hình khoá">
          <CheckRow
            text="Hiện lời đồng bộ thay tên nghệ sĩ (Android Auto, thông báo, màn hình khoá)"
            checked={settings.lockLyrics}
            onChange={(v) => updateSettings({ lockLyrics: v })}
          />
          <p className="text-xs text-[#8B93A1]">
            Nút phụ trên thông báo (ngoài ❤ ⏮ ⏯ ⏭, Android chỉ cho tối đa 5 nút):
          </p>
          <div className="flex items-center gap-2">
            <Pill
              text="🔀 Ngẫu nhiên"
              selected={settings.notifExtra === 'shuffle'}
              onClick={() => updateSettings({ notifExtra: 'shuffle' })}
            />
            <Pill
              text="🔁 Lặp lại"
              selected={settings.notifExtra === 'repeat'}
              onClick={() => updateSettings({ notifExtra: 'repeat' })}
            />
          </div>
          <div className="pt-1">
            <SoftBtn onClick={() => setLockLyricsOpen(true)}>
              Mở giao diện Lời toàn màn hình / HUD
            </SoftBtn>
          </div>
          <p className="text-xs text-[#8B93A1] leading-relaxed">
            Hiện app trên xe: Android Auto &gt; chạm 10 lần vào Phiên bản &gt; menu ⋮ &gt; Cài đặt dành cho nhà phát triển &gt; bật &quot;Nguồn không xác định&quot;.
          </p>
        </CSection>

        <CSection title="Hình Wyn trên Android Auto (cần root)">
          <p className="text-xs text-[#8B93A1] leading-relaxed">
            Wyn được mở trên màn hình ảo, AA Music chụp lại giao diện rồi hiện thay ảnh bìa trên xe. Khi ngắt kết nối, app đó sẽ bị đóng. (Trên bản web, chức năng này mô phỏng khung cắt xem trước.)
          </p>
          <CheckRow
            text="Bật khi kết nối Android Auto"
            checked={settings.capEnabled}
            onChange={(v) => updateSettings({ capEnabled: v })}
          />
          <CheckRow
            text="Chụp cả khi chưa kết nối Android Auto (để xem trên màn hình khoá điện thoại)"
            checked={settings.capAlways}
            onChange={(v) => updateSettings({ capAlways: v })}
          />
          <CheckRow
            text="Màn hình ảo riêng tư (giữ hình Wyn khi khoá máy, không hiện đồng hồ)"
            checked={settings.capPrivate}
            onChange={(v) => updateSettings({ capPrivate: v })}
          />
          <p className="text-[11px] text-[#8B93A1]">
            Đổi hai mục trên xong, bấm Dừng rồi Thử chụp để áp dụng.
          </p>
          <p className="text-[13px] text-white">
            App:{' '}
            {settings.capPkg
              ? `${settings.capLabel} (${settings.capPkg})`
              : '(chưa chọn)'}
          </p>
          <div className="flex items-center gap-2 overflow-x-auto no-scrollbar">
            <GradBtn onClick={() => setPickingApp(true)}>Chọn app</GradBtn>
            <SoftBtn
              onClick={() =>
                setRootMsg('Trình duyệt web không có quyền root Android; dùng nút Thử chụp để xem trước khung cắt.')
              }
            >
              Kiểm tra root
            </SoftBtn>
            <SoftBtn onClick={setWynPreset}>Mẫu Wyn</SoftBtn>
          </div>
          {rootMsg && <p className="text-xs text-[#FF7A18]">{rootMsg}</p>}

          <CheckRow
            text="Chọn theo dải ngang (khuyến nghị)"
            checked={settings.capBand}
            onChange={(v) => updateSettings({ capBand: v })}
          />

          {settings.capBand ? (
            <>
              <p className="text-xs text-[#8B93A1] leading-relaxed">
                Chọn dải ngang chứa thông tin chính (rộng gấp đôi cao). Ảnh gửi lên xe là hình vuông lấy quanh dải này, dải nằm đúng nửa giữa. Khi Android Auto thu nhỏ còn nửa ảnh (cắt giữa) thì dải vẫn đầy đủ, và ảnh không bị ghép chồng.
              </p>
              <CropSlider
                label="Trái"
                value={settings.capRx}
                min={0}
                max={100}
                onChange={(v) => updateSettings({ capRx: v })}
              />
              <CropSlider
                label="Trên"
                value={settings.capRy}
                min={0}
                max={100}
                onChange={(v) => updateSettings({ capRy: v })}
              />
              <CropSlider
                label="Rộng"
                value={settings.capRw}
                min={20}
                max={100}
                onChange={(v) => updateSettings({ capRw: v })}
              />
            </>
          ) : (
            <>
              <p className="text-[13px] font-semibold text-white">Ảnh vuông (không dùng dải ngang):</p>
              <CropSlider
                label="Trái"
                value={settings.capX}
                min={0}
                max={100}
                onChange={(v) => updateSettings({ capX: v })}
              />
              <CropSlider
                label="Trên"
                value={settings.capY}
                min={0}
                max={100}
                onChange={(v) => updateSettings({ capY: v })}
              />
              <CropSlider
                label="Cỡ"
                value={settings.capS}
                min={20}
                max={100}
                onChange={(v) => updateSettings({ capS: v })}
              />
            </>
          )}

          <div className="flex flex-wrap items-center gap-2">
            <GradBtn onClick={() => triggerMockCapture()}>Thử chụp</GradBtn>
            <SoftBtn onClick={() => screenshotInputRef.current?.click()}>Chọn ảnh chụp mẫu</SoftBtn>
            <SoftBtn onClick={stopCapture}>Dừng</SoftBtn>
          </div>
          <p className="text-xs text-[#FF7A18]">{capDiag}</p>

          {!capPreviewUrl ? (
            <p className="text-xs text-[#8B93A1]">
              Chưa có hình. Bấm &quot;Thử chụp&quot; để xem trước.
            </p>
          ) : (
            <div className="flex flex-col gap-3">
              <div className="relative w-full max-w-[240px] aspect-[9/16] rounded-xl overflow-hidden border border-white/10">
                <img
                  src={capPreviewUrl}
                  alt="Capture preview"
                  className="w-full h-full object-cover"
                />
                {settings.capBand ? (
                  (() => {
                    const bw = settings.capRw;
                    const bh = (bw / 2) * (9 / 16);
                    const bx = Math.max(0, Math.min(100 - bw, settings.capRx));
                    const by = Math.max(0, Math.min(100 - bh, settings.capRy));
                    const sqH = bw * (9 / 16);
                    const sy = by + bh / 2 - sqH / 2;
                    return (
                      <>
                        <div
                          className="absolute border-[3px] border-[#FF7A18] pointer-events-none"
                          style={{
                            left: `${bx}%`,
                            top: `${sy}%`,
                            width: `${bw}%`,
                            height: `${sqH}%`,
                          }}
                        />
                        <div
                          className="absolute border-[3px] border-[#FF3D81] pointer-events-none"
                          style={{
                            left: `${bx}%`,
                            top: `${by}%`,
                            width: `${bw}%`,
                            height: `${bh}%`,
                          }}
                        />
                      </>
                    );
                  })()
                ) : (
                  <div
                    className="absolute border-[3px] border-[#FF7A18] pointer-events-none"
                    style={{
                      left: `${Math.max(0, Math.min(100 - settings.capS, settings.capX))}%`,
                      top: `${Math.max(0, Math.min(100 - settings.capS * (9 / 16), settings.capY))}%`,
                      width: `${settings.capS}%`,
                      height: `${settings.capS * (9 / 16)}%`,
                    }}
                  />
                )}
              </div>

              {capArtUrl && (
                <div className="grid grid-cols-2 gap-3 max-w-md">
                  <div>
                    <p className="text-[11px] text-[#8B93A1] mb-1">Ảnh gửi lên xe</p>
                    <img
                      src={capArtUrl}
                      alt="Car art"
                      className="w-full aspect-square rounded-[10px] object-cover"
                    />
                  </div>
                  <div>
                    <p className="text-[11px] text-[#8B93A1] mb-1">Khi thu nhỏ (cắt giữa)</p>
                    <div className="w-full aspect-[2/1] rounded-[10px] overflow-hidden">
                      <img
                        src={capArtUrl}
                        alt="Car art cropped"
                        className="w-full h-full object-cover"
                      />
                    </div>
                  </div>
                </div>
              )}
            </div>
          )}
        </CSection>

        <CSection title="Radio online">
          <p className="text-xs text-[#8B93A1]">Mỗi dòng: Tên|URL</p>
          <textarea
            rows={4}
            value={streamsText}
            onChange={(e) => {
              setStreamsText(e.target.value);
              setStreamSavedMsg('');
            }}
            className="w-full rounded-xl bg-[#0B0D12]/80 border border-white/15 p-3 text-sm text-white focus:border-[#FF7A18] focus:outline-none"
          />
          <div className="flex items-center gap-3">
            <SoftBtn
              onClick={() => {
                updateSettings({ streams: streamsText });
                setStreamSavedMsg('Đã lưu danh sách radio.');
              }}
            >
              Lưu radio
            </SoftBtn>
            {streamSavedMsg && <span className="text-xs text-[#FF7A18]">{streamSavedMsg}</span>}
          </div>
        </CSection>

        <CSection title="Nâng cao (quyền truy cập, lời bài hát)">
          <p className="font-semibold text-sm text-white">Nguồn nhạc trên thiết bị</p>
          <div className="flex flex-wrap items-center gap-2">
            <GradBtn onClick={() => folderInputRef.current?.click()}>Chọn thư mục nhạc</GradBtn>
            <SoftBtn onClick={() => fileInputRef.current?.click()}>Thêm file nhạc</SoftBtn>
          </div>
          <p className="text-[13px] text-[#4CD964]">
            ✓ Trình duyệt hỗ trợ đọc &amp; ghi tag ID3v2 vào file MP3 (lưu trong IndexedDB hoặc tải về)
          </p>

          <p className="font-semibold text-sm text-white pt-2">Lời bài hát</p>
          <CheckRow
            text="Tìm thêm trên Kugeci và Lyricsify khi chạy đề xuất trong Kiểm tra tag"
            checked={settings.webSrc}
            onChange={(v) => updateSettings({ webSrc: v })}
          />
          <p className="text-xs text-[#8B93A1]">
            DeepSeek: thêm phiên âm pinyin và bản dịch tiếng Việt cho lời tiếng Trung
          </p>
          <input
            type="password"
            value={settings.deepseekKey}
            onChange={(e) => updateSettings({ deepseekKey: e.target.value.trim() })}
            placeholder="DeepSeek API key"
            className="w-full rounded-xl bg-[#0B0D12]/80 border border-white/15 px-3.5 py-2.5 text-sm text-white focus:border-[#FF7A18] focus:outline-none"
          />
          <CheckRow
            text="Tự gửi DeepSeek khi dán lời tiếng Trung"
            checked={settings.dsAuto}
            onChange={(v) => updateSettings({ dsAuto: v })}
          />
          <p className="text-[11px] text-[#8B93A1]">
            Lời bài hát được gửi tới máy chủ DeepSeek và tính phí theo tài khoản của bạn.
          </p>
        </CSection>

        <button
          type="button"
          onClick={quitApp}
          className="w-full rounded-[20px] bg-[#3A1620] hover:bg-[#491B28] p-4 flex items-center justify-center gap-2.5 cursor-pointer transition-colors"
        >
          <IconPower color="#FF6B81" size={22} />
          <span className="font-bold text-[#FF6B81]">Thoát hoàn toàn</span>
        </button>
      </div>

      {pickingApp && (
        <div className="fixed inset-0 z-50 bg-black/70 flex items-center justify-center p-4">
          <div className="w-full max-w-md rounded-3xl bg-[#151922] border border-white/15 p-5 flex flex-col gap-3">
            <h3 className="text-lg font-bold text-white">Chọn app</h3>
            {[
              { pkg: 'com.wyn.navigation', label: 'Wyn Navigation' },
              { pkg: 'com.google.android.apps.maps', label: 'Google Maps' },
              { pkg: 'com.vietmap.s2', label: 'Vietmap Live' },
            ].map((app) => (
              <button
                key={app.pkg}
                type="button"
                onClick={() => {
                  updateSettings({ capPkg: app.pkg, capLabel: app.label });
                  if ((app.label + app.pkg).toLowerCase().includes('wyn')) setWynPreset();
                  setPickingApp(false);
                }}
                className="w-full text-left p-3 rounded-xl bg-[#1E2430] hover:bg-[#272E3D] cursor-pointer"
              >
                <p className="text-sm font-medium text-white">{app.label}</p>
                <p className="text-xs text-[#8B93A1]">{app.pkg}</p>
              </button>
            ))}
            <div className="flex justify-end pt-1">
              <SoftBtn onClick={() => setPickingApp(false)}>Đóng</SoftBtn>
            </div>
          </div>
        </div>
      )}
    </div>
  );
};
