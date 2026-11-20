import React, { useCallback, useEffect, useRef, useState } from 'react';
import { useMusic } from '../context/MusicContext';
import type { Song } from '../types';

const ALPHABET = '#ABCDEFGHIJKLMNOPQRSTUVWXYZ';

// ---------------- Geometric Icons (matching Ui.kt) ----------------

export const IconPlay: React.FC<{ color?: string; size?: number }> = ({ color = '#FFFFFF', size = 24 }) => (
  <svg width={size} height={size} viewBox="0 0 100 100" aria-hidden="true">
    <polygon points="30,16 30,84 86,50" fill={color} />
  </svg>
);

export const IconPause: React.FC<{ color?: string; size?: number }> = ({ color = '#FFFFFF', size = 24 }) => (
  <svg width={size} height={size} viewBox="0 0 100 100" aria-hidden="true">
    <rect x="24" y="18" width="18" height="64" rx="5" fill={color} />
    <rect x="58" y="18" width="18" height="64" rx="5" fill={color} />
  </svg>
);

export const IconSkip: React.FC<{ next: boolean; color?: string; size?: number }> = ({
  next,
  color = '#FFFFFF',
  size = 24,
}) => (
  <svg width={size} height={size} viewBox="0 0 100 100" aria-hidden="true">
    {next ? (
      <>
        <polygon points="20,20 20,80 66,50" fill={color} />
        <rect x="72" y="20" width="10" height="60" rx="3" fill={color} />
      </>
    ) : (
      <>
        <polygon points="80,20 80,80 34,50" fill={color} />
        <rect x="18" y="20" width="10" height="60" rx="3" fill={color} />
      </>
    )}
  </svg>
);

export const IconShuffle: React.FC<{ color?: string; size?: number }> = ({ color = '#8B93A1', size = 24 }) => (
  <svg width={size} height={size} viewBox="0 0 100 100" aria-hidden="true">
    <path
      d="M10 30 L36 30 L62 70 L78 70"
      fill="none"
      stroke={color}
      strokeWidth="8.5"
      strokeLinecap="round"
      strokeLinejoin="round"
    />
    <path
      d="M10 70 L36 70 L62 30 L78 30"
      fill="none"
      stroke={color}
      strokeWidth="8.5"
      strokeLinecap="round"
      strokeLinejoin="round"
    />
    <polygon points="78,58 78,82 94,70" fill={color} />
    <polygon points="78,18 78,42 94,30" fill={color} />
  </svg>
);

export const IconRepeat: React.FC<{ color?: string; size?: number }> = ({ color = '#8B93A1', size = 24 }) => (
  <svg width={size} height={size} viewBox="0 0 100 100" aria-hidden="true">
    <rect
      x="12"
      y="28"
      width="76"
      height="46"
      rx="18"
      fill="none"
      stroke={color}
      strokeWidth="8.5"
      strokeLinecap="round"
    />
    <polygon points="58,8 58,48 80,28" fill={color} />
  </svg>
);

export const IconBack: React.FC<{ color?: string; size?: number }> = ({ color = '#FFFFFF', size = 26 }) => (
  <svg width={size} height={size} viewBox="0 0 100 100" aria-hidden="true">
    <polyline
      points="62,18 34,50 62,82"
      fill="none"
      stroke={color}
      strokeWidth="12"
      strokeLinecap="round"
      strokeLinejoin="round"
    />
  </svg>
);

export const IconPower: React.FC<{ color?: string; size?: number }> = ({ color = '#FF6B81', size = 22 }) => (
  <svg width={size} height={size} viewBox="0 0 100 100" aria-hidden="true">
    <path
      d="M 68 23 A 32 32 0 1 1 32 23"
      fill="none"
      stroke={color}
      strokeWidth="11"
      strokeLinecap="round"
    />
    <line x1="50" y1="8" x2="50" y2="50" stroke={color} strokeWidth="11" strokeLinecap="round" />
  </svg>
);

// ---------------- Futuristic Neon & Glass Buttons ----------------

