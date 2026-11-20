import React, { useState } from 'react';
import { AlignLeft, ListMusic, ListPlus, Monitor, Plus, Trash2, X } from 'lucide-react';
import { useMusic } from '../context/MusicContext';
import { LyricsView } from './NowPlayingScreen';
import { EmptyHint, GradBtn, IconSkip, Pill, PlayOrb, SoftBtn } from './UiPrimitives';

export const PlaylistPickerModal: React.FC = () => {
  const {
    pickForPlaylist,
    setPickForPlaylist,
    lists,
    addToPlaylist,
    createPlaylist,
  } = useMusic();
  const [name, setName] = useState('');

  if (!pickForPlaylist) return null;

  return (
    <div className="fixed inset-0 z-50 bg-black/75 backdrop-blur-md flex items-center justify-center p-4">
      <div className="w-full max-w-md rounded-3xl bg-[#121620] border border-white/[0.12] shadow-2xl p-5 flex flex-col gap-3 max-h-[85vh]">
        <div className="flex items-center justify-between">
          <div className="flex items-center gap-2">
            <ListPlus size={18} className="text-[#FF7A18]" />
            <h3 className="text-lg font-bold text-white">Thêm vào playlist</h3>
          </div>
          <button
            type="button"
            aria-label="Đóng"
            onClick={() => setPickForPlaylist(null)}
            className="w-8 h-8 rounded-lg hover:bg-white/10 flex items-center justify-center text-[#8B93A1] hover:text-white cursor-pointer"
          >
            <X size={16} />
          </button>
        </div>

        <div className="flex-1 overflow-y-auto flex flex-col gap-2">
          {Object.entries(lists.playlists).map(([n, ids]) => (
            <button
              key={n}
              type="button"
              onClick={() => {
                addToPlaylist(n, pickForPlaylist);
                setPickForPlaylist(null);
              }}
              className="w-full flex items-center justify-between gap-2 px-3.5 py-2.5 rounded-xl bg-white/[0.05] hover:bg-white/[0.1] border border-white/[0.08] text-left cursor-pointer transition-colors"
            >
              <span className="text-sm font-medium text-white truncate">{n}</span>
              <span className="text-xs text-[#8B93A1] font-mono-num shrink-0">{ids.length} bài</span>
            </button>
          ))}
          <input
            type="text"
            value={name}
            onChange={(e) => setName(e.target.value)}
            placeholder="Hoặc tạo playlist mới"
            className="w-full rounded-xl bg-white/[0.04] border border-white/[0.1] px-3.5 py-2.5 text-sm text-white focus:border-[#FF7A18] focus:outline-none mt-1"
          />
          <GradBtn
            onClick={() => {
              if (name.trim()) {
                createPlaylist(name, pickForPlaylist);
                setName('');
                setPickForPlaylist(null);
              }
            }}
          >
            <Plus size={15} />
            <span>Tạo và thêm bài</span>
          </GradBtn>
        </div>
        <div className="flex justify-end">
          <SoftBtn onClick={() => setPickForPlaylist(null)}>Đóng</SoftBtn>
        </div>
      </div>
    </div>
  );
};

export const NewPlaylistDialog: React.FC = () => {
  const { creatingPlaylist, setCreatingPlaylist, createPlaylist } = useMusic();
  const [name, setName] = useState('');

  if (!creatingPlaylist) return null;

  return (
    <div className="fixed inset-0 z-50 bg-black/75 backdrop-blur-md flex items-center justify-center p-4">
      <div className="w-full max-w-sm rounded-3xl bg-[#121620] border border-white/[0.12] shadow-2xl p-5 flex flex-col gap-3">
        <div className="flex items-center gap-2">
          <ListMusic size={18} className="text-[#FF7A18]" />
          <h3 className="text-lg font-bold text-white">Playlist mới</h3>
        </div>
        <input
          type="text"
          value={name}
          onChange={(e) => setName(e.target.value)}
          placeholder="Tên playlist"
          autoFocus
          className="w-full rounded-xl bg-white/[0.04] border border-white/[0.1] px-3.5 py-2.5 text-sm text-white focus:border-[#FF7A18] focus:outline-none"
        />
        <div className="flex justify-end gap-2 pt-1">
          <SoftBtn
            onClick={() => {
              setName('');
              setCreatingPlaylist(false);
            }}
          >
            Hủy
          </SoftBtn>
          <GradBtn
            onClick={() => {
              createPlaylist(name);
              setName('');
              setCreatingPlaylist(false);
            }}
          >
            <Plus size={15} />
            <span>Tạo</span>
          </GradBtn>
        </div>
      </div>
    </div>
  );
};

