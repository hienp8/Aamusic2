import React, { useCallback, useEffect, useRef, useState } from 'react';
import {
  AlertCircle,
  ArrowLeft,
  Check,
  Disc3,
  Download,
  Flame,
  Globe,
  History,
  ListMusic,
  ListPlus,
  Loader2,
  Music2,
  Play,
  Search,
  X,
} from 'lucide-react';
import { useMusic } from '../context/MusicContext';
import { prefsStore } from '../lib/db';
import { AndroidAuto } from '../lib/nativeAuto';
import { isNativeAndroid } from '../lib/nativeMusic';
import { fmtTime } from '../lib/lrc';
import {
  fetchOnlineExplore,
  fetchOnlinePlaylistTracks,
  searchOnlineTracks,
} from '../lib/onlineMusic';
import type {
  OnlineExploreData,
  OnlinePlaylist,
  OnlineSource,
  OnlineTrack,
} from '../types';
import { GradBtn, PlayingBars } from './UiPrimitives';

type SourceFilter = OnlineSource | 'all';

const SOURCE_OPTIONS: Array<{ id: SourceFilter; label: string }> = [
  { id: 'all', label: 'Tất cả' },
  { id: 'ytmusic', label: 'YouTube Music' },
  { id: 'zingmp3', label: 'Zing MP3' },
  { id: 'nhaccuatui', label: 'NhacCuaTui' },
];

function sourceLabel(src: OnlineSource): string {
  if (src === 'ytmusic') return 'YT Music';
  if (src === 'zingmp3') return 'Zing MP3';
  return 'NhacCuaTui';
}

function sourceAccentClass(src: OnlineSource): string {
  if (src === 'ytmusic') return 'text-[#FF6B6B]';
  if (src === 'zingmp3') return 'text-[#C084FC]';
  return 'text-[#38BDF8]';
}

const OnlineThumb: React.FC<{
  url: string;
  title: string;
  playing?: boolean;
  className?: string;
}> = ({ url, title, playing = false, className = 'w-11 h-11 rounded-xl' }) => {
  const [failed, setFailed] = useState(false);

  useEffect(() => {
    setFailed(false);
  }, [url]);

  return (
    <div
      className={`relative bg-gradient-to-br from-[#1E2536] to-[#111520] border border-white/[0.08] overflow-hidden flex items-center justify-center shrink-0 ${className}`}
    >
      {url && !failed ? (
        <img
          src={url}
          alt={title}
          loading="lazy"
          referrerPolicy="no-referrer"
          onError={() => setFailed(true)}
          className="w-full h-full object-cover"
        />
      ) : (
        <Music2 className="w-5 h-5 text-[#8B93A1]/70" strokeWidth={1.7} />
      )}
      {playing && (
        <div className="absolute inset-0 bg-black/55 flex items-center justify-center">
          <PlayingBars />
        </div>
      )}
    </div>
  );
};

