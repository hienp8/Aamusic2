import React, { useMemo, useRef, useState } from 'react';
import { MoreVertical } from 'lucide-react';
import { useMusic } from '../context/MusicContext';
import { alphaIndex, sortKey } from '../lib/lrc';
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
  ScreenHeader,
  SoftBtn,
} from './UiPrimitives';

const SUB_TABS = ['Bài hát', 'Thư mục', 'Yêu thích', 'Playlist', 'Album', 'Nghệ sĩ', 'Radio'];

const SongRow: React.FC<{
  song: Song;
  playlistName?: string | null;
  onPlay: () => void;
}> = ({ song, playlistName = null, onPlay }) => {
  const {
    current,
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
  const playing = current?.id === song.id;

  return (
    <div className="relative flex items-center gap-3.5 px-4 py-2 hover:bg-white/[0.04] transition-colors">
      <button
        type="button"
        onClick={onPlay}
        className="flex-1 min-w-0 flex items-center gap-3.5 text-left cursor-pointer"
      >
        <Art song={song} className="w-14 h-14" radius="rounded-[14px]" />
        <div className="flex-1 min-w-0">
          <p className={`text-[15px] font-medium truncate ${playing ? 'text-[#FF7A18]' : 'text-white'}`}>
            {getTitle(song)}
          </p>
          <p className="text-xs text-[#8B93A1] truncate mt-0.5">
            {getArtist(song)} • {getAlbum(song)}
          </p>
        </div>
      </button>

      {isFav(song) && <span className="text-[#FF3D81] text-base shrink-0">♥</span>}

      <div className="relative shrink-0">
        <button
          type="button"
          aria-label="Tuỳ chọn bài hát"
          onClick={() => setMenuOpen((o) => !o)}
          className="w-10 h-10 rounded-full flex items-center justify-center text-[#8B93A1] hover:text-white hover:bg-white/10 cursor-pointer"
        >
          <MoreVertical className="w-5 h-5" />
        </button>

        {menuOpen && (
          <>
            <div className="fixed inset-0 z-30" onClick={() => setMenuOpen(false)} />
            <div className="absolute right-0 top-10 z-40 w-56 rounded-2xl bg-[#1E2430] border border-white/15 shadow-2xl py-1.5 text-sm text-white">
              <button
                type="button"
                onClick={() => {
                  setMenuOpen(false);
                  toggleFav(song);
                }}
                className="w-full px-4 py-2.5 text-left hover:bg-white/10 cursor-pointer"
              >
                {isFav(song) ? '♥ Bỏ yêu thích' : '♡ Thêm vào yêu thích'}
              </button>
              <button
                type="button"
                onClick={() => {
                  setMenuOpen(false);
                  playNextInQueue(song);
                }}
                className="w-full px-4 py-2.5 text-left hover:bg-white/10 cursor-pointer"
              >
                ▶ Phát tiếp theo
              </button>
              <button
                type="button"
                onClick={() => {
                  setMenuOpen(false);
                  addToQueue(song);
                }}
                className="w-full px-4 py-2.5 text-left hover:bg-white/10 cursor-pointer"
              >
                ☰ Thêm vào hàng đợi
              </button>
              {!song.streaming && (
                <button
                  type="button"
                  onClick={() => {
                    setMenuOpen(false);
                    setPickForPlaylist(song);
                  }}
                  className="w-full px-4 py-2.5 text-left hover:bg-white/10 cursor-pointer"
                >
                  ＋ Thêm vào playlist
                </button>
              )}
              {playlistName && (
                <button
                  type="button"
                  onClick={() => {
                    setMenuOpen(false);
                    removeFromPlaylist(playlistName, song);
                  }}
                  className="w-full px-4 py-2.5 text-left hover:bg-white/10 cursor-pointer"
                >
                  ➖ Bỏ khỏi playlist này
                </button>
              )}
              {!song.streaming && (
                <>
                  <button
                    type="button"
                    onClick={() => {
                      setMenuOpen(false);
                      setEditingSong(song);
                    }}
                    className="w-full px-4 py-2.5 text-left hover:bg-white/10 cursor-pointer"
                  >
                    ✏ Sửa thông tin / bìa / lời
                  </button>
                  <button
                    type="button"
                    onClick={() => {
                      setMenuOpen(false);
                      hideSong(song);
                    }}
                    className="w-full px-4 py-2.5 text-left hover:bg-white/10 cursor-pointer"
                  >
                    🙈 Xóa khỏi danh sách
                  </button>
                  <button
                    type="button"
                    onClick={() => {
                      setMenuOpen(false);
                      setConfirmDeleteSong(song);
                    }}
                    className="w-full px-4 py-2.5 text-left text-[#FF3D81] hover:bg-white/10 cursor-pointer"
                  >
                    🗑 Xóa file khỏi máy
                  </button>
                </>
              )}
            </div>
          </>
        )}
      </div>
    </div>
  );
};

const SongList: React.FC<{
  list: Song[];
  header: boolean;
  playlistName?: string | null;
  alpha?: boolean;
}> = ({ list, header, playlistName = null, alpha = false }) => {
  const { playList, playShuffled, getTitle } = useMusic();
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
      onJumpToIndex={(idx) => {
        itemRefs.current[idx]?.scrollIntoView({ block: 'start' });
      }}
    >
      {header && (
        <div className="flex items-center gap-2.5 px-4 py-2">
          <GradBtn onClick={() => playList(list, 0)}>▶ Phát tất cả</GradBtn>
          <SoftBtn onClick={() => playShuffled(list)}>🔀 Ngẫu nhiên</SoftBtn>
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
  const scrollRef = useRef<HTMLDivElement>(null);
  const itemRefs = useRef<Array<HTMLButtonElement | null>>([]);

  const keys = useMemo(() => Object.keys(groups).sort((a, b) => sortKey(a).localeCompare(sortKey(b))), [groups]);
  const letters = useMemo(() => alphaIndex(keys), [keys]);

  if (keys.length === 0) {
    return <EmptyHint text="Không có mục nào." />;
  }

  return (
    <AlphabetScrollContainer
      itemCount={keys.length}
      letters={letters}
      scrollRef={scrollRef}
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
          className="w-full flex items-center gap-3.5 px-4 py-2 text-left hover:bg-white/[0.04] cursor-pointer"
        >
          <Art song={groups[k]?.[0]} className="w-14 h-14" radius="rounded-[14px]" />
          <div className="min-w-0 flex-1">
            <p className="text-[15px] font-medium text-white truncate">{k}</p>
            <p className="text-xs text-[#8B93A1] tabular-nums">{groups[k]?.length ?? 0} bài</p>
          </div>
        </button>
      ))}
    </AlphabetScrollContainer>
  );
};

