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
  Pause,
  Play,
  RotateCcw,
  RotateCw,
  Save,
  Search,
  Sparkles,
  Timer,
  X,
} from 'lucide-react';
import { useMusic } from '../context/MusicContext';
import {
  Chinese,
  Lrc,
  guessFromPath,
  hasHan,
  sanitizeAudioFileBase,
  similar,
  splitViCnTag,
  toTitleCaseWords,
} from '../lib/lrc';
import { LocalMusic, isNativeAndroid } from '../lib/nativeMusic';
import { Net } from '../lib/net';
import { isVietnameseText } from '../lib/lrc';
import {
  clearLyricLineTimestamp,
  ensurePinyinInLyrics,
  extractLeadingLrcTag,
  formatLrcTag,
  isLrcMetaTagLine,
  isPinyinLine,
  stampLyricLineTimestamp,
  stripLeadingLrcTags,
} from '../lib/pinyinLyrics';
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
    current,
    isPlaying,
    positionMs,
    durationMs,
    songs,
    playList,
    togglePlay,
    seekTo,
    getLivePositionMs,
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
  const [suggestingOne, setSuggestingOne] = useState(false);
  const [syncMode, setSyncMode] = useState(false);
  const [liveMs, setLiveMs] = useState(0);
  const [lastStampedIdx, setLastStampedIdx] = useState<number | null>(null);
  const [waitingLineIdx, setWaitingLineIdx] = useState<number | null>(null);

  const coverInputRef = useRef<HTMLInputElement>(null);
  const lyricsAreaRef = useRef<HTMLTextAreaElement>(null);
  const syncRowRefs = useRef<Array<HTMLDivElement | null>>([]);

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
    setSyncMode(false);
    setLastStampedIdx(null);
    setWaitingLineIdx(null);

    if (editingSong.path) {
      const g = guessFromPath(editingSong.path);
      setQuery(`${t || g.title} ${a || g.artist}`.trim());
    } else {
      setQuery(t);
    }

    void loadSongLyricsText(editingSong).then((txt) => {
      const enriched = ensurePinyinInLyrics(txt);
      setLyricsText(enriched);
      if (enriched !== txt) setLyricsDirty(true);
    });
  }, [editingSong?.id]);

  const isEditingCurrent = Boolean(editingSong && current?.id === editingSong.id);

  useEffect(() => {
    if (!syncMode) return;
    if (!isEditingCurrent) {
      setLiveMs(0);
      return;
    }
    setLiveMs(getLivePositionMs());
    if (!isPlaying) return;
    const id = window.setInterval(() => {
      setLiveMs(getLivePositionMs());
    }, 80);
    return () => window.clearInterval(id);
  }, [syncMode, isEditingCurrent, isPlaying, positionMs, getLivePositionMs]);

  if (!editingSong) return null;

  const s = editingSong;
  const candidateUrl = artLink.trim() || artUrl;
  const hasExistingCover = Boolean(coverUrls[s.id]);
  const isMp3 = s.path.toLowerCase().endsWith('.mp3');

  const readClip = async (): Promise<string> => {
    if (isNativeAndroid()) {
      try {
        const res = await LocalMusic.readClipboard();
        if (typeof res?.text === 'string' && res.text.length > 0) {
          return res.text;
        }
      } catch {
        // fallback to navigator clipboard
      }
    }
    try {
      if (navigator.clipboard?.readText) {
        return await navigator.clipboard.readText();
      }
    } catch {
      // handled below
    }
    return '';
  };

  const firstLine = (x: string) => x.trim().split(/\r?\n/)[0]?.trim() ?? '';

  const handleSuggestTrack = async () => {
    if (suggestingOne) return;
    setSuggestingOne(true);
    setStatus('Đang tìm đề xuất thông tin, bìa và lời bài hát...');
    try {
      const guessed = s.path ? guessFromPath(s.path) : { title: '', artist: '' };
      const prefViTitle = splitViCnTag(title).vi || splitViCnTag(guessed.title).vi;
      const prefViArtist = splitViCnTag(artist).vi || splitViCnTag(guessed.artist).vi;
      const checkEmpty =
        title.trim() || artist.trim() || query.trim() || guessed.title || guessed.artist;
      if (!checkEmpty) {
        setStatus('Chưa có tên bài hoặc ca sĩ để tìm đề xuất. Hãy nhập từ khoá trước.');
        return;
      }

      const outcome = await Net.suggestForTrack({
        title: title.trim() || guessed.title,
        artist: artist.trim() || guessed.artist,
        album: album.trim(),
        query: query.trim(),
        path: s.path,
      });
      setResults(outcome.candidates);

      const hit = outcome.best;
      const canUseHanzi = Boolean(
        outcome.verifiedChinese ||
          hasHan(title) ||
          hasHan(artist) ||
          hasHan(guessed.title) ||
          hasHan(guessed.artist)
      );
      const appliedParts: string[] = [];
      let nextT = title.trim() || guessed.title;
      let nextA = artist.trim() || guessed.artist;
      let nextB = album.trim();

      if (hit) {
        let rawT = hit.title || nextT;
        let rawA = hit.artist || nextA;
        if (canUseHanzi) {
          if (!hasHan(rawT) && outcome.hanTitleHint) rawT = outcome.hanTitleHint;
          if (!hasHan(rawA) && outcome.hanArtistHint) rawA = outcome.hanArtistHint;
        }
        if ((hasHan(rawT) || hasHan(rawA)) && canUseHanzi) {
          const loc = await Net.localizeZhTrackMeta(rawT, rawA, prefViTitle, prefViArtist);
          nextT = loc.tagTitle || rawT;
          nextA = loc.tagArtist || rawA;
        } else {
          const cleanT = hasHan(rawT) && !canUseHanzi && title.trim() ? title.trim() : rawT;
          const cleanA = hasHan(rawA) && !canUseHanzi && artist.trim() ? artist.trim() : rawA;
          nextT = toTitleCaseWords(cleanT);
          nextA = toTitleCaseWords(cleanA);
        }
        nextB = hit.album || nextB;

        const existingCleanT = title.trim();
        const existingCleanA = artist.trim();
        if (nextT && nextT !== existingCleanT && (!existingCleanT || canUseHanzi || !hasHan(nextT))) {
          setTitle(nextT);
          appliedParts.push('tên bài');
        }
        if (nextA && nextA !== existingCleanA && (!existingCleanA || canUseHanzi || !hasHan(nextA))) {
          setArtist(nextA);
          appliedParts.push('ca sĩ');
        }
        if (nextB && nextB !== album.trim()) {
          setAlbum(nextB);
          appliedParts.push('album');
        }
        if (hit.artUrl && (!hasExistingCover || !artUrl)) {
          setArtUrl(hit.artUrl);
          setPickedBytes(null);
          setPickedPreview(null);
          setArtLink('');
          setUseNewCover(true);
          appliedParts.push('ảnh bìa');
        }
      } else {
        // Do NOT overwrite title/artist/album with an unrelated track; still format Chinese tag if user already has Hanzi
        if (hasHan(nextT) || hasHan(nextA)) {
          const loc = await Net.localizeZhTrackMeta(nextT, nextA, prefViTitle, prefViArtist);
          if (loc.tagTitle && loc.tagTitle !== title.trim()) {
            nextT = loc.tagTitle;
            setTitle(nextT);
            appliedParts.push('chuẩn hoá tên bài');
          }
          if (loc.tagArtist && loc.tagArtist !== artist.trim()) {
            nextA = loc.tagArtist;
            setArtist(nextA);
            appliedParts.push('chuẩn hoá ca sĩ');
          }
        }
      }

      const curKind = Lrc.kind(lyricsText);
      const canAutoFetchLyrics = Boolean(hit || title.trim());
      if (curKind < 2 && nextT && canAutoFetchLyrics) {
        const lyrSearchT =
          outcome.hanTitleHint || splitViCnTag(nextT).cn || splitViCnTag(nextT).vi || nextT;
        const lyrSearchA =
          outcome.hanArtistHint || splitViCnTag(nextA).cn || splitViCnTag(nextA).vi || nextA;
        const lyr = await Net.lyricsAll(
          lyrSearchT,
          lyrSearchA,
          nextB,
          Math.round(s.durationMs / 1000),
          settings.webSrc
        );
        if (lyr && (lyr.synced || curKind === 0)) {
          setLyricsText(ensurePinyinInLyrics(lyr.text));
          setLyricsDirty(true);
          appliedParts.push(lyr.synced ? 'lời đồng bộ' : 'lời thường');
        }
      }

      if (appliedParts.length > 0) {
        setStatus(`Đã đề xuất: ${appliedParts.join(', ')}. Kiểm tra rồi bấm Lưu vào file.`);
      } else if (hit) {
        setStatus('Thông tin hiện tại đã khớp và đầy đủ.');
      } else if (outcome.candidates.length > 0) {
        setStatus(
          'Chưa tìm thấy bản khớp 100% — đã liệt kê gợi ý theo tên bài / ca sĩ bên dưới để bạn chọn.'
        );
      } else {
        setStatus('Không tìm thấy đề xuất phù hợp. Hãy sửa từ khoá (chỉ để tên bài hoặc ca sĩ) rồi thử lại.');
      }
    } finally {
      setSuggestingOne(false);
    }
  };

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

  const ensureEditingTrackPlaying = (autoStart = true) => {
    if (current?.id === s.id) {
      if (autoStart && !isPlaying) togglePlay();
      return;
    }
    const idx = songs.findIndex((x) => x.id === s.id);
    if (idx >= 0) playList(songs, idx);
    else playList([s], 0);
  };

  const handleToggleSyncPlay = () => {
    if (current?.id === s.id) {
      togglePlay();
      return;
    }
    ensureEditingTrackPlaying(true);
  };

  const findNextTargetLineIdx = (text: string, afterIdx: number): number | null => {
    const lines = text.split(/\r?\n/);
    const stampedLine = afterIdx >= 0 && afterIdx < lines.length ? lines[afterIdx] : '';
    const stampedContent = stripLeadingLrcTags(stampedLine);
    const stampedIsHan = hasHan(stampedContent);
    const stampedTag = extractLeadingLrcTag(stampedLine);

    let firstFallback: number | null = null;
    for (let j = Math.max(0, afterIdx + 1); j < lines.length; j++) {
      const cand = lines[j].trim();
      if (!cand || isLrcMetaTagLine(cand)) continue;
      if (firstFallback === null) firstFallback = j;

      // If previous stamped line was Hanzi, skip immediately following auto-stamped Pinyin/Vi sublines (up to 2 lines)
      if (stampedIsHan && j <= afterIdx + 2) {
        const subContent = stripLeadingLrcTags(cand);
        const subTag = extractLeadingLrcTag(cand);
        if (!hasHan(subContent) && subTag && subTag === stampedTag) {
          continue;
        }
      }
      return j;
    }
    return firstFallback;
  };

  const findInitialTargetLineIdx = (text: string): number | null => {
    const lines = text.split(/\r?\n/);
    let firstValid: number | null = null;
    for (let j = 0; j < lines.length; j++) {
      const cand = lines[j].trim();
      if (!cand || isLrcMetaTagLine(cand)) continue;
      if (firstValid === null) firstValid = j;
      if (!extractLeadingLrcTag(cand)) return j;
    }
    return firstValid;
  };

  const handleToggleSyncMode = () => {
    if (syncMode) {
      setSyncMode(false);
      return;
    }
    if (!lyricsText.trim()) {
      setStatus('Chưa có lời bài hát — hãy dán hoặc tải lời trước khi sửa lời đồng bộ.');
      return;
    }
    const initTarget = findInitialTargetLineIdx(lyricsText);
    setSyncMode(true);
    setLastStampedIdx(null);
    setWaitingLineIdx(initTarget);
    ensureEditingTrackPlaying(true);
    setStatus('Đang bật sửa lời đồng bộ — bấm "Gắn giờ dòng chờ" hoặc chạm trực tiếp vào dòng chờ bên dưới để gắn giờ.');
    if (initTarget !== null) {
      window.setTimeout(() => {
        syncRowRefs.current[initTarget]?.scrollIntoView({ block: 'center', behavior: 'smooth' });
      }, 80);
    }
  };

  const handleStampLine = (lineIdx: number) => {
    let stampMs = 0;
    if (current?.id === s.id) {
      stampMs = getLivePositionMs();
      if (!isPlaying) togglePlay();
    } else {
      ensureEditingTrackPlaying(true);
      stampMs = 0;
    }
    const next = stampLyricLineTimestamp(lyricsText, lineIdx, stampMs, true);
    setLyricsText(next);
    setLyricsDirty(true);
    setLastStampedIdx(lineIdx);
    setLiveMs(stampMs);
    const nextTarget = findNextTargetLineIdx(next, lineIdx);
    setWaitingLineIdx(nextTarget);
    if (nextTarget !== null) {
      window.setTimeout(() => {
        syncRowRefs.current[nextTarget]?.scrollIntoView({ block: 'center', behavior: 'smooth' });
      }, 30);
    }
  };

  const handleClearLineTag = (lineIdx: number) => {
    const next = clearLyricLineTimestamp(lyricsText, lineIdx);
    if (next !== lyricsText) {
      setLyricsText(next);
      setLyricsDirty(true);
      setWaitingLineIdx(lineIdx);
    }
  };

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
            <div className="flex items-center justify-between gap-2">
              <h3 className="font-semibold text-sm text-white">Thông tin bài hát</h3>
              <GradBtn onClick={() => void handleSuggestTrack()} className="py-1.5 px-3 text-xs">
                <Sparkles size={14} className={suggestingOne ? 'animate-spin' : ''} />
                <span>{suggestingOne ? 'Đang đề xuất...' : 'Đề xuất'}</span>
              </GradBtn>
            </div>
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
                  if (c.trim()) setTitle(toTitleCaseWords(firstLine(c)));
                  else setStatus('Bộ nhớ tạm đang trống.');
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
                  if (c.trim()) setArtist(toTitleCaseWords(firstLine(c)));
                  else setStatus('Bộ nhớ tạm đang trống.');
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
                  else setStatus('Bộ nhớ tạm đang trống.');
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
                    const tVi = toTitleCaseWords(splitViCnTag(title).vi || title.trim());
                    const aVi = toTitleCaseWords(splitViCnTag(artist).vi || artist.trim());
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
                  const r = await Net.smartSearchTracks(q0, title, artist);
                  setResults(r);
                  const exact = r.some((t) => similar(q0, t.title) || similar(title, t.title));
                  setStatus(
                    r.length === 0
                      ? 'Không tìm thấy gì. Hãy sửa từ khoá hoặc dùng nút tìm thủ công trên trình duyệt.'
                      : exact
                        ? 'Chọn một kết quả bên dưới:'
                        : 'Kết quả gợi ý theo tên bài / nghệ sĩ:'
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
                  const prefViT = splitViCnTag(title).vi;
                  const prefViA = splitViCnTag(artist).vi;
                  setTitle(toTitleCaseWords(t.title));
                  setArtist(toTitleCaseWords(t.artist));
                  setAlbum(t.album);
                  setArtUrl(t.artUrl);
                  setPickedBytes(null);
                  setPickedPreview(null);
                  setArtLink('');
                  setUseNewCover(t.artUrl !== null);
                  if (hasHan(t.title) || hasHan(t.artist)) {
                    setStatus('Đang dịch tên bài & ca sĩ tiếng Trung sang tiếng Việt...');
                    const loc = await Net.localizeZhTrackMeta(t.title, t.artist, prefViT, prefViA);
                    setTitle(loc.tagTitle);
                    setArtist(loc.tagArtist);
                    setStatus('Đã dịch Việt (Trung) và tự đổi tên file sang tiếng Việt viết hoa chữ cái đầu khi Lưu.');
                  } else {
                    setStatus('Đã chọn. Sẽ tự đổi tên file theo "Tên Bài - Ca Sĩ" khi Lưu vào file.');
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
              <button
                type="button"
                onClick={handleToggleSyncMode}
                className={`inline-flex items-center gap-1.5 px-3.5 py-2 rounded-xl text-[13px] font-semibold whitespace-nowrap shrink-0 transition-all cursor-pointer border ${
                  syncMode
                    ? 'text-white border-[#FF7A18]/50 shadow-lg shadow-[#FF7A18]/20'
                    : 'bg-white/[0.06] hover:bg-white/[0.11] border-white/[0.09] text-white/95'
                }`}
                style={
                  syncMode
                    ? { background: 'linear-gradient(90deg, #FF7A18, #FF3D81)' }
                    : undefined
                }
              >
                <Timer size={15} />
                <span>{syncMode ? 'Đang sửa đồng bộ' : 'Sửa lời đồng bộ'}</span>
              </button>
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
                    setLyricsText(ensurePinyinInLyrics(lyr.text));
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
                  // Automatically clear old lyrics before pasting clipboard content
                  setLyricsText('');
                  setLyricsDirty(true);
                  const t = await readClip();
                  if (t.trim()) {
                    const withPinyin = ensurePinyinInLyrics(t);
                    setLyricsText(withPinyin);
                    setLyricsDirty(true);
                    const addedPinyin = withPinyin !== t && hasHan(t);
                    setStatus(
                      addedPinyin
                        ? 'Đã xoá lời cũ, dán lời mới và tự động thêm Pinyin dưới tiếng Trung. Kiểm tra rồi bấm Lưu vào file.'
                        : 'Đã xoá lời cũ và dán lời bài hát mới. Kiểm tra rồi bấm Lưu vào file.'
                    );
                    if (
                      Chinese.isChinese(withPinyin) &&
                      settings.deepseekKey.trim() &&
                      settings.dsAuto
                    ) {
                      await runDeepSeek(withPinyin);
                    }
                  } else {
                    lyricsAreaRef.current?.focus();
                    try {
                      document.execCommand('paste');
                    } catch {
                      // ignore restricted programmatic paste
                    }
                    setStatus(
                      'Đã xoá lời cũ. Không đọc được tự động từ bộ nhớ tạm — nhấn giữ ô lời bên dưới để Dán.'
                    );
                  }
                }}
              >
                <ClipboardPaste size={15} />
                <span>Dán lời</span>
              </SoftBtn>
            </div>

            {syncMode ? (
              <div className="flex flex-col gap-2.5">
                {/* Mini Playback Controls & Live Stamp Clock */}
                <div className="rounded-xl bg-white/[0.06] border border-white/[0.12] p-2.5 flex flex-wrap items-center justify-between gap-2">
                  <div className="flex items-center gap-1.5 sm:gap-2">
                    <button
                      type="button"
                      onClick={handleToggleSyncPlay}
                      className="h-8 px-2.5 rounded-lg inline-flex items-center gap-1.5 text-xs font-semibold text-white cursor-pointer shrink-0 active:scale-95 transition-transform"
                      style={{ background: 'linear-gradient(135deg, #FF7A18, #FF3D81)' }}
                      title={isEditingCurrent && isPlaying ? 'Tạm dừng' : 'Phát bài này'}
                    >
                      {isEditingCurrent && isPlaying ? <Pause size={14} /> : <Play size={14} />}
                      <span>{isEditingCurrent && isPlaying ? 'Tạm dừng' : 'Phát'}</span>
                    </button>
                    <button
                      type="button"
                      onClick={() => {
                        if (!isEditingCurrent) ensureEditingTrackPlaying(true);
                        else {
                          const next = Math.max(0, getLivePositionMs() - 3000);
                          seekTo(next);
                          setLiveMs(next);
                        }
                      }}
                      className="px-2 py-1.5 rounded-lg bg-white/[0.06] hover:bg-white/[0.12] border border-white/[0.08] text-xs font-medium text-white inline-flex items-center gap-1 cursor-pointer"
                    >
                      <RotateCcw size={12} />
                      <span>3s</span>
                    </button>
                    <button
                      type="button"
                      onClick={() => {
                        if (!isEditingCurrent) ensureEditingTrackPlaying(true);
                        else {
                          const maxMs = durationMs > 0 ? durationMs : Number.MAX_SAFE_INTEGER;
                          const next = Math.min(maxMs, getLivePositionMs() + 3000);
                          seekTo(next);
                          setLiveMs(next);
                        }
                      }}
                      className="px-2 py-1.5 rounded-lg bg-white/[0.06] hover:bg-white/[0.12] border border-white/[0.08] text-xs font-medium text-white inline-flex items-center gap-1 cursor-pointer"
                    >
                      <RotateCw size={12} />
                      <span>3s</span>
                    </button>
                  </div>
                  <div className="flex items-center gap-2">
                    <span className="px-2 py-1 rounded-lg bg-[#FF7A18]/15 border border-[#FF7A18]/40 text-xs font-bold text-[#FF7A18] font-mono-num">
                      {formatLrcTag(liveMs)}
                    </span>
                    {waitingLineIdx !== null && (
                      <button
                        type="button"
                        onClick={() => handleStampLine(waitingLineIdx)}
                        className="h-8 px-2.5 rounded-lg bg-[#4CD964]/20 hover:bg-[#4CD964]/30 border border-[#4CD964]/50 text-xs font-bold text-[#4CD964] inline-flex items-center gap-1 cursor-pointer active:scale-95 transition-transform"
                        title="Gắn thời gian hiện tại vào dòng đang chờ và chuyển xuống dòng tiếp theo"
                      >
                        <Timer size={13} />
                        <span>Gắn dòng chờ</span>
                      </button>
                    )}
                  </div>
                </div>
                <p className="text-[11px] text-[#8B93A1] px-0.5">
                  Bấm <span className="text-[#4CD964] font-semibold">Gắn dòng chờ</span> (hoặc chạm trực tiếp vào dòng nổi sáng) — app sẽ gắn giờ và tự chuyển xuống dòng tiếp theo.
                </p>

                {/* Interactive Tap-Sync Lines */}
                <div className="max-h-[380px] overflow-y-auto rounded-xl bg-white/[0.03] border border-white/[0.08] p-2 flex flex-col gap-1.5">
                  {lyricsText.split(/\r?\n/).map((rawLine, idx) => {
                    const trimmed = rawLine.trim();
                    if (!trimmed) return null;
                    if (isLrcMetaTagLine(trimmed)) {
                      return (
                        <div
                          key={idx}
                          className="px-2.5 py-1 text-[11px] text-[#8B93A1]/70 font-mono-num"
                        >
                          {trimmed}
                        </div>
                      );
                    }
                    const tag = extractLeadingLrcTag(rawLine);
                    const content = stripLeadingLrcTags(rawLine);
                    const isHanLine = hasHan(content);
                    const isPy = !isHanLine && isPinyinLine(content);
                    const isVi = !isHanLine && !isPy && isVietnameseText(content);
                    const isWaiting = waitingLineIdx === idx;
                    const justStamped = lastStampedIdx === idx;

                    return (
                      <div
                        key={idx}
                        ref={(el) => {
                          syncRowRefs.current[idx] = el;
                        }}
                        className={`flex items-center gap-2 rounded-xl px-2 py-2 border transition-colors ${
                          isWaiting
                            ? 'bg-[#4CD964]/12 border-[#4CD964] ring-1 ring-[#4CD964]/45'
                            : justStamped
                              ? 'bg-[#FF7A18]/15 border-[#FF7A18]/50'
                              : 'bg-white/[0.02] hover:bg-white/[0.06] border-white/[0.06]'
                        }`}
                      >
                        <button
                          type="button"
                          onClick={() => handleStampLine(idx)}
                          className={`shrink-0 px-2 py-1 rounded-lg text-[11px] font-semibold font-mono-num cursor-pointer transition-all active:scale-95 ${
                            isWaiting
                              ? 'bg-[#4CD964]/25 border border-[#4CD964]/70 text-[#4CD964]'
                              : tag
                                ? 'bg-[#FF7A18]/20 border border-[#FF7A18]/45 text-[#FF7A18]'
                                : 'bg-white/[0.06] border border-dashed border-white/25 text-[#CFD3D8] hover:border-[#FF7A18]/60 hover:text-white'
                          }`}
                          title="Chạm để gắn thời gian phát hiện tại vào đầu dòng"
                        >
                          {isWaiting ? (tag ? `${tag} • Chờ` : 'Chờ gắn') : tag || '+ Gắn giờ'}
                        </button>
                        <button
                          type="button"
                          onClick={() => handleStampLine(idx)}
                          className={`flex-1 min-w-0 text-left leading-snug cursor-pointer ${
                            isPy
                              ? 'text-xs italic text-[#FFB074]'
                              : isVi
                                ? 'text-xs text-[#CFD3D8]'
                                : 'text-sm text-white font-medium'
                          }`}
                        >
                          {content}
                        </button>
                        {tag && (
                          <button
                            type="button"
                            onClick={() => handleClearLineTag(idx)}
                            className="shrink-0 w-6 h-6 rounded-lg hover:bg-white/10 text-[#8B93A1] hover:text-white flex items-center justify-center cursor-pointer"
                            title="Xoá mốc thời gian của dòng này"
                          >
                            <X size={13} />
                          </button>
                        )}
                      </div>
                    );
                  })}
                </div>
              </div>
            ) : (
              <div>
                <label className="block text-xs text-[#8B93A1] mb-1">
                  Nội dung lời (sửa tay; lời đồng bộ có dạng [mm:ss.xx] dòng lời)
                </label>
                <textarea
                  ref={lyricsAreaRef}
                  rows={14}
                  value={lyricsText}
                  onChange={(e) => {
                    setLyricsText(e.target.value);
                    setLyricsDirty(true);
                  }}
                  onBlur={() => {
                    if (hasHan(lyricsText)) {
                      const enriched = ensurePinyinInLyrics(lyricsText);
                      if (enriched !== lyricsText) {
                        setLyricsText(enriched);
                        setLyricsDirty(true);
                      }
                    }
                  }}
                  className="w-full min-h-[300px] rounded-xl bg-white/[0.04] border border-white/[0.1] p-3 text-sm text-white font-mono-num leading-relaxed focus:border-[#FF7A18] focus:outline-none"
                />
              </div>
            )}

            {/* Translation & Pinyin buttons moved to the end of the Lyrics section */}
            <div className="flex items-center gap-2 overflow-x-auto no-scrollbar pt-2 border-t border-white/[0.07]">
              <GradBtn onClick={() => void runFreeTranslate(lyricsText)}>
                <Languages size={15} />
                <span>Dịch lời (Miễn phí)</span>
              </GradBtn>
              <SoftBtn onClick={() => void runDeepSeek(lyricsText)}>
                <Languages size={15} />
                <span>Pinyin + Dịch (DeepSeek)</span>
              </SoftBtn>
            </div>
          </div>
        </div>
      </div>
    </div>
  );
};
