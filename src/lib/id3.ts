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

function decodeText(encoding: number, bytes: Uint8Array): string {
  if (bytes.length === 0) return '';
  try {
    if (encoding === 0) {
      return new TextDecoder('iso-8859-1').decode(bytes).replace(/\0+$/, '');
    }
    if (encoding === 1) {
      if (bytes.length >= 2 && bytes[0] === 0xff && bytes[1] === 0xfe) {
        return new TextDecoder('utf-16le').decode(bytes.slice(2)).replace(/\0+$/, '');
      }
      if (bytes.length >= 2 && bytes[0] === 0xfe && bytes[1] === 0xff) {
        return new TextDecoder('utf-16be').decode(bytes.slice(2)).replace(/\0+$/, '');
      }
      return new TextDecoder('utf-16le').decode(bytes).replace(/\0+$/, '');
    }
    if (encoding === 2) {
      return new TextDecoder('utf-16be').decode(bytes).replace(/\0+$/, '');
    }
    return new TextDecoder('utf-8').decode(bytes).replace(/\0+$/, '');
  } catch {
    return new TextDecoder('utf-8', { fatal: false }).decode(bytes).replace(/\0+$/, '');
  }
}

function parseUslt(data: Uint8Array): string {
  if (data.length < 5) return '';
  const enc = data[0];
  let i = 4; // skip encoding (1) + language (3)
  if (enc === 1 || enc === 2) {
    while (i + 1 < data.length && !(data[i] === 0 && data[i + 1] === 0)) i += 2;
    i += 2;
  } else {
    while (i < data.length && data[i] !== 0) i++;
    i += 1;
  }
  if (i >= data.length) return '';
  return decodeText(enc, data.slice(i));
}

function parseApic(data: Uint8Array): { mime: string; bytes: Uint8Array } | null {
  if (data.length < 6) return null;
  const enc = data[0];
  let i = 1;
  while (i < data.length && data[i] !== 0) i++;
  const mime = new TextDecoder('ascii').decode(data.slice(1, i)) || 'image/jpeg';
  i += 2; // null + picture type
  if (enc === 1 || enc === 2) {
    while (i + 1 < data.length && !(data[i] === 0 && data[i + 1] === 0)) i += 2;
    i += 2;
  } else {
    while (i < data.length && data[i] !== 0) i++;
    i += 1;
  }
  if (i >= data.length) return null;
  return { mime: mime.includes('/') ? mime : 'image/jpeg', bytes: data.slice(i) };
}

function parseId3v2(buf: Uint8Array): Partial<ParsedAudioTags> {
  if (buf.length < 10 || buf[0] !== 0x49 || buf[1] !== 0x44 || buf[2] !== 0x33) {
    return {};
  }
  const ver = buf[3];
  const flags = buf[5];
  const tagSize = readSynchsafe(buf, 6);
  const end = Math.min(buf.length, 10 + tagSize);
  let pos = 10;

  // Extended header
  if (flags & 0x40) {
    if (ver === 4 && pos + 4 <= end) {
      pos += readSynchsafe(buf, pos);
    } else if (pos + 4 <= end) {
      pos += 4 + readUint32BE(buf, pos);
    }
  }

  const out: Partial<ParsedAudioTags> = {};
  while (pos + 10 <= end) {
    if (buf[pos] === 0) break;
    const id = String.fromCharCode(buf[pos], buf[pos + 1], buf[pos + 2], buf[pos + 3]);
    const size = ver === 4 ? readSynchsafe(buf, pos + 4) : readUint32BE(buf, pos + 4);
    if (size <= 0 || pos + 10 + size > end) break;
    const data = buf.slice(pos + 10, pos + 10 + size);
    pos += 10 + size;

    if (id === 'TIT2') out.title = decodeText(data[0], data.slice(1)).trim();
    else if (id === 'TPE1') out.artist = decodeText(data[0], data.slice(1)).trim();
    else if (id === 'TALB') out.album = decodeText(data[0], data.slice(1)).trim();
    else if (id === 'USLT') out.lyrics = parseUslt(data).trim();
    else if (id === 'APIC' && !out.coverBytes) {
      const pic = parseApic(data);
      if (pic && pic.bytes.length > 0) {
        out.coverBytes = pic.bytes;
        out.coverMime = pic.mime;
      }
    }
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
      // Vorbis comment
      let p = 0;
      const dv = new DataView(block.buffer, block.byteOffset, block.byteLength);
      if (p + 4 <= block.length) {
        const vLen = dv.getUint32(p, true);
        p += 4 + vLen;
      }
      if (p + 4 <= block.length) {
        const count = dv.getUint32(p, true);
        p += 4;
        const td = new TextDecoder('utf-8');
        for (let i = 0; i < count && p + 4 <= block.length; i++) {
          const cLen = dv.getUint32(p, true);
          p += 4;
          if (p + cLen > block.length) break;
          const entry = td.decode(block.slice(p, p + cLen));
          p += cLen;
          const eq = entry.indexOf('=');
          if (eq <= 0) continue;
          const k = entry.slice(0, eq).toUpperCase();
          const v = entry.slice(eq + 1).trim();
          if (k === 'TITLE') out.title = v;
          else if (k === 'ARTIST') out.artist = v;
          else if (k === 'ALBUM') out.album = v;
          else if (k === 'LYRICS' || k === 'UNSYNCEDLYRICS') out.lyrics = v;
        }
      }
    } else if (type === 6 && !out.coverBytes) {
      // PICTURE block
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

/**
 * Rewrites or prepends an ID3v2.3 tag onto an MP3 Blob while preserving existing fields
 * that were not explicitly overridden (matching Id3Writer / Tags.kt behavior).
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

  if (buf.length >= 10 && buf[0] === 0x49 && buf[1] === 0x44 && buf[2] === 0x33) {
    const tagSize = readSynchsafe(buf, 6);
    audioOffset = Math.min(buf.length, 10 + tagSize);
    existing = parseId3v2(buf.slice(0, audioOffset));
  }

  const title = patch.title?.trim() || existing.title || '';
  const artist = patch.artist?.trim() || existing.artist || '';
  const album = patch.album?.trim() || existing.album || '';
  const lyrics = patch.lyrics !== undefined && patch.lyrics !== null ? patch.lyrics : (existing.lyrics || '');
  const cover = patch.cover ?? existing.coverBytes ?? null;
  const coverMime = patch.cover ? (patch.coverMime ?? 'image/jpeg') : (existing.coverMime ?? 'image/jpeg');

  const frames: Uint8Array[] = [];
  if (title) frames.push(makeTextFrame('TIT2', title));
  if (artist) frames.push(makeTextFrame('TPE1', artist));
  if (album) frames.push(makeTextFrame('TALB', album));
  if (lyrics) frames.push(makeUsltFrame(lyrics));
  if (cover && cover.length > 0) frames.push(makeApicFrame(cover, coverMime));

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
    type: origBlob.type || 'audio/mpeg',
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