export const DeleteConfirmDialog: React.FC = () => {
  const { confirmDeleteSong, setConfirmDeleteSong, getTitle, deleteSongFromDevice } = useMusic();
  const [msg, setMsg] = useState('');

  if (!confirmDeleteSong) return null;

  return (
    <div className="fixed inset-0 z-50 bg-black/75 backdrop-blur-md flex items-center justify-center p-4">
      <div className="w-full max-w-md rounded-3xl bg-[#121620] border border-white/[0.12] shadow-2xl p-5 flex flex-col gap-2.5">
        <div className="flex items-center gap-2">
          <Trash2 size={18} className="text-[#FF3D81]" />
          <h3 className="text-lg font-bold text-white">Xóa file khỏi máy?</h3>
        </div>
        <p className="text-sm font-semibold text-white">{getTitle(confirmDeleteSong)}</p>
        <p className="text-[11px] text-[#8B93A1] break-all font-mono-num">{confirmDeleteSong.path}</p>
        <p className="text-[13px] text-[#FF3D81]">
          File sẽ bị xóa vĩnh viễn khỏi thư viện và không thể khôi phục.
        </p>
        {msg && <p className="text-xs text-[#FF7A18]">{msg}</p>}
        <div className="flex justify-end gap-2 pt-2">
          <SoftBtn
            onClick={() => {
              setMsg('');
              setConfirmDeleteSong(null);
            }}
          >
            Hủy
          </SoftBtn>
          <button
            type="button"
            onClick={async () => {
              const err = await deleteSongFromDevice(confirmDeleteSong);
              if (!err) {
                setMsg('');
                setConfirmDeleteSong(null);
              } else {
                setMsg(err);
              }
            }}
            className="inline-flex items-center gap-1.5 px-5 py-2 rounded-xl bg-[#FF3D81] hover:brightness-110 text-white font-semibold text-sm cursor-pointer transition-all"
          >
            <Trash2 size={15} />
            <span>Xóa</span>
          </button>
        </div>
      </div>
    </div>
  );
};

export const LockLyricsModal: React.FC = () => {
  const {
    lockLyricsOpen,
    setLockLyricsOpen,
    current,
    getTitle,
    getArtist,
    isPlaying,
    togglePlay,
    playNextTrack,
    playPrevTrack,
    capPreviewUrl,
  } = useMusic();

  const [showImage, setShowImage] = useState(false);

  if (!lockLyricsOpen) return null;

  return (
    <div className="fixed inset-0 z-50 bg-[#050609]/98 backdrop-blur-2xl flex flex-col items-center p-5">
      <div className="w-full max-w-2xl h-full flex flex-col items-center">
        <div className="w-full flex items-center justify-between gap-3">
          <div className="min-w-0 flex-1 text-center sm:text-left">
            <h2 className="text-xl font-bold text-white truncate">
              {current ? getTitle(current) : 'AA Music'}
            </h2>
            <p className="text-[13px] text-[#8B93A1] truncate">
              {current ? getArtist(current) : ''}
            </p>
          </div>
          <button
            type="button"
            aria-label="Đóng HUD"
            onClick={() => setLockLyricsOpen(false)}
            className="w-10 h-10 rounded-xl bg-white/[0.06] hover:bg-white/[0.12] border border-white/[0.08] flex items-center justify-center text-white cursor-pointer shrink-0"
          >
            <X size={18} />
          </button>
        </div>

        <div className="flex items-center gap-2 mt-3">
          <Pill
            text="Lời bài hát"
            icon={<AlignLeft size={14} />}
            selected={!showImage}
            onClick={() => setShowImage(false)}
          />
          <Pill
            text="Hình Wyn"
            icon={<Monitor size={14} />}
            selected={showImage}
            onClick={() => setShowImage(true)}
          />
        </div>

        <div className="flex-1 min-h-0 w-full py-3 flex items-center justify-center">
          {showImage ? (
            capPreviewUrl ? (
              <img
                src={capPreviewUrl}
                alt="Wyn HUD"
                className="max-h-full max-w-full object-contain rounded-2xl border border-white/10"
              />
            ) : (
              <EmptyHint text='Chưa có hình. Bật mục Hình Wyn trong Cài đặt và bấm "Thử chụp".' />
            )
          ) : (
            <LyricsView />
          )}
        </div>

        <div className="w-full flex items-center justify-evenly py-2 shrink-0">
          <button
            type="button"
            aria-label="Bài trước"
            onClick={playPrevTrack}
            className="w-[52px] h-[52px] rounded-full bg-white/[0.06] hover:bg-white/[0.12] border border-white/[0.12] flex items-center justify-center cursor-pointer active:scale-90 transition-all"
          >
            <IconSkip next={false} color="#FFFFFF" size={24} />
          </button>
          <PlayOrb playing={isPlaying} onClick={togglePlay} />
          <button
            type="button"
            aria-label="Bài tiếp"
            onClick={playNextTrack}
            className="w-[52px] h-[52px] rounded-full bg-white/[0.06] hover:bg-white/[0.12] border border-white/[0.12] flex items-center justify-center cursor-pointer active:scale-90 transition-all"
          >
            <IconSkip next={true} color="#FFFFFF" size={24} />
          </button>
        </div>
      </div>
    </div>
  );
};
