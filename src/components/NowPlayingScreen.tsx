import React, { useEffect, useRef, useState } from 'react';
import {
  AlignLeft,
  Disc3,
  Heart,
  Library,
  Maximize2,
  Save,
  X,
} from 'lucide-react';
import { useMusic } from '../context/MusicContext';
import { fmtTime, isVietnameseText } from '../lib/lrc';
import {
  Art,
  GradBtn,
  IconRepeat,
  IconShuffle,
  IconSkip,
  NeonButton,
  PlayOrb,
} from './UiPrimitives';

const OffsetChip: React.FC<{ delta: number; onClick: () => void }> = ({ delta, onClick }) => {
  const neg = delta < 0;
  const txt = `${neg ? '−' : '+'}${Math.abs(delta) % 1000 === 0 ? Math.abs(delta) / 1000 : '0,5'}s`;
  return (
    <button
      type="button"
      onClick={onClick}
      className={`px-2.5 sm:px-3 py-1.5 rounded-xl border text-xs font-semibold text-white transition-all duration-150 active:scale-95 cursor-pointer tabular-nums ${
        neg
          ? 'bg-indigo-500/20 hover:bg-indigo-500/30 border-indigo-400/25'
          : 'bg-rose-500/20 hover:bg-rose-500/30 border-rose-400/25'
      }`}
    >
      {txt}
    </button>
  );
};

export const LyricOffsetBar: React.FC = () => {
  const {
    lyricOffsetMs,
    lyricSaveMsg,
    adjustLyricOffset,
    resetLyricOffset,
    bakeLyricOffset,
  } = useMusic();

  const label =
    lyricOffsetMs === 0
      ? 'Khớp gốc'
      : lyricOffsetMs > 0
        ? `Lời sớm hơn ${(lyricOffsetMs / 1000).toFixed(1)}s`
        : `Lời chậm hơn ${(-lyricOffsetMs / 1000).toFixed(1)}s`;

  return (
    <div className="w-full mt-2 rounded-2xl bg-[#121620]/85 backdrop-blur-md border border-white/[0.08] p-3 flex flex-col items-center gap-2 shrink-0">
      <div className="flex items-center gap-2 flex-wrap justify-center">
        <button
          type="button"
          onClick={resetLyricOffset}
          className={`text-xs font-semibold cursor-pointer ${
            lyricOffsetMs === 0 ? 'text-[#8B93A1]' : 'text-[#FF7A18]'
          }`}
        >
          {label}
        </button>
        <span className="text-[11px] text-[#8B93A1]">· (+ sớm, − chậm)</span>
      </div>
      <div className="w-full flex items-center justify-between gap-1">
        {[-2000, -1000, -500, 500, 1000, 2000].map((d) => (
          <OffsetChip key={d} delta={d} onClick={() => adjustLyricOffset(d)} />
        ))}
      </div>
      {lyricOffsetMs !== 0 && (
        <GradBtn onClick={() => void bakeLyricOffset()} className="text-xs py-2 px-3.5">
          <Save size={14} />
          <span>Lưu vào file (cộng/trừ mốc thời gian)</span>
        </GradBtn>
      )}
      {lyricSaveMsg && (
        <p className="text-[11px] text-[#FF7A18] text-center">{lyricSaveMsg}</p>
      )}
    </div>
  );
};

