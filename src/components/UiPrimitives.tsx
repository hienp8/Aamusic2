import React, { useCallback, useEffect, useRef, useState } from 'react';
import {
  ChevronDown,
  ChevronLeft,
  ChevronRight,
  Music2,
  Pause,
  Play,
  Power,
  Repeat,
  Shuffle,
  SkipBack,
  SkipForward,
} from 'lucide-react';
import { useMusic } from '../context/MusicContext';
import type { Song } from '../types';

const ALPHABET = '#ABCDEFGHIJKLMNOPQRSTUVWXYZ';

// ---------------- Brand Emblem ----------------

export const AppBrandIcon: React.FC<{ size?: number }> = ({ size = 32 }) => (
  <svg width={size} height={size} viewBox="0 0 128 128" fill="none" className="shrink-0" aria-hidden="true">
    <defs>
      <linearGradient id="brand-bg" x1="12" y1="12" x2="116" y2="116" gradientUnits="userSpaceOnUse">
        <stop offset="0%" stopColor="#1E2536" />
        <stop offset="100%" stopColor="#0D1017" />
      </linearGradient>
      <linearGradient id="brand-grad" x1="24" y1="28" x2="104" y2="100" gradientUnits="userSpaceOnUse">
        <stop offset="0%" stopColor="#FF7A18" />
        <stop offset="100%" stopColor="#FF3D81" />
      </linearGradient>
    </defs>
    <rect x="4" y="4" width="120" height="120" rx="30" fill="url(#brand-bg)" stroke="rgba(255,255,255,0.16)" strokeWidth="2.5" />
    <path
      d="M28 74C28 50 44 32 64 32C84 32 100 50 100 74"
      stroke="url(#brand-grad)"
      strokeWidth="6"
      strokeLinecap="round"
      opacity="0.35"
    />
    <rect x="34" y="58" width="10" height="30" rx="5" fill="url(#brand-grad)" />
    <rect x="50" y="40" width="10" height="54" rx="5" fill="url(#brand-grad)" />
    <rect x="66" y="48" width="10" height="46" rx="5" fill="url(#brand-grad)" />
    <rect x="82" y="62" width="10" height="26" rx="5" fill="url(#brand-grad)" />
  </svg>
);

// ---------------- Cohesive Lucide-Backed Media Icons ----------------

export const IconPlay: React.FC<{ color?: string; size?: number }> = ({ color = '#FFFFFF', size = 24 }) => (
  <Play size={size} color={color} fill={color} strokeWidth={2} className="translate-x-[1px]" aria-hidden="true" />
);

export const IconPause: React.FC<{ color?: string; size?: number }> = ({ color = '#FFFFFF', size = 24 }) => (
  <Pause size={size} color={color} fill={color} strokeWidth={2} aria-hidden="true" />
);

export const IconSkip: React.FC<{ next: boolean; color?: string; size?: number }> = ({
  next,
  color = '#FFFFFF',
  size = 22,
}) =>
  next ? (
    <SkipForward size={size} color={color} fill={color} strokeWidth={2} aria-hidden="true" />
  ) : (
    <SkipBack size={size} color={color} fill={color} strokeWidth={2} aria-hidden="true" />
  );

export const IconShuffle: React.FC<{ color?: string; size?: number }> = ({ color = '#8B93A1', size = 20 }) => (
  <Shuffle size={size} color={color} strokeWidth={2} aria-hidden="true" />
);

export const IconRepeat: React.FC<{ color?: string; size?: number }> = ({ color = '#8B93A1', size = 20 }) => (
  <Repeat size={size} color={color} strokeWidth={2} aria-hidden="true" />
);

export const IconBack: React.FC<{ color?: string; size?: number }> = ({ color = '#FFFFFF', size = 22 }) => (
  <ChevronLeft size={size} color={color} strokeWidth={2.25} aria-hidden="true" />
);