export const NeonButton: React.FC<{
  size?: number;
  active?: boolean;
  title?: string;
  onClick: () => void;
  children: React.ReactNode;
}> = ({ size = 48, active = false, title, onClick, children }) => (
  <button
    type="button"
    title={title}
    aria-label={title}
    onClick={onClick}
    style={{ width: size, height: size }}
    className={`relative shrink-0 rounded-full flex items-center justify-center transition-transform duration-150 active:scale-90 focus-visible:outline-2 focus-visible:outline-[#FF7A18] cursor-pointer ${
      active
        ? 'shadow-[0_0_18px_rgba(255,122,24,0.35)]'
        : 'hover:shadow-[0_0_14px_rgba(255,122,24,0.2)]'
    }`}
  >
    <span
      className="absolute inset-0 rounded-full p-[1.6px]"
      style={{
        background: active
          ? 'conic-gradient(#FF7A18, #FF3D81, #7C4DFF, #FF7A18)'
          : 'linear-gradient(135deg, #3A4254, #2A303C)',
      }}
    >
      <span
        className="w-full h-full rounded-full flex items-center justify-center"
        style={{
          background: 'radial-gradient(circle, #2B3345 0%, #141925 100%)',
        }}
      >
        {children}
      </span>
    </span>
  </button>
);

export const PlayOrb: React.FC<{ playing: boolean; onClick: () => void }> = ({ playing, onClick }) => (
  <button
    type="button"
    aria-label={playing ? 'Tạm dừng' : 'Phát'}
    onClick={onClick}
    className="relative w-[92px] h-[92px] shrink-0 rounded-full flex items-center justify-center transition-transform duration-150 active:scale-90 focus-visible:outline-2 focus-visible:outline-[#FF7A18] cursor-pointer"
  >
    {playing && (
      <span
        className="absolute -inset-1.5 rounded-full bg-[#FF3D81]/25 blur-md animate-orb-pulse pointer-events-none"
      />
    )}
    <span
      className={`absolute inset-0 rounded-full p-[4px] ${playing ? 'animate-orb-spin' : ''}`}
      style={{
        background: 'conic-gradient(#FF7A18, #FF3D81, #7C4DFF, #FF7A18)',
      }}
    >
      <span className="block w-full h-full rounded-full bg-[#0B0D12]" />
    </span>
    <span
      className="relative z-10 w-[76px] h-[76px] rounded-full flex items-center justify-center"
      style={{
        background: 'radial-gradient(circle, #2E364A 0%, #121722 100%)',
      }}
    >
      {playing ? <IconPause color="#FFFFFF" size={34} /> : <IconPlay color="#FFFFFF" size={34} />}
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
    className={`px-5 py-3 rounded-3xl text-white font-semibold text-sm whitespace-nowrap shrink-0 transition-transform duration-150 active:scale-90 disabled:opacity-50 cursor-pointer ${className}`}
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
    className={`px-4 py-2.5 rounded-3xl bg-[#1E2430] hover:bg-[#272E3D] text-white text-[13px] font-medium whitespace-nowrap shrink-0 transition-transform duration-150 active:scale-90 disabled:opacity-50 cursor-pointer ${className}`}
  >
    {children}
  </button>
);

export const Pill: React.FC<{
  text: string;
  selected: boolean;
  onClick: () => void;
}> = ({ text, selected, onClick }) => (
  <button
    type="button"
    onClick={onClick}
    className={`px-4 py-2 rounded-[20px] text-[13px] font-medium whitespace-nowrap shrink-0 transition-all duration-150 active:scale-90 cursor-pointer ${
      selected
        ? 'bg-[#FF7A18] text-black font-semibold'
        : 'bg-[#1E2430] text-white hover:bg-[#272E3D]'
    }`}
  >
    {text}
  </button>
);

// ---------------- Glass Containers & Headers ----------------

export const Section: React.FC<{ title: string; children: React.ReactNode }> = ({ title, children }) => (
  <div className="w-full rounded-[22px] bg-[#151922]/70 border border-white/[0.13] p-4 flex flex-col gap-2">
    <h2 className="text-base font-bold text-white">{title}</h2>
    {children}
  </div>
);

