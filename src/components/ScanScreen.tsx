import React, { useState } from 'react';
import { useMusic } from '../context/MusicContext';
import { missingTagsOf, proposalSummary } from '../lib/lrc';
import { GradBtn, Pill, SoftBtn } from './UiPrimitives';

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
    <div className="fixed inset-0 z-40 bg-[#0B0D12] flex flex-col">
      <div className="w-full max-w-5xl mx-auto h-full flex flex-col p-4">
        <div className="flex items-center gap-3 shrink-0">
          <h2 className="text-[26px] font-bold text-white flex-1">Kiểm tra tag</h2>
          <SoftBtn onClick={() => setScanVisible(false)}>✕ Đóng</SoftBtn>
        </div>

        <div className="flex items-center gap-2 mt-3 overflow-x-auto no-scrollbar shrink-0">
          <GradBtn onClick={() => void startScan()}>
            {scanning ? 'Đang quét...' : 'Quét thư viện'}
          </GradBtn>
          <SoftBtn onClick={() => void suggestAll()}>Tìm đề xuất (internet)</SoftBtn>
          {busy && <SoftBtn onClick={stopScan}>Dừng</SoftBtn>}
        </div>

        {busy && scanTotal > 0 && (
          <div className="mt-2.5 shrink-0">
            <div className="w-full h-1.5 rounded-full bg-[#1E2430] overflow-hidden">
              <div
                className="h-full"
                style={{
                  width: `${frac}%`,
                  background: 'linear-gradient(90deg, #FF7A18, #FF3D81)',
                }}
              />
            </div>
            <p className="text-xs text-[#8B93A1] mt-1 font-mono-num">
              {scanProgress}/{scanTotal}
            </p>
          </div>
        )}

        {scanMessage && (
          <p className="text-[13px] text-[#FF7A18] mt-2 shrink-0">{scanMessage}</p>
        )}

        {scanStates.length > 0 && (
          <div className="flex items-center gap-2 mt-2.5 overflow-x-auto no-scrollbar shrink-0">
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

        <div className="flex-1 overflow-y-auto mt-3 flex flex-col gap-2 pb-10">
          {proposals.length > 0 && (
            <>
              <div className="flex items-center justify-between py-1">
                <span className="font-bold text-white">{proposals.length} đề xuất</span>
                <GradBtn onClick={() => void applyAllProposals()}>Áp dụng tất cả</GradBtn>
              </div>
              {proposals.map((p) => (
                <div
                  key={`${p.songId}_${p.path}`}
                  className="rounded-[18px] bg-[#151922] p-3 flex flex-col gap-1.5"
                >
                  <button
                    type="button"
                    onClick={() => {
                      const s = songById(p.songId);
                      if (s) setEditingSong(s);
                    }}
                    className="text-left font-semibold text-white truncate cursor-pointer hover:text-[#FF7A18]"
                  >
                    {p.label}
                  </button>
                  <p className="text-xs text-[#8B93A1]">{proposalSummary(p)}</p>
                  <div className="flex items-center gap-2 pt-1">
                    <GradBtn onClick={() => void applyProposal(p)} className="py-2 px-4 text-xs">
                      Áp dụng
                    </GradBtn>
                    <SoftBtn onClick={() => dismissProposal(p)} className="py-2 px-4 text-xs">
                      Bỏ qua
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
                    className="w-full text-left rounded-[14px] bg-[#151922] hover:bg-[#1E2430] p-3 cursor-pointer transition-colors"
                  >
                    <p className="text-sm text-white truncate">{fileName}</p>
                    <p className="text-xs text-[#FF3D81]">
                      Thiếu: {missingTagsOf(st).join(', ')}
                    </p>
                    <p className="text-[11px] text-[#8B93A1]">Chạm để sửa hoặc tìm thủ công</p>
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
