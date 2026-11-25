import React, { useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import {
  ArrowLeft,
  Disc3,
  Eye,
  EyeOff,
  FileAudio,
  Folder,
  FolderPlus,
  Globe,
  Heart,
  ListMusic,
  ListPlus,
  MoreVertical,
  Music,
  Pencil,
  Play,
  Plus,
  Radio,
  RefreshCw,
  ScanSearch,
  Search,
  Shuffle,
  Trash2,
  User,
  X,
} from 'lucide-react';
import { OnlineMusicPanel } from './OnlineMusicPanel';
import { useMusic } from '../context/MusicContext';
import { alphaIndex, fmtTime, sortKey } from '../lib/lrc';
import type { LibrarySubTab, Song } from '../types';
import {
  AlphabetScrollContainer,
  Art,
  EmptyHint,
  GradBtn,
  IconPause,
  IconPlay,
  IconSkip,
  Pill,
  PlayingBars,
  ScreenHeader,
  SoftBtn,
} from './UiPrimitives';

const SUB_TABS: Array<{ label: string; icon: React.ReactNode }> = [
  { label: 'Bài hát', icon: <Music size={14} /> },
  { label: 'Online', icon: <Globe size={14} /> },
  { label: 'Thư mục', icon: <Folder size={14} /> },
  { label: 'Yêu thích', icon: <Heart size={14} /> },
  { label: 'Playlist', icon: <ListMusic size={14} /> },
  { label: 'Album', icon: <Disc3 size={14} /> },
  { label: 'Nghệ sĩ', icon: <User size={14} /> },
  { label: 'Radio', icon: <Radio size={14} /> },
];

const SongRow: React.FC<{
  song: Song;
  playlistName?: string | null;
  onPlay: () => void;
}> = ({ song, playlistName = null, onPlay }) => {
  const {
    current,
    isPlaying,
    getTitle,
    getArtist,
    getAlbum,
    isFav,
    toggleFav,
    playNextInQueue,
    addToQueue,
    setPickForPlaylist,
    removeFromPlaylist,
    setEditingSong,
    hideSong,
    setConfirmDeleteSong,
  } = useMusic();

  const [menuOpen, setMenuOpen] = useState(false);
  const [menuStyle, setMenuStyle] = useState<{ top: number; right: number; maxH: number }>({
    top: 0,
    right: 8,
    maxH: 360,
  });
  const btnRef = useRef<HTMLButtonElement>(null);
  const menuRef = useRef<HTMLDivElement>(null);
  const playing = current?.id === song.id;

  const updateMenuPosition = () => {
    const btn = btnRef.current;
    if (!btn) return;
    const rect = btn.getBoundingClientRect();
    const mh = menuRef.current?.offsetHeight || 310;
    const bottomReserve = current ? 72 : 16;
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
      const maxH = Math.max(160, window.innerHeight - rect.bottom - 18);
      const usedH = Math.min(mh, maxH);
      const top = Math.max(12, Math.min(rect.bottom + 6, window.innerHeight - usedH - 12));
      setMenuStyle({ top, right, maxH });
    }
  };

  useLayoutEffect(() => {
    if (!menuOpen) return;
    updateMenuPosition();
  }, [menuOpen, current?.id]);

  useEffect(() => {
    if (!menuOpen) return;
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') setMenuOpen(false);
    };
    const onScroll = (e: Event) => {
      if (menuRef.current && e.target instanceof Node && menuRef.current.contains(e.target)) {
        return;
      }
      setMenuOpen(false);
    };
    const onResize = () => updateMenuPosition();
    window.addEventListener('keydown', onKey);
    window.addEventListener('scroll', onScroll, true);
    window.addEventListener('resize', onResize);
    return () => {
      window.removeEventListener('keydown', onKey);
      window.removeEventListener('scroll', onScroll, true);
      window.removeEventListener('resize', onResize);
    };
  }, [menuOpen]);

  return (
    <div
      className={`relative flex items-center gap-1 pl-3 pr-0.5 py-1.5 rounded-xl mx-0.5 transition-colors ${
        playing ? 'bg-[#FF7A18]/10' : 'hover:bg-white/[0.04]'
      }`}
    >
      <button
        type="button"
        onClick={onPlay}
        className="flex-1 min-w-0 flex items-center gap-2.5 text-left cursor-pointer"
      >
        <div className="relative shrink-0">
          <Art song={song} className="w-11 h-11" radius="rounded-xl" />
          {playing && isPlaying && (
            <div className="absolute inset-0 rounded-xl bg-black/55 flex items-center justify-center">
              <PlayingBars />
            </div>
          )}
        </div>
        <div className="flex-1 min-w-0">
          <p className={`text-sm font-semibold truncate ${playing ? 'text-[#FF7A18]' : 'text-white'}`}>
            {getTitle(song)}
          </p>
          <p className="text-xs text-[#8B93A1] truncate mt-0.5">
            {getArtist(song)} · {getAlbum(song)}
          </p>
        </div>
      </button>

      {song.durationMs > 0 && (
        <span className="hidden sm:inline text-xs text-[#8B93A1] font-mono-num shrink-0 mr-1">
          {fmtTime(song.durationMs)}
        </span>
      )}

      <div className="flex items-center gap-0 shrink-0">
        <button
          type="button"
          aria-label={isFav(song) ? 'Bỏ yêu thích' : 'Thêm yêu thích'}
          onClick={() => toggleFav(song)}
          className={`w-7 h-8 rounded-lg flex items-center justify-center transition-colors cursor-pointer shrink-0 ${
            isFav(song) ? 'text-[#FF3D81]' : 'text-[#8B93A1]/55 hover:text-white'
          }`}
        >
          <Heart size={15} fill={isFav(song) ? '#FF3D81' : 'none'} />
        </button>

        <button
          ref={btnRef}
          type="button"
          aria-label="Tuỳ chọn bài hát"
          onClick={() => setMenuOpen((o) => !o)}
          className="w-7 h-8 rounded-lg flex items-center justify-center text-[#8B93A1] hover:text-white hover:bg-white/10 cursor-pointer shrink-0"
        >
          <MoreVertical size={17} />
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
              <button
                type="button"
                onClick={() => {
                  setMenuOpen(false);
                  toggleFav(song);
                }}
                className="w-full px-3.5 py-2.5 flex items-center gap-2.5 text-left hover:bg-white/[0.08] cursor-pointer"
              >
                <Heart size={15} className="text-[#FF3D81]" fill={isFav(song) ? '#FF3D81' : 'none'} />
                <span>{isFav(song) ? 'Bỏ yêu thích' : 'Thêm vào yêu thích'}</span>
              </button>
              <button
                type="button"
                onClick={() => {
                  setMenuOpen(false);
                  playNextInQueue(song);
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
                  addToQueue(song);
                }}
                className="w-full px-3.5 py-2.5 flex items-center gap-2.5 text-left hover:bg-white/[0.08] cursor-pointer"
              >
                <ListPlus size={15} className="text-[#8B93A1]" />
                <span>Thêm vào hàng đợi</span>
              </button>
              {!song.streaming && (
                <button
                  type="button"
                  onClick={() => {
                    setMenuOpen(false);
                    setPickForPlaylist(song);
                  }}
                  className="w-full px-3.5 py-2.5 flex items-center gap-2.5 text-left hover:bg-white/[0.08] cursor-pointer"
                >
                  <Plus size={15} className="text-[#8B93A1]" />
                  <span>Thêm vào playlist</span>
                </button>
              )}
              {playlistName && (
                <button
                  type="button"
                  onClick={() => {
                    setMenuOpen(false);
                    removeFromPlaylist(playlistName, song);
                  }}
                  className="w-full px-3.5 py-2.5 flex items-center gap-2.5 text-left hover:bg-white/[0.08] cursor-pointer"
                >
                  <X size={15} className="text-[#8B93A1]" />
                  <span>Bỏ khỏi playlist này</span>
                </button>
              )}
              {!song.streaming && (
                <>
                  <div className="my-1 border-t border-white/[0.08]" />
                  <button
                    type="button"
                    onClick={() => {
                      setMenuOpen(false);
                      setEditingSong(song);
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
                      hideSong(song);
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
                      setConfirmDeleteSong(song);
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
    </div>
  );
};

const SongList: React.FC<{
  list: Song[];
  header: boolean;
  playlistName?: string | null;
  alpha?: boolean;
}> = ({ list, header, playlistName = null, alpha = false }) => {
  const { playList, playShuffled, getTitle, handleListScroll } = useMusic();
  const scrollRef = useRef<HTMLDivElement>(null);
  const itemRefs = useRef<Array<HTMLDivElement | null>>([]);

  const letters = useMemo(() => {
    if (!alpha) return [];
    return alphaIndex(list.map((s) => getTitle(s)));
  }, [alpha, list, getTitle]);

  if (list.length === 0) {
    return (
      <EmptyHint text="Không có bài hát. Hãy nhập nhạc từ thiết bị trong tab Thư mục hoặc Cài đặt." />
    );
  }

  return (
    <AlphabetScrollContainer
      itemCount={list.length}
      letters={letters}
      scrollRef={scrollRef}
      onScroll={handleListScroll}
      onJumpToIndex={(idx) => {
        itemRefs.current[idx]?.scrollIntoView({ block: 'start' });
      }}
    >
      {header && (
        <div className="flex items-center gap-2.5 px-4 py-2">
          <GradBtn onClick={() => playList(list, 0)}>
            <Play size={15} fill="currentColor" />
            <span>Phát tất cả</span>
          </GradBtn>
          <SoftBtn onClick={() => playShuffled(list)}>
            <Shuffle size={15} />
            <span>Ngẫu nhiên</span>
          </SoftBtn>
        </div>
      )}
      {list.map((s, i) => (
        <div
          key={s.id}
          ref={(el) => {
            itemRefs.current[i] = el;
          }}
        >
          <SongRow song={s} playlistName={playlistName} onPlay={() => playList(list, i)} />
        </div>
      ))}
    </AlphabetScrollContainer>
  );
};

const GroupList: React.FC<{
  groups: Record<string, Song[]>;
  onOpen: (name: string) => void;
}> = ({ groups, onOpen }) => {
  const { handleListScroll } = useMusic();
  const scrollRef = useRef<HTMLDivElement>(null);
  const itemRefs = useRef<Array<HTMLButtonElement | null>>([]);

  const keys = useMemo(
    () => Object.keys(groups).sort((a, b) => sortKey(a).localeCompare(sortKey(b))),
    [groups]
  );
  const letters = useMemo(() => alphaIndex(keys), [keys]);

  if (keys.length === 0) {
    return <EmptyHint text="Không có mục nào." />;
  }

  return (
    <AlphabetScrollContainer
      itemCount={keys.length}
      letters={letters}
      scrollRef={scrollRef}
      onScroll={handleListScroll}
      onJumpToIndex={(idx) => {
        itemRefs.current[idx]?.scrollIntoView({ block: 'start' });
      }}
    >
      {keys.map((k, i) => (
        <button
          key={k}
          ref={(el) => {
            itemRefs.current[i] = el;
          }}
          type="button"
          onClick={() => onOpen(k)}
          className="w-full flex items-center gap-3.5 px-4 py-2 text-left hover:bg-white/[0.04] rounded-xl cursor-pointer transition-colors"
        >
          <Art song={groups[k]?.[0]} className="w-12 h-12" radius="rounded-xl" />
          <div className="min-w-0 flex-1">
            <p className="text-sm font-semibold text-white truncate">{k}</p>
            <p className="text-xs text-[#8B93A1] tabular-nums">{groups[k]?.length ?? 0} bài</p>
          </div>
        </button>
      ))}
    </AlphabetScrollContainer>
  );
};

const FolderTab: React.FC<{ onOpenFolder: (dir: string) => void }> = ({ onOpenFolder }) => {
  const {
    songs,
    lists,
    unhideAll,
    removeFolder,
    deleteFolderFromLibrary,
    importFiles,
    pickNativeFolder,
    handleListScroll,
  } = useMusic();
  const folderInputRef = useRef<HTMLInputElement>(null);
  const fileInputRef = useRef<HTMLInputElement>(null);
  const [confirmDir, setConfirmDir] = useState<string | null>(null);
  const [deleting, setDeleting] = useState(false);

  const groups = useMemo(() => {
    const map: Record<string, Song[]> = {};
    for (const s of songs) {
      if (!s.path) continue;
      const idx = s.path.lastIndexOf('/');
      const dir = idx > 0 ? s.path.slice(0, idx) : '/';
      if (!map[dir]) map[dir] = [];
      map[dir].push(s);
    }
    return map;
  }, [songs]);

  const dirs = useMemo(() => Object.keys(groups).sort(), [groups]);

  return (
    <div
      onScroll={(e) => handleListScroll(e.currentTarget)}
      className="flex-1 overflow-y-auto pb-40"
    >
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

      <div className="flex flex-wrap items-center gap-2 p-4">
        <GradBtn
          onClick={async () => {
            const handled = await pickNativeFolder();
            if (!handled) folderInputRef.current?.click();
          }}
        >
          <FolderPlus size={15} />
          <span>Chọn thư mục nguồn</span>
        </GradBtn>
        <SoftBtn onClick={() => fileInputRef.current?.click()}>
          <FileAudio size={15} />
          <span>Thêm file nhạc / .lrc</span>
        </SoftBtn>
        {lists.hidden.length > 0 && (
          <SoftBtn onClick={unhideAll}>
            <Eye size={15} />
            <span>Hiện lại {lists.hidden.length} bài ẩn</span>
          </SoftBtn>
        )}
      </div>

      {lists.folders.length > 0 ? (
        <div className="px-4 flex flex-col gap-1.5">
          <p className="text-xs text-[#8B93A1]">Chỉ hiện nhạc trong các thư mục đã chọn:</p>
          {lists.folders.map((fd) => (
            <div key={fd} className="flex items-center justify-between gap-2 py-1">
              <span className="text-xs text-white truncate">{fd}</span>
              <button
                type="button"
                aria-label={`Bỏ lọc thư mục ${fd}`}
                onClick={() => removeFolder(fd)}
                className="text-[#FF3D81] p-1.5 cursor-pointer"
              >
                <X size={15} />
              </button>
            </div>
          ))}
        </div>
      ) : (
        <p className="text-xs text-[#8B93A1] px-4 leading-relaxed">
          Đang hiện nhạc từ toàn bộ thư viện. Chọn thư mục hoặc thêm file nhạc (.mp3, .flac, .m4a, .wav) từ máy để phát và chỉnh tag.
        </p>
      )}

      <h3 className="text-sm font-bold text-white px-4 pt-4 pb-1">Thư mục trong thư viện</h3>
      {dirs.length === 0 ? (
        <p className="text-xs text-[#8B93A1] px-4 py-2">
          Chưa có thư mục nào trong thư viện. Bấm "Chọn thư mục nguồn" ở trên để quét nhạc.
        </p>
      ) : (
        dirs.map((dir) => {
          const name = dir.split('/').filter(Boolean).pop() || dir;
          const count = groups[dir]?.length ?? 0;
          return (
            <div
              key={dir}
              className="flex items-center gap-2 px-4 py-1.5 hover:bg-white/[0.04] rounded-xl transition-colors"
            >
              <button
                type="button"
                onClick={() => onOpenFolder(dir)}
                className="flex items-center gap-3.5 flex-1 min-w-0 py-0.5 text-left cursor-pointer"
              >
                <div className="w-12 h-12 rounded-xl bg-white/[0.06] border border-white/[0.08] flex items-center justify-center text-[#FF7A18] shrink-0">
                  <Folder size={20} />
                </div>
                <div className="min-w-0 flex-1">
                  <p className="text-sm font-semibold text-white truncate">{name}</p>
                  <p className="text-xs text-[#8B93A1] truncate tabular-nums">
                    {count} bài · {dir}
                  </p>
                </div>
              </button>
              <button
                type="button"
                aria-label={`Xoá thư mục ${name} khỏi thư viện`}
                title="Xoá thư mục khỏi thư viện"
                onClick={() => setConfirmDir(dir)}
                className="w-9 h-9 rounded-xl bg-white/[0.04] hover:bg-[#FF3D81]/15 border border-white/[0.08] hover:border-[#FF3D81]/40 text-[#8B93A1] hover:text-[#FF3D81] flex items-center justify-center shrink-0 cursor-pointer transition-colors"
              >
                <Trash2 size={15} />
              </button>
            </div>
          );
        })
      )}

      {confirmDir !== null &&
        createPortal(
          <div className="fixed inset-0 z-50 bg-black/75 backdrop-blur-md flex items-center justify-center p-4">
            <div className="w-full max-w-md rounded-3xl bg-[#121620] border border-white/[0.12] shadow-2xl p-5 flex flex-col gap-3">
              <div className="flex items-center gap-2">
                <Trash2 size={18} className="text-[#FF3D81]" />
                <h3 className="text-lg font-bold text-white">Xoá thư mục khỏi thư viện?</h3>
              </div>
              <p className="text-sm font-semibold text-white">
                {confirmDir.split('/').filter(Boolean).pop() || confirmDir}
              </p>
              <p className="text-xs text-[#8B93A1] break-all font-mono-num">
                {confirmDir} ({groups[confirmDir]?.length ?? 0} bài hát)
              </p>
              <p className="text-[13px] text-[#8B93A1] leading-relaxed">
                Thư mục và các bài hát trong đó sẽ bị gỡ khỏi danh sách thư viện Amusic để bạn có thể chọn lại thư mục mới (file nhạc gốc trên máy không bị xoá).
              </p>
              <div className="flex justify-end gap-2 pt-1">
                <SoftBtn
                  onClick={() => {
                    if (!deleting) setConfirmDir(null);
                  }}
                >
                  Huỷ
                </SoftBtn>
                <button
                  type="button"
                  disabled={deleting}
                  onClick={async () => {
                    if (deleting) return;
                    setDeleting(true);
                    try {
                      await deleteFolderFromLibrary(confirmDir);
                    } finally {
                      setDeleting(false);
                      setConfirmDir(null);
                    }
                  }}
                  className="inline-flex items-center gap-1.5 px-5 py-2 rounded-xl bg-[#FF3D81] hover:brightness-110 disabled:opacity-60 text-white font-semibold text-sm cursor-pointer transition-all"
                >
                  <Trash2 size={15} />
                  <span>{deleting ? 'Đang xoá...' : 'Xoá thư mục'}</span>
                </button>
              </div>
            </div>
          </div>,
          document.body
        )}
    </div>
  );
};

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
    <div className="fixed bottom-[64px] md:bottom-3 left-0 right-0 z-20 px-3 sm:px-4 max-w-5xl mx-auto pointer-events-none">
      <div className="pointer-events-auto w-full rounded-2xl bg-[#161B27]/95 backdrop-blur-xl border border-white/[0.12] shadow-2xl overflow-hidden">
        <div className="flex items-center p-2 gap-2.5">
          <button
            type="button"
            onClick={() => setScreen(0)}
            className="flex items-center gap-2.5 flex-1 min-w-0 text-left cursor-pointer"
          >
            <Art song={current} className="w-11 h-11" radius="rounded-xl" />
            <div className="min-w-0 flex-1">
              <p className="text-sm font-semibold text-white truncate">{getTitle(current)}</p>
              <p className="text-xs text-[#8B93A1] truncate">{getArtist(current)}</p>
            </div>
          </button>
          <button
            type="button"
            aria-label="Bài trước"
            onClick={playPrevTrack}
            className="w-10 h-10 rounded-xl hover:bg-white/[0.08] flex items-center justify-center active:scale-90 transition-all cursor-pointer"
          >
            <IconSkip next={false} color="#FFFFFF" size={18} />
          </button>
          <button
            type="button"
            aria-label={isPlaying ? 'Tạm dừng' : 'Phát'}
            onClick={togglePlay}
            className="w-10 h-10 rounded-xl bg-white/[0.1] hover:bg-white/[0.16] flex items-center justify-center active:scale-90 transition-all cursor-pointer"
          >
            {isPlaying ? <IconPause color="#FFFFFF" size={18} /> : <IconPlay color="#FFFFFF" size={18} />}
          </button>
          <button
            type="button"
            aria-label="Bài tiếp"
            onClick={playNextTrack}
            className="w-10 h-10 rounded-xl hover:bg-white/[0.08] flex items-center justify-center active:scale-90 transition-all cursor-pointer"
          >
            <IconSkip next={true} color="#FFFFFF" size={18} />
          </button>
        </div>
        <div className="w-full h-[2.5px] bg-white/[0.06]">
          <div
            className="h-full"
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

export const LibraryScreen: React.FC = () => {
  const {
    songs,
    streams,
    lists,
    libraryMsg,
    librarySub: sub,
    setLibrarySub: setSub,
    libraryFilter: filter,
    setLibraryFilter: setFilter,
    setScanVisible,
    editsVersion,
    setScreen,
    refreshLibrary,
    getTitle,
    getArtist,
    getAlbum,
    favSongs,
    songsOfPlaylist,
    deletePlaylist,
    setCreatingPlaylist,
    topChromeCollapsed,
    handleListScroll,
  } = useMusic();

  const [query, setQuery] = useState('');

  const sorted = useMemo(
    () => [...songs].sort((a, b) => sortKey(getTitle(a)).localeCompare(sortKey(getTitle(b)))),
    [songs, editsVersion, getTitle]
  );

  const q = query.trim().toLowerCase();
  const match = (s: Song) =>
    !q ||
    getTitle(s).toLowerCase().includes(q) ||
    getArtist(s).toLowerCase().includes(q) ||
    getAlbum(s).toLowerCase().includes(q);

  const albumGroups = useMemo(() => {
    const m: Record<string, Song[]> = {};
    for (const s of sorted.filter(match)) {
      const k = getAlbum(s);
      if (!m[k]) m[k] = [];
      m[k].push(s);
    }
    return m;
  }, [sorted, q, getAlbum]);

  const artistGroups = useMemo(() => {
    const m: Record<string, Song[]> = {};
    for (const s of sorted.filter(match)) {
      const k = getArtist(s);
      if (!m[k]) m[k] = [];
      m[k].push(s);
    }
    return m;
  }, [sorted, q, getArtist]);

  return (
    <div className="w-full h-full flex flex-col max-w-6xl mx-auto">
      <ScreenHeader
        title="Thư viện"
        onBack={() => setScreen(0)}
        collapsed={topChromeCollapsed}
        trailing={
          <div className="flex items-center gap-2">
            <SoftBtn onClick={() => setScanVisible(true)}>
              <ScanSearch size={15} className="text-[#FF7A18]" />
              <span className="hidden sm:inline">Kiểm tra tag</span>
            </SoftBtn>
            <SoftBtn onClick={() => void refreshLibrary()}>
              <RefreshCw size={15} />
              <span className="hidden sm:inline">Làm mới</span>
            </SoftBtn>
          </div>
        }
      />

      <div
        className={`shrink-0 overflow-hidden transition-all duration-200 ${
          topChromeCollapsed ? 'max-h-0 opacity-0 pointer-events-none' : 'max-h-44 opacity-100'
        }`}
      >
        {libraryMsg && (
          <p className="text-xs text-[#FF7A18] px-4 pb-1">{libraryMsg}</p>
        )}

        {/* Local Search Input (hidden when Online tab handles its own search) */}
        {(sub !== 1 || filter !== null) && (
          <div className="px-4 py-2 shrink-0">
            <div className="relative flex items-center">
              <Search size={16} className="absolute left-4 text-[#8B93A1] pointer-events-none" />
              <input
                type="search"
                value={query}
                onChange={(e) => setQuery(e.target.value)}
                placeholder="Tìm bài hát, nghệ sĩ, album..."
                className="w-full pl-11 pr-10 py-2.5 rounded-2xl bg-white/[0.05] border border-white/[0.08] focus:border-[#FF7A18] focus:outline-none text-sm text-white placeholder-[#8B93A1]"
              />
              {query && (
                <button
                  type="button"
                  onClick={() => setQuery('')}
                  className="absolute right-3 text-[#8B93A1] hover:text-white cursor-pointer"
                >
                  <X size={15} />
                </button>
              )}
            </div>
          </div>
        )}

        {/* Segmented Category Tabs */}
        <div className="px-4 pb-2 flex items-center gap-2 overflow-x-auto no-scrollbar shrink-0">
          {SUB_TABS.map((t, i) => (
            <Pill
              key={t.label}
              text={t.label}
              icon={t.icon}
              selected={sub === i && filter === null}
              onClick={() => {
                setSub(i as LibrarySubTab);
                setFilter(null);
              }}
            />
          ))}
        </div>
      </div>

      <div className="flex-1 min-h-0 flex flex-col">
        {filter && filter.kind === 'pl' ? (
          <>
            <div className="flex items-center px-4 py-2 gap-2 shrink-0">
              <button
                type="button"
                onClick={() => setFilter(null)}
                className="inline-flex items-center gap-1.5 flex-1 text-left text-[#FF7A18] font-semibold cursor-pointer truncate"
              >
                <ArrowLeft size={16} />
                <span className="truncate">{filter.value}</span>
              </button>
              <SoftBtn
                onClick={() => {
                  deletePlaylist(filter.value);
                  setFilter(null);
                }}
              >
                <Trash2 size={14} className="text-[#FF3D81]" />
                <span>Xoá playlist</span>
              </SoftBtn>
            </div>
            <SongList list={songsOfPlaylist(filter.value)} header={true} playlistName={filter.value} />
          </>
        ) : filter ? (
          <>
            <button
              type="button"
              onClick={() => setFilter(null)}
              className="inline-flex items-center gap-1.5 text-left text-[#FF7A18] font-semibold px-4 py-2.5 cursor-pointer shrink-0"
            >
              <ArrowLeft size={16} />
              <span>
                {filter.kind === 'folder'
                  ? filter.value.split('/').filter(Boolean).pop() || filter.value
                  : filter.value}
              </span>
            </button>
            <SongList
              list={sorted.filter((s) => {
                if (filter.kind === 'album') return getAlbum(s) === filter.value;
                if (filter.kind === 'artist') return getArtist(s) === filter.value;
                const idx = s.path.lastIndexOf('/');
                const dir = idx > 0 ? s.path.slice(0, idx) : '/';
                return dir === filter.value;
              })}
              header={true}
              alpha={true}
            />
          </>
        ) : sub === 0 ? (
          <SongList list={sorted.filter(match)} header={true} alpha={true} />
        ) : sub === 1 ? (
          <OnlineMusicPanel />
        ) : sub === 2 ? (
          <FolderTab onOpenFolder={(dir) => setFilter({ kind: 'folder', value: dir })} />
        ) : sub === 3 ? (
          (() => {
            const fav = favSongs().filter(match);
            return fav.length === 0 ? (
              <EmptyHint
                icon={<Heart size={22} />}
                text="Chưa có bài yêu thích. Chạm biểu tượng trái tim ở màn hình Đang phát hoặc trong danh sách bài hát."
              />
            ) : (
              <SongList list={fav} header={true} />
            );
          })()
        ) : sub === 4 ? (
          <div
            onScroll={(e) => handleListScroll(e.currentTarget)}
            className="flex-1 overflow-y-auto pb-40"
          >
            <div className="p-4">
              <GradBtn onClick={() => setCreatingPlaylist(true)}>
                <Plus size={16} />
                <span>Tạo playlist mới</span>
              </GradBtn>
            </div>
            {Object.keys(lists.playlists).length === 0 ? (
              <p className="text-sm text-[#8B93A1] px-4">
                Chưa có playlist. Thêm bài qua menu ⋮ của từng bài.
              </p>
            ) : (
              Object.entries(lists.playlists).map(([name, ids]) => (
                <button
                  key={name}
                  type="button"
                  onClick={() => setFilter({ kind: 'pl', value: name })}
                  className="w-full flex items-center gap-3.5 px-4 py-2 text-left hover:bg-white/[0.04] rounded-xl cursor-pointer transition-colors"
                >
                  <div
                    className="w-12 h-12 rounded-xl flex items-center justify-center text-white shrink-0"
                    style={{ background: 'linear-gradient(135deg, #FF7A18, #FF3D81)' }}
                  >
                    <ListMusic size={20} />
                  </div>
                  <div className="min-w-0 flex-1">
                    <p className="text-sm font-semibold text-white truncate">{name}</p>
                    <p className="text-xs text-[#8B93A1] tabular-nums">{ids.length} bài</p>
                  </div>
                </button>
              ))
            )}
          </div>
        ) : sub === 5 ? (
          <GroupList groups={albumGroups} onOpen={(name) => setFilter({ kind: 'album', value: name })} />
        ) : sub === 6 ? (
          <GroupList groups={artistGroups} onOpen={(name) => setFilter({ kind: 'artist', value: name })} />
        ) : streams.length === 0 ? (
          <EmptyHint
            icon={<Radio size={22} />}
            text="Chưa có radio. Thêm ở Cài đặt (mỗi dòng: Tên|URL)."
          />
        ) : (
          <SongList list={streams} header={false} />
        )}
      </div>

      <MiniPlayer />
    </div>
  );
};
