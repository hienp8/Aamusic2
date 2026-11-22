import React, { useCallback, useEffect, useState } from 'react';
import {
  AlertCircle,
  Check,
  Download,
  Globe,
  ListPlus,
  Loader2,
  Music2,
  Play,
  Search,
  X,
} from 'lucide-react';
import { useMusic } from '../context/MusicContext';
import { fmtTime } from '../lib/lrc';
import { searchOnlineTracks } from '../lib/onlineMusic';
import type { DownloadQuality, OnlineSource, OnlineTrack } from '../types';
import { GradBtn, PlayingBars } from './UiPrimitives';

type SourceFilter = OnlineSource | 'all';

const QUALITY_OPTIONS: Array<{ id: DownloadQuality; label: string }> = [
  { id: '320', label: '320kbps' },
  { id: '128', label: '128kbps' },
  { id: 'best', label: 'Cao nhất (M4A/MP3)' },
];

const SOURCE_OPTIONS: Array<{ id: SourceFilter; label: string }> = [
  { id: 'all', label: 'Tất cả' },
  { id: 'ytmusic', label: 'YouTube Music' },
  { id: 'zingmp3', label: 'Zing MP3' },
  { id: 'nhaccuatui', label: 'NhacCuaTui' },
];

const QUICK_TOPICS = ['V-Pop Hot', 'Sơn Tùng M-TP', 'Lofi Chill', 'Bolero', 'Nhạc Trẻ Remix'];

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