export const CSection: React.FC<{
  title: string;
  startOpen?: boolean;
  children: React.ReactNode;
}> = ({ title, startOpen = false, children }) => {
  const [open, setOpen] = useState(startOpen);
  return (
    <div className="w-full rounded-[22px] bg-[#151922]/70 border border-white/[0.13] overflow-hidden">
      <button
        type="button"
        onClick={() => setOpen((o) => !o)}
        className="w-full flex items-center justify-between p-4 text-left cursor-pointer hover:bg-white/[0.03] transition-colors"
      >
        <span className="text-base font-bold text-white">{title}</span>
        <span className="text-[#8B93A1] text-lg leading-none">{open ? '▾' : '▸'}</span>
      </button>
      {open && <div className="px-4 pb-4 flex flex-col gap-2.5">{children}</div>}
    </div>
  );
};

export const ScreenHeader: React.FC<{
  title: string;
  onBack: () => void;
  trailing?: React.ReactNode;
}> = ({ title, onBack, trailing }) => (
  <div className="w-full flex items-center gap-3.5 px-4 pt-3.5 pb-2 shrink-0">
    <NeonButton size={52} title="Quay lại" onClick={onBack}>
      <IconBack color="#FFFFFF" size={26} />
    </NeonButton>
    <h1 className="text-[24px] sm:text-[26px] font-bold text-white truncate flex-1">{title}</h1>
    {trailing && <div className="flex items-center gap-2 shrink-0">{trailing}</div>}
  </div>
);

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
      className="w-5 h-5 accent-[#FF7A18] rounded cursor-pointer shrink-0"
    />
    <span className="text-sm text-white/95 flex-1">{text}</span>
  </label>
);

export const EmptyHint: React.FC<{ text: string }> = ({ text }) => (
  <div className="w-full flex-1 flex items-center justify-center p-6 min-h-[200px]">
    <p className="text-sm text-[#8B93A1] text-center max-w-md leading-relaxed">{text}</p>
  </div>
);

// ---------------- Album Art Thumbnail ----------------

export const Art: React.FC<{
  song: Song | null | undefined;
  className?: string;
  radius?: string;
}> = ({ song, className = 'w-14 h-14', radius = 'rounded-[14px]' }) => {
  const { coverUrls, getTitle } = useMusic();
  const src = song ? coverUrls[song.id] : undefined;

  return (
    <div
      className={`${className} ${radius} bg-[#1E2430] overflow-hidden flex items-center justify-center shrink-0`}
    >
      {src ? (
        <img
          src={src}
          alt={song ? getTitle(song) : 'Album art'}
          referrerPolicy="no-referrer"
          className="w-full h-full object-cover"
        />
      ) : (
        <span className="text-[26px] text-[#8B93A1] select-none">♪</span>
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
  children: React.ReactNode;
}> = ({ itemCount, letters, onJumpToIndex, scrollRef, children }) => {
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
      if (hideTimer.current) window.clearTimeout(hideTimer.current);
      hideTimer.current = window.setTimeout(() => setScrolling(false), 700);
    };
    el.addEventListener('scroll', onScroll, { passive: true });
    return () => el.removeEventListener('scroll', onScroll);
  }, [scrollRef]);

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
        className={`flex-1 overflow-y-auto pb-40 ${showLetters ? 'pr-12' : 'pr-2'}`}
      >
        {children}
      </div>

      {itemCount >= 20 && (
        <div
          className="absolute right-1.5 top-2 bottom-28 w-2 pointer-events-none"
          aria-hidden="true"
        >
          <div
            className="w-[5px] h-14 rounded-full bg-[#FF7A18] transition-opacity duration-200"
            style={{
              opacity: scrolling || bubble ? 1 : 0.35,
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
          className="absolute right-4 top-1/2 -translate-y-1/2 h-[76%] w-6 rounded-xl bg-[#151922]/75 flex flex-col items-center justify-evenly py-1 select-none touch-none cursor-pointer z-10"
        >
          {Array.from(ALPHABET).map((ch) => (
            <span
              key={ch}
              className={`text-[10px] leading-none font-medium ${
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
          <div className="w-[76px] h-[76px] rounded-[22px] bg-black/80 flex items-center justify-center text-4xl font-bold text-[#FF7A18] shadow-xl">
            {bubble}
          </div>
        </div>
      )}
    </div>
  );
};
