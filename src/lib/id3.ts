export interface ParsedAudioTags {
  title: string;
  artist: string;
  album: string;
  lyrics: string;
  coverBytes: Uint8Array | null;
  coverMime: string;
  durationMs: number;
}

function readSynchsafe(b: Uint8Array, off: number): number {
  return ((b[off] & 0x7f) << 21) | ((b[off + 1] & 0x7f) << 14) | ((b[off + 2] & 0x7f) << 7) | (b[off + 3] & 0x7f);
}

function writeSynchsafe(val: number): [number, number, number, number] {
  return [(val >> 21) & 0x7f, (val >> 14) & 0x7f, (val >> 7) & 0x7f, val & 0x7f];
}

function readUint32BE(b: Uint8Array, off: number): number {
  return ((b[off] << 24) | (b[off + 1] << 16) | (b[off + 2] << 8) | b[off + 3]) >>> 0;
}

function writeUint32BE(val: number): [number, number, number, number] {
  return [(val >>> 24) & 0xff, (val >>> 16) & 0xff, (val >>> 8) & 0xff, val & 0xff];
}

function trimTrailingNul(bytes: Uint8Array): Uint8Array {
  let end = bytes.length;
  while (end > 0 && bytes[end - 1] === 0) end--;
  return bytes.subarray(0, end);
}

function hasCjk(str: string): boolean {
  for (let i = 0; i < str.length; i++) {
    const c = str.charCodeAt(i);
    if ((c >= 0x4e00 && c <= 0x9fff) || (c >= 0x3400 && c <= 0x4dbf) || (c >= 0x3000 && c <= 0x303f)) {
      return true;
    }
  }
  return false;
}

function tryDecodeStrict(encoding: string, bytes: Uint8Array): string | null {
  try {
    return new TextDecoder(encoding, { fatal: true }).decode(bytes);
  } catch {
    return null;
  }
}

function decodeBytesSmart(rawBytes: Uint8Array, isLyrics = false): string {
  const bytes = trimTrailingNul(rawBytes);
  if (bytes.length === 0) return '';
  if (bytes.length >= 2 && ((bytes[0] === 0xff && bytes[1] === 0xfe) || (bytes[0] === 0xfe && bytes[1] === 0xff))) {
    const encName = bytes[0] === 0xfe ? 'utf-16be' : 'utf-16le';
    const raw16 = new TextDecoder(encName).decode(bytes.slice(2));
    const cleaned = isLyrics ? raw16.replace(/\0/g, '').replace(/\ufeff/g, '') : raw16.split('\0')[0];
    return recoverMojibake(cleaned.trim());
  }
  if (bytes.length >= 4) {
    let evenZero = 0;
    let oddZero = 0;
    const pairs = Math.floor(bytes.length / 2);
    for (let i = 0; i + 1 < bytes.length; i += 2) {
      if (bytes[i] === 0 && bytes[i + 1] !== 0) evenZero++;
      if (bytes[i + 1] === 0 && bytes[i] !== 0) oddZero++;
    }
    if ((evenZero >= Math.max(2, Math.floor(pairs / 2)) && oddZero === 0) ||
        (oddZero >= Math.max(2, Math.floor(pairs / 2)) && evenZero === 0)) {
      const encName = evenZero > oddZero ? 'utf-16be' : 'utf-16le';
      const raw16 = new TextDecoder(encName).decode(bytes);
      const cleaned = isLyrics ? raw16.replace(/\0/g, '').replace(/\ufeff/g, '') : raw16.split('\0')[0];
      return recoverMojibake(cleaned.trim());
    }
  }
  let hasHigh = false;
  for (let i = 0; i < bytes.length; i++) {
    if (bytes[i] >= 0x80) {
      hasHigh = true;
      break;
    }
  }
  const cleanStr = (s: string) => (isLyrics ? s.replace(/\0/g, '').replace(/\ufeff/g, '').trim() : s.split('\0')[0].trim());
  if (!hasHigh) {
    return cleanStr(new TextDecoder('ascii').decode(bytes));
  }

  const utf8 = tryDecodeStrict('utf-8', bytes);
  if (utf8 !== null && !utf8.includes('\ufffd')) {
    return cleanStr(utf8);
  }

  const gb = tryDecodeStrict('gb18030', bytes);
  if (gb !== null && !gb.includes('\ufffd') && hasCjk(gb)) {
    return cleanStr(gb);
  }

  const win1258 = tryDecodeStrict('windows-1258', bytes);
  if (win1258 !== null) return cleanStr(win1258);

  return cleanStr(new TextDecoder('iso-8859-1').decode(bytes));
}

function recoverMojibake(str: string): string {
  if (!str) return str;
  let hasSymbolLatin1 = false;
  let hasHigh = false;
  for (let i = 0; i < str.length; i++) {
    const c = str.charCodeAt(i);
    if (c > 0xff) return str;
    if (c >= 0x80) {
      hasHigh = true;
      if (
        (c >= 0x80 && c <= 0xbf) ||
        c === 0xc3 ||
        c === 0xc4 ||
        c === 0xc5 ||
        c === 0xc6 ||
        c === 0xe1
      ) {
        hasSymbolLatin1 = true;
      }
    }
  }
  if (!hasHigh || !hasSymbolLatin1) return str;
  const raw = new Uint8Array(str.length);
  for (let i = 0; i < str.length; i++) {
    raw[i] = str.charCodeAt(i) & 0xff;
  }
  const utf8 = tryDecodeStrict('utf-8', raw);
  if (utf8 !== null && !utf8.includes('\ufffd')) return utf8;
  // Also recover GB18030 stored as Latin-1 chars when 0x80..0xBF symbols appear (e.g. "¿Õ" -> "空")
  let hasPureSymbol = false;
  for (let i = 0; i < raw.length; i++) {
    if (raw[i] >= 0x80 && raw[i] <= 0xbf) {
      hasPureSymbol = true;
      break;
    }
  }
  if (hasPureSymbol) {
    const gb = tryDecodeStrict('gb18030', raw);
    if (gb !== null && !gb.includes('\ufffd') && hasCjk(gb)) return gb;
  }
  return str;
}