export const IconPower: React.FC<{ color?: string; size?: number }> = ({ color = '#FF6B81', size = 20 }) => (
  <Power size={size} color={color} strokeWidth={2.2} aria-hidden="true" />
);

export const PlayingBars: React.FC = () => (
  <span className="inline-flex items-end gap-[2px] h-3.5 w-3.5 shrink-0" aria-hidden="true">
    <span className="w-[3px] rounded-full bg-[#FF7A18] animate-eq-1" />
    <span className="w-[3px] rounded-full bg-[#FF5B4D] animate-eq-2" />
    <span className="w-[3px] rounded-full bg-[#FF3D81] animate-eq-3" />
  </span>
);

// ---------------- Modern Glass & Accent Controls ----------------

export const NeonButton: React.FC<{
  size?: number;
  active?: boolean;
  title?: string;
  onClick: () => void;
  children: React.ReactNode;
}> = ({ size = 46, active = false, title, onClick, children }) => (
  <button
    type="button"
    title={title}
    aria-label={title}
    onClick={onClick}
    style={{ width: size, height: size }}
    className={`relative shrink-0 rounded-full flex items-center justify-center transition-all duration-150 active:scale-90 focus-visible:outline-2 focus-visible:outline-[#FF7A18] cursor-pointer border ${
      active
        ? 'bg-[#FF7A18]/15 border-[#FF7A18]/70 text-[#FF7A18] shadow-[0_0_20px_rgba(255,122,24,0.22)]'
        : 'bg-white/[0.05] hover:bg-white/[0.1] border-white/[0.1] text-white/90'
    }`}
  >
    {children}
  </button>
);

export const PlayOrb: React.FC<{ playing: boolean; size?: number; onClick: () => void }> = ({
  playing,
  size = 76,
  onClick,
}) => (
  <button
    type="button"
    aria-label={playing ? 'Tạm dừng' : 'Phát'}
    onClick={onClick}
    style={{ width: size, height: size }}
    className="relative shrink-0 rounded-full flex items-center justify-center transition-transform duration-150 active:scale-92 focus-visible:outline-2 focus-visible:outline-[#FF7A18] cursor-pointer"
  >
    {playing && (
      <span className="absolute -inset-2 rounded-full bg-gradient-to-tr from-[#FF7A18]/30 to-[#FF3D81]/30 blur-lg animate-orb-pulse pointer-events-none" />
    )}
    <span
      className={`absolute inset-0 rounded-full p-[2.5px] ${playing ? 'animate-orb-spin' : ''}`}
      style={{
        background: 'conic-gradient(from 0deg, #FF7A18, #FF3D81, #7C4DFF, #FF7A18)',
      }}
    >
      <span className="block w-full h-full rounded-full bg-[#090B10]" />
    </span>
    <span
      className="relative z-10 rounded-full flex items-center justify-center shadow-inner"
      style={{
        width: size - 10,
        height: size - 10,
        background: playing
          ? 'linear-gradient(135deg, #1F2638 0%, #111520 100%)'
          : 'linear-gradient(135deg, #FF7A18 0%, #FF3D81 100%)',
      }}
    >
      {playing ? <IconPause color="#FFFFFF" size={28} /> : <IconPlay color="#FFFFFF" size={28} />}
    </span>
  </button>
);

export const GradBtn: React.FC<{
  children: React.ReactNode;
  onClick: () => void;
  className?: string;
  disabled?: boolean;
}> = ({ children, onClick, className = '', disabled = false }) => (
  <button
    type="button"
    disabled={disabled}
    onClick={onClick}
    className={`inline-flex items-center justify-center gap-2 px-4 py-2.5 rounded-xl text-white font-semibold text-sm whitespace-nowrap shrink-0 transition-all duration-150 hover:brightness-110 active:scale-95 disabled:opacity-50 cursor-pointer shadow-[0_6px_20px_rgba(255,90,70,0.22)] ${className}`}
    style={{ background: 'linear-gradient(90deg, #FF7A18, #FF3D81)' }}
  >
    {children}
  </button>
);

