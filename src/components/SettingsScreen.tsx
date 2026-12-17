import React, { useEffect, useRef, useState } from 'react';
import {
  Camera,
  Car,
  Check,
  ChevronDown,
  FileAudio,
  FolderPlus,
  ImagePlus,
  Info,
  KeyRound,
  Maximize2,
  MonitorSmartphone,
  Music2,
  Play,
  Radio,
  Repeat,
  Save,
  Search,
  ShieldCheck,
  Shuffle,
  SlidersHorizontal,
  Smartphone,
  Square,
  X,
} from 'lucide-react';
import { useMusic } from '../context/MusicContext';
import { ScreenCapture } from '../lib/nativeCapture';
import { isNativeAndroid } from '../lib/nativeMusic';
import type { DownloadQuality } from '../types';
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
        className="flex-1 aa-slider h-1.5 rounded-full"
      />
    </div>
  );
};

const SubAccordion: React.FC<{
  title: string;
  badge?: string;
  badgeTone?: 'green' | 'amber' | 'neutral';
  icon: React.ReactNode;
  defaultOpen?: boolean;
  children: React.ReactNode;
}> = ({ title, badge, badgeTone = 'neutral', icon, defaultOpen = false, children }) => {
  const [open, setOpen] = useState(defaultOpen);
  const badgeCls =
    badgeTone === 'green'
      ? 'bg-[#4CD964]/15 text-[#4CD964]'
      : badgeTone === 'amber'
        ? 'bg-[#FF7A18]/20 text-[#FF7A18]'
        : 'bg-white/[0.08] text-[#8B93A1]';
  return (
    <div className="rounded-xl bg-white/[0.03] border border-white/[0.07] overflow-hidden">
      <button
        type="button"
        onClick={() => setOpen((v) => !v)}
        className="w-full px-3 py-2.5 flex items-center justify-between gap-2 text-left hover:bg-white/[0.04] transition-colors cursor-pointer"
      >
        <div className="flex items-center gap-2 min-w-0">
          <span className="text-[#FF7A18] shrink-0">{icon}</span>
          <span className="text-xs font-semibold text-white truncate">{title}</span>
        </div>
        <div className="flex items-center gap-2 shrink-0">
          {badge && (
            <span className={`px-2 py-0.5 rounded-lg text-[10px] font-semibold ${badgeCls}`}>{badge}</span>
          )}
          <ChevronDown
            size={15}
            className={`text-[#8B93A1] transition-transform duration-200 ${open ? 'rotate-180' : ''}`}
          />
        </div>
      </button>
      {open && <div className="px-3 pb-3 pt-1 flex flex-col gap-2.5 border-t border-white/[0.05]">{children}</div>}
    </div>
  );
};