function decodeText(
  encoding: number,
  bytes: Uint8Array,
  isLyrics = false,
  fallbackUtf16?: 'utf-16le' | 'utf-16be'
): string {
  if (bytes.length === 0) return '';
  const finalize = (raw: string) => {
    const noBom = raw.replace(/\ufeff/g, '');
    const cut = isLyrics ? noBom.replace(/\0/g, '') : noBom.split('\0')[0];
    return cut.trim();
  };
  try {
    if (encoding === 0) {
      return decodeBytesSmart(bytes, isLyrics);
    }
    if (encoding === 1) {
      let decoded = '';
      if (bytes.length >= 2 && bytes[0] === 0xff && bytes[1] === 0xfe) {
        decoded = finalize(new TextDecoder('utf-16le').decode(bytes.slice(2)));
      } else if (bytes.length >= 2 && bytes[0] === 0xfe && bytes[1] === 0xff) {
        decoded = finalize(new TextDecoder('utf-16be').decode(bytes.slice(2)));
      } else {
        let evenZeros = 0;
        let oddZeros = 0;
        for (let i = 0; i + 1 < bytes.length; i += 2) {
          if (bytes[i] === 0 && bytes[i + 1] !== 0) evenZeros++;
          if (bytes[i + 1] === 0 && bytes[i] !== 0) oddZeros++;
        }
        const encName =
          evenZeros !== oddZeros
            ? evenZeros > oddZeros
              ? 'utf-16be'
              : 'utf-16le'
            : fallbackUtf16 ?? 'utf-16le';
        decoded = finalize(new TextDecoder(encName).decode(bytes));
      }
      return recoverMojibake(decoded);
    }
    if (encoding === 2) {
      return recoverMojibake(finalize(new TextDecoder('utf-16be').decode(bytes)));
    }
    return finalize(new TextDecoder('utf-8').decode(bytes));
  } catch {
    return finalize(new TextDecoder('utf-8', { fatal: false }).decode(bytes));
  }
}

function findNullTerminator(data: Uint8Array, start: number, encoding: number): number {
  if (encoding === 1 || encoding === 2) {
    let i = start;
    while (i + 1 < data.length && !(data[i] === 0 && data[i + 1] === 0)) i += 2;
    return i < data.length - 1 ? i + 2 : data.length;
  }
  let i = start;
  while (i < data.length && data[i] !== 0) i++;
  return i < data.length ? i + 1 : data.length;
}

function hasNonNullBytes(data: Uint8Array, start: number): boolean {
  for (let i = start; i < data.length; i++) {
    if (data[i] !== 0) return true;
  }
  return false;
}