export const SoftBtn: React.FC<{
  children: React.ReactNode;
  onClick: () => void;
  className?: string;
  disabled?: boolean;
}> = ({ children, onClick, className = '', disabled = false }) => (
  <button
    type="button"
    disabled={disabled}
    onClick={onClick}
    className={`inline-flex items-center justify-center gap-2 px-3.5 py-2 rounded-xl bg-white/[0.06] hover:bg-white/[0.11] border border-white/[0.09] text-white/95 text-[13px] font-medium whitespace-nowrap shrink-0 transition-all duration-150 active:scale-95 disabled:opacity-50 cursor-pointer ${className}`}
  >
    {children}
  </button>
);

export const Pill: React.FC<{
  text: string;
  selected: boolean;
  icon?: React.ReactNode;
  onClick: () => void;
}> = ({ text, selected, icon, onClick }) => (
  <button
    type="button"
    onClick={onClick}
    className={`inline-flex items-center gap-1.5 px-3.5 py-2 rounded-xl text-[13px] font-medium whitespace-nowrap shrink-0 transition-all duration-150 active:scale-95 cursor-pointer border ${
      selected
        ? 'bg-[#FF7A18] border-[#FF7A18] text-black font-semibold shadow-[0_4px_16px_rgba(255,122,24,0.28)]'
        : 'bg-white/[0.05] border-white/[0.08] text-white/85 hover:bg-white/[0.1] hover:text-white'
    }`}
  >
    {icon}
    <span>{text}</span>
  </button>
);

// ---------------- Glass Containers & Headers ----------------

export const Section: React.FC<{
  title: string;
  icon?: React.ReactNode;
  children: React.ReactNode;
}> = ({ title, icon, children }) => (
  <div className="w-full shrink-0 rounded-2xl bg-[#121620]/75 backdrop-blur-md border border-white/[0.08] p-4 sm:p-5 flex flex-col gap-3">
    <div className="flex items-center gap-2.5">
      {icon && <span className="text-[#FF7A18]">{icon}</span>}
      <h2 className="text-base font-bold text-white tracking-tight">{title}</h2>
    </div>
    {children}
  </div>
);

export const CSection: React.FC<{
  title: string;
  icon?: React.ReactNode;
  startOpen?: boolean;
  children: React.ReactNode;
}> = ({ title, icon, startOpen = false, children }) => {
  const [open, setOpen] = useState(startOpen);
  return (
    <div className="w-full shrink-0 rounded-2xl bg-[#121620]/75 backdrop-blur-md border border-white/[0.08] overflow-hidden transition-colors">
      <button
        type="button"
        onClick={() => setOpen((o) => !o)}
        className="w-full flex items-center justify-between gap-3 p-4 text-left cursor-pointer hover:bg-white/[0.03] transition-colors"
      >
        <div className="flex items-center gap-2.5 min-w-0">
          {icon && <span className="text-[#FF7A18] shrink-0">{icon}</span>}
          <span className="text-[15px] font-semibold text-white truncate">{title}</span>
        </div>
        {open ? (
          <ChevronDown size={18} className="text-[#8B93A1] shrink-0" />
        ) : (
          <ChevronRight size={18} className="text-[#8B93A1] shrink-0" />
        )}
      </button>
      {open && (
        <div className="px-4 pb-4 pt-1 border-t border-white/[0.06] flex flex-col gap-2.5">
          {children}
        </div>
      )}
    </div>
  );
};

