import React, { useEffect, useRef, useState } from 'react';
import { useMusic } from '../context/MusicContext';
import { Chinese, Lrc, guessFromPath, similar } from '../lib/lrc';
import { Net } from '../lib/net';
import type { TrackSearchResult } from '../types';
import { Art, CheckRow, GradBtn, SoftBtn } from './UiPrimitives';

export const TagEditorModal: React.FC = () => {
  const {
    editingSong,
    setEditingSong,
    getTitle,
    getArtist,
    getAlbum,
    coverUrls,
    settings,
    loadSongLyricsText,
    applyTags,
    downloadTaggedFile,
  } = useMusic();

  const [title, setTitle] = useState('');
  const [artist, setArtist] = useState('');
  const [album, setAlbum] = useState('');
  const [lyricsText, setLyricsText] = useState('');
  const [lyricsDirty, setLyricsDirty] = useState(false);
  const [results, setResults] = useState<TrackSearchResult[]>([]);
  const [artUrl, setArtUrl] = useState<string | null>(null);
  const [artLink, setArtLink] = useState('');
  const [pickedBytes, setPickedBytes] = useState<Uint8Array | null>(null);
  const [pickedPreview, setPickedPreview] = useState<string | null>(null);
  const [useNewCover, setUseNewCover] = useState(true);
  const [status, setStatus] = useState('');
  const [query, setQuery] = useState('');

  const coverInputRef = useRef<HTMLInputElement>(null);

  useEffect(() => {
    if (!editingSong) return;
    const clean = (x: string) => (x.startsWith('Không rõ') ? '' : x);
    const t = getTitle(editingSong);
    const a = clean(getArtist(editingSong));
    const b = clean(getAlbum(editingSong));
    setTitle(t);
    setArtist(a);
    setAlbum(b);
    setLyricsDirty(false);
    setResults([]);
    setArtUrl(null);
    setArtLink('');
    setPickedBytes(null);
    setPickedPreview((prev) => {
      if (prev) URL.revokeObjectURL(prev);
      return null;
    });
    setUseNewCover(true);
    setStatus('');

    if (editingSong.path) {
      const g = guessFromPath(editingSong.path);
      setQuery(`${t || g.title} ${a || g.artist}`.trim());
    } else {
      setQuery(t);
    }

    void loadSongLyricsText(editingSong).then((txt) => {
      setLyricsText(txt);
    });
  }, [editingSong?.id]);

  if (!editingSong) return null;

  const s = editingSong;
  const candidateUrl = artLink.trim() || artUrl;
  const hasExistingCover = Boolean(coverUrls[s.id]);
  const isMp3 = s.path.toLowerCase().endsWith('.mp3');

  const readClip = async (): Promise<string> => {
    try {
      return await navigator.clipboard.readText();
    } catch {
      setStatus('Trình duyệt không cho phép đọc clipboard tự động — hãy dán trực tiếp vào ô.');
      return '';
    }
  };

  const firstLine = (x: string) => x.trim().split(/\r?\n/)[0]?.trim() ?? '';

  const runDeepSeek = async (textToAnnotate: string) => {
    setStatus('Đang gửi DeepSeek (có thể mất vài chục giây)...');
    const res = await Net.annotateDeepSeek(textToAnnotate, settings.deepseekKey);
    if (res.result) {
      setLyricsText(res.result);
      setLyricsDirty(true);
      setStatus(`${res.message}. Kiểm tra rồi bấm Lưu vào file.`);
    } else {
      setStatus(res.message);
    }
  };

  const handleSave = async () => {
    setStatus('Đang lưu...');
    const link = artLink.trim();
    const src = link || artUrl;
    let cover: Uint8Array | null = useNewCover ? pickedBytes : null;
    if (useNewCover && !cover && src) {
      cover = await Net.fetchImageBytes(src);
      if (!cover) {
        setStatus('Không tải được ảnh từ link, các phần khác vẫn được lưu.');
      }
    }
    const { err } = await applyTags(
      s,
      title,
      artist,
      album,
      lyricsDirty ? lyricsText : null,
      cover
    );
    if (!err) {
      setEditingSong(null);
    } else {
      setStatus(`Chưa ghi được vào file: ${err}. Đã lưu trong app.`);
    }
  };

  const lyricKind = Lrc.kind(lyricsText);
  const googleSearchUrl = (q: string, images: boolean) =>
    `https://www.google.com/search?${images ? 'tbm=isch&' : ''}q=${encodeURIComponent(q)}`;

  return (
    <div className="fixed inset-0 z-50 bg-[#0B0D12] flex flex-col">
      <div className="w-full max-w-4xl mx-auto h-full flex flex-col">
        {/* Top bar */}
        <div className="flex items-center gap-2 p-3 border-b border-white/10 shrink-0">
          <h2 className="text-xl sm:text-[22px] font-bold text-white flex-1 truncate">
            Sửa thông tin
          </h2>
          {isMp3 && (
            <SoftBtn onClick={() => void downloadTaggedFile(s)}>⬇ Tải MP3</SoftBtn>
          )}
          <SoftBtn onClick={() => setEditingSong(null)}>Đóng</SoftBtn>
          <GradBtn onClick={() => void handleSave()}>Lưu vào file</GradBtn>
        </div>

        {/* Scrollable body */}
        <div className="flex-1 overflow-y-auto px-4 py-3 flex flex-col gap-3 pb-12">
          {status && <p className="text-[13px] text-[#FF7A18]">{status}</p>}

          {/* Title / Artist / Album */}
          <div className="flex items-center gap-2">
            <div className="flex-1">
              <label className="block text-[11px] text-[#8B93A1] mb-1">Tên bài</label>
              <input
                type="text"
                value={title}
                onChange={(e) => setTitle(e.target.value)}
                className="w-full rounded-xl bg-[#151922] border border-white/15 px-3.5 py-2.5 text-sm text-white focus:border-[#FF7A18] focus:outline-none"
              />
            </div>
            <SoftBtn
              className="mt-4"
              onClick={async () => {
                const c = await readClip();
                if (c.trim()) setTitle(firstLine(c));
              }}
            >
              📋
            </SoftBtn>
          </div>

          <div className="flex items-center gap-2">
            <div className="flex-1">
              <label className="block text-[11px] text-[#8B93A1] mb-1">Nghệ sĩ</label>
              <input
                type="text"
                value={artist}
                onChange={(e) => setArtist(e.target.value)}
                className="w-full rounded-xl bg-[#151922] border border-white/15 px-3.5 py-2.5 text-sm text-white focus:border-[#FF7A18] focus:outline-none"
              />
            </div>
            <SoftBtn
              className="mt-4"
              onClick={async () => {
                const c = await readClip();
                if (c.trim()) setArtist(firstLine(c));
              }}
            >
              📋
            </SoftBtn>
          </div>

          <div className="flex items-center gap-2">
            <div className="flex-1">
              <label className="block text-[11px] text-[#8B93A1] mb-1">Album</label>
              <input
                type="text"
                value={album}
                onChange={(e) => setAlbum(e.target.value)}
                className="w-full rounded-xl bg-[#151922] border border-white/15 px-3.5 py-2.5 text-sm text-white focus:border-[#FF7A18] focus:outline-none"
              />
            </div>
            <SoftBtn
              className="mt-4"
              onClick={async () => {
                const c = await readClip();
                if (c.trim()) setAlbum(firstLine(c));
              }}
            >
              📋
            </SoftBtn>
          </div>

          {/* Internet Track Search */}
          <h3 className="font-semibold text-sm text-white pt-2">
            Tìm thông tin, album, ảnh bìa
          </h3>
          <div>
            <label className="block text-[11px] text-[#8B93A1] mb-1">
              Từ khoá tìm (sửa tay nếu không ra)
            </label>
            <input
              type="text"
              value={query}
              onChange={(e) => setQuery(e.target.value)}
              className="w-full rounded-xl bg-[#151922] border border-white/15 px-3.5 py-2.5 text-sm text-white focus:border-[#FF7A18] focus:outline-none"
            />
          </div>
          <div className="flex items-center gap-2 overflow-x-auto no-scrollbar">
            <GradBtn
              onClick={async () => {
                setStatus('Đang tìm...');
                const q0 = query.trim();
                const r = await Net.searchLoose(q0);
                setResults(r);
                const exact = r.some((t) => similar(q0, t.title));
                setStatus(
                  r.length === 0
                    ? 'Không tìm thấy gì. Hãy sửa từ khoá hoặc dùng nút tìm thủ công trên trình duyệt.'
                    : exact
                      ? 'Chọn một kết quả bên dưới:'
                      : 'Không có kết quả khớp hoàn toàn. Đây là vài kết quả gần giống để bạn chọn:'
                );
              }}
            >
              🔎 Tìm trên internet
            </GradBtn>
            <a
              href={googleSearchUrl(query.trim(), false)}
              target="_blank"
              rel="noopener noreferrer"
              className="px-4 py-2.5 rounded-3xl bg-[#1E2430] hover:bg-[#272E3D] text-white text-[13px] font-medium whitespace-nowrap shrink-0"
            >
              🌐 Tìm thủ công
            </a>
            <a
              href={googleSearchUrl(`${query.trim()} album cover`, true)}
              target="_blank"
              rel="noopener noreferrer"
              className="px-4 py-2.5 rounded-3xl bg-[#1E2430] hover:bg-[#272E3D] text-white text-[13px] font-medium whitespace-nowrap shrink-0"
            >
              🌐 Tìm ảnh bìa
            </a>
          </div>

          {results.map((t, idx) => (
            <button
              key={`${t.title}_${t.artist}_${idx}`}
              type="button"
              onClick={() => {
                setTitle(t.title);
                setArtist(t.artist);
                setAlbum(t.album);
                setArtUrl(t.artUrl);
                setPickedBytes(null);
                setPickedPreview(null);
                setArtLink('');
                setUseNewCover(t.artUrl !== null);
                setStatus('Đã chọn. Xem ảnh bìa bên dưới, chọn dùng hay không rồi bấm Lưu vào file.');
              }}
              className="w-full rounded-xl bg-[#1E2430] hover:bg-[#272E3D] p-2.5 flex items-center gap-3 text-left cursor-pointer"
            >
              <div className="w-[60px] h-[60px] rounded-xl bg-[#151922] overflow-hidden shrink-0 flex items-center justify-center">
                {t.thumbUrl ? (
                  <img
                    src={t.thumbUrl}
                    alt={t.title}
                    referrerPolicy="no-referrer"
                    className="w-full h-full object-cover"
                  />
                ) : (
                  <span className="text-[#8B93A1]">—</span>
                )}
              </div>
              <div className="min-w-0 flex-1">
                <p className="text-[13px] text-white font-medium truncate">
                  {t.title} — {t.artist}
                </p>
                <p className="text-xs text-[#8B93A1] truncate">{t.album}</p>
              </div>
            </button>
          ))}

          {/* Cover comparison */}
          {(pickedPreview || candidateUrl) && (
            <div className="pt-2">
              <h4 className="font-semibold text-sm text-white mb-2">So sánh ảnh bìa</h4>
              <div className="grid grid-cols-2 gap-3 max-w-md">
                <div>
                  <p className="text-[11px] text-[#8B93A1] mb-1">Hiện tại</p>
                  <Art song={s} className="w-full aspect-square" radius="rounded-xl" />
                </div>
                <div>
                  <p className="text-[11px] text-[#8B93A1] mb-1">Ảnh mới</p>
                  <div className="w-full aspect-square rounded-xl bg-[#1E2430] overflow-hidden flex items-center justify-center">
                    <img
                      src={
                        pickedPreview ??
                        (candidateUrl?.startsWith('data:') || candidateUrl?.startsWith('blob:')
                          ? candidateUrl
                          : `/api/image?url=${encodeURIComponent(candidateUrl!)}`)
                      }
                      alt="New cover"
                      referrerPolicy="no-referrer"
                      className="w-full h-full object-cover"
                    />
                  </div>
                </div>
              </div>
              <CheckRow
                text="Dùng ảnh bìa mới (bỏ chọn để giữ ảnh hiện tại)"
                checked={useNewCover}
                onChange={setUseNewCover}
              />
            </div>
          )}

          {/* Cover link / file picker */}
          <p className="text-xs text-[#8B93A1] pt-1">
            Ảnh bìa:{' '}
            {hasExistingCover || pickedBytes || artUrl || artLink.trim() ? 'có' : 'chưa có'}
          </p>
          <div className="flex items-center gap-2">
            <div className="flex-1">
              <label className="block text-[11px] text-[#8B93A1] mb-1">
                Link ảnh bìa (dán từ trình duyệt)
              </label>
              <input
                type="text"
                value={artLink}
                onChange={(e) => {
                  setArtLink(e.target.value);
                  setPickedBytes(null);
                  setPickedPreview(null);
                }}
                className="w-full rounded-xl bg-[#151922] border border-white/15 px-3.5 py-2.5 text-sm text-white focus:border-[#FF7A18] focus:outline-none"
              />
            </div>
            <SoftBtn
              className="mt-4"
              onClick={async () => {
                const c = await readClip();
                if (c.trim()) {
                  setArtLink(firstLine(c));
                  setPickedBytes(null);
                  setPickedPreview(null);
                  setUseNewCover(true);
                }
              }}
            >
              📋
            </SoftBtn>
          </div>
          <div>
            <input
              ref={coverInputRef}
              type="file"
              accept="image/*"
              className="hidden"
              onChange={async (e) => {
                const f = e.target.files?.[0];
                if (f) {
                  const bytes = new Uint8Array(await f.arrayBuffer());
                  setPickedBytes(bytes);
                  setPickedPreview(URL.createObjectURL(f));
                  setArtUrl(null);
                  setArtLink('');
                  setUseNewCover(true);
                  setStatus('Đã chọn ảnh bìa. Bấm Lưu để ghi vào file.');
                }
                e.target.value = '';
              }}
            />
            <SoftBtn onClick={() => coverInputRef.current?.click()}>
              🖼 Chọn ảnh bìa từ máy
            </SoftBtn>
          </div>

          {/* Lyrics Editor */}
          <h3 className="font-semibold text-sm text-white pt-2">Lời bài hát</h3>
          <p className="text-xs text-[#8B93A1]">
            {lyricKind === 2
              ? 'Đang có lời đồng bộ theo thời gian'
              : lyricKind === 1
                ? 'Đang có lời thường (chưa đồng bộ)'
                : 'Chưa có lời'}
          </p>
          <div className="flex items-center gap-2 overflow-x-auto no-scrollbar">
            <GradBtn onClick={() => void runDeepSeek(lyricsText)}>
              🈶 Phiên âm + dịch (DeepSeek)
            </GradBtn>
            <SoftBtn
              onClick={async () => {
                setStatus('Đang tìm lời bài hát...');
                const lyr = await Net.lyricsAll(
                  title || query,
                  artist,
                  album,
                  Math.round(s.durationMs / 1000),
                  settings.webSrc
                );
                if (lyr) {
                  setLyricsText(lyr.text);
                  setLyricsDirty(true);
                  setStatus(`Đã tải lời (${lyr.source}${lyr.synced ? ', đồng bộ' : ''}).`);
                } else {
                  setStatus('Không tìm thấy lời tự động. Hãy thử tìm trên web.');
                }
              }}
            >
              🔎 Tìm lời LRC
            </SoftBtn>
            <a
              href={googleSearchUrl(`${title || query} ${artist} lời bài hát`, false)}
              target="_blank"
              rel="noopener noreferrer"
              className="px-4 py-2.5 rounded-3xl bg-[#1E2430] hover:bg-[#272E3D] text-white text-[13px] font-medium whitespace-nowrap shrink-0"
            >
              🌐 Tìm lời trên web
            </a>
            <SoftBtn
              onClick={async () => {
                const t = await readClip();
                if (t.trim()) {
                  setLyricsText(t);
                  setLyricsDirty(true);
                  if (
                    Chinese.isChinese(t) &&
                    settings.deepseekKey.trim() &&
                    settings.dsAuto
                  ) {
                    await runDeepSeek(t);
                  }
                }
              }}
            >
              📋 Dán lời
            </SoftBtn>
          </div>

          <div>
            <label className="block text-[11px] text-[#8B93A1] mb-1">
              Nội dung lời (sửa tay; lời đồng bộ có dạng [mm:ss.xx] dòng lời)
            </label>
            <textarea
              rows={14}
              value={lyricsText}
              onChange={(e) => {
                setLyricsText(e.target.value);
                setLyricsDirty(true);
              }}
              className="w-full min-h-[320px] rounded-xl bg-[#151922] border border-white/15 p-3 text-sm text-white font-mono-num leading-relaxed focus:border-[#FF7A18] focus:outline-none"
            />
          </div>
        </div>
      </div>
    </div>
  );
};