function parseUslt(data: Uint8Array): string {
  if (data.length < 5) return '';
  const enc = data[0];
  let i = 4; // encoding (1) + language (3)
  let hintedUtf16: 'utf-16le' | 'utf-16be' | undefined;
  if (enc === 1 || enc === 2) {
    const startsBom =
      i + 1 < data.length &&
      ((data[i] === 0xff && data[i + 1] === 0xfe) || (data[i] === 0xfe && data[i + 1] === 0xff));
    if (startsBom && i + 3 < data.length && data[i + 2] === 0 && data[i + 3] === 0) {
      hintedUtf16 = data[i] === 0xfe ? 'utf-16be' : 'utf-16le';
      i += 4;
      if (
        i + 2 < data.length &&
        data[i] === 0 &&
        ((data[i + 1] === 0xff && data[i + 2] === 0xfe) || (data[i + 1] === 0xfe && data[i + 2] === 0xff))
      ) {
        i += 1;
      }
    } else if (startsBom) {
      const next = findNullTerminator(data, i, enc);
      if (next < data.length && hasNonNullBytes(data, next) && next - i <= 96) {
        const maybeDesc = decodeText(enc, data.slice(i, Math.max(i, next - 2)), false);
        if (!/[\r\n]/.test(maybeDesc) && !/\[\d{1,3}:\d{1,2}/.test(maybeDesc)) {
          hintedUtf16 = data[i] === 0xfe ? 'utf-16be' : 'utf-16le';
          i = next;
        }
      }
    } else if (
      i + 2 < data.length &&
      data[i] === 0 &&
      ((data[i + 1] === 0xff && data[i + 2] === 0xfe) || (data[i + 1] === 0xfe && data[i + 2] === 0xff))
    ) {
      i += 1;
    } else if (i + 1 < data.length && data[i] === 0 && data[i + 1] === 0) {
      i += 2;
    } else {
      const next = findNullTerminator(data, i, enc);
      if (next < data.length && hasNonNullBytes(data, next)) {
        i = next;
      } else {
        const scanLimit = Math.min(data.length - 3, i + 96);
        for (let k = i; k <= scanLimit; k++) {
          if (
            data[k] === 0 &&
            ((data[k + 1] === 0xff && data[k + 2] === 0xfe) ||
              (data[k + 1] === 0xfe && data[k + 2] === 0xff))
          ) {
            i = k + 1;
            break;
          }
        }
      }
    }
  } else {
    if (data[i] === 0x5b || data[i] === 0x0a || data[i] === 0x0d) {
      // Missing descriptor on enc 0/3 when text starts directly with LRC bracket/newline
    } else if (data[i] === 0) {
      while (i < data.length && data[i] === 0 && i < 16) i++;
    } else {
      const next = findNullTerminator(data, i, enc);
      if (next < data.length && hasNonNullBytes(data, next)) {
        const prefix = decodeBytesSmart(data.slice(i, Math.max(i, next - 1)), false);
        if (prefix.length <= 64 && !/[\r\n]/.test(prefix) && !/\[\d{1,3}:\d{1,2}/.test(prefix)) {
          i = next;
        }
      }
    }
  }
  if (i >= data.length) return '';
  return decodeText(enc, data.slice(i), true, hintedUtf16);
}

function parseSylt(data: Uint8Array): string {
  // enc(1) + lang(3) + timestampFormat(1) + contentType(1) + descriptor + entries(text\0 + uint32)
  if (data.length < 8) return '';
  const enc = data[0];
  const tsFormat = data[4]; // 1 = MPEG frames, 2 = milliseconds
  let i = findNullTerminator(data, 6, enc);
  const lines: string[] = [];
  while (i < data.length) {
    const textEnd = findNullTerminator(data, i, enc);
    const termLen = enc === 1 || enc === 2 ? 2 : 1;
    const rawSlice = data.slice(i, Math.max(i, textEnd - termLen));
    const txt = decodeText(enc, rawSlice).replace(/[\r\n]+/g, ' ').trim();
    i = textEnd;
    if (i + 4 > data.length) break;
    const rawTs = readUint32BE(data, i);
    i += 4;
    const ms = tsFormat === 1 ? Math.round(rawTs * 26.122) : rawTs;
    if (txt) {
      const m = Math.floor(ms / 60000);
      const s = Math.floor(ms / 1000) % 60;
      const cs = Math.floor((ms % 1000) / 10);
      lines.push(`[${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}.${String(cs).padStart(2, '0')}]${txt}`);
    }
  }
  return lines.join('\n');
}

function parseTxxx(data: Uint8Array): { desc: string; value: string } | null {
  if (data.length < 2) return null;
  const enc = data[0];
  const descEnd = findNullTerminator(data, 1, enc);
  const termLen = enc === 1 || enc === 2 ? 2 : 1;
  const desc = decodeText(enc, data.slice(1, Math.max(1, descEnd - termLen)), false).trim();
  const isLyricDesc = desc.toUpperCase().includes('LYRIC') || desc.toUpperCase().includes('LRC');
  const value = descEnd < data.length ? decodeText(enc, data.slice(descEnd), isLyricDesc).trim() : '';
  return { desc, value };
}

function parseApic(data: Uint8Array): { mime: string; bytes: Uint8Array } | null {
  if (data.length < 6) return null;
  const enc = data[0];
  let i = 1;
  while (i < data.length && data[i] !== 0) i++;
  const mime = new TextDecoder('ascii').decode(data.slice(1, i)) || 'image/jpeg';
  i += 2; // null + picture type
  i = findNullTerminator(data, i, enc);
  if (i >= data.length) return null;
  return { mime: mime.includes('/') ? mime : 'image/jpeg', bytes: data.slice(i) };
}

function undoUnsync(bytes: Uint8Array): Uint8Array {
  const out: number[] = [];
  for (let i = 0; i < bytes.length; i++) {
    out.push(bytes[i]);
    if (bytes[i] === 0xff && i + 1 < bytes.length && bytes[i + 1] === 0x00) {
      i++;
    }
  }
  return new Uint8Array(out);
}

function pickBetterLyrics(cur: string | undefined, next: string): string | undefined {
  const n = next.trim();
  if (!n) return cur;
  if (!cur) return n;
  const hasSync = (t: string) => /\[\d{1,3}:\d{1,2}(?:[.:]\d{1,3})?\]/.test(t);
  if (!hasSync(cur) && hasSync(n)) return n;
  if (hasSync(cur) === hasSync(n) && n.length > cur.length) return n;
  return cur;
}

function isValidFrameIdAt(b: Uint8Array, pos: number, len = 4): boolean {
  if (pos + len > b.length) return false;
  if (b[pos] === 0 && b[pos + 1] === 0 && b[pos + 2] === 0) return true;
  for (let i = 0; i < len; i++) {
    const c = b[pos + i];
    const ok = (c >= 0x41 && c <= 0x5a) || (c >= 0x30 && c <= 0x39);
    if (!ok) return false;
  }
  return true;
}

function parseV22Pic(data: Uint8Array): { mime: string; bytes: Uint8Array } | null {
  if (data.length < 7) return null;
  const enc = data[0];
  const fmt = String.fromCharCode(data[1], data[2], data[3]).toUpperCase();
  const mime = fmt === 'PNG' ? 'image/png' : 'image/jpeg';
  // data[4] is picture type; descriptor starts at 5
  const start = findNullTerminator(data, 5, enc);
  if (start >= data.length) return null;
  return { mime, bytes: data.slice(start) };
}

function parseId3v2FramesFromBody(
  body: Uint8Array,
  ver: number,
  flags: number,
  perFrameUnsync: boolean
): Partial<ParsedAudioTags> {
  const end = body.length;
  let pos = 0;

  const out: Partial<ParsedAudioTags> = {};
  if (ver === 2) {
    while (pos + 6 <= end) {
      if (body[pos] === 0) break;
      const id = String.fromCharCode(body[pos], body[pos + 1], body[pos + 2]);
      const size = (body[pos + 3] << 16) | (body[pos + 4] << 8) | body[pos + 5];
      if (size === 0) {
        pos += 6;
        continue;
      }
      if (size < 0 || pos + 6 + size > end) break;
      let data: Uint8Array = body.slice(pos + 6, pos + 6 + size);
      if (perFrameUnsync) data = undoUnsync(data);
      pos += 6 + size;
      if (id === 'TT2' && data.length > 1 && !out.title) out.title = decodeText(data[0], data.slice(1)).trim();
      else if (id === 'TP1' && data.length > 1 && !out.artist) out.artist = decodeText(data[0], data.slice(1)).trim();
      else if (id === 'TAL' && data.length > 1 && !out.album) out.album = decodeText(data[0], data.slice(1)).trim();
      else if (id === 'ULT') out.lyrics = pickBetterLyrics(out.lyrics, parseUslt(data));
      else if (id === 'PIC' && !out.coverBytes) {
        const pic = parseV22Pic(data);
        if (pic && pic.bytes.length > 0) {
          out.coverBytes = pic.bytes;
          out.coverMime = pic.mime;
        }
      }
    }
    return out;
  }

  // Extended header (v2.3 / v2.4)
  if (flags & 0x40) {
    if (ver === 4 && pos + 4 <= end) {
      pos += Math.max(4, readSynchsafe(body, pos));
    } else if (pos + 4 <= end) {
      pos += 4 + readUint32BE(body, pos);
    }
  }

  while (pos + 10 <= end) {
    if (body[pos] === 0) {
      let z = 0;
      while (pos + z < end && body[pos + z] === 0 && z < 64) z++;
      if (z >= 64 || pos + z + 10 > end || !isValidFrameIdAt(body, pos + z)) break;
      pos += z;
      continue;
    }
    const id = String.fromCharCode(body[pos], body[pos + 1], body[pos + 2], body[pos + 3]);
    const validSynchsafe = ((body[pos + 4] | body[pos + 5] | body[pos + 6] | body[pos + 7]) & 0x80) === 0;
    const synchSize = readSynchsafe(body, pos + 4);
    const beSize = readUint32BE(body, pos + 4);
    let size = ver === 4 && validSynchsafe ? synchSize : beSize;
    const frameFlags = (body[pos + 8] << 8) | body[pos + 9];
    if (ver === 4) {
      if (size <= 0 || pos + 10 + size > end) {
        if (beSize > 0 && pos + 10 + beSize <= end) size = beSize;
      } else if (validSynchsafe && synchSize !== beSize) {
        const synchOk = pos + 10 + synchSize === end || isValidFrameIdAt(body, pos + 10 + synchSize);
        const beOk =
          beSize > 0 &&
          pos + 10 + beSize <= end &&
          (pos + 10 + beSize === end || isValidFrameIdAt(body, pos + 10 + beSize));
        if (!synchOk && beOk) size = beSize;
      }
    }
    if (size === 0) {
      pos += 10;
      continue;
    }
    if (size < 0 || pos + 10 + size > end) break;
    let data: Uint8Array = body.slice(pos + 10, pos + 10 + size);
    if ((ver === 4 && (frameFlags & 0x02) !== 0) || perFrameUnsync) {
      data = undoUnsync(data);
    }
    if (ver === 4 && data.length > 0) {
      let skip = 0;
      if ((frameFlags & 0x40) !== 0) skip += 1;
      if ((frameFlags & 0x01) !== 0 && (frameFlags & 0x08) === 0 && data.length - skip > 4 && data[skip + 4] <= 3) {
        skip += 4;
      }
      if (skip > 0 && skip < data.length) data = data.slice(skip);
    }
    pos += 10 + size;

    if (id === 'TIT2' && data.length > 1) out.title = decodeText(data[0], data.slice(1)).trim();
    else if (id === 'TPE1' && data.length > 1) out.artist = decodeText(data[0], data.slice(1)).trim();
    else if (id === 'TALB' && data.length > 1) out.album = decodeText(data[0], data.slice(1)).trim();
    else if (id === 'USLT') out.lyrics = pickBetterLyrics(out.lyrics, parseUslt(data));
    else if (id === 'SYLT') out.lyrics = pickBetterLyrics(out.lyrics, parseSylt(data));
    else if (id === 'COMM') {
      const txt = parseUslt(data).trim();
      if (/\[\d{1,3}:\d{1,2}(?:[.:]\d{1,3})?\]/.test(txt) || (txt.split('\n').length >= 6 && txt.length >= 80)) {
        out.lyrics = pickBetterLyrics(out.lyrics, txt);
      }
    } else if (id === 'TXXX') {
      const kv = parseTxxx(data);
      if (kv && kv.value) {
        const key = kv.desc.toUpperCase();
        if (
          key.includes('LYRIC') ||
          key.includes('LRC') ||
          (!key && /\[\d{1,3}:\d{1,2}/.test(kv.value))
        ) {
          out.lyrics = pickBetterLyrics(out.lyrics, kv.value);
        }
      }
    } else if (id === 'APIC' && !out.coverBytes) {
      const pic = parseApic(data);
      if (pic && pic.bytes.length > 0) {
        out.coverBytes = pic.bytes;
        out.coverMime = pic.mime;
      }
    }
  }
  if (!out.lyrics) {
    const isLangByte = (b: number) => (b >= 0x61 && b <= 0x7a) || (b >= 0x41 && b <= 0x5a) || b === 0;
    for (let p = 0; p + 15 <= end; p++) {
      const isUslt = body[p] === 0x55 && body[p + 1] === 0x53 && body[p + 2] === 0x4c && body[p + 3] === 0x54;
      const isSylt = !isUslt && body[p] === 0x53 && body[p + 1] === 0x59 && body[p + 2] === 0x4c && body[p + 3] === 0x54;
      if (!isUslt && !isSylt) continue;
      const fFlags = (body[p + 8] << 8) | body[p + 9];
      const ssValid = ((body[p + 4] | body[p + 5] | body[p + 6] | body[p + 7]) & 0x80) === 0;
      const ssSize = ssValid ? readSynchsafe(body, p + 4) : -1;
      const beSize = readUint32BE(body, p + 4);
      let fSize = ver === 4 && ssSize > 4 && p + 10 + ssSize <= end ? ssSize : beSize;
      if (fSize <= 4 || fSize > 1024 * 1024 || p + 10 + fSize > end) {
        if (ssSize > 4 && ssSize <= 1024 * 1024 && p + 10 + ssSize <= end) fSize = ssSize;
        else continue;
      }
      let data: Uint8Array = body.slice(p + 10, p + 10 + fSize);
      if ((ver === 4 && (fFlags & 0x02) !== 0) || perFrameUnsync) data = undoUnsync(data);
      if (ver === 4 && data.length > 5 && (fFlags & 0x01) !== 0 && data[4] <= 3) data = data.slice(4);
      if (data.length < 5) continue;
      if (data[0] > 3 || !isLangByte(data[1]) || !isLangByte(data[2]) || !isLangByte(data[3])) continue;
      const cand = isUslt ? parseUslt(data) : parseSylt(data);
      if (cand) out.lyrics = pickBetterLyrics(out.lyrics, cand);
      p += 10 + fSize - 1;
    }
  }
  return out;
}

function parseId3v2(buf: Uint8Array): Partial<ParsedAudioTags> {
  if (buf.length < 10 || buf[0] !== 0x49 || buf[1] !== 0x44 || buf[2] !== 0x33) {
    return {};
  }
  const ver = buf[3];
  const flags = buf[5];
  const tagSize = readSynchsafe(buf, 6);
  const rawBody: Uint8Array = buf.slice(10, Math.min(buf.length, 10 + tagSize));
  const globalUnsync = (ver === 2 || ver === 3 || ver === 4) && (flags & 0x80) !== 0;
  const out = parseId3v2FramesFromBody(rawBody, ver, flags, globalUnsync);
  if (globalUnsync) {
    const alt = parseId3v2FramesFromBody(undoUnsync(rawBody), ver, flags, false);
    if (!out.title && alt.title) out.title = alt.title;
    if (!out.artist && alt.artist) out.artist = alt.artist;
    if (!out.album && alt.album) out.album = alt.album;
    if (!out.coverBytes && alt.coverBytes) {
      out.coverBytes = alt.coverBytes;
      out.coverMime = alt.coverMime;
    }
    if (alt.lyrics) out.lyrics = pickBetterLyrics(out.lyrics, alt.lyrics);
  }
  return out;
}

function parseFlac(buf: Uint8Array): Partial<ParsedAudioTags> {
  if (buf.length < 8 || buf[0] !== 0x66 || buf[1] !== 0x4c || buf[2] !== 0x61 || buf[3] !== 0x43) {
    return {};
  }
  const out: Partial<ParsedAudioTags> = {};
  let pos = 4;
  while (pos + 4 <= buf.length) {
    const hdr = buf[pos];
    const isLast = (hdr & 0x80) !== 0;
    const type = hdr & 0x7f;
    const len = (buf[pos + 1] << 16) | (buf[pos + 2] << 8) | buf[pos + 3];
    pos += 4;
    if (pos + len > buf.length) break;
    const block = buf.slice(pos, pos + len);
    pos += len;

    if (type === 4) {
      let p = 0;
      const dv = new DataView(block.buffer, block.byteOffset, block.byteLength);
      if (p + 4 <= block.length) {
        const vLen = dv.getUint32(p, true);
        p += 4 + vLen;
      }
      if (p + 4 <= block.length) {
        const count = dv.getUint32(p, true);
        p += 4;
        for (let i = 0; i < count && p + 4 <= block.length; i++) {
          const cLen = dv.getUint32(p, true);
          p += 4;
          if (p + cLen > block.length) break;
          const entry = decodeBytesSmart(block.slice(p, p + cLen));
          p += cLen;
          const eq = entry.indexOf('=');
          if (eq <= 0) continue;
          const k = entry.slice(0, eq).toUpperCase();
          const v = entry.slice(eq + 1).trim();
          if (k === 'TITLE') out.title = v;
          else if (k === 'ARTIST') out.artist = v;
          else if (k === 'ALBUM') out.album = v;
          else if (k === 'LYRICS' || k === 'UNSYNCEDLYRICS' || k === 'SYNCEDLYRICS' || k === 'SYNCED_LYRICS') {
            out.lyrics = pickBetterLyrics(out.lyrics, v);
          }
        }
      }
    } else if (type === 6 && !out.coverBytes) {
      const dv = new DataView(block.buffer, block.byteOffset, block.byteLength);
      if (block.length > 32) {
        let p = 4;
        const mimeLen = dv.getUint32(p, false);
        p += 4;
        const mime = new TextDecoder('ascii').decode(block.slice(p, p + mimeLen)) || 'image/jpeg';
        p += mimeLen;
        const descLen = dv.getUint32(p, false);
        p += 4 + descLen + 16;
        if (p + 4 <= block.length) {
          const picLen = dv.getUint32(p, false);
          p += 4;
          if (p + picLen <= block.length) {
            out.coverBytes = block.slice(p, p + picLen);
            out.coverMime = mime;
          }
        }
      }
    }
    if (isLast) break;
  }
  return out;
}

function atomType(b: Uint8Array, off: number): string {
  return String.fromCharCode(b[off], b[off + 1], b[off + 2], b[off + 3]);
}

function parseMp4Ilst(buf: Uint8Array, start: number, end: number, out: Partial<ParsedAudioTags>): void {
  let pos = start;
  while (pos + 8 <= end) {
    const size = readUint32BE(buf, pos);
    const type = atomType(buf, pos + 4);
    if (size < 8 || pos + size > end) break;
    const innerEnd = pos + size;
    if (type === 'moov' || type === 'udta' || type === 'ilst') {
      parseMp4Ilst(buf, pos + 8, innerEnd, out);
    } else if (type === 'meta' && pos + 12 <= innerEnd) {
      const prevLyr = out.lyrics;
      parseMp4Ilst(buf, pos + 12, innerEnd, out);
      if (out.lyrics === prevLyr && !out.coverBytes && pos + 8 < innerEnd) {
        parseMp4Ilst(buf, pos + 8, innerEnd, out);
      }
    } else if (type === '\xa9nam' || type === '\xa9ART' || type === '\xa9alb' || type === '\xa9lyr' || type === 'covr') {
      let dPos = pos + 8;
      while (dPos + 16 <= innerEnd) {
        const dSize = readUint32BE(buf, dPos);
        const dType = atomType(buf, dPos + 4);
        if (dSize < 16 || dPos + dSize > innerEnd) break;
        if (dType === 'data') {
          const payload = buf.slice(dPos + 16, dPos + dSize);
          if (type === 'covr') {
            if (!out.coverBytes && payload.length > 0) {
              out.coverBytes = payload;
              out.coverMime = payload[0] === 0x89 ? 'image/png' : 'image/jpeg';
            }
          } else {
            const val = decodeBytesSmart(payload, type === '\xa9lyr').trim();
            if (type === '\xa9nam' && val) out.title = val;
            else if (type === '\xa9ART' && val) out.artist = val;
            else if (type === '\xa9alb' && val) out.album = val;
            else if (type === '\xa9lyr' && val) out.lyrics = pickBetterLyrics(out.lyrics, val);
          }
        }
        dPos += dSize;
      }
    } else if (type === '----') {
      let dPos = pos + 8;
      let atomName = '';
      let atomData = '';
      while (dPos + 8 <= innerEnd) {
        const dSize = readUint32BE(buf, dPos);
        const dType = atomType(buf, dPos + 4);
        if (dSize < 8 || dPos + dSize > innerEnd) break;
        if (dType === 'name' && dPos + dSize > dPos + 12) {
          atomName = new TextDecoder('utf-8').decode(buf.slice(dPos + 12, dPos + dSize)).trim().toUpperCase();
        } else if (dType === 'data' && dPos + dSize > dPos + 16) {
          atomData = decodeBytesSmart(buf.slice(dPos + 16, dPos + dSize), true).trim();
        }
        dPos += dSize;
      }
      if (atomData && (atomName.includes('LYRIC') || atomName === 'LRC')) {
        out.lyrics = pickBetterLyrics(out.lyrics, atomData);
      }
    }
    pos = innerEnd;
  }
}

export async function readAudioTags(blob: Blob, filename: string): Promise<ParsedAudioTags> {
  try {
    const headSize = Math.min(blob.size, 2 * 1024 * 1024);
    const headBuf = new Uint8Array(await blob.slice(0, headSize).arrayBuffer());
    const lower = filename.toLowerCase();
    let parsed: Partial<ParsedAudioTags> = {};

    if (headBuf.length >= 10 && headBuf[0] === 0x49 && headBuf[1] === 0x44 && headBuf[2] === 0x33) {
      const tagSize = Math.min(blob.size, readSynchsafe(headBuf, 6) + 10, 16 * 1024 * 1024);
      const fullTagBuf =
        tagSize <= headBuf.length ? headBuf : new Uint8Array(await blob.slice(0, tagSize).arrayBuffer());
      parsed = parseId3v2(fullTagBuf);
    } else if (lower.endsWith('.flac') || (headBuf[0] === 0x66 && headBuf[1] === 0x4c)) {
      parsed = parseFlac(headBuf);
    } else if (
      lower.endsWith('.m4a') ||
      lower.endsWith('.mp4') ||
      (headBuf.length >= 8 && atomType(headBuf, 4) === 'ftyp')
    ) {
      const fullBuf =
        blob.size <= 16 * 1024 * 1024 ? new Uint8Array(await blob.arrayBuffer()) : headBuf;
      parseMp4Ilst(fullBuf, 0, fullBuf.length, parsed);
    }

    if ((!parsed.title || !parsed.artist || !parsed.album) && blob.size >= 128) {
      try {
        const tail = new Uint8Array(await blob.slice(blob.size - 128, blob.size).arrayBuffer());
        if (tail.length === 128 && tail[0] === 0x54 && tail[1] === 0x41 && tail[2] === 0x47) {
          const clean = (s: number, e: number) =>
            decodeBytesSmart(tail.slice(s, e)).replace(/[\0 ]+$/, '').trim();
          if (!parsed.title) parsed.title = clean(3, 33);
          if (!parsed.artist) parsed.artist = clean(33, 63);
          if (!parsed.album) parsed.album = clean(63, 93);
        }
      } catch {
        // ignore ID3v1 tail read failure
      }
    }

    return {
      title: parsed.title ?? '',
      artist: parsed.artist ?? '',
      album: parsed.album ?? '',
      lyrics: parsed.lyrics ?? '',
      coverBytes: parsed.coverBytes ?? null,
      coverMime: parsed.coverMime ?? 'image/jpeg',
      durationMs: 0,
    };
  } catch {
    return {
      title: '',
      artist: '',
      album: '',
      lyrics: '',
      coverBytes: null,
      coverMime: 'image/jpeg',
      durationMs: 0,
    };
  }
}

function encodeUtf16LeWithBom(text: string): Uint8Array {
  const bytes = new Uint8Array(2 + text.length * 2);
  bytes[0] = 0xff;
  bytes[1] = 0xfe;
  for (let i = 0; i < text.length; i++) {
    const code = text.charCodeAt(i);
    bytes[2 + i * 2] = code & 0xff;
    bytes[2 + i * 2 + 1] = (code >> 8) & 0xff;
  }
  return bytes;
}

function makeTextFrame(id: string, value: string): Uint8Array {
  const encoded = encodeUtf16LeWithBom(value);
  const payloadLen = 1 + encoded.length;
  const frame = new Uint8Array(10 + payloadLen);
  for (let i = 0; i < 4; i++) frame[i] = id.charCodeAt(i);
  frame.set(writeUint32BE(payloadLen), 4);
  frame[10] = 1; // UTF-16 with BOM
  frame.set(encoded, 11);
  return frame;
}

function makeUsltFrame(lyrics: string): Uint8Array {
  const encoded = encodeUtf16LeWithBom(lyrics);
  // enc(1) + lang('eng', 3) + desc_null(2) + text
  const payloadLen = 1 + 3 + 2 + encoded.length;
  const frame = new Uint8Array(10 + payloadLen);
  frame[0] = 0x55; // U
  frame[1] = 0x53; // S
  frame[2] = 0x4c; // L
  frame[3] = 0x54; // T
  frame.set(writeUint32BE(payloadLen), 4);
  frame[10] = 1; // UTF-16 with BOM
  frame[11] = 0x65; // e
  frame[12] = 0x6e; // n
  frame[13] = 0x67; // g
  frame[14] = 0x00;
  frame[15] = 0x00;
  frame.set(encoded, 16);
  return frame;
}

function makeApicFrame(cover: Uint8Array, mime = 'image/jpeg'): Uint8Array {
  const mimeBytes = new TextEncoder().encode(mime);
  // enc(1) + mime + 0x00 + picType(1: cover front=3) + desc(1: 0x00) + data
  const payloadLen = 1 + mimeBytes.length + 1 + 1 + 1 + cover.length;
  const frame = new Uint8Array(10 + payloadLen);
  frame[0] = 0x41; // A
  frame[1] = 0x50; // P
  frame[2] = 0x49; // I
  frame[3] = 0x43; // C
  frame.set(writeUint32BE(payloadLen), 4);
  let p = 10;
  frame[p++] = 0; // ISO-8859-1 for mime/desc
  frame.set(mimeBytes, p);
  p += mimeBytes.length;
  frame[p++] = 0;
  frame[p++] = 3; // Front cover
  frame[p++] = 0; // empty desc
  frame.set(cover, p);
  return frame;
}

type SniffedContainer = 'mp4' | 'flac' | 'ogg' | 'wav' | 'webm' | 'wma' | 'mp3';

function sniffContainerAt(buf: Uint8Array, off: number): { kind: SniffedContainer; mime: string } {
  if (off + 8 <= buf.length && buf[off + 4] === 0x66 && buf[off + 5] === 0x74 && buf[off + 6] === 0x79 && buf[off + 7] === 0x70) {
    return { kind: 'mp4', mime: 'audio/mp4' };
  }
  if (off + 4 <= buf.length && buf[off] === 0x66 && buf[off + 1] === 0x4c && buf[off + 2] === 0x61 && buf[off + 3] === 0x43) {
    return { kind: 'flac', mime: 'audio/flac' };
  }
  if (off + 4 <= buf.length && buf[off] === 0x4f && buf[off + 1] === 0x67 && buf[off + 2] === 0x67 && buf[off + 3] === 0x53) {
    return { kind: 'ogg', mime: 'audio/ogg' };
  }
  if (off + 4 <= buf.length && buf[off] === 0x52 && buf[off + 1] === 0x49 && buf[off + 2] === 0x46 && buf[off + 3] === 0x46) {
    return { kind: 'wav', mime: 'audio/wav' };
  }
  if (off + 4 <= buf.length && buf[off] === 0x1a && buf[off + 1] === 0x45 && buf[off + 2] === 0xdf && buf[off + 3] === 0xa3) {
    return { kind: 'webm', mime: 'audio/webm' };
  }
  if (off + 4 <= buf.length && buf[off] === 0x30 && buf[off + 1] === 0x26 && buf[off + 2] === 0xb2 && buf[off + 3] === 0x75) {
    return { kind: 'wma', mime: 'audio/x-ms-wma' };
  }
  return { kind: 'mp3', mime: 'audio/mpeg' };
}

function validateCoverImage(
  bytes: Uint8Array | null | undefined,
  fallbackMime = 'image/jpeg'
): { bytes: Uint8Array; mime: string } | null {
  if (!bytes || bytes.length < 12) return null;
  if (bytes[0] === 0xff && bytes[1] === 0xd8 && bytes[2] === 0xff) {
    return { bytes, mime: 'image/jpeg' };
  }
  if (bytes[0] === 0x89 && bytes[1] === 0x50 && bytes[2] === 0x4e && bytes[3] === 0x47) {
    return { bytes, mime: 'image/png' };
  }
  if (bytes[0] === 0x47 && bytes[1] === 0x49 && bytes[2] === 0x46) {
    return { bytes, mime: 'image/gif' };
  }
  if (
    bytes[0] === 0x52 &&
    bytes[1] === 0x49 &&
    bytes[2] === 0x46 &&
    bytes[3] === 0x46 &&
    bytes[8] === 0x57 &&
    bytes[9] === 0x45 &&
    bytes[10] === 0x42 &&
    bytes[11] === 0x50
  ) {
    return { bytes, mime: 'image/webp' };
  }
  if (bytes[0] === 0x42 && bytes[1] === 0x4d) {
    return { bytes, mime: fallbackMime || 'image/bmp' };
  }
  return null;
}

/**
 * Rewrites or prepends an ID3v2.3 tag onto an MP3 Blob while preserving existing fields
 * that were not explicitly overridden. Safely avoids corrupting non-MP3 containers (M4A/FLAC/OGG/WAV/WebM)
 * even if they were saved with a .mp3 extension, and strips accidental ID3 wrappers if present.
 */
export async function writeId3ToMp3Blob(
  origBlob: Blob,
  patch: {
    title?: string | null;
    artist?: string | null;
    album?: string | null;
    lyrics?: string | null;
    cover?: Uint8Array | null;
    coverMime?: string;
  }
): Promise<Blob> {
  const buf = new Uint8Array(await origBlob.arrayBuffer());
  let audioOffset = 0;
  let existing: Partial<ParsedAudioTags> = {};

  while (
    audioOffset + 10 <= buf.length &&
    buf[audioOffset] === 0x49 &&
    buf[audioOffset + 1] === 0x44 &&
    buf[audioOffset + 2] === 0x33 &&
    buf[audioOffset + 3] <= 4 &&
    ((buf[audioOffset + 6] | buf[audioOffset + 7] | buf[audioOffset + 8] | buf[audioOffset + 9]) & 0x80) === 0
  ) {
    const ver = buf[audioOffset + 3];
    const flags = buf[audioOffset + 5];
    const tagSize = readSynchsafe(buf, audioOffset + 6);
    const footerSize = ver === 4 && (flags & 0x10) !== 0 ? 10 : 0;
    const tagEnd = Math.min(buf.length, audioOffset + 10 + tagSize + footerSize);
    const parsedTag = parseId3v2(buf.slice(audioOffset, tagEnd));
    if (!existing.title && parsedTag.title) existing.title = parsedTag.title;
    if (!existing.artist && parsedTag.artist) existing.artist = parsedTag.artist;
    if (!existing.album && parsedTag.album) existing.album = parsedTag.album;
    if (parsedTag.lyrics) existing.lyrics = pickBetterLyrics(existing.lyrics, parsedTag.lyrics);
    if (!existing.coverBytes && parsedTag.coverBytes) {
      existing.coverBytes = parsedTag.coverBytes;
      existing.coverMime = parsedTag.coverMime;
    }
    if (tagEnd <= audioOffset) break;
    audioOffset = tagEnd;
  }

  const sniffed = sniffContainerAt(buf, audioOffset);
  if (sniffed.kind !== 'mp3') {
    if (audioOffset === 0) {
      return origBlob;
    }
    return new Blob([buf.slice(audioOffset) as BlobPart], {
      type: sniffed.mime,
    });
  }

  const title = patch.title?.trim() || existing.title || '';
  const artist = patch.artist?.trim() || existing.artist || '';
  const album = patch.album?.trim() || existing.album || '';
  const lyrics = patch.lyrics !== undefined && patch.lyrics !== null ? patch.lyrics : (existing.lyrics || '');
  const validCover = validateCoverImage(
    patch.cover ?? existing.coverBytes ?? null,
    patch.cover ? (patch.coverMime ?? 'image/jpeg') : (existing.coverMime ?? 'image/jpeg')
  );

  const frames: Uint8Array[] = [];
  if (title) frames.push(makeTextFrame('TIT2', title));
  if (artist) frames.push(makeTextFrame('TPE1', artist));
  if (album) frames.push(makeTextFrame('TALB', album));
  if (lyrics) frames.push(makeUsltFrame(lyrics));
  if (validCover) frames.push(makeApicFrame(validCover.bytes, validCover.mime));

  const bodyLen = frames.reduce((acc, f) => acc + f.length, 0);
  const header = new Uint8Array(10);
  header[0] = 0x49;
  header[1] = 0x44;
  header[2] = 0x33;
  header[3] = 3; // ID3v2.3
  header[4] = 0;
  header[5] = 0;
  header.set(writeSynchsafe(bodyLen), 6);

  const audioPart = buf.slice(audioOffset);
  return new Blob([header as BlobPart, ...(frames as BlobPart[]), audioPart as BlobPart], {
    type: 'audio/mpeg',
  });
}

export function probeAudioDuration(blob: Blob): Promise<number> {
  return new Promise((resolve) => {
    const url = URL.createObjectURL(blob);
    const audio = new Audio();
    const cleanup = (ms: number) => {
      audio.src = '';
      URL.revokeObjectURL(url);
      resolve(ms);
    };
    const timer = setTimeout(() => cleanup(0), 900);
    audio.preload = 'metadata';
    audio.onloadedmetadata = () => {
      clearTimeout(timer);
      const dur = Number.isFinite(audio.duration) ? Math.round(audio.duration * 1000) : 0;
      cleanup(dur);
    };
    audio.onerror = () => {
      clearTimeout(timer);
      cleanup(0);
    };
    audio.src = url;
  });
}

/** Extract dominant color from an image URL and blend 55% toward black (matching Palette + ColorUtils.blendARGB in Ui.kt). */
export function extractDominantTint(imageUrl: string): Promise<string> {
  return new Promise((resolve) => {
    const img = new Image();
    img.crossOrigin = 'anonymous';
    img.onload = () => {
      try {
        const canvas = document.createElement('canvas');
        canvas.width = 24;
        canvas.height = 24;
        const ctx = canvas.getContext('2d');
        if (!ctx) {
          resolve('#1E2430');
          return;
        }
        ctx.drawImage(img, 0, 0, 24, 24);
        const data = ctx.getImageData(0, 0, 24, 24).data;
        let rSum = 0;
        let gSum = 0;
        let bSum = 0;
        let weightSum = 0;
        for (let i = 0; i < data.length; i += 4) {
          const r = data[i];
          const g = data[i + 1];
          const b = data[i + 2];
          const max = Math.max(r, g, b);
          const min = Math.min(r, g, b);
          const sat = max === 0 ? 0 : (max - min) / max;
          const weight = 0.4 + sat * 1.8;
          rSum += r * weight;
          gSum += g * weight;
          bSum += b * weight;
          weightSum += weight;
        }
        if (weightSum === 0) {
          resolve('#1E2430');
          return;
        }
        // Blend 55% toward black (0.45 * dominant)
        const r = Math.round((rSum / weightSum) * 0.45);
        const g = Math.round((gSum / weightSum) * 0.45);
        const b = Math.round((bSum / weightSum) * 0.45);
        resolve(`rgb(${r}, ${g}, ${b})`);
      } catch {
        resolve('#1E2430');
      }
    };
    img.onerror = () => resolve('#1E2430');
    img.src = imageUrl;
  });
}
