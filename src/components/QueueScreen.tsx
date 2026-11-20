import React from 'react';
import { useMusic } from '../context/MusicContext';
import { Art, EmptyHint, ScreenHeader, SoftBtn } from './UiPrimitives';

export const QueueScreen: React.FC = () => {
  const {
    queue,
    queueOrder,
    currentQueueIndex,
    shuffle,
    setScreen,
    getTitle,
    getArtist,
    clearQueue,
    jumpToQueue,
    moveInQueue,
    removeFromQueue,
  } = useMusic();

  return (
    <div className="w-full h-full flex flex-col max-w-5xl mx-auto">
      <ScreenHeader
        title={`Hàng đợi (${queue.length})`}
        onBack={() => setScreen(0)}
        trailing={<SoftBtn onClick={clearQueue}>Xoá hết</SoftBtn>}
      />

      {shuffle && (
        <p className="text-xs text-[#FF7A18] px-5 py-1 shrink-0">
          Đang phát ngẫu nhiên: danh sách theo đúng thứ tự sẽ phát
        </p>
      )}

      {queue.length === 0 ? (
        <EmptyHint text="Hàng đợi trống. Dùng menu ⋮ của bài để Phát tiếp theo hoặc Thêm vào hàng đợi." />
      ) : (
        <div className="flex-1 overflow-y-auto pb-10">
          {queueOrder.map((i, k) => {
            const s = queue[i];
            if (!s) return null;
            const isCur = i === currentQueueIndex;
            return (
              <div
                key={`${s.id}_${i}`}
                className={`flex items-center gap-2.5 px-3 py-1.5 ${
                  isCur ? 'bg-[#FF7A18]/15' : 'hover:bg-white/[0.04]'
                }`}
              >
                <span className="text-xs text-[#8B93A1] w-7 text-center font-mono-num shrink-0">
                  {k + 1}
                </span>
                <button
                  type="button"
                  onClick={() => jumpToQueue(i)}
                  className="flex-1 min-w-0 flex items-center gap-2.5 text-left cursor-pointer"
                >
                  <Art song={s} className="w-11 h-11" radius="rounded-[10px]" />
                  <div className="min-w-0 flex-1">
                    <p
                      className={`text-sm font-medium truncate ${
                        isCur ? 'text-[#FF7A18]' : 'text-white'
                      }`}
                    >
                      {getTitle(s)}
                    </p>
                    <p className="text-xs text-[#8B93A1] truncate">{getArtist(s)}</p>
                  </div>
                </button>
                {!shuffle && (
                  <>
                    <button
                      type="button"
                      aria-label="Lên"
                      onClick={() => moveInQueue(i, i - 1)}
                      className="px-2.5 py-2 text-[#8B93A1] hover:text-white cursor-pointer"
                    >
                      ▲
                    </button>
                    <button
                      type="button"
                      aria-label="Xuống"
                      onClick={() => moveInQueue(i, i + 1)}
                      className="px-2.5 py-2 text-[#8B93A1] hover:text-white cursor-pointer"
                    >
                      ▼
                    </button>
                  </>
                )}
                <button
                  type="button"
                  aria-label="Xoá khỏi hàng đợi"
                  onClick={() => removeFromQueue(i)}
                  className="px-2.5 py-2 text-[#FF3D81] cursor-pointer"
                >
                  ✕
                </button>
              </div>
            );
          })}
        </div>
      )}
    </div>
  );
};
