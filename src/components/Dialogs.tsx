import React, { useState } from 'react';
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
    <div className="fixed inset-0 z-50 bg-black/70 flex items-center justify-center p-4">
      <div className="w-full max-w-md rounded-3xl bg-[#151922] border border-white/15 p-5 flex flex-col gap-3 max-h-[85vh]">
        <h3 className="text-lg font-bold text-white">Thêm vào playlist</h3>
        <div className="flex-1 overflow-y-auto flex flex-col gap-2">
          {Object.entries(lists.playlists).map(([n, ids]) => (
            <SoftBtn
              key={n}
              className="w-full text-left"
              onClick={() => {
                addToPlaylist(n, pickForPlaylist);
                setPickForPlaylist(null);
              }}
            >
              {n} ({ids.length})
            </SoftBtn>
          ))}
          <input
            type="text"
            value={name}
            onChange={(e) => setName(e.target.value)}
            placeholder="Hoặc tạo playlist mới"
            className="w-full rounded-xl bg-[#0B0D12] border border-white/15 px-3.5 py-2.5 text-sm text-white focus:border-[#FF7A18] focus:outline-none mt-1"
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
            Tạo và thêm bài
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
    <div className="fixed inset-0 z-50 bg-black/70 flex items-center justify-center p-4">
      <div className="w-full max-w-sm rounded-3xl bg-[#151922] border border-white/15 p-5 flex flex-col gap-3">
        <h3 className="text-lg font-bold text-white">Playlist mới</h3>
        <input
          type="text"
          value={name}
          onChange={(e) => setName(e.target.value)}
          placeholder="Tên playlist"
          autoFocus
          className="w-full rounded-xl bg-[#0B0D12] border border-white/15 px-3.5 py-2.5 text-sm text-white focus:border-[#FF7A18] focus:outline-none"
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
            Tạo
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
    <div className="fixed inset-0 z-50 bg-black/70 flex items-center justify-center p-4">
      <div className="w-full max-w-md rounded-3xl bg-[#151922] border border-white/15 p-5 flex flex-col gap-2.5">
        <h3 className="text-lg font-bold text-white">Xóa file khỏi máy?</h3>
        <p className="text-sm font-semibold text-white">{getTitle(confirmDeleteSong)}</p>
        <p className="text-[11px] text-[#8B93A1] break-all">{confirmDeleteSong.path}</p>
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
            className="px-5 py-2.5 rounded-3xl bg-[#FF3D81] text-white font-semibold text-sm cursor-pointer"
          >
            Xóa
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
    <div className="fixed inset-0 z-50 bg-black flex flex-col items-center p-5">
      <div className="w-full max-w-2xl h-full flex flex-col items-center">
        <h2 className="text-xl font-bold text-white truncate max-w-full">
          {current ? getTitle(current) : 'AA Music'}
        </h2>
        <p className="text-[13px] text-[#8B93A1]">
          {current ? getArtist(current) : ''}
        </p>

        <div className="flex items-center gap-2 mt-2">
          <Pill text="Lời bài hát" selected={!showImage} onClick={() => setShowImage(false)} />
          <Pill text="Hình Wyn" selected={showImage} onClick={() => setShowImage(true)} />
        </div>

        <div className="flex-1 min-h-0 w-full py-3 flex items-center justify-center">
          {showImage ? (
            capPreviewUrl ? (
              <img
                src={capPreviewUrl}
                alt="Wyn HUD"
                className="max-h-full max-w-full object-contain rounded-2xl"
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
            className="w-[52px] h-[52px] rounded-full bg-[#151922] border border-white/15 flex items-center justify-center cursor-pointer active:scale-90 transition-transform"
          >
            <IconSkip next={false} color="#FFFFFF" size={24} />
          </button>
          <PlayOrb playing={isPlaying} onClick={togglePlay} />
          <button
            type="button"
            aria-label="Bài tiếp"
            onClick={playNextTrack}
            className="w-[52px] h-[52px] rounded-full bg-[#151922] border border-white/15 flex items-center justify-center cursor-pointer active:scale-90 transition-transform"
          >
            <IconSkip next={true} color="#FFFFFF" size={24} />
          </button>
        </div>

        <div className="flex items-center gap-2.5 mt-2 shrink-0">
          <SoftBtn onClick={() => setLockLyricsOpen(false)}>Mở ứng dụng</SoftBtn>
          <SoftBtn onClick={() => setLockLyricsOpen(false)}>Đóng</SoftBtn>
        </div>
      </div>
    </div>
  );
};
