import { Capacitor } from '@capacitor/core';
import type { LyricResult, TrackSearchResult } from '../types';
import { Chinese, Lrc, foldText, formatViWithCnTag, hasHan, splitViCnTag } from './lrc';

const isNative = () => Capacitor.isNativePlatform();

function upgradeItunesArt(url?: string): { artUrl: string | null; thumbUrl: string | null } {
  if (!url) return { artUrl: null, thumbUrl: null };
  return {
    artUrl: url.replace('100x100bb', '600x600bb'),
    thumbUrl: url,
  };
}

export const Net = {
  async searchTracks(q: string): Promise<TrackSearchResult[]> {
    try {
      if (isNative()) {
        const res = await fetch(
          `https://itunes.apple.com/search?term=${encodeURIComponent(q)}&media=music&entity=song&limit=12`
        );
        if (!res.ok) return [];
        const data = (await res.json()) as {
          results?: Array<{
            trackName?: string;
            artistName?: string;
            collectionName?: string;
            artworkUrl100?: string;
          }>;
        };
        return (data.results ?? []).map((item) => {
          const { artUrl, thumbUrl } = upgradeItunesArt(item.artworkUrl100);
          return {
            title: item.trackName ?? '',
            artist: item.artistName ?? '',
            album: item.collectionName ?? '',
            artUrl,
            thumbUrl,
          };
        });
      }
      const res = await fetch(`/api/itunes?term=${encodeURIComponent(q)}`);
      if (!res.ok) return [];
      const data = (await res.json()) as { results?: TrackSearchResult[] };
      return data.results ?? [];
    } catch {
      return [];
    }
  },

  async searchLoose(q: string): Promise<TrackSearchResult[]> {
    const clean = q.trim();
    if (!clean) return [];
    const noAccent = foldText(clean);
    const words = noAccent.split(/\s+/).filter(Boolean);
    const variants = Array.from(
      new Set([
        clean,
        noAccent,
        ...(words.length > 2 ? [words.slice(0, 2).join(' '), words.slice(-2).join(' ')] : []),
        ...(words.length > 1 ? [words[0]] : []),
      ])
    );

    const seen = new Set<string>();
    const out: TrackSearchResult[] = [];
    for (const v of variants) {
      const list = await this.searchTracks(v);
      for (const t of list) {
        const key = `${t.title}|${t.artist}`;
        if (!seen.has(key)) {
          seen.add(key);
          out.push(t);
        }
      }
      if (out.length >= 14) break;
    }

    const qw = new Set(words.map((w) => w.toLowerCase()));
    const score = (t: TrackSearchResult) => {
      const tw = new Set(foldText(`${t.title} ${t.artist}`).toLowerCase().split(/\s+/));
      let count = 0;
      for (const w of qw) if (tw.has(w)) count++;
      return count;
    };
    return out.sort((a, b) => score(b) - score(a)).slice(0, 12);
  },

  async lyrics(title: string, artist: string, album: string, durationSec: number): Promise<LyricResult | null> {
    try {
      if (isNative()) {
        const cleanTitle = title.replace(/\s*\([^)]*\)/g, '').replace(/\s*\[[^\]]*\]/g, '').trim() || title;
        const params = new URLSearchParams({
          track_name: cleanTitle,
          artist_name: artist,
          ...(album ? { album_name: album } : {}),
          ...(durationSec > 0 ? { duration: String(Math.round(durationSec)) } : {}),
        });
        const direct = await fetch(`https://lrclib.net/api/get?${params.toString()}`);
        if (direct.ok) {
          const item = (await direct.json()) as { syncedLyrics?: string; plainLyrics?: string };
          if (item.syncedLyrics?.trim()) {
            return { text: item.syncedLyrics.trim(), synced: true, source: 'LRCLIB' };
          }
          if (item.plainLyrics?.trim()) {
            return { text: item.plainLyrics.trim(), synced: false, source: 'LRCLIB' };
          }
        }
        const searchParams = new URLSearchParams({
          q: `${cleanTitle} ${artist}`.trim(),
        });
        const sr = await fetch(`https://lrclib.net/api/search?${searchParams.toString()}`);
        if (!sr.ok) return null;
        const arr = (await sr.json()) as Array<{ syncedLyrics?: string; plainLyrics?: string }>;
        const synced = arr.find((x) => x.syncedLyrics?.trim());
        if (synced?.syncedLyrics) {
          return { text: synced.syncedLyrics.trim(), synced: true, source: 'LRCLIB' };
        }
        const plain = arr.find((x) => x.plainLyrics?.trim());
        if (plain?.plainLyrics) {
          return { text: plain.plainLyrics.trim(), synced: false, source: 'LRCLIB' };
        }
        return null;
      }

      const params = new URLSearchParams({
        title,
        artist,
        album,
        duration: String(Math.round(durationSec)),
      });
      const res = await fetch(`/api/lrclib?${params.toString()}`);
      if (!res.ok) return null;
      const data = (await res.json()) as { lyric?: LyricResult | null };
      return data.lyric ?? null;
    } catch {
      return null;
    }
  },

  async lyricsWeb(title: string, artist: string): Promise<{ lyric: LyricResult | null; notes: string }> {
    if (isNative()) {
      return { lyric: null, notes: '' };
    }
    try {
      const params = new URLSearchParams({ title, artist });
      const res = await fetch(`/api/lyricsweb?${params.toString()}`);
      if (!res.ok) return { lyric: null, notes: '' };
      const data = (await res.json()) as { lyric?: LyricResult | null; notes?: string };
      return { lyric: data.lyric ?? null, notes: data.notes ?? '' };
    } catch {
      return { lyric: null, notes: '' };
    }
  },

  async lyricsAll(
    title: string,
    artist: string,
    album: string,
    durationSec: number,
    webSrcEnabled: boolean
  ): Promise<LyricResult | null> {
    const r = await this.lyrics(title, artist, album, durationSec);
    if (r && r.synced) return r;
    if (!webSrcEnabled) return r;
    const web = await this.lyricsWeb(title, artist);
    return web.lyric ?? r;
  },

  async fetchImageBytes(url: string): Promise<Uint8Array | null> {
    try {
      const target =
        url.startsWith('data:') || url.startsWith('blob:') || isNative()
          ? url
          : `/api/image?url=${encodeURIComponent(url)}`;
      const res = await fetch(target);
      if (!res.ok) return null;
      const buf = await res.arrayBuffer();
      return new Uint8Array(buf);
    } catch {
      return null;
    }
  },

  async annotateDeepSeek(text: string, apiKey: string): Promise<{ result: string | null; message: string }> {
    const parsed = Lrc.parse(text);
    const synced = parsed.length > 0;
    if (synced && parsed.some((l) => l.extras.length > 0)) {
      return { result: null, message: 'Lời đã có phiên âm và dịch' };
    }
    const src: Array<{ timeMs: number | null; text: string }> = synced
      ? parsed.map((l) => ({ timeMs: l.timeMs, text: l.text }))
      : text.split(/\r?\n/).map((line) => ({ timeMs: null, text: line.trim() }));

    const hanIdx = src
      .map((item, idx) => (Array.from(item.text).some((ch) => Chinese.isHan(ch)) ? idx : -1))
      .filter((idx) => idx >= 0);

    if (hanIdx.length === 0) {
      return { result: null, message: 'Không có chữ Hán trong lời' };
    }

    const py = new Map<number, string>();
    const vi = new Map<number, string>();

    for (let start = 0; start < hanIdx.length; start += 40) {
      const chunk = hanIdx.slice(start, start + 40);
      const payloadLines = chunk.map((i) => src[i].text);
      try {
        if (isNative()) {
          if (!apiKey.trim()) {
            return { result: null, message: 'Chưa nhập DeepSeek API key trong Cài đặt' };
          }
          const prompt =
            'Với mỗi dòng lời bài hát tiếng Trung được đánh số dưới đây, trả về JSON dạng {"items":[{"pinyin":"...","vi":"..."}]} giữ nguyên thứ tự và số lượng phần tử:\n' +
            payloadLines.map((l, idx) => `${idx + 1}. ${l}`).join('\n');
          const res = await fetch('https://api.deepseek.com/chat/completions', {
            method: 'POST',
            headers: {
              'Content-Type': 'application/json',
              Authorization: `Bearer ${apiKey.trim()}`,
            },
            body: JSON.stringify({
              model: 'deepseek-chat',
              messages: [{ role: 'user', content: prompt }],
              response_format: { type: 'json_object' },
            }),
          });
          if (!res.ok) {
            return { result: null, message: `DeepSeek: HTTP ${res.status}` };
          }
          const json = (await res.json()) as {
            choices?: Array<{ message?: { content?: string } }>;
          };
          const raw = json.choices?.[0]?.message?.content ?? '{}';
          const parsedBody = JSON.parse(raw) as { items?: Array<{ pinyin?: string; vi?: string }> };
          const items = parsedBody.items ?? [];
          chunk.forEach((idx, k) => {
            py.set(idx, items[k]?.pinyin ?? '');
            vi.set(idx, items[k]?.vi ?? '');
          });
        } else {
          const res = await fetch('/api/deepseek', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ key: apiKey.trim(), lines: payloadLines }),
          });
          const data = (await res.json()) as {
            error?: string;
            lines?: Array<{ pinyin: string; vi: string }>;
          };
          if (!res.ok || !data.lines) {
            return { result: null, message: data.error || `DeepSeek: HTTP ${res.status}` };
          }
          chunk.forEach((idx, k) => {
            py.set(idx, data.lines![k]?.pinyin ?? '');
            vi.set(idx, data.lines![k]?.vi ?? '');
          });
        }
      } catch (err) {
        return {
          result: null,
          message: `DeepSeek: lỗi ${err instanceof Error ? err.message : 'kết nối'}`,
        };
      }
    }

    const out: string[] = [];
    src.forEach((p, i) => {
      const prefix = p.timeMs !== null ? Chinese.fmtTag(p.timeMs) : '';
      out.push(`${prefix}${p.text}`);
      if (py.has(i)) {
        const pLine = py.get(i)?.trim();
        const vLine = vi.get(i)?.trim();
        if (pLine) out.push(`${prefix}${pLine}`);
        if (vLine) out.push(`${prefix}${vLine}`);
      }
    });

    return {
      result: out.join('\n').trimEnd(),
      message: 'Đã thêm phiên âm và bản dịch (DeepSeek)',
    };
  },

  async translateZhToVi(text: string): Promise<string> {
    const clean = text.trim();
    if (!clean) return '';
    try {
      if (isNative()) {
        const url =
          `https://translate.googleapis.com/translate_a/single?client=gtx&sl=zh-CN&tl=vi&dt=t&q=${encodeURIComponent(clean)}`;
        const res = await fetch(url);
        if (!res.ok) return '';
        const arr = (await res.json()) as unknown[];
        const segs = Array.isArray(arr[0]) ? (arr[0] as unknown[]) : [];
        return segs
          .map((s) => (Array.isArray(s) && typeof s[0] === 'string' ? s[0] : ''))
          .join('')
          .trim();
      }
      const res = await fetch(`/api/translate?sl=zh-CN&tl=vi&q=${encodeURIComponent(clean)}`);
      if (!res.ok) return '';
      const data = (await res.json()) as { translated?: string };
      return (data.translated ?? '').trim();
    } catch {
      return '';
    }
  },

  async localizeZhTrackMeta(
    rawTitle: string,
    rawArtist: string
  ): Promise<{
    isChinese: boolean;
    tagTitle: string;
    tagArtist: string;
    fileTitle: string;
    fileArtist: string;
  }> {
    const isCorrupt = (v: string) =>
      /[\uFFFD\u2200-\u27BF\uE000-\uF8FF\u0000-\u001F\u007F-\u009F]/.test(v);
    const safeTitle = isCorrupt(rawTitle) ? '' : rawTitle;
    const safeArtist = isCorrupt(rawArtist) ? '' : rawArtist;
    const tSplit = splitViCnTag(safeTitle);
    const aSplit = splitViCnTag(safeArtist);
    const isChinese = hasHan(safeTitle) || hasHan(safeArtist);
    if (!isChinese) {
      return {
        isChinese: false,
        tagTitle: safeTitle.trim(),
        tagArtist: safeArtist.trim(),
        fileTitle: safeTitle.trim(),
        fileArtist: safeArtist.trim(),
      };
    }

    const cnTitle = tSplit.cn || (hasHan(tSplit.vi) ? tSplit.vi : '');
    const cnArtist = aSplit.cn || (hasHan(aSplit.vi) ? aSplit.vi : '');

    let viTitle = tSplit.vi && !hasHan(tSplit.vi) ? tSplit.vi : '';
    let viArtist = aSplit.vi && !hasHan(aSplit.vi) ? aSplit.vi : '';

    if (!viTitle && cnTitle) {
      viTitle = (await this.translateZhToVi(cnTitle)) || cnTitle;
    }
    if (!viArtist && cnArtist) {
      viArtist = (await this.translateZhToVi(cnArtist)) || cnArtist;
    }

    const fileTitle = viTitle || rawTitle.trim();
    const fileArtist = viArtist || rawArtist.trim();
    const tagTitle = cnTitle ? formatViWithCnTag(fileTitle, cnTitle) : fileTitle;
    const tagArtist = cnArtist ? formatViWithCnTag(fileArtist, cnArtist) : fileArtist;

    return {
      isChinese: true,
      tagTitle,
      tagArtist,
      fileTitle,
      fileArtist,
    };
  },

  async annotateFreeZhToVi(text: string): Promise<{ result: string | null; message: string }> {
    const parsed = Lrc.parse(text);
    const synced = parsed.length > 0;
    if (synced && parsed.some((l) => l.extras.length > 0)) {
      return { result: null, message: 'Lời đã có bản dịch' };
    }
    const src: Array<{ timeMs: number | null; text: string }> = synced
      ? parsed.map((l) => ({ timeMs: l.timeMs, text: l.text }))
      : text.split(/\r?\n/).map((line) => ({ timeMs: null, text: line.trim() }));

    const hanIdx = src
      .map((item, idx) => (Array.from(item.text).some((ch) => Chinese.isHan(ch)) ? idx : -1))
      .filter((idx) => idx >= 0);

    if (hanIdx.length === 0) {
      return { result: null, message: 'Không có chữ Hán trong lời' };
    }

    const viMap = new Map<number, string>();
    for (let start = 0; start < hanIdx.length; start += 18) {
      const chunk = hanIdx.slice(start, start + 18);
      const joined = chunk.map((idx) => src[idx].text).join('\n');
      const translatedBlock = await this.translateZhToVi(joined);
      const split = translatedBlock ? translatedBlock.split(/\r?\n/) : [];
      if (split.length === chunk.length) {
        chunk.forEach((idx, k) => {
          const lineVi = split[k]?.trim() ?? '';
          if (lineVi && lineVi !== src[idx].text) viMap.set(idx, lineVi);
        });
      } else {
        await Promise.all(
          chunk.map(async (idx) => {
            const lineVi = (await this.translateZhToVi(src[idx].text)).trim();
            if (lineVi && lineVi !== src[idx].text) viMap.set(idx, lineVi);
          })
        );
      }
    }

    if (viMap.size === 0) {
      return { result: null, message: 'Không dịch được lời tiếng Trung lúc này' };
    }

    const out: string[] = [];
    src.forEach((p, i) => {
      const prefix = p.timeMs !== null ? Chinese.fmtTag(p.timeMs) : '';
      out.push(`${prefix}${p.text}`);
      const vLine = viMap.get(i)?.trim();
      if (vLine) out.push(`${prefix}${vLine}`);
    });

    return {
      result: out.join('\n').trimEnd(),
      message: 'Đã dịch lời tiếng Trung sang tiếng Việt',
    };
  },
};
