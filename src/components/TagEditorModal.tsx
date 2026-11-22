import React, { useEffect, useRef, useState } from 'react';
import { Capacitor } from '@capacitor/core';
import {
  ClipboardPaste,
  Download,
  ExternalLink,
  Globe,
  ImagePlus,
  Languages,
  Music2,
  Save,
  Search,
  X,
} from 'lucide-react';
import { useMusic } from '../context/MusicContext';
import { Chinese, Lrc, guessFromPath, hasHan, sanitizeAudioFileBase, similar, splitViCnTag } from '../lib/lrc';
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

  const runFreeTranslate = async (textToTranslate: string) => {
    setStatus('Đang dịch lời tiếng Trung sang tiếng Việt (miễn phí)...');
    const res = await Net.annotateFreeZhToVi(textToTranslate);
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
    <div className="fixed inset-0 z-50 bg-[#090B10]/95 backdrop-blur-xl flex flex-col">
      <div className="w-full max-w-4xl mx-auto h-full flex flex-col">
        {/* Top bar */}
        <div className="flex items-center gap-2 p-3 sm:p-4 border-b border-white/[0.08] shrink-0">
          <h2 className="text-lg sm:text-xl font-bold text-white tracking-tight flex-1 truncate">
            Sửa thông tin
          </h2>
          {isMp3 && (
            <SoftBtn onClick={() => void downloadTaggedFile(s)}>
              <Download size={15} />
              <span className="hidden sm:inline">Tải MP3</span>
            </SoftBtn>
          )}
          <SoftBtn onClick={() => setEditingSong(null)}>
            <X size={15} />
            <span className="hidden sm:inline">Đóng</span>
          </SoftBtn>
          <GradBtn onClick={() => void handleSave()}>
            <Save size={15} />
            <span>Lưu vào file</span>
          </GradBtn>
        </div>

        {/* Scrollable body */}
        <div className="flex-1 overflow-y-auto px-4 py-4 flex flex-col gap-3.5 pb-14">
          {status && (
            <div className="rounded-xl bg-[#FF7A18]/10 border border-[#FF7A18]/25 px-3.5 py-2 text-[13px] text-[#FF7A18]">
              {status}
            </div>
          )}

          {/* Metadata Section */}
          <div className="rounded-2xl bg-[#121620]/75 border border-white/[0.08] p-4 flex flex-col gap-3">
            <div className="flex items-end gap-2">
              <div className="flex-1">
                <label className="block text-xs text-[#8B93A1] mb-1">Tên bài</label>
                <input
                  type="text"
                  value={title}
                  onChange={(e) => setTitle(e.target.value)}
                  className="w-full rounded-xl bg-white/[0.04] border border-white/[0.1] px-3.5 py-2.5 text-sm text-white focus:border-[#FF7A18] focus:outline-none"
                />
              </div>
              <SoftBtn
                className="h-[42px]"
                onClick={async () => {
                  const c = await readClip();
                  if (c.trim()) setTitle(firstLine(c));
                }}
              >
                <ClipboardPaste size={15} />
              </SoftBtn>
            </div>

            <div className="flex items-end gap-2">
              <div className="flex-1">
                <label className="block text-xs text-[#8B93A1] mb-1">Nghệ sĩ</label>
                <input
                  type="text"
                  value={artist}
                  onChange={(e) => setArtist(e.target.value)}
                  className="w-full rounded-xl bg-white/[0.04] border border-white/[0.1] px-3.5 py-2.5 text-sm text-white focus:border-[#FF7A18] focus:outline-none"
                />
              </div>
              <SoftBtn
                className="h-[42px]"
                onClick={async () => {
                  const c = await readClip();
                  if (c.trim()) setArtist(firstLine(c));
                }}
              >
                <ClipboardPaste size={15} />
              </SoftBtn>
            </div>

            <div className="flex items-end gap-2">
              <div className="flex-1">
                <label className="block text-xs text-[#8B93A1] mb-1">Album</label>
                <input
                  type="text"
                  value={album}
                  onChange={(e) => setAlbum(e.target.value)}
                  className="w-full rounded-xl bg-white/[0.04] border border-white/[0.1] px-3.5 py-2.5 text-sm text-white focus:border-[#FF7A18] focus:outline-none"
                />
              </div>
              <SoftBtn
                className="h-[42px]"
                onClick={async () => {
                  const c = await readClip();
                  if (c.trim()) setAlbum(firstLine(c));
                }}
              >
                <ClipboardPaste size={15} />
              </SoftBtn>
            </div>
            {!s.streaming && title.trim() && (
              <p className="text-[11px] text-[#8B93A1] truncate">
                Tên file khi lưu:{' '}
                <span className="text-white/90 font-mono-num">
                  {(() => {
                    const tVi = splitViCnTag(title).vi || title.trim();
                    const aVi = splitViCnTag(artist).vi || artist.trim();
                    const ext = s.path.match(/\.[^.]+$/)?.[0] || '.mp3';
                    return `${sanitizeAudioFileBase(aVi ? `${tVi} - ${aVi}` : tVi)}${ext}`;
                  })()}
                </span>
              </p>
            )}
          </div>

          {/* Internet Track Search */}
          <div className="rounded-2xl bg-[#121620]/75 border border-white/[0.08] p-4 flex flex-col gap-3">
            <h3 className="font-semibold text-sm text-white">Tìm thông tin, album, ảnh bìa</h3>
            <div>
              <label className="block text-xs text-[#8B93A1] mb-1">
                Từ khoá tìm (sửa tay nếu không ra)
              </label>
              <input
                type="text"
                value={query}
                onChange={(e) => setQuery(e.target.value)}
                className="w-full rounded-xl bg-white/[0.04] border border-white/[0.1] px-3.5 py-2.5 text-sm text-white focus:border-[#FF7A18] focus:outline-none"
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
                <Search size={15} />
                <span>Tìm trên internet</span>
              </GradBtn>
              <a
                href={googleSearchUrl(query.trim(), false)}
                target="_blank"
                rel="noopener noreferrer"
                className="inline-flex items-center gap-1.5 px-3.5 py-2 rounded-xl bg-white/[0.06] hover:bg-white/[0.11] border border-white/[0.09] text-white/95 text-[13px] font-medium whitespace-nowrap shrink-0 transition-colors"
              >
                <Globe size={14} />
                <span>Tìm thủ công</span>
                <ExternalLink size={12} className="text-[#8B93A1]" />
              </a>
              <a
                href={googleSearchUrl(`${query.trim()} album cover`, true)}
                target="_blank"
                rel="noopener noreferrer"
                className="inline-flex items-center gap-1.5 px-3.5 py-2 rounded-xl bg-white/[0.06] hover:bg-white/[0.11] border border-white/[0.09] text-white/95 text-[13px] font-medium whitespace-nowrap shrink-0 transition-colors"
              >
                <ImagePlus size={14} />
                <span>Tìm ảnh bìa</span>
                <ExternalLink size={12} className="text-[#8B93A1]" />
              </a>
            </div>

            {results.map((t, idx) => (
              <button
                key={`${t.title}_${t.artist}_${idx}`}
                type="button"
                onClick={async () => {
                  setTitle(t.title);
                  setArtist(t.artist);
                  setAlbum(t.album);
                  setArtUrl(t.artUrl);
                  setPickedBytes(null);
                  setPickedPreview(null);
                  setArtLink('');
                  setUseNewCover(t.artUrl !== null);
                  if (hasHan(t.title) || hasHan(t.artist)) {
                    setStatus('Đang dịch tên bài & ca sĩ tiếng Trung sang tiếng Việt...');
                    const loc = await Net.localizeZhTrackMeta(t.title, t.artist);
                    setTitle(loc.tagTitle);
                    setArtist(loc.tagArtist);
                    setStatus('Đã dịch Việt (Trung) và tự đổi tên file sang tiếng Việt khi Lưu.');
                  } else {
                    setStatus('Đã chọn. Sẽ tự đổi tên file theo "Tên bài - Ca sĩ" khi Lưu vào file.');
                  }
                }}
                className="w-full rounded-xl bg-white/[0.04] hover:bg-white/[0.09] border border-white/[0.07] p-2.5 flex items-center gap-3 text-left cursor-pointer transition-colors"
              >
                <div className="w-14 h-14 rounded-xl bg-[#1A202E] overflow-hidden shrink-0 flex items-center justify-center">
                  {t.thumbUrl ? (
                    <img
                      src={t.thumbUrl}
                      alt={t.title}
                      referrerPolicy="no-referrer"
                      className="w-full h-full object-cover"
                    />
                  ) : (
                    <Music2 size={18} className="text-[#8B93A1]" />
                  )}
                </div>
                <div className="min-w-0 flex-1">
                  <p className="text-[13px] text-white font-semibold truncate">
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
                    <div className="w-full aspect-square rounded-xl bg-[#1A202E] border border-white/[0.08] overflow-hidden flex items-center justify-center">
                      <img
                        src={
                          pickedPreview ??
                          (candidateUrl?.startsWith('data:') ||
                          candidateUrl?.startsWith('blob:') ||
                          Capacitor.isNativePlatform()
                            ? (candidateUrl ?? undefined)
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
            <p className="text-xs text-[#8B93A1]">
              Ảnh bìa:{' '}
              {hasExistingCover || pickedBytes || artUrl || artLink.trim() ? 'có' : 'chưa có'}
            </p>
            <div className="flex items-end gap-2">
              <div className="flex-1">
                <label className="block text-xs text-[#8B93A1] mb-1">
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
                  className="w-full rounded-xl bg-white/[0.04] border border-white/[0.1] px-3.5 py-2.5 text-sm text-white focus:border-[#FF7A18] focus:outline-none"
                />
              </div>
              <SoftBtn
                className="h-[42px]"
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
                <ClipboardPaste size={15} />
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
                <ImagePlus size={15} />
                <span>Chọn ảnh bìa từ máy</span>
              </SoftBtn>
            </div>
          </div>

          {/* Lyrics Editor */}
          <div className="rounded-2xl bg-[#121620]/75 border border-white/[0.08] p-4 flex flex-col gap-3">
            <div className="flex items-center justify-between gap-2">
              <h3 className="font-semibold text-sm text-white">Lời bài hát</h3>
              <span className="text-xs text-[#8B93A1]">
                {lyricKind === 2
                  ? 'Đồng bộ theo thời gian'
                  : lyricKind === 1
                    ? 'Lời thường (chưa đồng bộ)'
                    : 'Chưa có lời'}
              </span>
            </div>

            <div className="flex items-center gap-2 overflow-x-auto no-scrollbar">
              <GradBtn onClick={() => void runFreeTranslate(lyricsText)}>
                <Languages size={15} />
                <span>Dịch lời (Miễn phí)</span>
              </GradBtn>
              <SoftBtn onClick={() => void runDeepSeek(lyricsText)}>
                <Languages size={15} />
                <span>Pinyin + Dịch (DeepSeek)</span>
              </SoftBtn>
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
                <Search size={15} />
                <span>Tìm lời LRC</span>
              </SoftBtn>
              <a
                href={googleSearchUrl(`${title || query} ${artist} lời bài hát`, false)}
                target="_blank"
                rel="noopener noreferrer"
                className="inline-flex items-center gap-1.5 px-3.5 py-2 rounded-xl bg-white/[0.06] hover:bg-white/[0.11] border border-white/[0.09] text-white/95 text-[13px] font-medium whitespace-nowrap shrink-0 transition-colors"
              >
                <Globe size={14} />
                <span>Tìm lời trên web</span>
                <ExternalLink size={12} className="text-[#8B93A1]" />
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
                <ClipboardPaste size={15} />
                <span>Dán lời</span>
              </SoftBtn>
            </div>

            <div>
              <label className="block text-xs text-[#8B93A1] mb-1">
                Nội dung lời (sửa tay; lời đồng bộ có dạng [mm:ss.xx] dòng lời)
              </label>
              <textarea
                rows={14}
                value={lyricsText}
                onChange={(e) => {
                  setLyricsText(e.target.value);
                  setLyricsDirty(true);
                }}
                className="w-full min-h-[300px] rounded-xl bg-white/[0.04] border border-white/[0.1] p-3 text-sm text-white font-mono-num leading-relaxed focus:border-[#FF7A18] focus:outline-none"
              />
            </div>
          </div>
        </div>
      </div>
    </div>
  );
};
