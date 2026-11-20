import React, { useEffect, useRef, useState } from 'react';
import { useMusic } from '../context/MusicContext';
import { fmtTime, isVietnameseText } from '../lib/lrc';
import {
  Art,
  GradBtn,
  IconPlay,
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
      className="px-3 py-2 rounded-2xl border border-white/20 text-xs font-bold text-white transition-transform duration-150 active:scale-90 cursor-pointer tabular-nums"
      style={{
        background: neg
          ? 'linear-gradient(180deg, #3B4C9B, #28356A)'
          : 'linear-gradient(180deg, #B0426A, #6E2A45)',
      }}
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
        ? `Lời sớm hơn ${(lyricOffsetMs / 1000).toFixed(1)} giây`
        : `Lời chậm hơn ${(-lyricOffsetMs / 1000).toFixed(1)} giây`;

  return (
    <div className="w-full mt-1.5 rounded-[22px] bg-[#151922]/75 border border-white/[0.13] p-2.5 flex flex-col items-center gap-2 shrink-0">
      <div className="flex items-center gap-2 flex-wrap justify-center">
        <button
          type="button"
          onClick={resetLyricOffset}
          className={`text-sm font-semibold cursor-pointer ${
            lyricOffsetMs === 0 ? 'text-[#8B93A1]' : 'text-[#FF7A18]'
          }`}
        >
          {label}
        </button>
        <span className="text-[11px] text-[#8B93A1]">(+ sớm, − chậm)</span>
      </div>
      <div className="w-full flex items-center justify-between gap-1.5">
        {[-2000, -1000, -500, 500, 1000, 2000].map((d) => (
          <OffsetChip key={d} delta={d} onClick={() => adjustLyricOffset(d)} />
        ))}
      </div>
      {lyricOffsetMs !== 0 && (
        <GradBtn onClick={() => void bakeLyricOffset()} className="text-xs py-2 px-4">
          💾 Lưu vào file (tự cộng/trừ thời gian các dòng)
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
      <div className="w-full h-full flex items-center justify-center overflow-y-auto px-3 py-4">
        <p
          className={`text-center whitespace-pre-line leading-[26px] text-sm sm:text-base ${
            plainLyrics ? 'text-white' : 'text-[#8B93A1]'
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
              className="w-full py-2 px-2 flex flex-col items-center text-center cursor-pointer hover:bg-white/[0.03] rounded-xl transition-colors"
            >
              <span
                className={`transition-all duration-200 leading-snug ${
                  cur
                    ? 'text-[22px] sm:text-[24px] font-bold text-[#FF7A18]'
                    : 'text-[17px] sm:text-[18px] font-normal text-[#B0B6C0]'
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

  // Reset showLyrics if song changes and new song has no lyrics
  useEffect(() => {
    if (!hasLyrics) setShowLyrics(false);
  }, [current?.id, hasLyrics]);

  return (
    <div className="w-full h-full flex flex-col px-5 pt-3 pb-4 max-w-5xl mx-auto">
      {/* Top Bar */}
      <div className="w-full flex items-center gap-2 shrink-0">
        <span className="text-[13px] text-[#8B93A1] flex-1 pl-1">Đang phát</span>
        <NeonButton size={44} title="Thư viện" onClick={() => setScreen(1)}>
          <span className="text-lg">📚</span>
        </NeonButton>
        <NeonButton size={44} title="Hàng đợi" onClick={() => setScreen(4)}>
          <span className="text-lg">📃</span>
        </NeonButton>
        <NeonButton size={44} title="Âm thanh" onClick={() => setScreen(2)}>
          <span className="text-lg">🎚</span>
        </NeonButton>
        <NeonButton size={44} title="Cài đặt" onClick={() => setScreen(3)}>
          <span className="text-lg">⚙</span>
        </NeonButton>
      </div>

      {!current ? (
        <div className="flex-1 flex flex-col items-center justify-center gap-3.5">
          <p className="text-[#8B93A1] text-base">Chưa phát bài nào</p>
          <GradBtn onClick={() => setScreen(1)}>Mở thư viện</GradBtn>
        </div>
      ) : (
        <div className="flex-1 min-h-0 flex flex-col lg:flex-row lg:items-center lg:gap-10 mt-3">
          {/* Left / Top Stage: Album Art OR Lyrics */}
          <div className="flex-1 min-h-0 w-full flex items-center justify-center lg:h-full lg:max-h-[540px]">
            {showLyrics ? (
              <div className="relative w-full h-full max-w-[520px] rounded-[28px] bg-black/40 border border-white/10 p-3 flex flex-col">
                <button
                  type="button"
                  aria-label="Đóng lời"
                  onClick={() => setShowLyrics(false)}
                  className="absolute top-3 right-3 z-10 w-9 h-9 rounded-full bg-black/50 text-white text-lg flex items-center justify-center hover:bg-black/75 cursor-pointer"
                >
                  ✕
                </button>
                <LyricsView />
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
                className={`relative w-full max-w-[380px] sm:max-w-[440px] aspect-square rounded-[28px] shadow-[0_24px_48px_rgba(0,0,0,0.65)] transition-transform duration-150 select-none touch-pan-y ${
                  hasLyrics ? 'cursor-pointer' : ''
                }`}
              >
                <Art song={current} className="w-full h-full" radius="rounded-[28px]" />
                {hasLyrics && (
                  <div className="absolute bottom-3 left-1/2 -translate-x-1/2 px-3 py-1.5 rounded-2xl bg-black/60 text-[11px] text-white whitespace-nowrap pointer-events-none">
                    Nhấn để xem lời bài hát
                  </div>
                )}
              </div>
            )}
          </div>

          {/* Right / Bottom Controls */}
          <div className="w-full lg:w-[420px] shrink-0 flex flex-col mt-3.5 lg:mt-0">
            <div className="flex items-center gap-2">
              <h2 className="text-[22px] sm:text-2xl font-bold text-white truncate flex-1 text-center lg:text-left">
                {getTitle(current)}
              </h2>
              <button
                type="button"
                aria-label={isFav(current) ? 'Bỏ yêu thích' : 'Thêm vào yêu thích'}
                onClick={() => toggleFav(current)}
                className={`p-2 text-[28px] leading-none transition-transform duration-150 active:scale-90 cursor-pointer ${
                  isFav(current) ? 'text-[#FF3D81]' : 'text-[#8B93A1]'
                }`}
              >
                {isFav(current) ? '♥' : '♡'}
              </button>
            </div>

            <p className="text-sm text-[#CFD3D8] truncate text-center lg:text-left">
              {getArtist(current)} • {getAlbum(current)}
            </p>

            {/* Seek Slider */}
            <div className="mt-3">
              <input
                type="range"
                min={0}
                max={dur}
                value={Math.min(positionMs, dur)}
                onMouseDown={() => setSeeking(true)}
                onTouchStart={() => setSeeking(true)}
                onChange={(e) => {
                  const val = Number(e.target.value);
                  setPreviewPositionMs(val);
                }}
                onMouseUp={(e) => {
                  const val = Number((e.target as HTMLInputElement).value);
                  seekTo(val);
                  setSeeking(false);
                }}
                onTouchEnd={(e) => {
                  const val = Number((e.target as HTMLInputElement).value);
                  seekTo(val);
                  setSeeking(false);
                }}
                style={{
                  background: `linear-gradient(to right, #FF7A18 ${pct}%, rgba(255,255,255,0.27) ${pct}%)`,
                }}
                className="w-full aa-slider h-1 rounded-full"
              />
              <div className="flex items-center justify-between text-xs text-[#8B93A1] mt-1 font-mono-num">
                <span>{fmtTime(positionMs)}</span>
                <span>{fmtTime(durationMs)}</span>
              </div>
            </div>

            {/* Transport Row */}
            <div className="mt-3 flex items-center justify-evenly">
              <NeonButton size={48} active={shuffle} title="Ngẫu nhiên" onClick={toggleShuffle}>
                <IconShuffle color={shuffle ? '#FF7A18' : '#8B93A1'} size={22} />
              </NeonButton>
              <NeonButton size={56} title="Bài trước" onClick={playPrevTrack}>
                <IconSkip next={false} color="#FFFFFF" size={26} />
              </NeonButton>
              <PlayOrb playing={isPlaying} onClick={togglePlay} />
              <NeonButton size={56} title="Bài tiếp" onClick={playNextTrack}>
                <IconSkip next={true} color="#FFFFFF" size={26} />
              </NeonButton>
              <NeonButton
                size={48}
                active={repeatMode !== 'off'}
                title="Lặp lại"
                onClick={cycleRepeat}
              >
                <div className="relative flex items-center justify-center">
                  <IconRepeat color={repeatMode !== 'off' ? '#FF7A18' : '#8B93A1'} size={22} />
                  {repeatMode === 'one' && (
                    <span className="absolute text-[10px] font-bold text-white">1</span>
                  )}
                </div>
              </NeonButton>
            </div>
          </div>
        </div>
      )}
    </div>
  );
};