export const ScreenHeader: React.FC<{
  title: string;
  onBack?: () => void;
  trailing?: React.ReactNode;
  collapsed?: boolean;
}> = ({ title, onBack, trailing, collapsed = false }) => (
  <div
    className={`w-full flex items-center gap-3 px-4 shrink-0 overflow-hidden transition-all duration-200 ${
      collapsed ? 'max-h-0 pt-0 pb-0 opacity-0 pointer-events-none' : 'max-h-20 pt-3 pb-2 opacity-100'
    }`}
  >
    {onBack && (
      <button
        type="button"
        title="Quay lại"
        aria-label="Quay lại"
        onClick={onBack}
        className="md:hidden w-10 h-10 rounded-xl bg-white/[0.06] hover:bg-white/[0.12] border border-white/[0.08] flex items-center justify-center text-white active:scale-95 transition-all cursor-pointer shrink-0"
      >
        <IconBack color="#FFFFFF" size={20} />
      </button>
    )}
    <h1 className="text-xl sm:text-2xl font-bold text-white tracking-tight truncate flex-1">{title}</h1>
    {trailing && <div className="flex items-center gap-2 shrink-0">{trailing}</div>}
  </div>
);

export function useAutoHideOnScroll() {
  const [collapsed, setCollapsed] = useState(false);
  const collapsedRef = useRef(false);
  const lastTopRef = useRef(0);
  const cooldownUntilRef = useRef(0);

  const onScrollEl = useCallback((el: HTMLElement) => {
    const now = performance.now();
    const st = Math.max(0, el.scrollTop);
    if (now < cooldownUntilRef.current) {
      lastTopRef.current = st;
      return;
    }
    const dy = st - lastTopRef.current;
    lastTopRef.current = st;
    const maxScroll = Math.max(0, el.scrollHeight - el.clientHeight);
    if (!collapsedRef.current) {
      if (maxScroll > 120 && st > 56 && dy > 6) {
        collapsedRef.current = true;
        cooldownUntilRef.current = now + 260;
        setCollapsed(true);
      }
    } else {
      const awayFromBottom = st < maxScroll - 12 || maxScroll <= 120;
      if (st <= 16 || (dy < -12 && awayFromBottom)) {
        collapsedRef.current = false;
        cooldownUntilRef.current = now + 260;
        setCollapsed(false);
      }
    }
  }, []);

  const reset = useCallback(() => {
    collapsedRef.current = false;
    lastTopRef.current = 0;
    cooldownUntilRef.current = 0;
    setCollapsed(false);
  }, []);

  return { collapsed, onScrollEl, reset };
}

export const CheckRow: React.FC<{
  text: string;
  checked: boolean;
  onChange: (checked: boolean) => void;
}> = ({ text, checked, onChange }) => (
  <label className="w-full flex items-center gap-3 py-1.5 cursor-pointer select-none min-h-[40px]">
    <input
      type="checkbox"
      checked={checked}
      onChange={(e) => onChange(e.target.checked)}
      className="w-[18px] h-[18px] accent-[#FF7A18] rounded cursor-pointer shrink-0"
    />
    <span className="text-sm text-white/90 flex-1 leading-snug">{text}</span>
  </label>
);

export const EmptyHint: React.FC<{ text: string; icon?: React.ReactNode }> = ({ text, icon }) => (
  <div className="w-full flex-1 flex flex-col items-center justify-center gap-3 p-6 min-h-[200px]">
    <div className="w-12 h-12 rounded-2xl bg-white/[0.04] border border-white/[0.08] flex items-center justify-center text-[#8B93A1]">
      {icon ?? <Music2 size={22} />}
    </div>
    <p className="text-sm text-[#8B93A1] text-center max-w-md leading-relaxed">{text}</p>
  </div>
);

// ---------------- Album Art Thumbnail ----------------

export const Art: React.FC<{
  song: Song | null | undefined;
  className?: string;
  radius?: string;
}> = ({ song, className = 'w-12 h-12', radius = 'rounded-xl' }) => {
  const { coverUrls, getTitle } = useMusic();
  const src = song ? (coverUrls[song.id] || song.artworkUrl) : undefined;
  const [imgErr, setImgErr] = useState(false);

  useEffect(() => {
    setImgErr(false);
  }, [src]);

  return (
    <div
      className={`${className} ${radius} bg-gradient-to-br from-[#1E2536] to-[#111520] border border-white/[0.08] overflow-hidden flex items-center justify-center shrink-0`}
    >
      {src && !imgErr ? (
        <img
          src={src}
          alt={song ? getTitle(song) : 'Album art'}
          loading="lazy"
          referrerPolicy="no-referrer"
          onError={() => setImgErr(true)}
          className="w-full h-full object-cover"
        />
      ) : (
        <Music2 className="w-2/5 h-2/5 text-[#8B93A1]/70" strokeWidth={1.6} />
      )}
    </div>
  );
};