const FolderTab: React.FC<{ onOpenFolder: (dir: string) => void }> = ({ onOpenFolder }) => {
  const { songs, lists, unhideAll, removeFolder, importFiles } = useMusic();
  const folderInputRef = useRef<HTMLInputElement>(null);
  const fileInputRef = useRef<HTMLInputElement>(null);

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
    <div className="flex-1 overflow-y-auto pb-40">
      <input
        ref={folderInputRef}
        type="file"
        multiple
        // @ts-expect-error webkitdirectory is standard in Chromium/WebKit browsers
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
        <GradBtn onClick={() => folderInputRef.current?.click()}>＋ Chọn thư mục nguồn</GradBtn>
        <SoftBtn onClick={() => fileInputRef.current?.click()}>＋ Thêm file nhạc / .lrc</SoftBtn>
        {lists.hidden.length > 0 && (
          <SoftBtn onClick={unhideAll}>Hiện lại {lists.hidden.length} bài ẩn</SoftBtn>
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
                onClick={() => removeFolder(fd)}
                className="text-[#FF3D81] px-2.5 py-1 cursor-pointer"
              >
                ✕
              </button>
            </div>
          ))}
        </div>
      ) : (
        <p className="text-xs text-[#8B93A1] px-4">
          Đang hiện nhạc từ toàn bộ thư viện. Chọn thư mục hoặc thêm file nhạc (.mp3, .flac, .m4a, .wav) từ máy để phát và chỉnh tag.
        </p>
      )}

      <h3 className="text-sm font-bold text-white px-4 pt-4 pb-1">Thư mục trong thư viện</h3>
      {dirs.map((dir) => {
        const name = dir.split('/').filter(Boolean).pop() || dir;
        return (
          <button
            key={dir}
            type="button"
            onClick={() => onOpenFolder(dir)}
            className="w-full flex items-center gap-3.5 px-4 py-2 text-left hover:bg-white/[0.04] cursor-pointer"
          >
            <div className="w-12 h-12 rounded-xl bg-[#1E2430] flex items-center justify-center text-[22px] shrink-0">
              📁
            </div>
            <div className="min-w-0 flex-1">
              <p className="text-[15px] font-medium text-white truncate">{name}</p>
              <p className="text-[11px] text-[#8B93A1] truncate tabular-nums">
                {groups[dir]?.length ?? 0} bài • {dir}
              </p>
            </div>
          </button>
        );
      })}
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
    <div className="fixed bottom-3 left-0 right-0 z-20 px-4 max-w-5xl mx-auto pointer-events-none">
      <div className="pointer-events-auto w-full rounded-[22px] bg-[#1E2430]/95 backdrop-blur-md border border-white/10 shadow-2xl overflow-hidden">
        <div className="flex items-center p-2.5 gap-2.5">
          <button
            type="button"
            onClick={() => setScreen(0)}
            className="flex items-center gap-2.5 flex-1 min-w-0 text-left cursor-pointer"
          >
            <Art song={current} className="w-[46px] h-[46px]" radius="rounded-xl" />
            <div className="min-w-0 flex-1">
              <p className="text-sm font-semibold text-white truncate">{getTitle(current)}</p>
              <p className="text-xs text-[#8B93A1] truncate">{getArtist(current)}</p>
            </div>
          </button>
          <button
            type="button"
            aria-label="Bài trước"
            onClick={playPrevTrack}
            className="p-2.5 active:scale-90 transition-transform cursor-pointer"
          >
            <IconSkip next={false} color="#FFFFFF" size={20} />
          </button>
          <button
            type="button"
            aria-label={isPlaying ? 'Tạm dừng' : 'Phát'}
            onClick={togglePlay}
            className="p-2.5 active:scale-90 transition-transform cursor-pointer"
          >
            {isPlaying ? <IconPause color="#FFFFFF" size={24} /> : <IconPlay color="#FFFFFF" size={24} />}
          </button>
          <button
            type="button"
            aria-label="Bài tiếp"
            onClick={playNextTrack}
            className="p-2.5 active:scale-90 transition-transform cursor-pointer"
          >
            <IconSkip next={true} color="#FFFFFF" size={20} />
          </button>
        </div>
        <div className="w-full h-[3px] bg-[#151922]">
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
    editsVersion,
    setScreen,
    setScanVisible,
    refreshLibrary,
    getTitle,
    getArtist,
    getAlbum,
    favSongs,
    songsOfPlaylist,
    deletePlaylist,
    setCreatingPlaylist,
  } = useMusic();

  const [sub, setSub] = useState<LibrarySubTab>(0);
  const [query, setQuery] = useState('');
  const [filter, setFilter] = useState<{ kind: 'playlist' | 'folder' | 'album' | 'artist'; value: string } | null>(
    null
  );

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
    <div className="w-full h-full flex flex-col max-w-5xl mx-auto">
      <ScreenHeader
        title="Thư viện"
        onBack={() => setScreen(0)}
        trailing={
          <>
            <SoftBtn onClick={() => void refreshLibrary()}>🔄</SoftBtn>
            <SoftBtn onClick={() => setScanVisible(true)}>🩺 Tag</SoftBtn>
          </>
        }
      />

      {libraryMsg && (
        <p className="text-xs text-[#FF7A18] px-5 pb-1">{libraryMsg}</p>
      )}

      <div className="px-4 py-2 shrink-0">
        <input
          type="search"
          value={query}
          onChange={(e) => setQuery(e.target.value)}
          placeholder="Tìm bài hát, nghệ sĩ, album..."
          className="w-full px-5 py-3 rounded-[26px] bg-[#151922]/60 border border-[#1E2430] focus:border-[#FF7A18] focus:outline-none text-sm text-white placeholder-[#8B93A1]"
        />
      </div>

      <div className="px-4 pb-2 flex items-center gap-2 overflow-x-auto no-scrollbar shrink-0">
        {SUB_TABS.map((t, i) => (
          <Pill
            key={t}
            text={t}
            selected={sub === i && filter === null}
            onClick={() => {
              setSub(i as LibrarySubTab);
              setFilter(null);
            }}
          />
        ))}
      </div>

      <div className="flex-1 min-h-0 flex flex-col">
        {filter && filter.kind === 'playlist' ? (
          <>
            <div className="flex items-center px-4 py-2 gap-2 shrink-0">
              <button
                type="button"
                onClick={() => setFilter(null)}
                className="flex-1 text-left text-[#FF7A18] font-semibold cursor-pointer truncate"
              >
                ← {filter.value}
              </button>
              <SoftBtn
                onClick={() => {
                  deletePlaylist(filter.value);
                  setFilter(null);
                }}
              >
                🗑 Xoá playlist
              </SoftBtn>
            </div>
            <SongList list={songsOfPlaylist(filter.value)} header={true} playlistName={filter.value} />
          </>
        ) : filter ? (
          <>
            <button
              type="button"
              onClick={() => setFilter(null)}
              className="text-left text-[#FF7A18] font-semibold px-4 py-3 cursor-pointer shrink-0"
            >
              ← {filter.kind === 'folder' ? filter.value.split('/').filter(Boolean).pop() || filter.value : filter.value}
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
          <FolderTab onOpenFolder={(dir) => setFilter({ kind: 'folder', value: dir })} />
        ) : sub === 2 ? (
          (() => {
            const fav = favSongs().filter(match);
            return fav.length === 0 ? (
              <EmptyHint text="Chưa có bài yêu thích. Chạm ♡ ở màn hình Đang phát hoặc dùng menu ⋮ của bài." />
            ) : (
              <SongList list={fav} header={true} />
            );
          })()
        ) : sub === 3 ? (
          <div className="flex-1 overflow-y-auto pb-40">
            <div className="p-4">
              <GradBtn onClick={() => setCreatingPlaylist(true)}>＋ Tạo playlist mới</GradBtn>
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
                  onClick={() => setFilter({ kind: 'playlist', value: name })}
                  className="w-full flex items-center gap-3.5 px-4 py-2 text-left hover:bg-white/[0.04] cursor-pointer"
                >
                  <div
                    className="w-14 h-14 rounded-[14px] flex items-center justify-center text-2xl text-white shrink-0"
                    style={{ background: 'linear-gradient(90deg, #FF7A18, #FF3D81)' }}
                  >
                    ♪
                  </div>
                  <div className="min-w-0 flex-1">
                    <p className="text-[15px] font-medium text-white truncate">{name}</p>
                    <p className="text-xs text-[#8B93A1] tabular-nums">{ids.length} bài</p>
                  </div>
                </button>
              ))
            )}
          </div>
        ) : sub === 4 ? (
          <GroupList groups={albumGroups} onOpen={(name) => setFilter({ kind: 'album', value: name })} />
        ) : sub === 5 ? (
          <GroupList groups={artistGroups} onOpen={(name) => setFilter({ kind: 'artist', value: name })} />
        ) : streams.length === 0 ? (
          <EmptyHint text="Chưa có radio. Thêm ở Cài đặt (mỗi dòng: Tên|URL)." />
        ) : (
          <SongList list={streams} header={false} />
        )}
      </div>

      <MiniPlayer />
    </div>
  );
};