export const OnlineMusicPanel: React.FC = () => {
  const {
    current,
    isPlaying,
    downloadingIds,
    downloadedIds,
    playOnlineTrack,
    enqueueOnlineTrack,
    downloadOnlineTrack,
    topChromeCollapsed,
    handleListScroll,
    resetTopChrome,
  } = useMusic();

  const [source, setSource] = useState<SourceFilter>('all');
  const [query, setQuery] = useState('');
  const [lastSearched, setLastSearched] = useState('');
  const [searchHistory, setSearchHistory] = useState<string[]>(() =>
    prefsStore.getOnlineHistory()
  );
  const [results, setResults] = useState<OnlineTrack[]>([]);
  const [searching, setSearching] = useState(false);

  const [exploreData, setExploreData] = useState<OnlineExploreData>({
    charts: [],
    playlists: [],
  });
  const [loadingExplore, setLoadingExplore] = useState(false);
  const exploreCacheRef = useRef<Partial<Record<SourceFilter, OnlineExploreData>>>({});
  const exploreReqIdRef = useRef(0);

  const [openedPlaylist, setOpenedPlaylist] = useState<OnlinePlaylist | null>(null);
  const [playlistTracks, setPlaylistTracks] = useState<OnlineTrack[]>([]);
  const [loadingPlaylist, setLoadingPlaylist] = useState(false);

  const [errorMsg, setErrorMsg] = useState('');
  const [actionBusyId, setActionBusyId] = useState<string | null>(null);
  const [queuedMap, setQueuedMap] = useState<Record<string, boolean>>({});
  const [statusMsg, setStatusMsg] = useState('');

  const loadExplore = useCallback(async (src: SourceFilter, force = false) => {
    const cached = !force ? exploreCacheRef.current[src] : undefined;
    if (cached && (cached.charts.length > 0 || cached.playlists.length > 0)) {
      setExploreData(cached);
      setLoadingExplore(false);
      return;
    }
    const reqId = ++exploreReqIdRef.current;
    setLoadingExplore(true);
    try {
      const data = await fetchOnlineExplore(src);
      if (exploreReqIdRef.current !== reqId) return;
      if (data.charts.length > 0 || data.playlists.length > 0) {
        exploreCacheRef.current[src] = data;
      }
      setExploreData(data);
    } catch {
      if (exploreReqIdRef.current === reqId) {
        setExploreData({ charts: [], playlists: [] });
      }
    } finally {
      if (exploreReqIdRef.current === reqId) {
        setLoadingExplore(false);
      }
    }
  }, []);

  useEffect(() => {
    void loadExplore(source);
  }, [source, loadExplore]);

  const recordHistory = useCallback((term: string) => {
    const clean = term.trim();
    if (!clean) return;
    setSearchHistory((prev) => {
      const next = [
        clean,
        ...prev.filter((item) => item.toLowerCase() !== clean.toLowerCase()),
      ].slice(0, 12);
      prefsStore.saveOnlineHistory(next);
      if (isNativeAndroid()) {
        void AndroidAuto.syncOnlineHistory({ history: next }).catch(() => {});
      }
      return next;
    });
  }, []);

  const clearHistory = () => {
    setSearchHistory([]);
    prefsStore.saveOnlineHistory([]);
    if (isNativeAndroid()) {
      void AndroidAuto.syncOnlineHistory({ history: [] }).catch(() => {});
    }
  };

  const exitToExplore = useCallback(() => {
    setLastSearched('');
    setResults([]);
    setOpenedPlaylist(null);
    setPlaylistTracks([]);
    setErrorMsg('');
    resetTopChrome();
  }, [resetTopChrome]);

  const runSearch = useCallback(
    async (qText: string, src: SourceFilter) => {
      const q = qText.trim();
      if (!q) {
        exitToExplore();
        return;
      }
      resetTopChrome();
      recordHistory(q);
      setOpenedPlaylist(null);
      setPlaylistTracks([]);
      setSearching(true);
      setErrorMsg('');
      setStatusMsg('');
      setLastSearched(q);
      try {
        const items = await searchOnlineTracks(src, q);
        setResults(items);
        if (items.length === 0) {
          setErrorMsg('Không tìm thấy bài hát phù hợp. Hãy thử từ khoá hoặc nguồn khác.');
        }
      } catch (err) {
        setResults([]);
        setErrorMsg(err instanceof Error ? err.message : 'Lỗi tìm kiếm nhạc online');
      } finally {
        setSearching(false);
      }
    },
    [exitToExplore, recordHistory, resetTopChrome]
  );

  const handleSubmit = (e: React.FormEvent) => {
    e.preventDefault();
    void runSearch(query, source);
  };

  const handleSourceChange = (nextSrc: SourceFilter) => {
    const wasSame = nextSrc === source;
    setSource(nextSrc);
    setErrorMsg('');
    setStatusMsg('');
    if (query.trim() && lastSearched && !wasSame) {
      void runSearch(query, nextSrc);
      return;
    }
    setLastSearched('');
    setResults([]);
    setOpenedPlaylist(null);
    setPlaylistTracks([]);
    resetTopChrome();
  };

  const handleOpenPlaylist = async (pl: OnlinePlaylist) => {
    resetTopChrome();
    setOpenedPlaylist(pl);
    setPlaylistTracks([]);
    setLoadingPlaylist(true);
    setErrorMsg('');
    setStatusMsg('');
    try {
      const tracks = await fetchOnlinePlaylistTracks(pl.source, pl.externalId);
      setPlaylistTracks(tracks);
      if (tracks.length === 0) {
        setErrorMsg(`Không tải được danh sách bài hát trong "${pl.title}".`);
      }
    } catch (err) {
      setErrorMsg(err instanceof Error ? err.message : 'Lỗi tải danh sách phát');
    } finally {
      setLoadingPlaylist(false);
    }
  };

  const handlePlay = async (track: OnlineTrack, contextList: OnlineTrack[]) => {
    setActionBusyId(track.id);
    setErrorMsg('');
    try {
      await playOnlineTrack(track, contextList.length > 0 ? contextList : [track]);
    } catch (err) {
      setErrorMsg(
        `Không phát được "${track.title}": ${err instanceof Error ? err.message : 'Lỗi kết nối nguồn'}`
      );
    } finally {
      setActionBusyId(null);
    }
  };

  const handleEnqueue = async (track: OnlineTrack) => {
    setActionBusyId(track.id);
    setErrorMsg('');
    try {
      await enqueueOnlineTrack(track);
      setQueuedMap((prev) => ({ ...prev, [track.id]: true }));
      setStatusMsg(`Đã thêm "${track.title}" vào hàng đợi`);
    } catch (err) {
      setErrorMsg(
        `Không thêm được "${track.title}": ${err instanceof Error ? err.message : 'Lỗi nguồn phát'}`
      );
    } finally {
      setActionBusyId(null);
    }
  };

  const handleDownload = async (track: OnlineTrack) => {
    setErrorMsg('');
    setStatusMsg('');
    try {
      const name = await downloadOnlineTrack(track);
      if (name) {
        setStatusMsg(`Đã tải xong "${track.title}" (${name}) vào thư mục Music`);
      }
    } catch (err) {
      setErrorMsg(
        `Tải "${track.title}" thất bại: ${err instanceof Error ? err.message : 'Không lấy được file âm thanh'}`
      );
    }
  };

  const renderTrackRow = (
    track: OnlineTrack,
    contextList: OnlineTrack[],
    rank?: number
  ) => {
    const playing = current?.id === track.id && isPlaying;
    const isBusy = actionBusyId === track.id;
    const isDl = Boolean(downloadingIds[track.id]);
    const isDone = Boolean(downloadedIds[track.id]);
    const isQueued = Boolean(queuedMap[track.id]);

    return (
      <div
        key={`${track.id}_${rank ?? ''}`}
        className={`flex items-center gap-1.5 px-2 py-1.5 rounded-xl transition-colors ${
          current?.id === track.id ? 'bg-[#FF7A18]/10' : 'hover:bg-white/[0.04]'
        }`}
      >
        {typeof rank === 'number' && (
          <span
            className={`w-5 text-center text-xs font-bold font-mono-num shrink-0 ${
              rank === 1
                ? 'text-[#FF7A18]'
                : rank === 2
                  ? 'text-[#38BDF8]'
                  : rank === 3
                    ? 'text-[#4CD964]'
                    : 'text-[#8B93A1]'
            }`}
          >
            {rank}
          </span>
        )}
        <button
          type="button"
          onClick={() => void handlePlay(track, contextList)}
          className="flex-1 min-w-0 flex items-center gap-2.5 text-left cursor-pointer"
        >
          <OnlineThumb url={track.artworkUrl} title={track.title} playing={playing} />
          <div className="min-w-0 flex-1">
            <p
              className={`text-sm font-semibold truncate ${
                current?.id === track.id ? 'text-[#FF7A18]' : 'text-white'
              }`}
            >
              {track.title}
            </p>
            <div className="flex items-center gap-1.5 text-xs text-[#8B93A1] truncate mt-0.5 tabular-nums">
              <span className="truncate">{track.artist || 'Không rõ nghệ sĩ'}</span>
              <span aria-hidden="true">·</span>
              <span className={`shrink-0 font-medium ${sourceAccentClass(track.source)}`}>
                {sourceLabel(track.source)}
              </span>
              {track.durationMs > 0 && (
                <>
                  <span aria-hidden="true">·</span>
                  <span className="shrink-0 font-mono-num">{fmtTime(track.durationMs)}</span>
                </>
              )}
            </div>
          </div>
        </button>

        <div className="flex items-center gap-0.5 shrink-0">
          <button
            type="button"
            title="Phát ngay"
            aria-label={`Phát ${track.title}`}
            disabled={isBusy}
            onClick={() => void handlePlay(track, contextList)}
            className="w-7 h-8 rounded-lg bg-white/[0.06] hover:bg-[#FF7A18]/20 text-white hover:text-[#FF7A18] flex items-center justify-center transition-colors cursor-pointer disabled:opacity-50"
          >
            {isBusy ? (
              <Loader2 size={14} className="animate-spin text-[#FF7A18]" />
            ) : (
              <Play size={14} fill="currentColor" />
            )}
          </button>

          <button
            type="button"
            title="Thêm vào hàng đợi"
            aria-label={`Thêm ${track.title} vào hàng đợi`}
            disabled={isBusy}
            onClick={() => void handleEnqueue(track)}
            className={`w-7 h-8 rounded-lg flex items-center justify-center transition-colors cursor-pointer disabled:opacity-50 ${
              isQueued
                ? 'bg-[#FF7A18]/15 text-[#FF7A18]'
                : 'bg-white/[0.05] hover:bg-white/[0.12] text-[#B0B6C0] hover:text-white'
            }`}
          >
            {isQueued ? <Check size={14} /> : <ListPlus size={14} />}
          </button>

          <button
            type="button"
            title={isDone ? 'Đã tải về máy' : 'Tải về máy'}
            aria-label={`Tải ${track.title} về máy`}
            disabled={isDl}
            onClick={() => void handleDownload(track)}
            className={`w-7 h-8 rounded-lg flex items-center justify-center transition-colors cursor-pointer disabled:opacity-60 ${
              isDone
                ? 'bg-[#4CD964]/15 text-[#4CD964]'
                : 'bg-white/[0.05] hover:bg-white/[0.12] text-[#B0B6C0] hover:text-white'
            }`}
          >
            {isDl ? (
              <Loader2 size={14} className="animate-spin text-[#FF7A18]" />
            ) : isDone ? (
              <Check size={14} />
            ) : (
              <Download size={14} />
            )}
          </button>
        </div>
      </div>
    );
  };

  const inSearchMode = Boolean(lastSearched);

  return (
    <div className="flex-1 min-h-0 flex flex-col">
      {/* Search + Source controls + Recent History (auto-hides on scroll down) */}
      <div
        className={`px-4 flex flex-col gap-2 shrink-0 overflow-hidden transition-all duration-200 ${
          topChromeCollapsed && !searching && !loadingExplore && !loadingPlaylist
            ? 'max-h-0 pt-0 pb-0 opacity-0 pointer-events-none'
            : 'max-h-72 pt-1 pb-2 opacity-100'
        }`}
      >
        <form onSubmit={handleSubmit} className="flex items-center gap-2">
          <div className="relative flex-1 min-w-0 flex items-center">
            <Search size={16} className="absolute left-3.5 text-[#8B93A1] pointer-events-none" />
            <input
              type="search"
              value={query}
              onChange={(e) => {
                const v = e.target.value;
                setQuery(v);
                if (!v.trim() && lastSearched) {
                  exitToExplore();
                }
              }}
              placeholder="Tìm trên YouTube Music, Zing MP3, NhacCuaTui..."
              className="w-full pl-10 pr-9 py-2.5 rounded-2xl bg-white/[0.05] border border-white/[0.09] focus:border-[#FF7A18] focus:outline-none text-sm text-white placeholder-[#8B93A1]"
            />
            {query && (
              <button
                type="button"
                aria-label="Xoá từ khoá"
                onClick={() => {
                  setQuery('');
                  if (lastSearched) exitToExplore();
                }}
                className="absolute right-2.5 p-1 text-[#8B93A1] hover:text-white cursor-pointer"
              >
                <X size={15} />
              </button>
            )}
          </div>
          <GradBtn
            onClick={() => void runSearch(query, source)}
            disabled={searching || !query.trim()}
            className="min-h-[42px] px-4"
          >
            {searching ? <Loader2 size={16} className="animate-spin" /> : <Search size={15} />}
            <span>Tìm</span>
          </GradBtn>
        </form>

        {/* In-App Source Tabs (Explore Suggested Playlists & Charts or Filter Search) */}
        <div className="flex items-center gap-1.5 overflow-x-auto no-scrollbar">
          {SOURCE_OPTIONS.map((opt) => {
            const active = source === opt.id;
            return (
              <button
                key={opt.id}
                type="button"
                onClick={() => handleSourceChange(opt.id)}
                className={`px-3 py-1.5 rounded-xl text-xs font-medium whitespace-nowrap shrink-0 border transition-colors cursor-pointer ${
                  active
                    ? 'bg-[#FF7A18] border-[#FF7A18] text-black font-semibold'
                    : 'bg-white/[0.04] border-white/[0.08] text-white/80 hover:text-white hover:bg-white/[0.09]'
                }`}
              >
                {opt.label}
              </button>
            );
          })}
          {inSearchMode && (
            <button
              type="button"
              onClick={exitToExplore}
              className="inline-flex items-center gap-1 px-2.5 py-1.5 rounded-xl text-xs font-medium whitespace-nowrap shrink-0 border border-white/10 bg-white/[0.05] text-[#FF7A18] hover:bg-[#FF7A18]/15 cursor-pointer"
            >
              <Flame size={12} />
              <span>BXH & Gợi ý</span>
            </button>
          )}
        </div>

        {/* Recent Search History Row */}
        <div className="flex items-center gap-1.5 overflow-x-auto no-scrollbar min-h-[28px]">
          <History size={13} className="text-[#8B93A1] shrink-0" />
          {searchHistory.length > 0 ? (
            <>
              {searchHistory.map((item) => (
                <button
                  key={item}
                  type="button"
                  onClick={() => {
                    setQuery(item);
                    void runSearch(item, source);
                  }}
                  className="px-2.5 py-1 rounded-lg bg-white/[0.04] hover:bg-white/[0.1] border border-white/[0.06] text-[11px] text-[#B0B6C0] hover:text-white whitespace-nowrap shrink-0 cursor-pointer transition-colors"
                >
                  {item}
                </button>
              ))}
              <button
                type="button"
                onClick={clearHistory}
                className="px-2 py-1 rounded-lg text-[11px] text-[#8B93A1] hover:text-[#FF6B81] whitespace-nowrap shrink-0 cursor-pointer"
                title="Xoá lịch sử tìm kiếm"
              >
                Xoá
              </button>
            </>
          ) : (
            <span className="text-[11px] text-[#8B93A1]/75 whitespace-nowrap">
              Lịch sử tìm kiếm gần nhất sẽ hiển thị tại đây
            </span>
          )}
        </div>

        {statusMsg && (
          <p className="text-xs text-[#4CD964] flex items-center gap-1.5">
            <Check size={14} className="shrink-0" />
            <span className="truncate">{statusMsg}</span>
          </p>
        )}

        {errorMsg && (
          <p className="text-xs text-[#FF6B81] flex items-center gap-1.5">
            <AlertCircle size={14} className="shrink-0" />
            <span>{errorMsg}</span>
          </p>
        )}
      </div>

      {/* Main Content Area: Search Results / Opened Playlist / Suggested Playlists & Charts */}
      <div
        onScroll={(e) => handleListScroll(e.currentTarget)}
        className="flex-1 min-h-0 overflow-y-auto px-2 pb-6"
      >
        {searching ? (
          <div className="flex flex-col items-center justify-center gap-3 py-16 text-[#8B93A1]">
            <Loader2 size={28} className="animate-spin text-[#FF7A18]" />
            <p className="text-sm">Đang tìm kiếm trên các nguồn nhạc...</p>
          </div>
        ) : inSearchMode ? (
          results.length === 0 ? (
            <div className="flex flex-col items-center justify-center gap-3 py-14 px-4 text-center">
              <div className="w-12 h-12 rounded-2xl bg-white/[0.04] border border-white/[0.08] flex items-center justify-center text-[#FF7A18]">
                <Globe size={22} />
              </div>
              <p className="text-sm font-semibold text-white">
                {`Không có kết quả cho "${lastSearched}"`}
              </p>
              <button
                type="button"
                onClick={exitToExplore}
                className="px-4 py-2 rounded-xl bg-white/[0.06] hover:bg-white/[0.12] text-xs font-medium text-[#FF7A18] cursor-pointer"
              >
                Xem BXH & Danh sách phát gợi ý
              </button>
            </div>
          ) : (
            <div className="flex flex-col gap-1">
              {results.map((track) => renderTrackRow(track, results))}
            </div>
          )
        ) : openedPlaylist ? (
          <div className="flex flex-col gap-2">
            <div className="flex items-center gap-2.5 px-2 py-2 rounded-2xl bg-white/[0.04] border border-white/[0.07]">
              <button
                type="button"
                onClick={() => {
                  setOpenedPlaylist(null);
                  setPlaylistTracks([]);
                  setErrorMsg('');
                }}
                aria-label="Quay lại danh sách gợi ý"
                className="w-9 h-9 rounded-xl bg-white/[0.06] hover:bg-white/[0.12] flex items-center justify-center text-white shrink-0 cursor-pointer"
              >
                <ArrowLeft size={16} />
              </button>
              <OnlineThumb
                url={openedPlaylist.artworkUrl}
                title={openedPlaylist.title}
                className="w-11 h-11 rounded-xl"
              />
              <div className="min-w-0 flex-1">
                <p className="text-sm font-semibold text-white truncate">
                  {openedPlaylist.title}
                </p>
                <p className="text-[11px] text-[#8B93A1] truncate">
                  <span className={sourceAccentClass(openedPlaylist.source)}>
                    {sourceLabel(openedPlaylist.source)}
                  </span>
                  {openedPlaylist.subtitle ? ` · ${openedPlaylist.subtitle}` : ''}
                </p>
              </div>
              {playlistTracks.length > 0 && (
                <button
                  type="button"
                  onClick={() => void handlePlay(playlistTracks[0], playlistTracks)}
                  className="inline-flex items-center gap-1 px-3 py-1.5 rounded-xl bg-[#FF7A18] text-black text-xs font-semibold shrink-0 cursor-pointer"
                >
                  <Play size={13} fill="currentColor" />
                  <span>Phát</span>
                </button>
              )}
            </div>

            {loadingPlaylist ? (
              <div className="flex flex-col items-center justify-center gap-3 py-14 text-[#8B93A1]">
                <Loader2 size={26} className="animate-spin text-[#FF7A18]" />
                <p className="text-xs">Đang tải danh sách bài hát...</p>
              </div>
            ) : playlistTracks.length === 0 ? (
              <p className="text-xs text-[#8B93A1] text-center py-10">
                Danh sách phát này hiện chưa có bài hát phát được.
              </p>
            ) : (
              <div className="flex flex-col gap-1">
                {playlistTracks.map((track, idx) =>
                  renderTrackRow(track, playlistTracks, idx + 1)
                )}
              </div>
            )}
          </div>
        ) : loadingExplore &&
          exploreData.playlists.length === 0 &&
          exploreData.charts.length === 0 ? (
          <div className="flex flex-col items-center justify-center gap-3 py-16 text-[#8B93A1]">
            <Loader2 size={28} className="animate-spin text-[#FF7A18]" />
            <p className="text-sm">
              Đang tải danh sách phát gợi ý & bảng xếp hạng...
            </p>
          </div>
        ) : exploreData.playlists.length === 0 && exploreData.charts.length === 0 ? (
          <div className="flex flex-col items-center justify-center gap-3 py-14 px-4 text-center">
            <div className="w-12 h-12 rounded-2xl bg-white/[0.04] border border-white/[0.08] flex items-center justify-center text-[#FF7A18]">
              <Disc3 size={22} />
            </div>
            <p className="text-sm font-semibold text-white">
              Chưa tải được bảng xếp hạng lúc này
            </p>
            <button
              type="button"
              onClick={() => void loadExplore(source, true)}
              className="px-4 py-2 rounded-xl bg-white/[0.07] hover:bg-white/[0.12] text-xs font-medium text-[#FF7A18] cursor-pointer"
            >
              Thử tải lại
            </button>
          </div>
        ) : (
          <div className="flex flex-col gap-4 pt-1">
            {exploreData.playlists.length > 0 && (
              <section className="flex flex-col gap-2">
                <div className="flex items-center justify-between px-2">
                  <div className="flex items-center gap-1.5 text-xs font-semibold uppercase tracking-wider text-white/90">
                    <ListMusic size={14} className="text-[#FF7A18]" />
                    <span>Danh sách phát gợi ý</span>
                  </div>
                  {loadingExplore && (
                    <Loader2 size={14} className="animate-spin text-[#FF7A18]" />
                  )}
                </div>
                <div className="flex items-stretch gap-2.5 overflow-x-auto no-scrollbar px-2 pb-1">
                  {exploreData.playlists.map((pl) => (
                    <button
                      key={pl.id}
                      type="button"
                      onClick={() => void handleOpenPlaylist(pl)}
                      className="w-32 shrink-0 flex flex-col gap-1.5 text-left group cursor-pointer"
                    >
                      <div className="relative w-32 h-32 rounded-2xl overflow-hidden bg-white/[0.05] border border-white/[0.08] group-hover:border-[#FF7A18]/60 transition-colors">
                        {pl.artworkUrl ? (
                          <img
                            src={pl.artworkUrl}
                            alt={pl.title}
                            loading="lazy"
                            referrerPolicy="no-referrer"
                            className="w-full h-full object-cover group-hover:scale-105 transition-transform duration-300"
                          />
                        ) : (
                          <div className="w-full h-full flex items-center justify-center text-[#8B93A1]">
                            <ListMusic size={26} />
                          </div>
                        )}
                        <span
                          className={`absolute bottom-1.5 left-1.5 px-1.5 py-0.5 rounded-md text-[10px] font-semibold bg-black/75 backdrop-blur-sm ${sourceAccentClass(
                            pl.source
                          )}`}
                        >
                          {sourceLabel(pl.source)}
                        </span>
                      </div>
                      <p className="text-xs font-semibold text-white line-clamp-2 leading-snug">
                        {pl.title}
                      </p>
                      {pl.subtitle && (
                        <p className="text-[11px] text-[#8B93A1] truncate -mt-0.5">
                          {pl.subtitle}
                        </p>
                      )}
                    </button>
                  ))}
                </div>
              </section>
            )}

            {exploreData.charts.length > 0 && (
              <section className="flex flex-col gap-1.5">
                <div className="flex items-center justify-between px-2">
                  <div className="flex items-center gap-1.5 text-xs font-semibold uppercase tracking-wider text-white/90">
                    <Flame size={14} className="text-[#FF7A18]" />
                    <span>Bảng xếp hạng</span>
                  </div>
                  <button
                    type="button"
                    onClick={() =>
                      void handlePlay(exploreData.charts[0], exploreData.charts)
                    }
                    className="inline-flex items-center gap-1 px-2.5 py-1 rounded-lg bg-white/[0.06] hover:bg-[#FF7A18]/20 text-[11px] font-semibold text-[#FF7A18] cursor-pointer"
                  >
                    <Play size={11} fill="currentColor" />
                    <span>Phát tất cả</span>
                  </button>
                </div>
                <div className="flex flex-col gap-1">
                  {exploreData.charts.map((track, idx) =>
                    renderTrackRow(track, exploreData.charts, idx + 1)
                  )}
                </div>
              </section>
            )}
          </div>
        )}
      </div>
    </div>
  );
};