// ---------------- FastScroller + Alphabet Index ----------------

export const AlphabetScrollContainer: React.FC<{
  itemCount: number;
  letters: Array<[string, number]>;
  onJumpToIndex: (index: number) => void;
  scrollRef: React.RefObject<HTMLDivElement | null>;
  onScroll?: (el: HTMLDivElement) => void;
  children: React.ReactNode;
}> = ({ itemCount, letters, onJumpToIndex, scrollRef, onScroll: onScrollCb, children }) => {
  const [bubble, setBubble] = useState<string | null>(null);
  const [scrollFrac, setScrollFrac] = useState(0);
  const [scrolling, setScrolling] = useState(false);
  const hideTimer = useRef<number | null>(null);
  const alphaRef = useRef<HTMLDivElement>(null);

  const showLetters = letters.length >= 3 && itemCount >= 20;

  useEffect(() => {
    const el = scrollRef.current;
    if (!el) return;
    const onScroll = () => {
      const max = el.scrollHeight - el.clientHeight;
      setScrollFrac(max > 0 ? el.scrollTop / max : 0);
      setScrolling(true);
      onScrollCb?.(el);
      if (hideTimer.current) window.clearTimeout(hideTimer.current);
      hideTimer.current = window.setTimeout(() => setScrolling(false), 700);
    };
    el.addEventListener('scroll', onScroll, { passive: true });
    return () => el.removeEventListener('scroll', onScroll);
  }, [scrollRef, onScrollCb]);

  const pickLetter = useCallback(
    (clientY: number) => {
      const box = alphaRef.current?.getBoundingClientRect();
      if (!box || box.height <= 0 || letters.length === 0) return;
      const idx = Math.max(
        0,
        Math.min(ALPHABET.length - 1, Math.floor(((clientY - box.top) / box.height) * ALPHABET.length))
      );
      const ch = ALPHABET[idx];
      const target =
        letters.find((l) => l[0] === ch) ??
        letters.find((l) => l[0] > ch) ??
        letters[letters.length - 1];
      setBubble(ch);
      onJumpToIndex(target[1]);
    },
    [letters, onJumpToIndex]
  );

  const avail = new Set(letters.map((l) => l[0]));

  return (
    <div className="relative flex-1 min-h-0 flex flex-col">
      <div
        ref={scrollRef}
        className={`flex-1 overflow-y-auto pb-6 ${showLetters ? 'pr-7' : 'pr-1'}`}
      >
        {children}
      </div>

      {itemCount >= 20 && (
        <div
          className="absolute right-0.5 top-2 bottom-4 w-1.5 pointer-events-none"
          aria-hidden="true"
        >
          <div
            className="w-[3px] h-14 rounded-full bg-[#FF7A18] transition-opacity duration-200"
            style={{
              opacity: scrolling || bubble ? 1 : 0.3,
              transform: `translateY(${scrollFrac * 240}px)`,
            }}
          />
        </div>
      )}

      {showLetters && (
        <div
          ref={alphaRef}
          onPointerDown={(e) => {
            e.currentTarget.setPointerCapture(e.pointerId);
            pickLetter(e.clientY);
          }}
          onPointerMove={(e) => {
            if (e.buttons > 0) pickLetter(e.clientY);
          }}
          onPointerUp={() => setBubble(null)}
          onPointerCancel={() => setBubble(null)}
          className="absolute right-1.5 top-1/2 -translate-y-1/2 h-[76%] w-5 rounded-xl bg-[#121620]/85 border border-white/[0.08] flex flex-col items-center justify-evenly py-1 select-none touch-none cursor-pointer z-10"
        >
          {Array.from(ALPHABET).map((ch) => (
            <span
              key={ch}
              className={`text-[9.5px] leading-none font-medium ${
                avail.has(ch) ? 'text-[#FF7A18]' : 'text-[#8B93A1]'
              }`}
            >
              {ch}
            </span>
          ))}
        </div>
      )}

      {bubble && (
        <div className="absolute inset-0 pointer-events-none flex items-center justify-center z-20">
          <div className="w-[76px] h-[76px] rounded-2xl bg-black/85 border border-white/15 flex items-center justify-center text-4xl font-bold text-[#FF7A18] shadow-2xl">
            {bubble}
          </div>
        </div>
      )}
    </div>
  );
};