export const SettingsScreen: React.FC = () => {
  const {
    settings,
    updateSettings,
    aaConnected,
    setScreen,
    registerOverlayBackHandler,
    setLockLyricsOpen,
    importFiles,
    pickNativeFolder,
    capPreviewUrl,
    capArtUrl,
    capBandUrl,
    capDiag,
    capRunning,
    capPixelInfo,
    installedApps,
    loadInstalledApps,
    checkNativeRoot,
    startNativeCapture,
    startProjectionCapture,
    triggerMockCapture,
    stopCapture,
    quitApp,
    telemetryStatus,
    requestTrafficAccess,
    pairA500s,
    refreshTelemetryStatus,
    topChromeCollapsed,
    handleListScroll,
  } = useMusic();

  const [streamsText, setStreamsText] = useState(settings.streams);
  const [streamSavedMsg, setStreamSavedMsg] = useState('');
  const [pairMsg, setPairMsg] = useState('');
  const [pairingCam, setPairingCam] = useState(false);
  const [pickingApp, setPickingApp] = useState(false);
  const [loadingApps, setLoadingApps] = useState(false);
  const [appSearch, setAppSearch] = useState('');
  const [customPkg, setCustomPkg] = useState('');
  const [a11yEnabled, setA11yEnabled] = useState(false);
  const [a11ySupported, setA11ySupported] = useState(true);
  const [rootGranted, setRootGranted] = useState<boolean | null>(null);
  const [captureMode, setCaptureMode] = useState<string>('stopped');
  const [nativeDiag, setNativeDiag] = useState<string>('');

  const fileInputRef = useRef<HTMLInputElement>(null);
  const folderInputRef = useRef<HTMLInputElement>(null);
  const screenshotInputRef = useRef<HTMLInputElement>(null);

  useEffect(() => {
    if (!pickingApp) {
      registerOverlayBackHandler(null);
      return;
    }
    registerOverlayBackHandler(() => {
      setPickingApp(false);
      return true;
    });
    return () => registerOverlayBackHandler(null);
  }, [pickingApp, registerOverlayBackHandler]);

  useEffect(() => {
    if (!isNativeAndroid()) return;
    const refreshStatus = () => {
      void ScreenCapture.getCaptureStatus()
        .then((st) => {
          setA11yEnabled(Boolean(st.accessibilityEnabled));
          setA11ySupported(st.accessibilitySupported !== false);
          setRootGranted(Boolean(st.rootGranted));
          setCaptureMode(st.mode || 'stopped');
          setNativeDiag(st.diag || '');
        })
        .catch(() => {});
    };
    refreshStatus();
    void refreshTelemetryStatus();
    const onFocus = () => {
      refreshStatus();
      void refreshTelemetryStatus();
    };
    window.addEventListener('focus', onFocus);
    return () => window.removeEventListener('focus', onFocus);
  }, [capRunning, settings.capPrivate, refreshTelemetryStatus]);

  const openAppPicker = async () => {
    setPickingApp(true);
    setAppSearch('');
    setCustomPkg(settings.capPkg || '');
    setLoadingApps(true);
    await loadInstalledApps();
    setLoadingApps(false);
  };

  const setSpeedAppPreset = () => {
    updateSettings({
      capBand: true,
      capX: 26,
      capY: 14,
      capS: 72,
      capRx: 26,
      capRy: 14,
      capRw: 70,
      capBandPos: 50,
    });
  };

  const applySizePreset = (pct: number) => {
    if (settings.capBand) {
      updateSettings({
        capRw: pct,
        capRx: Math.min(settings.capRx, Math.max(0, 100 - pct)),
      });
    } else {
      updateSettings({
        capS: pct,
        capX: Math.min(settings.capX, Math.max(0, 100 - pct)),
      });
    }
  };

  return (
    <div className="w-full h-full flex flex-col max-w-5xl mx-auto">
      <ScreenHeader title="Cài đặt" onBack={() => setScreen(0)} collapsed={topChromeCollapsed} />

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

      <div
        onScroll={(e) => handleListScroll(e.currentTarget)}
        className="flex-1 overflow-y-auto px-4 py-2 flex flex-col gap-3 pb-10"
      >
        <CSection
          title="Nhạc, thông báo & lời bài hát"
          icon={<Music2 size={18} />}
          startOpen={true}
        >
          <p className="font-semibold text-sm text-white">Nguồn nhạc trên thiết bị</p>
          <div className="flex flex-wrap items-center gap-2">
            <GradBtn
              onClick={async () => {
                const handled = await pickNativeFolder();
                if (!handled) folderInputRef.current?.click();
              }}
            >
              <FolderPlus size={15} />
              <span>Chọn thư mục nhạc</span>
            </GradBtn>
            <SoftBtn onClick={() => fileInputRef.current?.click()}>
              <FileAudio size={15} />
              <span>Thêm file nhạc</span>
            </SoftBtn>
          </div>
          <div className="flex items-start gap-2 text-[13px] text-[#4CD964]">
            <Check size={16} className="shrink-0 mt-0.5" />
            <span>
              Trình duyệt hỗ trợ đọc &amp; ghi tag ID3v2 vào file MP3 (lưu trong IndexedDB hoặc tải về)
            </span>
          </div>

          <p className="font-semibold text-sm text-white pt-1">Chất lượng tải nhạc online (chỉ âm thanh)</p>
          <div className="flex flex-wrap items-center gap-2">
            {(
              [
                { id: '320', label: '320kbps' },
                { id: '128', label: '128kbps' },
                { id: 'best', label: 'Cao nhất (M4A/MP3)' },
              ] as Array<{ id: DownloadQuality; label: string }>
            ).map((qOpt) => {
              const active = (settings.dlQuality || '320') === qOpt.id;
              return (
                <button
                  key={qOpt.id}
                  type="button"
                  onClick={() => updateSettings({ dlQuality: qOpt.id })}
                  className={`px-3 py-1.5 rounded-xl text-xs font-semibold border transition-colors cursor-pointer ${
                    active
                      ? 'bg-[#FF7A18]/20 border-[#FF7A18]/50 text-[#FF7A18]'
                      : 'bg-white/[0.04] border-white/[0.08] text-white/80 hover:text-white'
                  }`}
                >
                  {qOpt.label}
                </button>
              );
            })}
          </div>

          <p className="font-semibold text-sm text-white pt-1">Thông báo, màn hình khoá &amp; hiển thị lời</p>
          <CheckRow
            text="Hiện lời đồng bộ thay tên nghệ sĩ (Android Auto, thông báo, màn hình khoá)"
            checked={settings.lockLyrics}
            onChange={(v) => updateSettings({ lockLyrics: v })}
          />
          <CheckRow
            text="Hiển thị phiên âm Pinyin thay cho chữ Hán trên thông báo & Android Auto"
            checked={settings.notifPinyin}
            onChange={(v) => updateSettings({ notifPinyin: v })}
          />
          <p className="text-xs text-[#8B93A1]">
            Nút phụ trên thông báo (ngoài yêu thích và điều khiển phát, Android chỉ cho tối đa 5 nút):
          </p>
          <div className="flex items-center gap-2">
            <Pill
              text="Ngẫu nhiên"
              icon={<Shuffle size={14} />}
              selected={settings.notifExtra === 'shuffle'}
              onClick={() => updateSettings({ notifExtra: 'shuffle' })}
            />
            <Pill
              text="Lặp lại"
              icon={<Repeat size={14} />}
              selected={settings.notifExtra === 'repeat'}
              onClick={() => updateSettings({ notifExtra: 'repeat' })}
            />
          </div>
          <div className="pt-0.5">
            <SoftBtn onClick={() => setLockLyricsOpen(true)}>
              <Maximize2 size={15} />
              <span>Mở giao diện Lời toàn màn hình / HUD</span>
            </SoftBtn>
          </div>

          <p className="font-semibold text-sm text-white pt-1">Tìm lời &amp; dịch thuật (DeepSeek)</p>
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
            className="w-full rounded-xl bg-white/[0.04] border border-white/[0.1] px-3.5 py-2.5 text-sm text-white focus:border-[#FF7A18] focus:outline-none"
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

        <CSection title="Radio online" icon={<Radio size={18} />}>
          <p className="text-xs text-[#8B93A1]">Mỗi dòng: Tên|URL</p>
          <textarea
            rows={4}
            value={streamsText}
            onChange={(e) => {
              setStreamsText(e.target.value);
              setStreamSavedMsg('');
            }}
            className="w-full rounded-xl bg-white/[0.04] border border-white/[0.1] p-3 text-sm text-white font-mono-num focus:border-[#FF7A18] focus:outline-none"
          />
          <div className="flex items-center gap-3">
            <SoftBtn
              onClick={() => {
                updateSettings({ streams: streamsText });
                setStreamSavedMsg('Đã lưu danh sách radio.');
              }}
            >
              <Save size={15} />
              <span>Lưu radio</span>
            </SoftBtn>
            {streamSavedMsg && <span className="text-xs text-[#FF7A18]">{streamSavedMsg}</span>}
          </div>
        </CSection>

        <CSection
          title="Nâng cao (Android Auto, HUD tốc độ & Camera AI)"
          icon={<SlidersHorizontal size={18} />}
        >
          <div className="flex items-center justify-between gap-2 text-xs rounded-xl bg-white/[0.04] border border-white/[0.07] px-3 py-2">
            <span className="inline-flex items-center gap-1.5 text-white/90">
              <Car size={14} className={aaConnected ? 'text-[#4CD964]' : 'text-[#8B93A1]'} />
              <span>
                {aaConnected
                  ? 'Đã kết nối Android Auto'
                  : 'Chưa kết nối Android Auto (App tốc độ sẽ không tự mở khi mở app)'}
              </span>
            </span>
          </div>
          <p className="text-[11px] text-[#8B93A1] leading-relaxed">
            Hiện app trên xe: Android Auto &gt; chạm 10 lần vào Phiên bản &gt; menu tuỳ chọn &gt; Cài đặt dành cho nhà phát triển &gt; bật &quot;Nguồn không xác định&quot;.
          </p>

          <div className="rounded-xl bg-white/[0.03] border border-white/[0.08] p-3 flex flex-col gap-2">
            <p className="text-xs font-semibold text-white">
              Chế độ ảnh bìa Android Auto (chọn 1 trong 2)
            </p>
            <div className="flex flex-wrap items-center gap-2">
              <Pill
                text="Tắt"
                selected={(settings.aaHudMode ?? 'off') === 'off'}
                onClick={() => updateSettings({ aaHudMode: 'off' })}
              />
              <Pill
                text="Cách 1: Dữ liệu chia sẻ + Ảnh bìa gốc"
                selected={settings.aaHudMode === 'share_overlay'}
                onClick={() => updateSettings({ aaHudMode: 'share_overlay' })}
              />
              <Pill
                text="Cách 2: Chụp app tốc độ (Thay ảnh bìa)"
                selected={settings.aaHudMode === 'screen_capture'}
                onClick={() => updateSettings({ aaHudMode: 'screen_capture' })}
              />
            </div>
            <p className="text-[11px] text-[#8B93A1] leading-relaxed">
              {settings.aaHudMode === 'share_overlay'
                ? 'Cách 1: Giữ nguyên ảnh bìa gốc của bài hát đang phát và ghép thêm tốc độ / giới hạn / biển báo từ Waze Mod, Wyn Mod (hoặc AI 70mai A500S). Không chụp app tốc độ.'
                : settings.aaHudMode === 'screen_capture'
                  ? 'Cách 2: Chụp màn hình app tốc độ (Datmap, Vietmap...) để thay thế hoàn toàn ảnh bìa trên Android Auto. Không ghép thêm dữ liệu Waze/Wyn lên ảnh chụp.'
                  : 'Đang tắt: Android Auto chỉ hiển thị ảnh bìa gốc bình thường của bài hát.'}
            </p>
          </div>

          {settings.aaHudMode === 'screen_capture' && (
          <SubAccordion
            title="Cách 2: Chụp app tốc độ thay ảnh bìa"
            icon={<MonitorSmartphone size={16} />}
            defaultOpen={true}
            badge={capRunning ? 'Đang chạy' : settings.capPkg ? settings.capLabel || 'Đã chọn app' : undefined}
            badgeTone={capRunning ? 'green' : 'neutral'}
          >
            <p className="text-xs text-[#8B93A1] leading-relaxed">
              Chụp màn hình app tốc độ / dẫn đường (Datmap, Wyn, Vietmap...) để thay thế ảnh bìa gốc trên Android Auto — cắt thành 2 kiểu: vuông 1:1 (Full) và dải 2:1 (thu nhỏ).
            </p>
            <CheckRow
              text="Tự mở app tốc độ (chạy ẩn), liên tục chụp thay ảnh bìa khi kết nối Android Auto — và tự thoát app + dừng nhạc khi ngắt kết nối"
              checked={settings.capEnabled}
              onChange={(v) => updateSettings({ capEnabled: v })}
            />
            <CheckRow
              text="Luôn chụp cả khi chưa kết nối xe (dùng để thử nghiệm trên điện thoại)"
              checked={settings.capAlways}
              onChange={(v) => updateSettings({ capAlways: v })}
            />
            <CheckRow
              text="Ưu tiên chạy ẩn app tốc độ trên màn hình ảo (Root) & giữ hiển thị khi khoá máy"
              checked={settings.capPrivate}
              onChange={(v) => updateSettings({ capPrivate: v })}
            />

            <div className="flex items-center justify-between gap-2 text-[13px] text-white/95 bg-white/[0.04] border border-white/[0.06] rounded-xl px-3 py-2.5">
              <div className="flex items-center gap-2 min-w-0">
                <Smartphone size={15} className="text-[#FF7A18] shrink-0" />
                <span className="truncate">
                  App:{' '}
                  {settings.capPkg
                    ? `${settings.capLabel || settings.capPkg} (${settings.capPkg})`
                    : '(chưa chọn app tốc độ)'}
                </span>
              </div>
              <div className="flex items-center gap-1.5 shrink-0">
                {isNativeAndroid() && rootGranted !== null && (
                  <span
                    className={`px-2 py-0.5 rounded-lg text-[11px] font-semibold ${
                      rootGranted
                        ? 'bg-[#4CD964]/15 text-[#4CD964]'
                        : 'bg-white/[0.07] text-[#8B93A1]'
                    }`}
                  >
                    {rootGranted ? (captureMode === 'root-vd' ? 'Root VD (khoá máy OK)' : 'Có Root') : 'Chưa Root'}
                  </span>
                )}
                {capRunning && (
                  <span className="px-2 py-0.5 rounded-lg bg-[#4CD964]/15 text-[#4CD964] text-[11px] font-semibold">
                    Đang chạy
                  </span>
                )}
              </div>
            </div>

            <div className="flex flex-wrap items-center gap-2">
              <GradBtn onClick={() => void openAppPicker()}>
                <Smartphone size={15} />
                <span>Chọn app</span>
              </GradBtn>
              <SoftBtn onClick={() => void checkNativeRoot()}>
                <ShieldCheck size={15} />
                <span>Kiểm tra root</span>
              </SoftBtn>
              {a11ySupported && (
                <SoftBtn onClick={() => void ScreenCapture.openAccessibilitySettings()}>
                  <KeyRound size={15} className={a11yEnabled ? 'text-[#4CD964]' : 'text-[#FF7A18]'} />
                  <span>{a11yEnabled ? 'Trợ năng: Đã bật' : 'Bật Trợ năng (không cần hỏi lại)'}</span>
                </SoftBtn>
              )}
              {isNativeAndroid() && a11ySupported && !a11yEnabled && (
                <SoftBtn onClick={() => void ScreenCapture.openAppInfoSettings()}>
                  <ShieldCheck size={15} className="text-[#FF7A18]" />
                  <span>Mở Thông tin ứng dụng</span>
                </SoftBtn>
              )}
              <SoftBtn onClick={setSpeedAppPreset}>Mẫu khung chuẩn</SoftBtn>
            </div>
            {isNativeAndroid() && a11ySupported && !a11yEnabled && (
              <p className="text-[11px] text-[#8B93A1] leading-relaxed">
                Nếu mục Trợ năng cho Amusic bị mờ trên Android 13+/One UI: bấm &quot;Mở Thông tin ứng dụng&quot; &gt; menu ⋮ góc trên &gt; &quot;Cho phép cài đặt bị hạn chế&quot;, rồi quay lại bật Trợ năng để chụp màn hình tự động mà không hiện hộp thoại xác nhận.
              </p>
            )}

            <CheckRow
              text="Chế độ 2 kiểu: Dải ngang 2:1 (thông báo) + Vuông 1:1 (Full)"
              checked={settings.capBand}
              onChange={(v) => updateSettings({ capBand: v })}
            />

            <div className="flex flex-wrap items-center gap-1.5">
              <span className="text-[11px] text-[#8B93A1] mr-1">Cỡ nhanh:</span>
              {[40, 55, 70, 85, 100].map((pct) => {
                const currentPct = settings.capBand ? settings.capRw : settings.capS;
                return (
                  <button
                    key={pct}
                    type="button"
                    onClick={() => applySizePreset(pct)}
                    className={`px-2.5 py-1 rounded-lg text-xs font-semibold border cursor-pointer transition-colors ${
                      currentPct === pct
                        ? 'bg-[#FF7A18]/20 border-[#FF7A18]/50 text-[#FF7A18]'
                        : 'bg-white/[0.04] border-white/[0.08] text-white/80 hover:text-white'
                    }`}
                  >
                    {pct}%
                  </button>
                );
              })}
            </div>

            {settings.capBand ? (
              <div className="flex flex-col gap-2 rounded-xl bg-white/[0.03] border border-white/[0.06] p-3">
                <p className="text-xs text-[#8B93A1] leading-relaxed">
                  Khung hồng (Ngang 2:1) trượt lên xuống bên trong khung vuông cam (1:1). Khi phóng to hiện đủ ảnh vuông; khi thông báo thu nhỏ sẽ hiển thị đúng dải ngang 2:1 ở vị trí bạn chọn (0% = sát trên, 50% = giữa, 100% = sát dưới).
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
                <CropSlider
                  label="Vị trí 2:1"
                  value={settings.capBandPos ?? 50}
                  min={0}
                  max={100}
                  onChange={(v) => updateSettings({ capBandPos: v })}
                />
              </div>
            ) : (
              <div className="flex flex-col gap-2 rounded-xl bg-white/[0.03] border border-white/[0.06] p-3">
                <p className="text-xs font-semibold text-white">Ảnh vuông 1:1 (nửa giữa 2:1 tự cắt cho thông báo):</p>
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
              </div>
            )}

            <div className="flex flex-wrap items-center gap-2 pt-1">
              <GradBtn onClick={() => void startNativeCapture(Boolean(settings.capPkg), false)}>
                <Play size={14} />
                <span>Bắt đầu chụp</span>
              </GradBtn>
              {isNativeAndroid() && !a11ySupported && (
                <SoftBtn onClick={() => void startProjectionCapture()}>
                  <Camera size={15} />
                  <span>Chụp thủ công (Android &lt;11)</span>
                </SoftBtn>
              )}
              <SoftBtn onClick={() => triggerMockCapture()}>
                <MonitorSmartphone size={15} />
                <span>Thử chụp / Mẫu</span>
              </SoftBtn>
              <SoftBtn onClick={() => screenshotInputRef.current?.click()}>
                <ImagePlus size={15} />
                <span>Chọn ảnh mẫu</span>
              </SoftBtn>
              <SoftBtn onClick={stopCapture}>
                <Square size={14} />
                <span>Dừng</span>
              </SoftBtn>
            </div>
            {capDiag && <p className="text-xs text-[#FF7A18]">{capDiag}</p>}
            {nativeDiag && !capDiag.includes(nativeDiag) && (
              <p className="text-[11px] text-[#8B93A1] font-mono-num">Chi tiết HUD: {nativeDiag}</p>
            )}
            {capPixelInfo && <p className="text-[11px] text-[#4CD964] font-mono-num">{capPixelInfo}</p>}

            <div className="flex flex-col gap-3 pt-1">
              <div className="flex items-center gap-4 text-[11px] text-[#8B93A1]">
                <span className="inline-flex items-center gap-1.5">
                  <span className="w-3 h-3 rounded-sm border-2 border-[#FF7A18]" />
                  <span>Vuông 1:1 (Hiển thị Full)</span>
                </span>
                <span className="inline-flex items-center gap-1.5">
                  <span className="w-3 h-2 rounded-sm border-2 border-[#FF3D81]" />
                  <span>Ngang 2:1 (Thu nhỏ 1/2)</span>
                </span>
              </div>

              <div className="flex flex-col sm:flex-row items-start gap-4">
                <div className="relative w-full max-w-[220px] aspect-[9/16] rounded-xl overflow-hidden border border-white/15 bg-[#090C14] shrink-0">
                  {capPreviewUrl ? (
                    <img
                      src={capPreviewUrl}
                      alt="Capture preview"
                      className="w-full h-full object-cover"
                    />
                  ) : (
                    <div className="w-full h-full flex flex-col items-center justify-center p-4 text-center gap-2 bg-[radial-gradient(circle_at_50%_30%,#1E293B,#090C14)]">
                      <MonitorSmartphone size={26} className="text-[#8B93A1]/60" />
                      <p className="text-[11px] text-[#8B93A1]">
                        Khung canh vùng chụp 9:16. Bấm &quot;Thử chụp / Mẫu&quot; hoặc &quot;Bắt đầu chụp&quot; để xem ảnh trực tiếp.
                      </p>
                    </div>
                  )}

                  {settings.capBand ? (
                    (() => {
                      const sqW = Math.max(20, Math.min(100, settings.capRw));
                      const sqH = sqW * (9 / 16);
                      const sx = Math.max(0, Math.min(100 - sqW, settings.capRx));
                      const sy = Math.max(0, Math.min(100 - sqH, settings.capRy));
                      const bh = sqH / 2;
                      const posFrac = Math.max(0, Math.min(100, settings.capBandPos ?? 50)) / 100;
                      const by = sy + (sqH - bh) * posFrac;
                      return (
                        <>
                          <div
                            className="absolute border-[2.5px] border-[#FF7A18] bg-[#FF7A18]/10 pointer-events-none"
                            style={{
                              left: `${sx}%`,
                              top: `${sy}%`,
                              width: `${sqW}%`,
                              height: `${sqH}%`,
                            }}
                          />
                          <div
                            className="absolute border-[2.5px] border-[#FF3D81] bg-[#FF3D81]/15 pointer-events-none"
                            style={{
                              left: `${sx}%`,
                              top: `${by}%`,
                              width: `${sqW}%`,
                              height: `${bh}%`,
                            }}
                          />
                        </>
                      );
                    })()
                  ) : (
                    (() => {
                      const sqW = settings.capS;
                      const sqH = sqW * (9 / 16);
                      const sx = Math.max(0, Math.min(100 - sqW, settings.capX));
                      const sy = Math.max(0, Math.min(100 - sqH, settings.capY));
                      const bh = sqH / 2;
                      const by = sy + sqH / 4;
                      return (
                        <>
                          <div
                            className="absolute border-[2.5px] border-[#FF7A18] bg-[#FF7A18]/10 pointer-events-none"
                            style={{
                              left: `${sx}%`,
                              top: `${sy}%`,
                              width: `${sqW}%`,
                              height: `${sqH}%`,
                            }}
                          />
                          <div
                            className="absolute border-[2.5px] border-[#FF3D81] bg-[#FF3D81]/15 pointer-events-none"
                            style={{
                              left: `${sx}%`,
                              top: `${by}%`,
                              width: `${sqW}%`,
                              height: `${bh}%`,
                            }}
                          />
                        </>
                      );
                    })()
                  )}
                </div>

                {(capArtUrl || capBandUrl) && (
                  <div className="flex-1 w-full grid grid-cols-1 sm:grid-cols-2 gap-3">
                    {capArtUrl && (
                      <div>
                        <p className="text-[11px] text-[#FF7A18] font-semibold mb-1">
                          Kiểu 1: Vuông 1:1 (Hiển thị Full)
                        </p>
                        <img
                          src={capArtUrl}
                          alt="Square HUD crop"
                          className="w-full max-w-[190px] aspect-square rounded-xl object-cover border border-[#FF7A18]/40"
                        />
                      </div>
                    )}
                    {(capBandUrl || capArtUrl) && (
                      <div>
                        <p className="text-[11px] text-[#FF3D81] font-semibold mb-1">
                          Kiểu 2: Ngang 2:1 (Thu nhỏ 1/2)
                        </p>
                        <img
                          src={capBandUrl || capArtUrl!}
                          alt="Wide 2:1 band HUD crop"
                          className="w-full max-w-[220px] aspect-[2/1] rounded-xl object-cover border border-[#FF3D81]/40 bg-[#090C14]"
                        />
                      </div>
                    )}
                  </div>
                )}
              </div>
            </div>
          </SubAccordion>
          )}

          {settings.aaHudMode === 'share_overlay' && (
          <>
          <SubAccordion
            title="Cách 1: Dữ liệu Waze Mod / Wyn Mod lên ảnh bìa gốc"
            icon={<ShieldCheck size={16} />}
            defaultOpen={true}
            badge={
              telemetryStatus.trafficConnected
                ? telemetryStatus.trafficSource === 'wyn'
                  ? 'Wyn Mod OK'
                  : 'Waze Mod OK'
                : (settings.trafficMode ?? 'auto') !== 'off'
                  ? settings.trafficMode ?? 'auto'
                  : undefined
            }
            badgeTone={telemetryStatus.trafficConnected ? 'green' : 'amber'}
          >
            <p className="text-xs text-[#8B93A1] leading-relaxed">
              Đọc trực tiếp tốc độ, giới hạn tốc độ &amp; biển báo từ Waze Mod / Wyn Mod (chuẩn Morphee) để gắn gọn lên ảnh bìa gốc của bài hát đang phát trên Android Auto.
            </p>
            <div className="flex flex-wrap items-center gap-2">
              {(
                [
                  ['off', 'Không dùng'],
                  ['auto', 'Tự động (Waze/Wyn)'],
                  ['waze', 'Waze Mod'],
                  ['wyn', 'Wyn Mod'],
                ] as const
              ).map(([val, label]) => (
                <Pill
                  key={val}
                  text={label}
                  selected={(settings.trafficMode ?? 'off') === val}
                  onClick={() => updateSettings({ trafficMode: val })}
                />
              ))}
            </div>
            <CheckRow
              text="Luôn phóng to biển tốc độ tối đa hết cỡ ảnh bìa (mặc định tự phóng to khi thu nhỏ app xuống thanh dưới Android Auto)"
              checked={Boolean(settings.aaFullLimitCover)}
              onChange={(v) => updateSettings({ aaFullLimitCover: v })}
            />
            <div className="flex flex-wrap items-center gap-2">
              <SoftBtn onClick={() => void requestTrafficAccess('waze')}>
                <KeyRound size={14} className="text-[#FF7A18]" />
                <span>Cấp quyền Waze Mod</span>
              </SoftBtn>
              <SoftBtn onClick={() => void requestTrafficAccess('wyn')}>
                <KeyRound size={14} className="text-[#4CD964]" />
                <span>Cấp quyền Wyn Mod</span>
              </SoftBtn>
            </div>
            {telemetryStatus.trafficStatus && (
              <p
                className={`text-[11px] font-mono-num ${
                  telemetryStatus.trafficAccessNeeded
                    ? 'text-[#FF3D81]'
                    : telemetryStatus.trafficConnected
                      ? 'text-[#4CD964]'
                      : 'text-[#8B93A1]'
                }`}
              >
                {telemetryStatus.trafficStatus}
                {telemetryStatus.alertLabel
                  ? ` · ${telemetryStatus.alertLabel}${telemetryStatus.alertDistanceM && telemetryStatus.alertDistanceM >= 0 ? ` (${telemetryStatus.alertDistanceM}m)` : ''}`
                  : ''}
              </p>
            )}
          </SubAccordion>

          <SubAccordion
            title="Camera 70mai A500S & Cảnh báo khoảng cách (ADAS)"
            icon={<Camera size={16} />}
            badge={
              settings.adasEnabled
                ? telemetryStatus.adasStreaming
                  ? 'Đang quét AI'
                  : 'Đang chờ Wi-Fi'
                : undefined
            }
            badgeTone={telemetryStatus.adasStreaming ? 'green' : 'amber'}
          >
            <p className="text-xs text-[#8B93A1] leading-relaxed">
              Đo khoảng cách xe cùng làn offline qua Wi-Fi 70mai A500S theo Luật giao thông VN (TT 38/2024: 60→35m, 80→55m, 100→70m, &gt;100→100m). Dùng với Android Auto cắm cáp để tránh xung đột Wi-Fi.
            </p>
            <CheckRow
              text="Bật AI đo khoảng cách xe cùng làn qua Wi-Fi camera 70mai A500S"
              checked={Boolean(settings.adasEnabled)}
              onChange={(v) => updateSettings({ adasEnabled: v })}
            />
            <CheckRow
              text="Phát âm cảnh báo ngắn khi khoảng cách nhỏ hơn mức tối thiểu theo luật"
              checked={settings.adasVoiceAlert !== false}
              onChange={(v) => updateSettings({ adasVoiceAlert: v })}
            />
            <p className="text-xs text-[#8B93A1]">Cách tính khoảng cách an toàn tối thiểu:</p>
            <div className="flex flex-wrap items-center gap-2">
              {(
                [
                  ['law_max', 'Luật VN (MAX tốc độ/biển)'],
                  ['law_speed', 'Luật VN (theo tốc độ xe)'],
                  ['ttc_2s', 'Quy tắc 2 giây'],
                ] as const
              ).map(([val, label]) => (
                <Pill
                  key={val}
                  text={label}
                  selected={(settings.adasRule ?? 'law_max') === val}
                  onClick={() => updateSettings({ adasRule: val })}
                />
              ))}
            </div>
            <div className="flex flex-col gap-1.5">
              <label className="text-[11px] text-[#8B93A1]">Địa chỉ RTSP camera 70mai A500S:</label>
              <div className="flex flex-wrap items-center gap-2">
                <input
                  type="text"
                  value={settings.adasRtspUrl || 'rtsp://192.168.0.1:554/livestream/12'}
                  onChange={(e) => updateSettings({ adasRtspUrl: e.target.value })}
                  className="flex-1 min-w-[210px] rounded-xl bg-white/[0.05] border border-white/[0.1] px-3 py-2 text-xs text-white font-mono-num focus:border-[#FF7A18] focus:outline-none"
                />
                <SoftBtn
                  onClick={() => {
                    if (pairingCam) return;
                    setPairingCam(true);
                    setPairMsg('Đang gửi yêu cầu ghép nối tới 192.168.0.1 (nếu cam hỏi hãy bấm nút trên A500S)...');
                    void pairA500s().then((res) => {
                      setPairingCam(false);
                      setPairMsg(res.message);
                    });
                  }}
                >
                  <Camera size={14} className="text-[#FF7A18]" />
                  <span>{pairingCam ? 'Đang ghép nối...' : 'Ghép nối A500S'}</span>
                </SoftBtn>
              </div>
              {pairMsg && <p className="text-[11px] text-[#FF7A18]">{pairMsg}</p>}
            </div>

            <div className="flex flex-col gap-2 pt-1">
              <CropSlider
                label="Hệ số m"
                value={settings.adasDistanceScale ?? 100}
                min={60}
                max={150}
                onChange={(v) => updateSettings({ adasDistanceScale: v })}
              />
              <CropSlider
                label="Tâm làn"
                value={settings.adasLaneCenterX ?? 50}
                min={30}
                max={70}
                onChange={(v) => updateSettings({ adasLaneCenterX: v })}
              />
              <CropSlider
                label="Rộng làn"
                value={settings.adasLaneWidthScale ?? 100}
                min={60}
                max={150}
                onChange={(v) => updateSettings({ adasLaneWidthScale: v })}
              />
            </div>

            {telemetryStatus.adasStatus && (
              <p
                className={`text-[11px] font-mono-num ${
                  telemetryStatus.adasLevel === 3
                    ? 'text-[#FF3D81]'
                    : telemetryStatus.adasLevel === 2
                      ? 'text-[#FFCC00]'
                      : telemetryStatus.adasStreaming
                        ? 'text-[#4CD964]'
                        : 'text-[#8B93A1]'
                }`}
              >
                {telemetryStatus.adasStatus}
              </p>
            )}
            {telemetryStatus.adasPreviewDataUrl && (
              <img
                src={telemetryStatus.adasPreviewDataUrl}
                alt="70mai A500S AI lane preview"
                className="w-full max-w-[320px] aspect-video rounded-xl object-cover border border-white/15 bg-[#090C14]"
              />
            )}
          </SubAccordion>
          </>
          )}
        </CSection>

        <CSection title="Giới thiệu ứng dụng (About)" icon={<Info size={18} />}>
          <div className="flex items-center gap-3.5 p-3 rounded-2xl bg-white/[0.04] border border-white/[0.08]">
            <div className="w-12 h-12 rounded-2xl bg-gradient-to-br from-[#FF7A18] to-[#FF3D81] flex items-center justify-center text-black font-extrabold text-xl shadow-lg shrink-0">
              A
            </div>
            <div className="min-w-0 flex-1">
              <p className="text-sm font-bold text-white">Amusic (AA Music HUD)</p>
              <p className="text-xs text-[#8B93A1]">Phiên bản v3.0.0 (Build 2026)</p>
            </div>
          </div>
          <p className="text-xs text-[#8B93A1] leading-relaxed">
            Trình phát nhạc thông minh đa nền tảng (Web & Android / Android Auto). Hỗ trợ phát nhạc cục bộ, nghe & tải nhạc trực tuyến từ YouTube Music, Zing MP3, NhacCuaTui kèm lời bài hát đồng bộ, phiên âm pinyin và dịch thuật DeepSeek/Google.
          </p>
          <div className="flex items-center justify-between text-xs text-[#8B93A1] border-t border-white/[0.06] pt-2.5">
            <span>Phát triển bởi Hud Music Team</span>
            <span className="text-white/80 font-medium">Bản quyền © 2026</span>
          </div>
        </CSection>

        <button
          type="button"
          onClick={quitApp}
          className="w-full rounded-2xl bg-[#FF3D81]/10 hover:bg-[#FF3D81]/20 border border-[#FF3D81]/25 p-4 flex items-center justify-center gap-2.5 cursor-pointer transition-colors"
        >
          <IconPower color="#FF6B81" size={20} />
          <span className="font-semibold text-[#FF6B81]">Thoát hoàn toàn</span>
        </button>
      </div>

      {pickingApp && (
        <div className="fixed inset-0 z-50 bg-black/75 backdrop-blur-md flex items-center justify-center p-4">
          <div className="w-full max-w-md max-h-[85dvh] rounded-3xl bg-[#121620] border border-white/[0.12] shadow-2xl p-5 flex flex-col gap-3">
            <div className="flex items-center justify-between shrink-0">
              <div className="flex items-center gap-2">
                <Smartphone size={18} className="text-[#FF7A18]" />
                <h3 className="text-lg font-bold text-white">Chọn ứng dụng chụp</h3>
              </div>
              <button
                type="button"
                aria-label="Đóng"
                onClick={() => setPickingApp(false)}
                className="w-8 h-8 rounded-lg hover:bg-white/10 flex items-center justify-center text-[#8B93A1] hover:text-white cursor-pointer"
              >
                <X size={16} />
              </button>
            </div>

            <div className="relative flex items-center shrink-0">
              <Search size={15} className="absolute left-3.5 text-[#8B93A1] pointer-events-none" />
              <input
                type="search"
                value={appSearch}
                onChange={(e) => setAppSearch(e.target.value)}
                placeholder="Tìm tên ứng dụng hoặc package..."
                className="w-full pl-9 pr-3 py-2 rounded-xl bg-white/[0.04] border border-white/[0.1] text-sm text-white placeholder-[#8B93A1] focus:border-[#FF7A18] focus:outline-none"
              />
            </div>

            <div className="flex-1 min-h-0 overflow-y-auto flex flex-col gap-2 pr-1">
              {loadingApps ? (
                <p className="text-xs text-[#8B93A1] py-6 text-center">Đang tải danh sách ứng dụng...</p>
              ) : (
                installedApps
                  .filter((app) => {
                    const q = appSearch.trim().toLowerCase();
                    if (!q) return true;
                    return app.label.toLowerCase().includes(q) || app.pkg.toLowerCase().includes(q);
                  })
                  .map((app) => {
                    const selected = settings.capPkg === app.pkg;
                    return (
                      <button
                        key={app.pkg}
                        type="button"
                        onClick={() => {
                          updateSettings({ capPkg: app.pkg, capLabel: app.label, capEnabled: true });
                          if (!settings.capPkg) setSpeedAppPreset();
                          setPickingApp(false);
                        }}
                        className={`w-full text-left p-3 rounded-2xl border cursor-pointer transition-colors ${
                          selected
                            ? 'bg-[#FF7A18]/15 border-[#FF7A18]/50'
                            : 'bg-white/[0.05] hover:bg-white/[0.1] border-white/[0.08]'
                        }`}
                      >
                        <p className="text-sm font-semibold text-white truncate">{app.label}</p>
                        <p className="text-xs text-[#8B93A1] font-mono-num truncate">{app.pkg}</p>
                      </button>
                    );
                  })
              )}
            </div>

            <div className="pt-2 border-t border-white/[0.08] flex items-center gap-2 shrink-0">
              <input
                type="text"
                value={customPkg}
                onChange={(e) => setCustomPkg(e.target.value)}
                placeholder="Hoặc nhập tên package (VD: com.vietmap.s2)"
                className="flex-1 min-w-0 rounded-xl bg-white/[0.04] border border-white/[0.1] px-3 py-2 text-xs text-white focus:border-[#FF7A18] focus:outline-none"
              />
              <GradBtn
                onClick={() => {
                  const pkg = customPkg.trim();
                  if (!pkg) return;
                  updateSettings({ capPkg: pkg, capLabel: pkg, capEnabled: true });
                  setPickingApp(false);
                }}
              >
                <span>Chọn</span>
              </GradBtn>
            </div>
          </div>
        </div>
      )}
    </div>
  );
};
