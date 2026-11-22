import type { LrcLine, Proposal, TagState } from '../types';

const LRC_TAG_RE = /\[(\d{1,3}):(\d{1,2})(?:[.:,](\d{1,3}))?\]/g;

export function fmtTime(ms: number): string {
  const s = Math.max(0, Math.floor(ms / 1000));
  const m = Math.floor(s / 60);
  const rem = s % 60;
  return `${m}:${String(rem).padStart(2, '0')}`;
}

export const Lrc = {
  parse(text: string): LrcLine[] {
    const out: LrcLine[] = [];
    for (const line of text.split(/\r?\n/)) {
      const matches = [...line.matchAll(LRC_TAG_RE)];
      if (matches.length === 0) continue;
      const last = matches[matches.length - 1];
      const content = line.slice((last.index ?? 0) + last[0].length).trim();
      for (const m of matches) {
        const min = Number(m[1]);
        const sec = Number(m[2]);
        const fr = m[3] ?? '';
        const frac = fr === '' ? 0 : Number(fr.padEnd(3, '0').slice(0, 3));
        out.push({
          timeMs: min * 60000 + sec * 1000 + frac,
          text: content,
          extras: [],
        });
      }
    }
    out.sort((a, b) => a.timeMs - b.timeMs);
    const merged: LrcLine[] = [];
    for (const l of out) {
      const prev = merged[merged.length - 1];
      if (prev && prev.timeMs === l.timeMs && prev.text.trim() !== '' && l.text.trim() !== '') {
        prev.extras = [...prev.extras, l.text];
      } else {
        merged.push(l);
      }
    }
    return merged;
  },

  shift(text: string, deltaMs: number): string {
    return text.replace(LRC_TAG_RE, (_full, m1: string, m2: string, m3?: string) => {
      const min = Number(m1);
      const sec = Number(m2);
      const fr = m3 ?? '';
      const frac = fr === '' ? 0 : Number(fr.padEnd(3, '0').slice(0, 3));
      const t = Math.max(0, min * 60000 + sec * 1000 + frac + deltaMs);
      const nm = Math.floor(t / 60000);
      const ns = Math.floor(t / 1000) % 60;
      const ncs = Math.floor((t % 1000) / 10);
      return `[${String(nm).padStart(2, '0')}:${String(ns).padStart(2, '0')}.${String(ncs).padStart(2, '0')}]`;
    });
  },

  kind(text: string): 0 | 1 | 2 {
    if (!text.trim()) return 0;
    return this.parse(text).length > 0 ? 2 : 1;
  },
};

export const Chinese = {
  isHan(ch: string): boolean {
    const code = ch.charCodeAt(0);
    return (code >= 0x4e00 && code <= 0x9fff) || (code >= 0x3400 && code <= 0x4dbf);
  },

  isChinese(text: string): boolean {
    let letters = 0;
    let han = 0;
    let kana = 0;
    for (const ch of text) {
      if (/\p{L}/u.test(ch)) letters++;
      if (this.isHan(ch)) han++;
      const c = ch.charCodeAt(0);
      if (c >= 0x3040 && c <= 0x30ff) kana++;
    }
    if (letters === 0) return false;
    return han >= 6 && Math.floor((han * 100) / letters) >= 40 && kana * 10 < han;
  },

  fmtTag(ms: number): string {
    const m = Math.floor(ms / 60000);
    const s = Math.floor(ms / 1000) % 60;
    const cs = Math.floor((ms % 1000) / 10);
    return `[${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}.${String(cs).padStart(2, '0')}]`;
  },
};

const VIETNAMESE_CHARS =
  'ăâđêôơưĂÂĐÊÔƠƯạảãấầẩẫậắằẳẵặẹẻẽếềểễệỉĩịọỏốồổỗộớờởỡợụủứừửữựỳỵỷỹ';

export function isVietnameseText(s: string): boolean {
  for (const ch of s) {
    if (VIETNAMESE_CHARS.includes(ch)) return true;
  }
  return false;
}

export function foldText(s: string): string {
  return s
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .replace(/đ/g, 'd')
    .replace(/Đ/g, 'D');
}

export function sortKey(s: string): string {
  return foldText(s.trim()).toLowerCase();
}

export function foldSearchKey(x: string): string {
  return foldText(x.toLowerCase())
    .replace(/[^a-z0-9 ]/g, ' ')
    .replace(/\s+/g, ' ')
    .trim();
}

export function letterOf(s: string): string {
  const c = foldText(s.trim()).charAt(0).toUpperCase();
  return c >= 'A' && c <= 'Z' ? c : '#';
}

export function alphaIndex(keys: string[]): Array<[string, number]> {
  const out: Array<[string, number]> = [];
  const seen = new Set<string>();
  keys.forEach((k, i) => {
    const c = letterOf(k);
    if (!seen.has(c)) {
      seen.add(c);
      out.push([c, i]);
    }
  });
  return out;
}

export function normCompare(s: string): string {
  return foldText(s.trim())
    .toLowerCase()
    .replace(/[^\p{L}\p{N}]/gu, '');
}

export function splitCamelCase(s: string): string {
  return s
    .replace(/([\p{Ll}\p{N}])(\p{Lu})/gu, '$1 $2')
    .replace(/(\p{Lu}+)(\p{Lu}\p{Ll})/gu, '$1 $2')
    .replace(/\s+/g, ' ')
    .trim();
}