const OnlineThumb: React.FC<{ url: string; title: string; playing: boolean }> = ({
  url,
  title,
  playing,
}) => {
  const [failed, setFailed] = useState(false);

  useEffect(() => {
    setFailed(false);
  }, [url]);

  return (
    <div className="relative w-12 h-12 rounded-xl bg-gradient-to-br from-[#1E2536] to-[#111520] border border-white/[0.08] overflow-hidden flex items-center justify-center shrink-0">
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
    settings,
    updateSettings,
    downloadingIds,
    downloadedIds,
    playOnlineTrack,
    enqueueOnlineTrack,
    downloadOnlineTrack,
  } = useMusic();

  const [source, setSource] = useState<SourceFilter>('all');
  const [query, setQuery] = useState('');
  const [lastSearched, setLastSearched] = useState('');
  const [results, setResults] = useState<OnlineTrack[]>([]);
  const [searching, setSearching] = useState(false);
  const [errorMsg, setErrorMsg] = useState('');
  const [actionBusyId, setActionBusyId] = useState<string | null>(null);
  const [queuedMap, setQueuedMap] = useState<Record<string, boolean>>({});
  const [statusMsg, setStatusMsg] = useState('');

  const runSearch = useCallback(
    async (qText: string, src: SourceFilter) => {
      const q = qText.trim();
      if (!q) {
        setResults([]);
        setErrorMsg('');
        setLastSearched('');
        return;
      }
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
    []
  );

  const handleSubmit = (e: React.FormEvent) => {
    e.preventDefault();
    void runSearch(query, source);
  };

  const handleSourceChange = (nextSrc: SourceFilter) => {
    setSource(nextSrc);
    if (query.trim()) {
      void runSearch(query, nextSrc);
    }
  };

  const handlePlay = async (track: OnlineTrack) => {
    setActionBusyId(track.id);
    setErrorMsg('');
    try {
      await playOnlineTrack(track, results);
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

  return (
    <div className="flex-1 min-h-0 flex flex-col">
      {/* Search + Source controls */}
      <div className="px-4 pt-1 pb-2 flex flex-col gap-2.5 shrink-0">
        <form onSubmit={handleSubmit} className="flex items-center gap-2">
          <div className="relative flex-1 min-w-0 flex items-center">
            <Search size={16} className="absolute left-3.5 text-[#8B93A1] pointer-events-none" />
            <input
              type="search"
              value={query}
              onChange={(e) => setQuery(e.target.value)}
              placeholder="Tìm trên YouTube Music, Zing MP3, NhacCuaTui..."
              className="w-full pl-10 pr-9 py-2.5 rounded-2xl bg-white/[0.05] border border-white/[0.09] focus:border-[#FF7A18] focus:outline-none text-sm text-white placeholder-[#8B93A1]"
            />
            {query && (
              <button
                type="button"
                aria-label="Xoá từ khoá"
                onClick={() => setQuery('')}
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

        {/* Source Segmented Filter */}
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
        </div>

        {/* Audio Download Quality Selector (audio-only) */}
        <div className="flex items-center gap-1.5 overflow-x-auto no-scrollbar">
          <span className="text-[11px] text-[#8B93A1] whitespace-nowrap shrink-0 mr-0.5">
            Chất lượng nhạc tải:
          </span>
          {QUALITY_OPTIONS.map((qOpt) => {
            const active = (settings.dlQuality || '320') === qOpt.id;
            return (
              <button
                key={qOpt.id}
                type="button"
                onClick={() => updateSettings({ dlQuality: qOpt.id })}
                className={`px-2.5 py-1 rounded-lg text-[11px] font-semibold whitespace-nowrap shrink-0 border transition-colors cursor-pointer ${
                  active
                    ? 'bg-[#FF7A18]/20 border-[#FF7A18]/50 text-[#FF7A18]'
                    : 'bg-white/[0.04] border-white/[0.08] text-[#B0B6C0] hover:text-white'
                }`}
              >
                {qOpt.label}
              </button>
            );
          })}
        </div>

        {/* Quick Topic Shortcuts */}
        <div className="flex items-center gap-1.5 overflow-x-auto no-scrollbar">
          {QUICK_TOPICS.map((topic) => (
            <button
              key={topic}
              type="button"
              onClick={() => {
                setQuery(topic);
                void runSearch(topic, source);
              }}
              className="px-2.5 py-1 rounded-lg bg-white/[0.04] hover:bg-white/[0.1] border border-white/[0.06] text-[11px] text-[#B0B6C0] hover:text-white whitespace-nowrap shrink-0 cursor-pointer transition-colors"
            >
              {topic}
            </button>
          ))}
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

      {/* Results Area */}
      <div className="flex-1 min-h-0 overflow-y-auto px-3 pb-40">
        {searching ? (
          <div className="flex flex-col items-center justify-center gap-3 py-16 text-[#8B93A1]">
            <Loader2 size={28} className="animate-spin text-[#FF7A18]" />
            <p className="text-sm">Đang tìm kiếm trên các nguồn nhạc...</p>
          </div>
        ) : results.length === 0 ? (
          <div className="flex flex-col items-center justify-center gap-3 py-14 px-4 text-center">
            <div className="w-12 h-12 rounded-2xl bg-white/[0.04] border border-white/[0.08] flex items-center justify-center text-[#FF7A18]">
              <Globe size={22} />
            </div>
            <p className="text-sm font-semibold text-white">
              {lastSearched ? `Không có kết quả cho "${lastSearched}"` : 'Nghe & Tải nhạc Online'}
            </p>
            <p className="text-xs text-[#8B93A1] max-w-md leading-relaxed">
              Tìm bài hát từ YouTube Music, Zing MP3 hoặc NhacCuaTui để nghe trực tuyến kèm lời đồng bộ và tải về máy vào thư viện Amusic.
            </p>
          </div>
        ) : (
          <div className="flex flex-col gap-1">
            {results.map((track) => {
              const playing = current?.id === track.id && isPlaying;
              const isBusy = actionBusyId === track.id;
              const isDl = Boolean(downloadingIds[track.id]);
              const isDone = Boolean(downloadedIds[track.id]);
              const isQueued = Boolean(queuedMap[track.id]);

              return (
                <div
                  key={track.id}
                  className={`flex items-center gap-3 px-3 py-2 rounded-xl transition-colors ${
                    current?.id === track.id ? 'bg-[#FF7A18]/10' : 'hover:bg-white/[0.04]'
                  }`}
                >
                  <button
                    type="button"
                    onClick={() => void handlePlay(track)}
                    className="flex-1 min-w-0 flex items-center gap-3 text-left cursor-pointer"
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

                  <div className="flex items-center gap-1 shrink-0">
                    <button
                      type="button"
                      title="Phát ngay"
                      aria-label={`Phát ${track.title}`}
                      disabled={isBusy}
                      onClick={() => void handlePlay(track)}
                      className="w-10 h-10 rounded-xl bg-white/[0.06] hover:bg-[#FF7A18]/20 text-white hover:text-[#FF7A18] flex items-center justify-center transition-colors cursor-pointer disabled:opacity-50"
                    >
                      {isBusy ? (
                        <Loader2 size={16} className="animate-spin text-[#FF7A18]" />
                      ) : (
                        <Play size={16} fill="currentColor" />
                      )}
                    </button>

                    <button
                      type="button"
                      title="Thêm vào hàng đợi"
                      aria-label={`Thêm ${track.title} vào hàng đợi`}
                      disabled={isBusy}
                      onClick={() => void handleEnqueue(track)}
                      className={`w-10 h-10 rounded-xl flex items-center justify-center transition-colors cursor-pointer disabled:opacity-50 ${
                        isQueued
                          ? 'bg-[#FF7A18]/15 text-[#FF7A18]'
                          : 'bg-white/[0.05] hover:bg-white/[0.12] text-[#B0B6C0] hover:text-white'
                      }`}
                    >
                      {isQueued ? <Check size={16} /> : <ListPlus size={16} />}
                    </button>

                    <button
                      type="button"
                      title={isDone ? 'Đã tải về máy' : 'Tải về máy'}
                      aria-label={`Tải ${track.title} về máy`}
                      disabled={isDl}
                      onClick={() => void handleDownload(track)}
                      className={`w-10 h-10 rounded-xl flex items-center justify-center transition-colors cursor-pointer disabled:opacity-60 ${
                        isDone
                          ? 'bg-[#4CD964]/15 text-[#4CD964]'
                          : 'bg-white/[0.05] hover:bg-white/[0.12] text-[#B0B6C0] hover:text-white'
                      }`}
                    >
                      {isDl ? (
                        <Loader2 size={16} className="animate-spin text-[#FF7A18]" />
                      ) : isDone ? (
                        <Check size={16} />
                      ) : (
                        <Download size={16} />
                      )}
                    </button>
                  </div>
                </div>
              );
            })}
          </div>
        )}
      </div>
    </div>
  );
};
