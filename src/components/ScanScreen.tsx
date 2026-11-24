import React, { useEffect, useState } from 'react';
import { Check, Globe, RefreshCw, ScanSearch, Square, X } from 'lucide-react';
import { useMusic } from '../context/MusicContext';
import { missingTagsOf, proposalSummary } from '../lib/lrc';
import { GradBtn, Pill, SoftBtn, useAutoHideOnScroll } from './UiPrimitives';

type ScanFilter = 'all' | 'title' | 'artist' | 'album' | 'cover' | 'lyric0' | 'lyric1';

export const ScanScreen: React.FC = () => {
  const {
    scanVisible,
    setScanVisible,
    scanStates,
    proposals,
    scanning,
    suggesting,
    applyingScan,
    scanProgress,
    scanTotal,
    scanMessage,
    startScan,
    suggestAll,
    stopScan,
    applyProposal,
    applyAllProposals,
    dismissProposal,
    songById,
    setEditingSong,
  } = useMusic();

  const [filter, setFilter] = useState<ScanFilter>('all');
  const { collapsed: chromeCollapsed, onScrollEl, reset: resetChrome } = useAutoHideOnScroll();

  useEffect(() => {
    if (!scanVisible) resetChrome();
  }, [scanVisible, filter, resetChrome]);

  if (!scanVisible) return null;

  const busy = scanning || suggesting || applyingScan;
  const bad = scanStates.filter((st) => st.ok && missingTagsOf(st).length > 0);
  const shown = scanStates.filter((st) => {
    if (!st.ok) return false;
    switch (filter) {
      case 'title':
        return !st.title.trim();
      case 'artist':
        return !st.artist.trim();
      case 'album':
        return !st.album.trim();
      case 'cover':
        return !st.hasCover;
      case 'lyric0':
        return st.lyricKind === 0;
      case 'lyric1':
        return st.lyricKind === 1;
      default:
        return missingTagsOf(st).length > 0;
    }
  });

  const frac = scanTotal > 0 ? Math.max(0, Math.min(100, (scanProgress / scanTotal) * 100)) : 0;

  return (
    <div className="fixed inset-0 z-40 bg-[#090B10]/95 backdrop-blur-xl flex flex-col">
      <div className="w-full max-w-5xl mx-auto h-full flex flex-col p-4 sm:p-5">
        <div
          className={`shrink-0 overflow-hidden transition-all duration-200 ${
            chromeCollapsed ? 'max-h-0 opacity-0 pointer-events-none' : 'max-h-[420px] opacity-100'
          }`}
        >
          <div className="flex items-center gap-3 pb-3 border-b border-white/[0.08]">
            <div className="w-10 h-10 rounded-xl bg-[#FF7A18]/15 border border-[#FF7A18]/30 flex items-center justify-center text-[#FF7A18] shrink-0">
              <ScanSearch size={20} />
            </div>
            <h2 className="text-xl sm:text-2xl font-bold text-white tracking-tight flex-1">
              Kiểm tra tag
            </h2>
            <SoftBtn onClick={() => setScanVisible(false)}>
              <X size={15} />
              <span>Đóng</span>
            </SoftBtn>
          </div>

          <div className="flex items-center gap-2 mt-3.5 overflow-x-auto no-scrollbar">
            <GradBtn onClick={() => void startScan()}>
              <RefreshCw size={15} className={scanning ? 'animate-spin' : ''} />
              <span>{scanning ? 'Đang quét...' : 'Quét thư viện'}</span>
            </GradBtn>
            <SoftBtn onClick={() => void suggestAll()}>
              <Globe size={15} />
              <span>Tìm đề xuất (internet)</span>
            </SoftBtn>
            {busy && (
              <SoftBtn onClick={stopScan}>
                <Square size={14} />
                <span>Dừng</span>
              </SoftBtn>
            )}
          </div>

          {busy && scanTotal > 0 && (
            <div className="mt-3 rounded-xl bg-white/[0.04] border border-white/[0.08] p-3">
              <div className="w-full h-1.5 rounded-full bg-white/[0.08] overflow-hidden">
                <div
                  className="h-full transition-all duration-200"
                  style={{
                    width: `${frac}%`,
                    background: 'linear-gradient(90deg, #FF7A18, #FF3D81)',
                  }}
                />
              </div>
              <p className="text-xs text-[#8B93A1] mt-1.5 font-mono-num">
                {scanProgress}/{scanTotal} bài
              </p>
            </div>
          )}

          {scanMessage && (
            <p className="text-[13px] text-[#FF7A18] mt-2.5">{scanMessage}</p>
          )}

          {scanStates.length > 0 && (
            <div className="flex items-center gap-2 mt-3 overflow-x-auto no-scrollbar">
              <Pill text={`Tất cả ${bad.length}`} selected={filter === 'all'} onClick={() => setFilter('all')} />
              <Pill
                text={`Thiếu tên ${scanStates.filter((s) => s.ok && !s.title.trim()).length}`}
                selected={filter === 'title'}
                onClick={() => setFilter(filter === 'title' ? 'all' : 'title')}
              />
              <Pill
                text={`Thiếu nghệ sĩ ${scanStates.filter((s) => s.ok && !s.artist.trim()).length}`}
                selected={filter === 'artist'}
                onClick={() => setFilter(filter === 'artist' ? 'all' : 'artist')}
              />
              <Pill
                text={`Thiếu album ${scanStates.filter((s) => s.ok && !s.album.trim()).length}`}
                selected={filter === 'album'}
                onClick={() => setFilter(filter === 'album' ? 'all' : 'album')}
              />
              <Pill
                text={`Thiếu bìa ${scanStates.filter((s) => s.ok && !s.hasCover).length}`}
                selected={filter === 'cover'}
                onClick={() => setFilter(filter === 'cover' ? 'all' : 'cover')}
              />
              <Pill
                text={`Chưa có lời ${scanStates.filter((s) => s.ok && s.lyricKind === 0).length}`}
                selected={filter === 'lyric0'}
                onClick={() => setFilter(filter === 'lyric0' ? 'all' : 'lyric0')}
              />
              <Pill
                text={`Có lời, chưa đồng bộ ${scanStates.filter((s) => s.ok && s.lyricKind === 1).length}`}
                selected={filter === 'lyric1'}
                onClick={() => setFilter(filter === 'lyric1' ? 'all' : 'lyric1')}
              />
            </div>
          )}
        </div>

        <div
          onScroll={(e) => onScrollEl(e.currentTarget)}
          className="flex-1 overflow-y-auto mt-2 flex flex-col gap-2.5 pb-10"
        >
          {proposals.length > 0 && (
            <>
              <div className="flex items-center justify-between py-1">
                <span className="font-bold text-white">{proposals.length} đề xuất</span>
                <GradBtn onClick={() => void applyAllProposals()}>
                  <Check size={15} />
                  <span>Áp dụng tất cả</span>
                </GradBtn>
              </div>
              {proposals.map((p) => (
                <div
                  key={`${p.songId}_${p.path}`}
                  className="rounded-2xl bg-[#121620]/85 border border-white/[0.08] p-3.5 flex flex-col gap-2"
                >
                  <button
                    type="button"
                    onClick={() => {
                      const s = songById(p.songId);
                      if (s) setEditingSong(s);
                    }}
                    className="text-left font-semibold text-white truncate cursor-pointer hover:text-[#FF7A18] transition-colors"
                  >
                    {p.label}
                  </button>
                  <p className="text-xs text-[#8B93A1]">{proposalSummary(p)}</p>
                  <div className="flex items-center gap-2 pt-0.5">
                    <GradBtn onClick={() => void applyProposal(p)} className="py-1.5 px-3.5 text-xs">
                      <Check size={14} />
                      <span>Áp dụng</span>
                    </GradBtn>
                    <SoftBtn onClick={() => dismissProposal(p)} className="py-1.5 px-3.5 text-xs">
                      <X size={14} />
                      <span>Bỏ qua</span>
                    </SoftBtn>
                  </div>
                </div>
              ))}
            </>
          )}

          {shown.length > 0 && (
            <>
              <h3 className="font-bold text-white pt-2">Danh sách ({shown.length} bài)</h3>
              {shown.slice(0, 300).map((st) => {
                const fileName = st.path.split('/').pop() || st.title || st.id;
                return (
                  <button
                    key={st.id}
                    type="button"
                    onClick={() => {
                      const s = songById(st.id);
                      if (s) setEditingSong(s);
                    }}
                    className="w-full text-left rounded-2xl bg-[#121620]/75 hover:bg-white/[0.06] border border-white/[0.07] p-3.5 cursor-pointer transition-colors"
                  >
                    <p className="text-sm font-medium text-white truncate">{fileName}</p>
                    <p className="text-xs text-[#FF3D81] mt-0.5">
                      Thiếu: {missingTagsOf(st).join(', ')}
                    </p>
                    <p className="text-[11px] text-[#8B93A1] mt-0.5">Chạm để sửa hoặc tìm thủ công</p>
                  </button>
                );
              })}
            </>
          )}
        </div>
      </div>
    </div>
  );
};
