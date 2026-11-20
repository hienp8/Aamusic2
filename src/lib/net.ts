import { Capacitor } from '@capacitor/core';
import type { LyricResult, TrackSearchResult } from '../types';
import { Chinese, Lrc, foldText } from './lrc';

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
};