export const LyricsView: React.FC<{ showOffsetBar?: boolean }> = ({ showOffsetBar = true }) => {
  const { lyricLines, plainLyrics, positionMs, lyricOffsetMs, seekTo } = useMusic();
  const containerRef = useRef<HTMLDivElement>(null);
  const lineRefs = useRef<Array<HTMLButtonElement | null>>([]);

  const pos = positionMs + lyricOffsetMs;
  let activeIdx = 0;
  for (let i = 0; i < lyricLines.length; i++) {
    if (lyricLines[i].timeMs <= pos + 250) activeIdx = i;
    else break;
  }

  useEffect(() => {
    const container = containerRef.current;
    const el = lineRefs.current[activeIdx];
    if (!container || !el) return;
    const targetTop = el.offsetTop - container.clientHeight * 0.28;
    container.scrollTo({
      top: Math.max(0, targetTop),
      behavior: 'smooth',
    });
  }, [activeIdx, lyricLines.length]);

  if (lyricLines.length === 0) {
    return (
      <div className="w-full h-full flex items-center justify-center overflow-y-auto px-4 py-6">
        <p
          className={`text-center whitespace-pre-line leading-7 text-sm sm:text-base ${
            plainLyrics ? 'text-white/95' : 'text-[#8B93A1]'
          }`}
        >
          {plainLyrics ||
            'Chưa có lời.\nVào menu ⋮ của bài, chọn Sửa thông tin để tải hoặc dán lời.'}
        </p>
      </div>
    );
  }

  return (
    <div className="w-full h-full flex flex-col min-h-0">
      <div
        ref={containerRef}
        className="flex-1 overflow-y-auto px-2 pt-2 pb-44 flex flex-col items-center"
      >
        {lyricLines.map((l, i) => {
          const cur = i === activeIdx;
          return (
            <button
              key={`${l.timeMs}_${i}`}
              ref={(el) => {
                lineRefs.current[i] = el;
              }}
              type="button"
              onClick={() => seekTo(Math.max(0, l.timeMs - lyricOffsetMs))}
              className={`w-full py-2.5 px-3 flex flex-col items-center text-center cursor-pointer rounded-xl transition-all duration-200 ${
                cur ? 'bg-white/[0.04]' : 'hover:bg-white/[0.03]'
              }`}
            >
              <span
                className={`transition-all duration-200 leading-snug ${
                  cur
                    ? 'text-[21px] sm:text-[24px] font-bold text-[#FF7A18]'
                    : 'text-[16px] sm:text-[18px] font-normal text-[#B0B6C0]/80'
                }`}
              >
                {l.text || '♪'}
              </span>
              {l.extras.map((ex, j) => {
                const vn = isVietnameseText(ex);
                return (
                  <span
                    key={j}
                    className={`mt-0.5 leading-snug ${
                      cur ? 'text-[15px]' : 'text-[13px]'
                    } ${vn ? 'not-italic' : 'italic'} ${
                      vn
                        ? cur
                          ? 'text-white'
                          : 'text-[#8B93A1]'
                        : cur
                          ? 'text-[#FFB074]'
                          : 'text-[#7A808C]'
                    }`}
                  >
                    {ex}
                  </span>
                );
              })}
            </button>
          );
        })}
      </div>
      {showOffsetBar && <LyricOffsetBar />}
    </div>
  );
};