export function similar(a: string, b: string): boolean {
  const x = normCompare(a);
  const y = normCompare(b);
  if (!x || !y) return false;
  if (x === y) return true;
  const minLen = Math.min(x.length, y.length);
  const bothHan = hasHan(x) && hasHan(y);
  if (bothHan) {
    return minLen >= 2 && (x.includes(y) || y.includes(x));
  }
  return minLen >= 3 && (x.includes(y) || y.includes(x));
}

export function guessFromPath(path: string): { artist: string; title: string } {
  const base = path.split('/').pop() ?? path;
  let noExt = base.replace(/\.[^.]+$/, '');
  noExt = noExt
    .replace(/\s*\[[^\]]*(?:kbps|mp3|flac|lossless|320|128|m4a)[^\]]*\]/gi, '')
    .replace(/__\d{2,4}$/i, '')
    .replace(/[-_]\d{5,}$/, '')
    .replace(/^\d+[.\-\s]+/, '')
    .trim();

  const normalizeSegment = (seg: string): string => {
    const spaced = seg.replace(/_/g, ' ').replace(/\s+/g, ' ').trim();
    if (!spaced) return '';
    return spaced
      .split(/\s+/)
      .map((tok) => (/^[\p{L}\p{N}]+$/u.test(tok) && !hasHan(tok) ? splitCamelCase(tok) : tok))
      .join(' ')
      .replace(/\s+/g, ' ')
      .trim();
  };

  let rawLeft = '';
  let rawRight = '';
  const dblUnder = noExt.indexOf('__');
  const spacedDash = noExt.indexOf(' - ');
  if (spacedDash >= 0) {
    rawLeft = noExt.slice(0, spacedDash);
    rawRight = noExt.slice(spacedDash + 3);
  } else if (dblUnder >= 0) {
    rawLeft = noExt.slice(0, dblUnder);
    rawRight = noExt.slice(dblUnder + 2);
  } else {
    const plainDash = noExt.indexOf('-');
    if (plainDash > 0 && plainDash < noExt.length - 1) {
      rawLeft = noExt.slice(0, plainDash);
      rawRight = noExt.slice(plainDash + 1);
    }
  }

  if (rawLeft && rawRight) {
    // Most Zing/NCT/CSN filenames follow "Title - Artist", while some use "Artist - Title".
    // Put right side as artist and left side as title; suggestion scoring handles both directions cleanly.
    return {
      title: normalizeSegment(rawLeft),
      artist: normalizeSegment(rawRight.replace(/__/g, ' ')),
    };
  }
  return { artist: '', title: normalizeSegment(noExt.replace(/__/g, ' ')) };
}

export function missingTagsOf(st: TagState): string[] {
  const m: string[] = [];
  if (!st.title.trim()) m.push('tên bài');
  if (!st.artist.trim()) m.push('nghệ sĩ');
  if (!st.album.trim()) m.push('album');
  if (!st.hasCover) m.push('bìa');
  if (st.lyricKind === 0) m.push('lời');
  else if (st.lyricKind === 1) m.push('lời đồng bộ');
  return m;
}

export function proposalSummary(p: Proposal): string {
  const s: string[] = [];
  if (p.title) s.push(`tên bài: ${p.title}`);
  if (p.artist) s.push(`nghệ sĩ: ${p.artist}`);
  if (p.album) s.push(`album: ${p.album}`);
  if (p.artUrl) s.push('bìa album');
  if (p.lyrics) s.push(p.lyrics.synced ? 'lời đồng bộ' : 'lời thường');
  return 'Thêm ' + s.join(', ');
}

export function hasHan(text: string): boolean {
  return Array.from(text).some((ch) => Chinese.isHan(ch));
}

export function splitViCnTag(raw: string): { vi: string; cn: string } {
  const trimmed = raw.trim();
  const paren = trimmed.match(/^(.+?)\s*\(([^()]+)\)\s*$/);
  if (paren && hasHan(paren[2]) && !hasHan(paren[1])) {
    return { vi: paren[1].trim(), cn: paren[2].trim() };
  }
  const slash = trimmed.match(/^(.+?)\s*\/\s*(.+)$/);
  if (slash) {
    if (hasHan(slash[2]) && !hasHan(slash[1])) {
      return { vi: slash[1].trim(), cn: slash[2].trim() };
    }
    if (hasHan(slash[1]) && !hasHan(slash[2])) {
      return { vi: slash[2].trim(), cn: slash[1].trim() };
    }
  }
  if (hasHan(trimmed)) {
    return { vi: '', cn: trimmed };
  }
  return { vi: trimmed, cn: '' };
}

export function toTitleCaseWords(text: string): string {
  const trimmed = text.trim();
  if (!trimmed) return '';
  return trimmed.replace(/(^|[^\p{L}\p{N}'’])(\p{L})/gu, (_m, sep: string, ch: string) => {
    return `${sep}${ch.toLocaleUpperCase('vi-VN')}`;
  });
}

export function formatViWithCnTag(vi: string, cn: string): string {
  const v = toTitleCaseWords(vi);
  const c = cn.trim();
  if (!c) return v;
  if (!v || v.toLowerCase() === c.toLowerCase()) return c;
  if (v.includes(c)) return v;
  return `${v} (${c})`;
}

export function sanitizeAudioFileBase(name: string): string {
  return name
    .replace(/[\\/:*?"<>|]/g, '_')
    .replace(/\s+/g, ' ')
    .trim();
}

