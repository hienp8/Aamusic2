import React, { useEffect, useRef } from 'react';
import { ChevronDown, ChevronUp, ListMusic, Trash2, X } from 'lucide-react';
import { useMusic } from '../context/MusicContext';
import { Art, EmptyHint, PlayingBars, ScreenHeader, SoftBtn } from './UiPrimitives';

export const QueueScreen: React.FC = () => {
  const {
    queue,
    queueOrder,
    currentQueueIndex,
    isPlaying,
    shuffle,
    setScreen,
    getTitle,
    getArtist,
    clearQueue,
    jumpToQueue,
    moveInQueue,
    removeFromQueue,
    topChromeCollapsed,
    handleListScroll,
  } = useMusic();

  const rowRefs = useRef<Record<number, HTMLDivElement | null>>({});
  const didInitialScrollRef = useRef(false);

  useEffect(() => {
    if (queue.length === 0 || currentQueueIndex < 0) return;
    const isInitial = !didInitialScrollRef.current;
    didInitialScrollRef.current = true;
    const raf = window.requestAnimationFrame(() => {
      rowRefs.current[currentQueueIndex]?.scrollIntoView({
        block: isInitial ? 'center' : 'nearest',
        behavior: isInitial ? 'auto' : 'smooth',
      });
    });
    return () => window.cancelAnimationFrame(raf);
  }, [currentQueueIndex, queue.length]);

  return (
    <div className="w-full h-full flex flex-col max-w-6xl mx-auto">
      <ScreenHeader
        title={`Hàng đợi (${queue.length})`}
        onBack={() => setScreen(0)}
        collapsed={topChromeCollapsed}
        trailing={
          <SoftBtn onClick={clearQueue}>
            <Trash2 size={14} className="text-[#FF3D81]" />
            <span>Xoá hết</span>
          </SoftBtn>
        }
      />

      {shuffle && (
        <p className="text-xs text-[#FF7A18] px-4 py-1 shrink-0">
          Đang phát ngẫu nhiên: danh sách theo đúng thứ tự sẽ phát
        </p>
      )}

      {queue.length === 0 ? (
        <EmptyHint
          icon={<ListMusic size={22} />}
          text="Hàng đợi trống. Dùng menu ⋮ của bài để Phát tiếp theo hoặc Thêm vào hàng đợi."
        />
      ) : (
        <div
          onScroll={(e) => handleListScroll(e.currentTarget)}
          className="flex-1 overflow-y-auto px-2 pb-6"
        >
          {queueOrder.map((i, k) => {
            const s = queue[i];
            if (!s) return null;
            const isCur = i === currentQueueIndex;
            return (
              <div
                key={`${s.id}_${i}`}
                ref={(el) => {
                  rowRefs.current[i] = el;
                }}
                className={`flex items-center gap-1.5 px-2 py-1.5 rounded-xl transition-colors ${
                  isCur ? 'bg-[#FF7A18]/15' : 'hover:bg-white/[0.04]'
                }`}
              >
                <span className="text-[11px] text-[#8B93A1] w-5 text-center font-mono-num shrink-0">
                  {isCur && isPlaying ? <PlayingBars /> : k + 1}
                </span>
                <button
                  type="button"
                  onClick={() => jumpToQueue(i)}
                  className="flex-1 min-w-0 flex items-center gap-2 text-left cursor-pointer"
                >
                  <Art song={s} className="w-10 h-10" radius="rounded-xl" />
                  <div className="min-w-0 flex-1">
                    <p
                      className={`text-sm font-semibold truncate ${
                        isCur ? 'text-[#FF7A18]' : 'text-white'
                      }`}
                    >
                      {getTitle(s)}
                    </p>
                    <p className="text-xs text-[#8B93A1] truncate">{getArtist(s)}</p>
                  </div>
                </button>
                <div className="flex items-center gap-0 shrink-0">
                  {!shuffle && (
                    <>
                      <button
                        type="button"
                        aria-label="Lên"
                        onClick={() => moveInQueue(i, i - 1)}
                        className="w-7 h-8 rounded-lg hover:bg-white/10 text-[#8B93A1] hover:text-white flex items-center justify-center cursor-pointer"
                      >
                        <ChevronUp size={15} />
                      </button>
                      <button
                        type="button"
                        aria-label="Xuống"
                        onClick={() => moveInQueue(i, i + 1)}
                        className="w-7 h-8 rounded-lg hover:bg-white/10 text-[#8B93A1] hover:text-white flex items-center justify-center cursor-pointer"
                      >
                        <ChevronDown size={15} />
                      </button>
                    </>
                  )}
                  <button
                    type="button"
                    aria-label="Xoá khỏi hàng đợi"
                    onClick={() => removeFromQueue(i)}
                    className="w-7 h-8 rounded-lg hover:bg-white/10 text-[#FF3D81] flex items-center justify-center cursor-pointer"
                  >
                    <X size={15} />
                  </button>
                </div>
              </div>
            );
          })}
        </div>
      )}
    </div>
  );
};