export const NowPlayingScreen: React.FC = () => {
  const {
    current,
    isPlaying,
    positionMs,
    durationMs,
    shuffle,
    repeatMode,
    lyricLines,
    plainLyrics,
    setScreen,
    setLockLyricsOpen,
    getTitle,
    getArtist,
    getAlbum,
    isFav,
    toggleFav,
    togglePlay,
    playNextTrack,
    playPrevTrack,
    seekTo,
    setSeeking,
    setPreviewPositionMs,
    toggleShuffle,
    cycleRepeat,
  } = useMusic();

  const [showLyrics, setShowLyrics] = useState(false);
  const [dragDx, setDragDx] = useState(0);
  const dragStartX = useRef<number | null>(null);
  const didSwipe = useRef(false);

  const hasLyrics = lyricLines.length > 0 || plainLyrics.trim().length > 0;
  const dur = Math.max(durationMs, 1);
  const pct = Math.max(0, Math.min(100, (positionMs / dur) * 100));

  useEffect(() => {
    if (!hasLyrics) setShowLyrics(false);
  }, [current?.id, hasLyrics]);

  if (!current) {
    return (
      <div className="w-full h-full flex flex-col items-center justify-center gap-4 px-5 max-w-5xl mx-auto">
        <div className="w-16 h-16 rounded-2xl bg-white/[0.05] border border-white/[0.09] flex items-center justify-center text-[#8B93A1]">
          <Disc3 size={30} />
        </div>
        <p className="text-[#8B93A1] text-base">Chưa phát bài nào</p>
        <GradBtn onClick={() => setScreen(1)}>
          <Library size={16} />
          <span>Mở thư viện</span>
        </GradBtn>
      </div>
    );
  }

  return (
    <div className="w-full h-full flex flex-col justify-center px-5 pt-2 pb-20 md:pb-6 max-w-6xl mx-auto overflow-y-auto">
      <div className="w-full grid grid-cols-1 lg:grid-cols-12 gap-6 lg:gap-12 items-center">
        {/* Left Stage: Cover Art or Synced Lyrics */}
        <div className="lg:col-span-6 flex flex-col items-center justify-center min-h-0">
          {showLyrics ? (
            <div className="relative w-full max-w-[460px] h-[380px] sm:h-[440px] lg:h-[480px] rounded-3xl bg-[#121620]/75 backdrop-blur-xl border border-white/[0.1] p-3.5 flex flex-col shadow-2xl">
              <div className="flex items-center justify-between pb-2 px-1 border-b border-white/[0.07] shrink-0">
                <div className="flex items-center gap-2 text-xs font-medium text-[#8B93A1]">
                  <AlignLeft size={14} className="text-[#FF7A18]" />
                  <span>Lời bài hát</span>
                </div>
                <div className="flex items-center gap-1">
                  <button
                    type="button"
                    title="Toàn màn hình HUD"
                    onClick={() => setLockLyricsOpen(true)}
                    className="w-8 h-8 rounded-lg hover:bg-white/10 text-[#8B93A1] hover:text-white flex items-center justify-center cursor-pointer"
                  >
                    <Maximize2 size={15} />
                  </button>
                  <button
                    type="button"
                    aria-label="Đóng lời"
                    onClick={() => setShowLyrics(false)}
                    className="w-8 h-8 rounded-lg hover:bg-white/10 text-[#8B93A1] hover:text-white flex items-center justify-center cursor-pointer"
                  >
                    <X size={16} />
                  </button>
                </div>
              </div>
              <div className="flex-1 min-h-0">
                <LyricsView />
              </div>
            </div>
          ) : (
            <div
              onPointerDown={(e) => {
                dragStartX.current = e.clientX;
                didSwipe.current = false;
              }}
              onPointerMove={(e) => {
                if (dragStartX.current === null) return;
                const dx = e.clientX - dragStartX.current;
                if (Math.abs(dx) > 8) didSwipe.current = true;
                setDragDx(dx);
              }}
              onPointerUp={() => {
                if (dragStartX.current !== null) {
                  if (dragDx < -75) playNextTrack();
                  else if (dragDx > 75) playPrevTrack();
                }
                dragStartX.current = null;
                setDragDx(0);
              }}
              onPointerCancel={() => {
                dragStartX.current = null;
                setDragDx(0);
              }}
              onClick={() => {
                if (!didSwipe.current && hasLyrics) setShowLyrics(true);
              }}
              style={{
                transform: `translateX(${dragDx}px)`,
                opacity: Math.max(0.5, 1 - Math.abs(dragDx) / 900),
              }}
              className={`group relative w-full max-w-[330px] sm:max-w-[420px] aspect-square rounded-3xl shadow-[0_28px_60px_rgba(0,0,0,0.65)] transition-transform duration-150 select-none touch-pan-y ${
                hasLyrics ? 'cursor-pointer' : ''
              }`}
            >
              <Art song={current} className="w-full h-full" radius="rounded-3xl" />
              {hasLyrics && (
                <div className="absolute bottom-3.5 left-1/2 -translate-x-1/2 inline-flex items-center gap-1.5 px-3.5 py-1.5 rounded-xl bg-black/65 backdrop-blur-md border border-white/10 text-xs text-white/95 whitespace-nowrap pointer-events-none">
                  <AlignLeft size={13} className="text-[#FF7A18]" />
                  <span>Nhấn để xem lời bài hát</span>
                </div>
              )}
            </div>
          )}
        </div>

        {/* Right Stage: Track Details, Scrub Bar & Transport */}
        <div className="lg:col-span-6 w-full max-w-[460px] mx-auto lg:mx-0 flex flex-col">
          {/* Quick Mode Switcher when lyrics exist */}
          <div className="flex items-center justify-between mb-3">
            <div className="inline-flex items-center p-1 rounded-xl bg-white/[0.05] border border-white/[0.08]">
              <button
                type="button"
                onClick={() => setShowLyrics(false)}
                className={`inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg text-xs font-medium transition-colors cursor-pointer ${
                  !showLyrics ? 'bg-white/15 text-white' : 'text-[#8B93A1] hover:text-white'
                }`}
              >
                <Disc3 size={13} />
                <span>Ảnh bìa</span>
              </button>
              <button
                type="button"
                onClick={() => setShowLyrics(true)}
                className={`inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg text-xs font-medium transition-colors cursor-pointer ${
                  showLyrics ? 'bg-white/15 text-white' : 'text-[#8B93A1] hover:text-white'
                }`}
              >
                <AlignLeft size={13} />
                <span>Lời bài hát</span>
              </button>
            </div>

            <button
              type="button"
              onClick={() => setLockLyricsOpen(true)}
              className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-xl bg-white/[0.05] hover:bg-white/[0.1] border border-white/[0.08] text-xs font-medium text-[#8B93A1] hover:text-white transition-colors cursor-pointer"
            >
              <Maximize2 size={13} />
              <span>HUD</span>
            </button>
          </div>

          {/* Title + Favorite */}
          <div className="flex items-start gap-3">
            <div className="flex-1 min-w-0">
              <h2 className="text-2xl sm:text-[28px] font-bold text-white tracking-tight truncate">
                {getTitle(current)}
              </h2>
              <p className="text-sm text-[#CFD3D8] truncate mt-1">
                {getArtist(current)} · {getAlbum(current)}
              </p>
            </div>
            <button
              type="button"
              aria-label={isFav(current) ? 'Bỏ yêu thích' : 'Thêm vào yêu thích'}
              onClick={() => toggleFav(current)}
              className={`w-11 h-11 rounded-xl flex items-center justify-center transition-all duration-150 active:scale-90 cursor-pointer shrink-0 border ${
                isFav(current)
                  ? 'bg-[#FF3D81]/15 border-[#FF3D81]/40 text-[#FF3D81]'
                  : 'bg-white/[0.04] border-white/[0.08] text-[#8B93A1] hover:text-white'
              }`}
            >
              <Heart
                size={20}
                fill={isFav(current) ? '#FF3D81' : 'none'}
                strokeWidth={2}
              />
            </button>
          </div>

          {/* Seek Slider */}
          <div className="mt-6">
            <input
              type="range"
              min={0}
              max={dur}
              value={Math.min(positionMs, dur)}
              onMouseDown={() => setSeeking(true)}
              onTouchStart={() => setSeeking(true)}
              onChange={(e) => {
                setPreviewPositionMs(Number(e.target.value));
              }}
              onMouseUp={(e) => {
                seekTo(Number((e.target as HTMLInputElement).value));
                setSeeking(false);
              }}
              onTouchEnd={(e) => {
                seekTo(Number((e.target as HTMLInputElement).value));
                setSeeking(false);
              }}
              style={{
                background: `linear-gradient(to right, #FF7A18 ${pct}%, rgba(255,255,255,0.18) ${pct}%)`,
              }}
              className="w-full aa-slider h-1.5 rounded-full"
            />
            <div className="flex items-center justify-between text-xs text-[#8B93A1] mt-2 font-mono-num">
              <span>{fmtTime(positionMs)}</span>
              <span>{fmtTime(durationMs)}</span>
            </div>
          </div>

          {/* Transport Row */}
          <div className="mt-5 flex items-center justify-between sm:justify-evenly gap-2">
            <NeonButton size={44} active={shuffle} title="Ngẫu nhiên" onClick={toggleShuffle}>
              <IconShuffle color={shuffle ? '#FF7A18' : '#8B93A1'} size={18} />
            </NeonButton>
            <NeonButton size={52} title="Bài trước" onClick={playPrevTrack}>
              <IconSkip next={false} color="#FFFFFF" size={22} />
            </NeonButton>
            <PlayOrb playing={isPlaying} size={78} onClick={togglePlay} />
            <NeonButton size={52} title="Bài tiếp" onClick={playNextTrack}>
              <IconSkip next={true} color="#FFFFFF" size={22} />
            </NeonButton>
            <NeonButton
              size={44}
              active={repeatMode !== 'off'}
              title="Lặp lại"
              onClick={cycleRepeat}
            >
              <div className="relative flex items-center justify-center">
                <IconRepeat color={repeatMode !== 'off' ? '#FF7A18' : '#8B93A1'} size={18} />
                {repeatMode === 'one' && (
                  <span className="absolute -top-1 -right-1.5 w-3.5 h-3.5 rounded-full bg-[#FF7A18] text-[9px] font-bold text-black flex items-center justify-center">
                    1
                  </span>
                )}
              </div>
            </NeonButton>
          </div>
        </div>
      </div>
    </div>
  );
};
