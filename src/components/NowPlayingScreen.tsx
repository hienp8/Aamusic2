import React, { useEffect, useLayoutEffect, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import {
  AlertCircle,
  AlignLeft,
  Clock,
  Disc3,
  EyeOff,
  Globe,
  Heart,
  Library,
  ListMusic,
  ListPlus,
  Maximize2,
  MoreVertical,
  Pause,
  Pencil,
  Play,
  Plus,
  RotateCcw,
  RotateCw,
  Save,
  Timer,
  Trash2,
  X,
} from 'lucide-react';
import { useMusic } from '../context/MusicContext';
import { fmtTime, hasHan, isVietnameseText } from '../lib/lrc';
import {
  clearLyricLineTimestamp,
  ensurePinyinInLyrics,
  extractLeadingLrcTag,
  formatLrcTag,
  isLrcMetaTagLine,
  isPinyinLine,
  stampLyricLineTimestamp,
  stripLeadingLrcTags,
} from '../lib/pinyinLyrics';
import {
  Art,
  GradBtn,
  IconRepeat,
  IconShuffle,
  IconSkip,
  NeonButton,
  PlayOrb,
  SoftBtn,
} from './UiPrimitives';

const OffsetChip: React.FC<{ delta: number; onClick: () => void }> = ({ delta, onClick }) => {
  const neg = delta < 0;
  const txt = `${neg ? '−' : '+'}${Math.abs(delta) % 1000 === 0 ? Math.abs(delta) / 1000 : '0,5'}s`;
  return (
    <button
      type="button"
      onClick={onClick}
      className={`flex-1 min-w-0 py-1 px-1 rounded-lg border text-[11px] font-semibold text-white transition-all duration-150 active:scale-95 cursor-pointer tabular-nums ${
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
        ? `Sớm +${(lyricOffsetMs / 1000).toFixed(1)}s`
        : `Chậm ${(lyricOffsetMs / 1000).toFixed(1)}s`;

  return (
    <div className="w-full mt-1.5 rounded-xl bg-white/[0.04] border border-white/[0.08] px-2 py-1.5 flex flex-col gap-1.5 shrink-0">
      <div className="w-full flex items-center gap-1">
        {[-2000, -1000, -500, 500, 1000, 2000].map((d) => (
          <OffsetChip key={d} delta={d} onClick={() => adjustLyricOffset(d)} />
        ))}
      </div>
      <div className="flex items-center justify-between gap-2 px-0.5">
        <button
          type="button"
          onClick={resetLyricOffset}
          className={`inline-flex items-center gap-1 text-[11px] font-semibold cursor-pointer ${
            lyricOffsetMs === 0 ? 'text-[#8B93A1]' : 'text-[#FF7A18]'
          }`}
        >
          {lyricOffsetMs !== 0 && <RotateCcw size={11} />}
          <span>{label}</span>
        </button>
        {lyricOffsetMs !== 0 ? (
          <button
            type="button"
            onClick={() => void bakeLyricOffset()}
            className="inline-flex items-center gap-1 px-2.5 py-1 rounded-lg text-[11px] font-semibold text-white cursor-pointer"
            style={{ background: 'linear-gradient(90deg, #FF7A18, #FF3D81)' }}
          >
            <Save size={11} />
            <span>Lưu vào file</span>
          </button>
        ) : (
          <span className="text-[10px] text-[#8B93A1]">+ sớm, − chậm</span>
        )}
      </div>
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
    const cRect = container.getBoundingClientRect();
    const eRect = el.getBoundingClientRect();
    const elTopInScroll = eRect.top - cRect.top + container.scrollTop;
    const targetTop = elTopInScroll - container.clientHeight * 0.28;
    container.scrollTo({
      top: Math.max(0, targetTop),
      behavior: 'smooth',
    });
  }, [activeIdx, lyricLines.length]);

  if (lyricLines.length === 0) {
    return (
      <div className="w-full h-full flex items-center justify-center overflow-y-auto px-4 py-4">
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
        className="relative flex-1 min-h-0 overflow-y-auto px-2 pt-5 pb-24 flex flex-col items-center"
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
              className={`w-full py-2 px-2.5 flex flex-col items-center text-center cursor-pointer rounded-xl transition-all duration-200 ${
                cur ? 'bg-white/[0.05]' : 'hover:bg-white/[0.03]'
              }`}
            >
              <span
                className={`transition-all duration-200 leading-snug ${
                  cur
                    ? 'text-[19px] sm:text-[22px] font-bold text-[#FF7A18]'
                    : 'text-[15px] sm:text-[17px] font-normal text-[#B0B6C0]/80'
                }`}
              >
                {l.text || '♪'}
              </span>
              {l.extras.map((ex, j) => {
                const vn = !isPinyinLine(ex) && isVietnameseText(ex);
                return (
                  <span
                    key={j}
                    className={`mt-0.5 leading-snug ${
                      cur ? 'text-[14px]' : 'text-[12px]'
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
    queue,
    isPlaying,
    positionMs,
    durationMs,
    playbackError,
    clearPlaybackError,
    shuffle,
    repeatMode,
    lyricLines,
    plainLyrics,
    lyricOffsetMs,
    setScreen,
    setLibrarySub,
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
    loadSongLyricsText,
    applyTags,
    getLivePositionMs,
    playNextInQueue,
    addToQueue,
    setPickForPlaylist,
    setEditingSong,
    hideSong,
    setConfirmDeleteSong,
  } = useMusic();

  const [showLyrics, setShowLyrics] = useState(false);
  const [offsetOpen, setOffsetOpen] = useState(false);
  const [syncMode, setSyncMode] = useState(false);
  const [syncDraft, setSyncDraft] = useState('');
  const [syncDirty, setSyncDirty] = useState(false);
  const [syncSaving, setSyncSaving] = useState(false);
  const [syncSaveMsg, setSyncSaveMsg] = useState('');
  const [liveMs, setLiveMs] = useState(0);
  const [lastStampedIdx, setLastStampedIdx] = useState<number | null>(null);
  const syncRowRefs = useRef<Array<HTMLDivElement | null>>([]);
  const [dragDx, setDragDx] = useState(0);
  const dragStartX = useRef<number | null>(null);
  const didSwipe = useRef(false);
  const [menuOpen, setMenuOpen] = useState(false);
  const [menuStyle, setMenuStyle] = useState<{ top: number; right: number; maxH: number }>({
    top: 0,
    right: 12,
    maxH: 360,
  });
  const menuBtnRef = useRef<HTMLButtonElement>(null);
  const menuRef = useRef<HTMLDivElement>(null);

  const hasLyrics = lyricLines.length > 0 || plainLyrics.trim().length > 0;
  const dur = Math.max(durationMs, 1);
  const pct = Math.max(0, Math.min(100, (positionMs / dur) * 100));

  useEffect(() => {
    if (!hasLyrics) setShowLyrics(false);
  }, [current?.id, hasLyrics]);

  useEffect(() => {
    setSyncMode(false);
    setSyncDraft('');
    setSyncDirty(false);
    setSyncSaveMsg('');
    setLastStampedIdx(null);
    setMenuOpen(false);
  }, [current?.id]);

  const updateMenuPosition = () => {
    const btn = menuBtnRef.current;
    if (!btn) return;
    const rect = btn.getBoundingClientRect();
    const mh = menuRef.current?.offsetHeight || 310;
    const bottomReserve = window.innerWidth >= 768 ? 16 : 68;
    const spaceBelow = window.innerHeight - rect.bottom - bottomReserve;
    const spaceAbove = rect.top - 12;
    const openUp = spaceBelow < mh + 8 && spaceAbove > spaceBelow;
    const right = Math.max(8, window.innerWidth - rect.right);

    if (openUp) {
      const maxH = Math.max(160, rect.top - 18);
      const usedH = Math.min(mh, maxH);
      const top = Math.max(12, rect.top - usedH - 6);
      setMenuStyle({ top, right, maxH });
    } else {
      const maxH = Math.max(160, window.innerHeight - rect.bottom - bottomReserve);
      const usedH = Math.min(mh, maxH);
      const top = Math.max(12, Math.min(rect.bottom + 6, window.innerHeight - usedH - bottomReserve));
      setMenuStyle({ top, right, maxH });
    }
  };

  useLayoutEffect(() => {
    if (!menuOpen) return;
    updateMenuPosition();
  }, [menuOpen]);

  useEffect(() => {
    if (!menuOpen) return;
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') setMenuOpen(false);
    };
    const onResize = () => updateMenuPosition();
    window.addEventListener('keydown', onKey);
    window.addEventListener('resize', onResize);
    return () => {
      window.removeEventListener('keydown', onKey);
      window.removeEventListener('resize', onResize);
    };
  }, [menuOpen]);

  useEffect(() => {
    if (!syncMode || !showLyrics) return;
    setLiveMs(getLivePositionMs());
    if (!isPlaying) return;
    const id = window.setInterval(() => {
      setLiveMs(getLivePositionMs());
    }, 80);
    return () => window.clearInterval(id);
  }, [syncMode, showLyrics, isPlaying, positionMs, getLivePositionMs]);

  if (!current) {
    return (
      <div className="w-full h-full flex flex-col items-center justify-center gap-4 px-5 max-w-5xl mx-auto">
        <div className="w-16 h-16 rounded-2xl bg-white/[0.05] border border-white/[0.09] flex items-center justify-center text-[#8B93A1]">
          <Disc3 size={30} />
        </div>
        <p className="text-[#8B93A1] text-base">Chưa phát bài nào</p>
        <div className="flex flex-wrap items-center justify-center gap-2.5">
          <GradBtn
            onClick={() => {
              setLibrarySub(0);
              setScreen(1);
            }}
          >
            <Library size={16} />
            <span>Mở thư viện</span>
          </GradBtn>
          <SoftBtn onClick={() => setScreen(5)}>
            <Globe size={16} className="text-[#FF7A18]" />
            <span>Nhạc Online</span>
          </SoftBtn>
          {queue.length > 0 && (
            <SoftBtn onClick={() => setScreen(4)}>
              <ListMusic size={16} className="text-[#FF7A18]" />
              <span>{`Hàng đợi (${queue.length})`}</span>
            </SoftBtn>
          )}
        </div>
      </div>
    );
  }

  return (
    <div className="w-full h-full flex flex-col lg:justify-center px-4 sm:px-6 py-2 sm:py-4 max-w-6xl mx-auto overflow-hidden">
      <div className="w-full h-full lg:h-auto flex flex-col lg:grid lg:grid-cols-12 gap-2.5 sm:gap-5 lg:gap-12 lg:items-center min-h-0">
        {/* Top/Left Stage: Cover Art or Synced Lyrics (auto-adapts to available height) */}
        <div className="flex-1 min-h-0 w-full lg:flex-none lg:col-span-6 flex flex-col items-center justify-center">
          {showLyrics ? (
            <div className="relative w-full max-w-[460px] h-full lg:h-[480px] min-h-0 rounded-2xl sm:rounded-3xl bg-[#121620]/75 backdrop-blur-xl border border-white/[0.1] p-2.5 sm:p-3.5 flex flex-col shadow-2xl">
              <div className="flex items-center justify-between gap-2 pb-1.5 px-1 border-b border-white/[0.07] shrink-0">
                <div className="flex items-center gap-1.5 text-xs font-medium text-[#8B93A1]">
                  <AlignLeft size={14} className="text-[#FF7A18]" />
                  <span>Lời bài hát</span>
                </div>
                <div className="flex items-center gap-1">
                  <button
                    type="button"
                    onClick={async () => {
                      if (syncMode) {
                        setSyncMode(false);
                        return;
                      }
                      setSyncSaveMsg('');
                      setLastStampedIdx(null);
                      const loaded = await loadSongLyricsText(current);
                      const enriched = ensurePinyinInLyrics(loaded || plainLyrics || '');
                      if (!enriched.trim()) {
                        setSyncSaveMsg('Chưa có lời để sửa đồng bộ.');
                        return;
                      }
                      setSyncDraft(enriched);
                      setSyncDirty(false);
                      setSyncMode(true);
                      if (!isPlaying) togglePlay();
                    }}
                    className={`inline-flex items-center gap-1 px-2 py-1 rounded-lg text-[11px] font-semibold border transition-colors cursor-pointer ${
                      syncMode
                        ? 'bg-[#FF7A18]/20 border-[#FF7A18]/50 text-[#FF7A18]'
                        : 'bg-white/[0.04] border-white/[0.08] text-[#8B93A1] hover:text-white'
                    }`}
                  >
                    <Timer size={12} />
                    <span>{syncMode ? 'Đang sửa đồng bộ' : 'Sửa đồng bộ'}</span>
                  </button>
                  {lyricLines.length > 0 && !syncMode && (
                    <button
                      type="button"
                      onClick={() => setOffsetOpen((o) => !o)}
                      className={`inline-flex items-center gap-1 px-2 py-1 rounded-lg text-[11px] font-semibold border transition-colors cursor-pointer tabular-nums ${
                        offsetOpen || lyricOffsetMs !== 0
                          ? 'bg-[#FF7A18]/15 border-[#FF7A18]/40 text-[#FF7A18]'
                          : 'bg-white/[0.04] border-white/[0.08] text-[#8B93A1] hover:text-white'
                      }`}
                    >
                      <Clock size={12} />
                      <span>
                        {lyricOffsetMs === 0
                          ? '±0.0s'
                          : `${lyricOffsetMs > 0 ? '+' : ''}${(lyricOffsetMs / 1000).toFixed(1)}s`}
                      </span>
                    </button>
                  )}
                  <button
                    type="button"
                    title="Toàn màn hình HUD"
                    onClick={() => setLockLyricsOpen(true)}
                    className="w-7 h-7 rounded-lg hover:bg-white/10 text-[#8B93A1] hover:text-white flex items-center justify-center cursor-pointer"
                  >
                    <Maximize2 size={14} />
                  </button>
                  <button
                    type="button"
                    aria-label="Đóng lời"
                    onClick={() => setShowLyrics(false)}
                    className="w-7 h-7 rounded-lg hover:bg-white/10 text-[#8B93A1] hover:text-white flex items-center justify-center cursor-pointer"
                  >
                    <X size={15} />
                  </button>
                </div>
              </div>
              <div className="flex-1 min-h-0 flex flex-col">
                {syncMode ? (
                  <div className="flex-1 min-h-0 flex flex-col gap-1.5 pt-1.5">
                    <div className="rounded-xl bg-white/[0.04] border border-white/[0.08] px-2 py-1.5 flex items-center justify-between gap-1.5 shrink-0">
                      <div className="flex items-center gap-1">
                        <button
                          type="button"
                          onClick={togglePlay}
                          className="w-7 h-7 rounded-lg flex items-center justify-center text-white cursor-pointer shrink-0"
                          style={{ background: 'linear-gradient(135deg, #FF7A18, #FF3D81)' }}
                          title={isPlaying ? 'Tạm dừng' : 'Phát'}
                        >
                          {isPlaying ? <Pause size={13} /> : <Play size={13} />}
                        </button>
                        <button
                          type="button"
                          onClick={() => {
                            const next = Math.max(0, getLivePositionMs() - 3000);
                            seekTo(next);
                            setLiveMs(next);
                          }}
                          className="px-1.5 py-1 rounded-lg bg-white/[0.06] hover:bg-white/[0.12] border border-white/[0.08] text-[11px] font-medium text-white inline-flex items-center gap-0.5 cursor-pointer"
                        >
                          <RotateCcw size={11} />
                          <span>3s</span>
                        </button>
                        <button
                          type="button"
                          onClick={() => {
                            const maxMs = durationMs > 0 ? durationMs : Number.MAX_SAFE_INTEGER;
                            const next = Math.min(maxMs, getLivePositionMs() + 3000);
                            seekTo(next);
                            setLiveMs(next);
                          }}
                          className="px-1.5 py-1 rounded-lg bg-white/[0.06] hover:bg-white/[0.12] border border-white/[0.08] text-[11px] font-medium text-white inline-flex items-center gap-0.5 cursor-pointer"
                        >
                          <RotateCw size={11} />
                          <span>3s</span>
                        </button>
                        <span className="ml-1 px-2 py-0.5 rounded-md bg-[#FF7A18]/15 border border-[#FF7A18]/40 text-[11px] font-bold text-[#FF7A18] font-mono-num">
                          {formatLrcTag(liveMs)}
                        </span>
                      </div>
                      <button
                        type="button"
                        disabled={syncSaving || !syncDirty}
                        onClick={async () => {
                          setSyncSaving(true);
                          setSyncSaveMsg('');
                          try {
                            const { err } = await applyTags(
                              current,
                              null,
                              null,
                              null,
                              syncDraft,
                              null
                            );
                            if (err) {
                              setSyncSaveMsg(`Đã lưu trong app (${err}).`);
                            } else {
                              setSyncSaveMsg('Đã lưu lời đồng bộ!');
                            }
                            setSyncDirty(false);
                          } finally {
                            setSyncSaving(false);
                          }
                        }}
                        className={`inline-flex items-center gap-1 px-2.5 py-1 rounded-lg text-[11px] font-semibold text-white cursor-pointer transition-opacity ${
                          !syncDirty ? 'opacity-50' : ''
                        }`}
                        style={{ background: 'linear-gradient(90deg, #FF7A18, #FF3D81)' }}
                      >
                        <Save size={11} />
                        <span>{syncSaving ? 'Đang lưu...' : 'Lưu'}</span>
                      </button>
                    </div>
                    {syncSaveMsg ? (
                      <p className="text-[11px] text-[#FF7A18] text-center shrink-0">{syncSaveMsg}</p>
                    ) : (
                      <p className="text-[10px] text-[#8B93A1] text-center shrink-0">
                        Chạm vào đầu dòng (hoặc dòng lời) để gắn giờ phát hiện tại
                      </p>
                    )}
                    <div className="flex-1 min-h-0 overflow-y-auto px-0.5 pb-6 flex flex-col gap-1">
                      {syncDraft.split(/\r?\n/).map((rawLine, idx) => {
                        const trimmed = rawLine.trim();
                        if (!trimmed) return null;
                        if (isLrcMetaTagLine(trimmed)) {
                          return (
                            <div
                              key={idx}
                              className="px-2 py-0.5 text-[10px] text-[#8B93A1]/70 font-mono-num"
                            >
                              {trimmed}
                            </div>
                          );
                        }
                        const tag = extractLeadingLrcTag(rawLine);
                        const content = stripLeadingLrcTags(rawLine);
                        const isHanLine = hasHan(content);
                        const isPy = !isHanLine && isPinyinLine(content);
                        const isVi = !isHanLine && !isPy && isVietnameseText(content);
                        const justStamped = lastStampedIdx === idx;

                        const stampThisLine = () => {
                          const ms = getLivePositionMs();
                          if (!isPlaying) togglePlay();
                          const next = stampLyricLineTimestamp(syncDraft, idx, ms, true);
                          setSyncDraft(next);
                          setSyncDirty(true);
                          setSyncSaveMsg('');
                          setLastStampedIdx(idx);
                          setLiveMs(ms);
                          const arr = next.split(/\r?\n/);
                          for (let j = idx + 1; j < arr.length; j++) {
                            const cand = arr[j].trim();
                            if (cand && !isLrcMetaTagLine(cand)) {
                              syncRowRefs.current[j]?.scrollIntoView({
                                block: 'nearest',
                                behavior: 'smooth',
                              });
                              break;
                            }
                          }
                        };

                        return (
                          <div
                            key={idx}
                            ref={(el) => {
                              syncRowRefs.current[idx] = el;
                            }}
                            className={`flex items-center gap-1.5 rounded-xl px-2 py-1 border transition-colors ${
                              justStamped
                                ? 'bg-[#FF7A18]/15 border-[#FF7A18]/50'
                                : 'bg-white/[0.02] hover:bg-white/[0.06] border-white/[0.06]'
                            }`}
                          >
                            <button
                              type="button"
                              onClick={stampThisLine}
                              className={`shrink-0 px-1.5 py-0.5 rounded-md text-[10px] font-semibold font-mono-num cursor-pointer active:scale-95 ${
                                tag
                                  ? 'bg-[#FF7A18]/20 border border-[#FF7A18]/45 text-[#FF7A18]'
                                  : 'bg-white/[0.06] border border-dashed border-white/25 text-[#CFD3D8]'
                              }`}
                            >
                              {tag || '+ Gắn giờ'}
                            </button>
                            <button
                              type="button"
                              onClick={stampThisLine}
                              className={`flex-1 min-w-0 text-left leading-snug cursor-pointer ${
                                isPy
                                  ? 'text-[11px] italic text-[#FFB074]'
                                  : isVi
                                    ? 'text-[11px] text-[#CFD3D8]'
                                    : 'text-xs text-white font-medium'
                              }`}
                            >
                              {content}
                            </button>
                            {tag && (
                              <button
                                type="button"
                                onClick={() => {
                                  const next = clearLyricLineTimestamp(syncDraft, idx);
                                  if (next !== syncDraft) {
                                    setSyncDraft(next);
                                    setSyncDirty(true);
                                    setSyncSaveMsg('');
                                  }
                                }}
                                className="shrink-0 w-5 h-5 rounded-md hover:bg-white/10 text-[#8B93A1] hover:text-white flex items-center justify-center cursor-pointer"
                                title="Xoá mốc giờ dòng này"
                              >
                                <X size={11} />
                              </button>
                            )}
                          </div>
                        );
                      })}
                    </div>
                  </div>
                ) : (
                  <LyricsView showOffsetBar={offsetOpen} />
                )}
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
              className={`group relative h-full max-h-[280px] sm:max-h-[360px] lg:h-auto lg:max-h-none lg:w-full lg:max-w-[420px] aspect-square max-w-full rounded-3xl shadow-[0_24px_54px_rgba(0,0,0,0.65)] transition-transform duration-150 select-none touch-pan-y ${
                hasLyrics ? 'cursor-pointer' : ''
              }`}
            >
              <Art song={current} className="w-full h-full" radius="rounded-3xl" />
              {hasLyrics && (
                <div className="absolute bottom-3 left-1/2 -translate-x-1/2 inline-flex items-center gap-1.5 px-3 py-1 rounded-xl bg-black/65 backdrop-blur-md border border-white/10 text-[11px] sm:text-xs text-white/95 whitespace-nowrap pointer-events-none">
                  <AlignLeft size={12} className="text-[#FF7A18]" />
                  <span>Nhấn để xem lời</span>
                </div>
              )}
            </div>
          )}
        </div>

        {/* Bottom/Right Stage: Track Details, Scrub Bar & Transport (always visible, never clipped) */}
        <div className="shrink-0 lg:col-span-6 w-full max-w-[460px] mx-auto lg:mx-0 flex flex-col">
          {/* Quick Mode Switcher */}
          <div className="flex items-center justify-between gap-1.5 mb-2">
            <div className="inline-flex items-center p-0.5 rounded-xl bg-white/[0.05] border border-white/[0.08] shrink-0">
              <button
                type="button"
                onClick={() => setShowLyrics(false)}
                className={`inline-flex items-center gap-1 sm:gap-1.5 px-2 sm:px-2.5 py-1 rounded-lg text-xs font-medium whitespace-nowrap transition-colors cursor-pointer ${
                  !showLyrics ? 'bg-white/15 text-white' : 'text-[#8B93A1] hover:text-white'
                }`}
              >
                <Disc3 size={13} />
                <span>Ảnh bìa</span>
              </button>
              <button
                type="button"
                onClick={() => setShowLyrics(true)}
                className={`inline-flex items-center gap-1 sm:gap-1.5 px-2 sm:px-2.5 py-1 rounded-lg text-xs font-medium whitespace-nowrap transition-colors cursor-pointer ${
                  showLyrics ? 'bg-white/15 text-white' : 'text-[#8B93A1] hover:text-white'
                }`}
              >
                <AlignLeft size={13} />
                <span>Lời bài hát</span>
              </button>
            </div>

            <div className="flex items-center gap-1.5 shrink-0">
              <button
                type="button"
                onClick={() => setScreen(4)}
                className="inline-flex items-center gap-1 sm:gap-1.5 px-2 sm:px-2.5 py-1 rounded-xl bg-white/[0.05] hover:bg-white/[0.1] border border-white/[0.08] text-xs font-medium text-[#8B93A1] hover:text-white whitespace-nowrap transition-colors cursor-pointer"
                title="Mở hàng đợi phát"
              >
                <ListMusic size={13} className="text-[#FF7A18]" />
                <span>Hàng đợi</span>
                {queue.length > 0 && (
                  <span className="text-[10px] font-mono-num text-[#FF7A18]">
                    {queue.length}
                  </span>
                )}
              </button>
              <button
                type="button"
                onClick={() => setLockLyricsOpen(true)}
                className="inline-flex items-center gap-1 sm:gap-1.5 px-2 sm:px-2.5 py-1 rounded-xl bg-white/[0.05] hover:bg-white/[0.1] border border-white/[0.08] text-xs font-medium text-[#8B93A1] hover:text-white whitespace-nowrap transition-colors cursor-pointer"
              >
                <Maximize2 size={13} />
                <span>HUD</span>
              </button>
            </div>
          </div>

          {/* Title + Favorite + 3-dot menu */}
          <div className="flex items-center gap-2">
            <div className="flex-1 min-w-0">
              <h2 className="text-xl sm:text-[26px] font-bold text-white tracking-tight truncate">
                {getTitle(current)}
              </h2>
              <p className="text-xs sm:text-sm text-[#CFD3D8] truncate mt-0.5">
                {getArtist(current)} · {getAlbum(current)}
              </p>
            </div>
            <button
              type="button"
              aria-label={isFav(current) ? 'Bỏ yêu thích' : 'Thêm vào yêu thích'}
              onClick={() => toggleFav(current)}
              className={`w-10 h-10 rounded-xl flex items-center justify-center transition-all duration-150 active:scale-90 cursor-pointer shrink-0 border ${
                isFav(current)
                  ? 'bg-[#FF3D81]/15 border-[#FF3D81]/40 text-[#FF3D81]'
                  : 'bg-white/[0.04] border-white/[0.08] text-[#8B93A1] hover:text-white'
              }`}
            >
              <Heart
                size={18}
                fill={isFav(current) ? '#FF3D81' : 'none'}
                strokeWidth={2}
              />
            </button>
            <button
              ref={menuBtnRef}
              type="button"
              aria-label="Tuỳ chọn bài hát"
              title="Tuỳ chọn bài hát"
              onClick={() => setMenuOpen((o) => !o)}
              className={`w-10 h-10 rounded-xl flex items-center justify-center transition-all duration-150 active:scale-90 cursor-pointer shrink-0 border ${
                menuOpen
                  ? 'bg-white/[0.12] border-white/20 text-white'
                  : 'bg-white/[0.04] hover:bg-white/[0.1] border-white/[0.08] text-[#8B93A1] hover:text-white'
              }`}
            >
              <MoreVertical size={18} />
            </button>
          </div>

          {menuOpen &&
            typeof document !== 'undefined' &&
            createPortal(
              <>
                <div className="fixed inset-0 z-[70]" onClick={() => setMenuOpen(false)} />
                <div
                  ref={menuRef}
                  style={{ top: menuStyle.top, right: menuStyle.right, maxHeight: menuStyle.maxH }}
                  className="fixed z-[80] w-60 overflow-y-auto rounded-2xl bg-[#1A202E] border border-white/[0.12] shadow-2xl py-1.5 text-[13px] text-white"
                >
                  {!current.streaming && (
                    <>
                      <button
                        type="button"
                        onClick={() => {
                          setMenuOpen(false);
                          setEditingSong(current);
                        }}
                        className="w-full px-3.5 py-2.5 flex items-center gap-2.5 text-left hover:bg-white/[0.08] cursor-pointer"
                      >
                        <Pencil size={15} className="text-[#FF7A18]" />
                        <span>Sửa thông tin / bìa / lời</span>
                      </button>
                      <button
                        type="button"
                        onClick={() => {
                          setMenuOpen(false);
                          setPickForPlaylist(current);
                        }}
                        className="w-full px-3.5 py-2.5 flex items-center gap-2.5 text-left hover:bg-white/[0.08] cursor-pointer"
                      >
                        <Plus size={15} className="text-[#8B93A1]" />
                        <span>Thêm vào playlist</span>
                      </button>
                      <div className="my-1 border-t border-white/[0.08]" />
                    </>
                  )}
                  <button
                    type="button"
                    onClick={() => {
                      setMenuOpen(false);
                      toggleFav(current);
                    }}
                    className="w-full px-3.5 py-2.5 flex items-center gap-2.5 text-left hover:bg-white/[0.08] cursor-pointer"
                  >
                    <Heart
                      size={15}
                      className="text-[#FF3D81]"
                      fill={isFav(current) ? '#FF3D81' : 'none'}
                    />
                    <span>{isFav(current) ? 'Bỏ yêu thích' : 'Thêm vào yêu thích'}</span>
                  </button>
                  <button
                    type="button"
                    onClick={() => {
                      setMenuOpen(false);
                      playNextInQueue(current);
                    }}
                    className="w-full px-3.5 py-2.5 flex items-center gap-2.5 text-left hover:bg-white/[0.08] cursor-pointer"
                  >
                    <Play size={15} className="text-[#FF7A18]" />
                    <span>Phát tiếp theo</span>
                  </button>
                  <button
                    type="button"
                    onClick={() => {
                      setMenuOpen(false);
                      addToQueue(current);
                    }}
                    className="w-full px-3.5 py-2.5 flex items-center gap-2.5 text-left hover:bg-white/[0.08] cursor-pointer"
                  >
                    <ListPlus size={15} className="text-[#8B93A1]" />
                    <span>Thêm vào hàng đợi</span>
                  </button>
                  <button
                    type="button"
                    onClick={() => {
                      setMenuOpen(false);
                      setScreen(4);
                    }}
                    className="w-full px-3.5 py-2.5 flex items-center gap-2.5 text-left hover:bg-white/[0.08] cursor-pointer"
                  >
                    <ListMusic size={15} className="text-[#8B93A1]" />
                    <span>Mở hàng đợi phát</span>
                  </button>
                  <button
                    type="button"
                    onClick={() => {
                      setMenuOpen(false);
                      setLockLyricsOpen(true);
                    }}
                    className="w-full px-3.5 py-2.5 flex items-center gap-2.5 text-left hover:bg-white/[0.08] cursor-pointer"
                  >
                    <Maximize2 size={15} className="text-[#8B93A1]" />
                    <span>Mở HUD toàn màn hình</span>
                  </button>
                  {!current.streaming && (
                    <>
                      <div className="my-1 border-t border-white/[0.08]" />
                      <button
                        type="button"
                        onClick={() => {
                          setMenuOpen(false);
                          hideSong(current);
                        }}
                        className="w-full px-3.5 py-2.5 flex items-center gap-2.5 text-left hover:bg-white/[0.08] cursor-pointer"
                      >
                        <EyeOff size={15} className="text-[#8B93A1]" />
                        <span>Xóa khỏi danh sách</span>
                      </button>
                      <button
                        type="button"
                        onClick={() => {
                          setMenuOpen(false);
                          setConfirmDeleteSong(current);
                        }}
                        className="w-full px-3.5 py-2.5 flex items-center gap-2.5 text-left text-[#FF3D81] hover:bg-white/[0.08] cursor-pointer"
                      >
                        <Trash2 size={15} />
                        <span>Xóa file khỏi máy</span>
                      </button>
                    </>
                  )}
                </div>
              </>,
              document.body
            )}

          {/* Playback Error Banner */}
          {playbackError && (
            <div className="mt-2 rounded-xl bg-[#FF3D81]/15 border border-[#FF3D81]/35 px-3 py-2 flex items-center justify-between gap-2 text-xs text-[#FFB4C8]">
              <span className="inline-flex items-center gap-1.5 min-w-0">
                <AlertCircle size={14} className="shrink-0 text-[#FF3D81]" />
                <span className="truncate">{playbackError}</span>
              </span>
              <button
                type="button"
                aria-label="Đóng thông báo lỗi"
                onClick={clearPlaybackError}
                className="shrink-0 text-[#FFB4C8] hover:text-white cursor-pointer"
              >
                <X size={14} />
              </button>
            </div>
          )}

          {/* Seek Slider */}
          <div className="mt-3 sm:mt-5">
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
            <div className="flex items-center justify-between text-[11px] sm:text-xs text-[#8B93A1] mt-1.5 font-mono-num">
              <span>{fmtTime(positionMs)}</span>
              <span>{fmtTime(durationMs)}</span>
            </div>
          </div>

          {/* Transport Row */}
          <div className="mt-2 sm:mt-4 flex items-center justify-between sm:justify-evenly gap-2">
            <NeonButton size={40} active={shuffle} title="Ngẫu nhiên" onClick={toggleShuffle}>
              <IconShuffle color={shuffle ? '#FF7A18' : '#8B93A1'} size={17} />
            </NeonButton>
            <NeonButton size={48} title="Bài trước" onClick={playPrevTrack}>
              <IconSkip next={false} color="#FFFFFF" size={20} />
            </NeonButton>
            <PlayOrb playing={isPlaying} size={68} onClick={togglePlay} />
            <NeonButton size={48} title="Bài tiếp" onClick={playNextTrack}>
              <IconSkip next={true} color="#FFFFFF" size={20} />
            </NeonButton>
            <NeonButton
              size={40}
              active={repeatMode !== 'off'}
              title="Lặp lại"
              onClick={cycleRepeat}
            >
              <div className="relative flex items-center justify-center">
                <IconRepeat color={repeatMode !== 'off' ? '#FF7A18' : '#8B93A1'} size={17} />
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
