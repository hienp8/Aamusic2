import type { LyricResult, TrackSearchResult } from '../types';
import { Chinese, Lrc, foldText } from './lrc';

export const Net = {
  async searchTracks(q: string): Promise<TrackSearchResult[]> {
    try {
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
      const proxied = url.startsWith('data:') || url.startsWith('blob:') ? url : `/api/image?url=${encodeURIComponent(url)}`;
      const res = await fetch(proxied);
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