// ---------------- Persistent Global Mini Player ----------------

export const MiniPlayer: React.FC = () => {
  const {
    current,
    isPlaying,
    positionMs,
    durationMs,
    setScreen,
    getTitle,
    getArtist,
    togglePlay,
    playNextTrack,
    playPrevTrack,
  } = useMusic();

  if (!current) return null;
  const frac = durationMs > 0 ? Math.max(0, Math.min(100, (positionMs / durationMs) * 100)) : 0;

  return (
    <div className="shrink-0 z-20 px-2.5 sm:px-4 pt-1.5 pb-1.5 md:pb-3 w-full max-w-5xl mx-auto">
      <div className="w-full rounded-2xl bg-[#161B27]/95 backdrop-blur-xl border border-white/[0.12] shadow-[0_10px_30px_rgba(0,0,0,0.5)] overflow-hidden">
        <div className="flex items-center px-2 py-1.5 gap-2">
          <button
            type="button"
            onClick={() => setScreen(0)}
            className="flex items-center gap-2.5 flex-1 min-w-0 text-left cursor-pointer"
          >
            <div className="relative shrink-0">
              <Art song={current} className="w-10 h-10" radius="rounded-xl" />
              {isPlaying && (
                <div className="absolute inset-0 rounded-xl bg-black/45 flex items-center justify-center">
                  <PlayingBars />
                </div>
              )}
            </div>
            <div className="min-w-0 flex-1">
              <p className="text-[13px] sm:text-sm font-semibold text-white truncate">
                {getTitle(current)}
              </p>
              <p className="text-[11px] sm:text-xs text-[#8B93A1] truncate">
                {getArtist(current)}
              </p>
            </div>
          </button>
          <button
            type="button"
            aria-label="Bài trước"
            onClick={playPrevTrack}
            className="w-9 h-9 rounded-xl hover:bg-white/[0.08] flex items-center justify-center active:scale-90 transition-all cursor-pointer shrink-0"
          >
            <IconSkip next={false} color="#FFFFFF" size={17} />
          </button>
          <button
            type="button"
            aria-label={isPlaying ? 'Tạm dừng' : 'Phát'}
            onClick={togglePlay}
            className="w-9 h-9 rounded-xl bg-white/[0.1] hover:bg-white/[0.16] flex items-center justify-center active:scale-90 transition-all cursor-pointer shrink-0"
          >
            {isPlaying ? <IconPause color="#FFFFFF" size={17} /> : <IconPlay color="#FFFFFF" size={17} />}
          </button>
          <button
            type="button"
            aria-label="Bài tiếp"
            onClick={playNextTrack}
            className="w-9 h-9 rounded-xl hover:bg-white/[0.08] flex items-center justify-center active:scale-90 transition-all cursor-pointer shrink-0"
          >
            <IconSkip next={true} color="#FFFFFF" size={17} />
          </button>
        </div>
        <div className="w-full h-[2.5px] bg-white/[0.06]">
          <div
            className="h-full transition-[width] duration-200"
            style={{
              width: `${frac}%`,
              background: 'linear-gradient(90deg, #FF7A18, #FF3D81)',
            }}
          />
        </div>
      </div>
    </div>
  );
};
