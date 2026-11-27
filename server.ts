import express from 'express';
import crypto from 'node:crypto';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { createServer as createViteServer } from 'vite';

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);

const UA = 'AAMusicHud/3.0 (https://github.com/hienp8/AAMusicHUD)';
const blockedUntil = new Map<string, number>();

function isHan(ch: string): boolean {
  const code = ch.charCodeAt(0);
  return (code >= 0x4e00 && code <= 0x9fff) || (code >= 0x3400 && code <= 0x4dbf);
}

function norm(s: string): string {
  return s
    .toLowerCase()
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .replace(/đ/g, 'd')
    .replace(/[^\p{L}\p{N}]/gu, '');
}

function similar(a: string, b: string): boolean {
  const x = norm(a);
  const y = norm(b);
  if (!x || !y) return false;
  if (x === y) return true;
  const minLen = Math.min(x.length, y.length);
  const hasCjk = Array.from(x).some(isHan) && Array.from(y).some(isHan);
  return minLen >= (hasCjk ? 2 : 3) && (x.includes(y) || y.includes(x));
}

function decodeHtmlEntities(html: string): string {
  return html
    .replace(/<br\s*\/?>/gi, '\n')
    .replace(/<\/?(p|div|li|tr|h[1-6])[^>]*>/gi, '\n')
    .replace(/<[^>]+>/g, '')
    .replace(/&nbsp;/g, ' ')
    .replace(/&amp;/g, '&')
    .replace(/&lt;/g, '<')
    .replace(/&gt;/g, '>')
    .replace(/&quot;/g, '"')
    .replace(/&#39;/g, "'")
    .replace(/&#(\d+);/g, (_, d) => String.fromCharCode(Number(d)));
}

function extractLrc(html: string): string | null {
  const tsRe = /^\[\d{1,3}:\d{2}(?:[.:]\d{1,3})?\]/;
  const plain = decodeHtmlEntities(html);
  const lines = plain
    .split(/\r?\n/)
    .map((l) => l.trim())
    .filter((l) => tsRe.test(l));
  return lines.length >= 6 ? lines.join('\n') : null;
}

function absUrl(base: string, href: string): string {
  if (href.startsWith('http')) return href;
  if (href.startsWith('//')) return `https:${href}`;
  if (href.startsWith('/')) return base + href;
  return `${base}/${href}`;
}

async function fetchTextWithTimeout(url: string, timeoutMs = 10000): Promise<{ status: number; text: string | null }> {
  const ctrl = new AbortController();
  const timer = setTimeout(() => ctrl.abort(), timeoutMs);
  try {
    const res = await fetch(url, {
      signal: ctrl.signal,
      headers: {
        'User-Agent': UA,
        'Accept-Language': 'vi,en;q=0.8,zh;q=0.6',
      },
    });
    if (!res.ok) return { status: res.status, text: null };
    return { status: res.status, text: await res.text() };
  } catch {
    return { status: -1, text: null };
  } finally {
    clearTimeout(timer);
  }
}

function blockSource(name: string, code: number): void {
  if (code === 403 || code === 429 || code === 503) {
    blockedUntil.set(name, Date.now() + 10 * 60 * 1000);
  }
}

async function tryWebSource(
  name: string,
  base: string,
  searchUrl: string,
  linkPattern: RegExp,
  title: string,
  notes: string[]
): Promise<string | null> {
  const until = blockedUntil.get(name) ?? 0;
  if (until > Date.now()) {
    notes.push(`${name}: đang tạm ngừng (bị chặn)`);
    return null;
  }
  const { status, text: html } = await fetchTextWithTimeout(searchUrl, 10000);
  if (!html) {
    blockSource(name, status);
    notes.push(`${name}: ${status > 0 ? `HTTP ${status}` : 'không kết nối được'}`);
    return null;
  }
  const linkRe = /<a\b[^>]*?href=["']([^"']+)["'][^>]*>([\s\S]*?)<\/a>/gi;
  const cands: Array<{ href: string; label: string }> = [];
  let m: RegExpExecArray | null;
  while ((m = linkRe.exec(html)) !== null) {
    const href = m[1];
    if (!linkPattern.test(href)) continue;
    if (cands.some((c) => c.href === href)) continue;
    cands.push({ href, label: decodeHtmlEntities(m[2]).trim() });
  }
  if (cands.length === 0) {
    notes.push(`${name}: không có kết quả`);
    return null;
  }
  const ordered = cands
    .sort((a, b) => {
      const sa = similar(a.label, title) || similar(a.href, title) ? 1 : 0;
      const sb = similar(b.label, title) || similar(b.href, title) ? 1 : 0;
      return sb - sa;
    })
    .slice(0, 3);

  const dlRe = /href=["']([^"']*(?:\.lrc|\/lrc\/|download)[^"']*)["']/i;
  for (const cand of ordered) {
    const { status: c2, text: page } = await fetchTextWithTimeout(absUrl(base, cand.href), 10000);
    if (!page) {
      blockSource(name, c2);
      continue;
    }
    const direct = extractLrc(page);
    if (direct) return direct;
    const dlMatch = dlRe.exec(page);
    if (dlMatch?.[1]) {
      const { text: dlText } = await fetchTextWithTimeout(absUrl(base, dlMatch[1]), 10000);
      if (dlText) {
        const ext = extractLrc(dlText);
        if (ext) return ext;
      }
    }
    await new Promise((r) => setTimeout(r, 400));
  }
  notes.push(`${name}: có trang nhưng không thấy lời có mốc thời gian`);
  return null;
}

function isAllowedRemoteUrl(rawUrl: string): boolean {
  try {
    const u = new URL(rawUrl);
    if (u.protocol !== 'https:' && u.protocol !== 'http:') return false;
    const h = u.hostname.toLowerCase().replace(/^\[|\]$/g, '');
    if (
      !h ||
      h === 'localhost' ||
      h === '::1' ||
      h.startsWith('127.') ||
      h === '0.0.0.0' ||
      h.startsWith('10.') ||
      h.startsWith('192.168.') ||
      h.startsWith('169.254.') ||
      /^172\.(1[6-9]|2\d|3[0-1])\./.test(h) ||
      h.startsWith('fc') ||
      h.startsWith('fd') ||
      h.startsWith('fe80') ||
      h.endsWith('.local') ||
      h.endsWith('.internal')
    ) {
      return false;
    }
    return true;
  } catch {
    return false;
  }
}

const DESKTOP_UA =
  'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/125.0.0.0 Safari/537.36';
const ANDROID_VR_UA =
  'com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip';

const ZING_API_KEY = 'X5BM3w8N7MKozC0B85o4KMlzLZKhV00y';
const ZING_SECRET = 'acOrvUS15XRW2o9JksiK1KgQ6Vbds8ZW';
const ZING_VERSION = '1.22.4';
let cachedZingCookie = '';
let cachedZingCookieAt = 0;

interface OnlineTrackDto {
  id: string;
  source: 'ytmusic' | 'zingmp3' | 'nhaccuatui';
  externalId: string;
  title: string;
  artist: string;
  album: string;
  durationMs: number;
  artworkUrl: string;
  streamUrl: string;
}

interface OnlinePlaylistDto {
  id: string;
  source: 'ytmusic' | 'zingmp3' | 'nhaccuatui';
  externalId: string;
  title: string;
  subtitle?: string;
  artworkUrl: string;
}

interface OnlineExploreDto {
  charts: OnlineTrackDto[];
  playlists: OnlinePlaylistDto[];
}

function parseDurStrMs(s: string): number {
  if (!s || !s.includes(':')) return 0;
  const parts = s.trim().split(':').map((p) => Number(p.replace(/[^0-9]/g, '')));
  if (parts.some((n) => Number.isNaN(n))) return 0;
  let sec = 0;
  for (const n of parts) sec = sec * 60 + n;
  return sec * 1000;
}

function readYtRuns(obj?: Record<string, unknown>): string {
  const runs = (obj?.runs as Array<{ text?: string }> | undefined) ?? [];
  return Array.isArray(runs) ? runs.map((x) => x.text ?? '').join('').trim() : '';
}

function readYtThumbs(thumbObj?: Record<string, unknown>): string {
  const thumbs =
    (
      thumbObj as
        | { musicThumbnailRenderer?: { thumbnail?: { thumbnails?: Array<{ url?: string }> } } }
        | undefined
    )?.musicThumbnailRenderer?.thumbnail?.thumbnails ??
    ((thumbObj as { thumbnails?: Array<{ url?: string }> } | undefined)?.thumbnails ?? []);
  let url = thumbs[thumbs.length - 1]?.url ?? '';
  if (url.includes('=w120-h120')) url = url.replace('=w120-h120', '=w544-h544');
  if (url.includes('=w60-h60')) url = url.replace('=w60-h60', '=w544-h544');
  return url;
}

function parseYtTrackRenderer(ren: Record<string, unknown> | undefined): OnlineTrackDto | null {
  if (!ren) return null;
  const vid = String((ren.playlistItemData as { videoId?: string } | undefined)?.videoId ?? '');
  if (!vid) return null;
  const flex = (ren.flexColumns as Array<Record<string, unknown>> | undefined) ?? [];
  const colText = (col?: Record<string, unknown>) =>
    readYtRuns((col?.musicResponsiveListItemFlexColumnRenderer as { text?: Record<string, unknown> } | undefined)?.text);
  const title = colText(flex[0]);
  if (!title) return null;
  const sub = colText(flex[1]);
  const parts = sub.split('•').map((p) => p.trim()).filter(Boolean);
  const last = parts[parts.length - 1] ?? '';
  const durFromSub = last.includes(':') ? parseDurStrMs(last) : 0;
  const fixedCols = (ren.fixedColumns as Array<Record<string, unknown>> | undefined) ?? [];
  const fixedText = readYtRuns(
    (fixedCols[0]?.musicResponsiveListItemFixedColumnRenderer as { text?: Record<string, unknown> } | undefined)?.text
  );
  const durationMs = durFromSub || parseDurStrMs(fixedText);
  const artist = parts[0] && !parts[0].includes('lượt xem') ? parts[0] : '';
  const album = parts.length > 2 && !parts[1].includes(':') ? parts[1] : '';
  const artworkUrl = readYtThumbs(ren.thumbnail as Record<string, unknown> | undefined);
  return {
    id: `ytmusic:${vid}`,
    source: 'ytmusic',
    externalId: vid,
    title,
    artist,
    album,
    durationMs,
    artworkUrl,
    streamUrl: '',
  };
}

async function postYtMusic(endpoint: string, body: Record<string, unknown>): Promise<Record<string, unknown> | null> {
  try {
    const r = await fetch(`https://music.youtube.com/youtubei/v1/${endpoint}?prettyPrint=false`, {
      method: 'POST',
      signal: AbortSignal.timeout(10000),
      headers: {
        'Content-Type': 'application/json',
        'User-Agent': DESKTOP_UA,
        Origin: 'https://music.youtube.com',
        Referer: 'https://music.youtube.com/',
      },
      body: JSON.stringify({
        context: {
          client: { clientName: 'WEB_REMIX', clientVersion: '1.20241127.01.00', hl: 'vi', gl: 'VN' },
        },
        ...body,
      }),
    });
    if (!r.ok) return null;
    return (await r.json()) as Record<string, unknown>;
  } catch {
    return null;
  }
}

async function searchYouTubeMusic(query: string): Promise<OnlineTrackDto[]> {
  const data = await postYtMusic('search', {
    query,
    params: 'EgWKAQIIAWoKEAMQBBAJEAoQBQ%3D%3D',
  });
  if (!data) return [];
  const tabs = (
    (data.contents as Record<string, unknown> | undefined)?.tabbedSearchResultsRenderer as
      | { tabs?: Array<Record<string, unknown>> }
      | undefined
  )?.tabs;
  const sections = (
    tabs?.[0]?.tabRenderer as
      | { content?: { sectionListRenderer?: { contents?: Array<Record<string, unknown>> } } }
      | undefined
  )?.content?.sectionListRenderer?.contents;
  if (!Array.isArray(sections)) return [];

  const out: OnlineTrackDto[] = [];
  for (const sec of sections) {
    const shelf = (sec.musicShelfRenderer as { contents?: Array<Record<string, unknown>> } | undefined)?.contents;
    if (!Array.isArray(shelf)) continue;
    for (const item of shelf) {
      if (out.length >= 15) break;
      const track = parseYtTrackRenderer(item.musicResponsiveListItemRenderer as Record<string, unknown> | undefined);
      if (track) out.push(track);
    }
  }
  return out;
}

async function fetchYouTubeMusicPlaylistTracks(browseId: string): Promise<OnlineTrackDto[]> {
  let targetId = browseId.trim();
  if (!targetId) return [];
  if (targetId.startsWith('PL') || targetId.startsWith('OLAK')) {
    targetId = `VL${targetId}`;
  }
  const data = await postYtMusic('browse', { browseId: targetId });
  if (!data) return [];

  const twoCol = (data.contents as Record<string, unknown> | undefined)?.twoColumnBrowseResultsRenderer as
    | { secondaryContents?: { sectionListRenderer?: { contents?: Array<Record<string, unknown>> } } }
    | undefined;
  const singleCol = (data.contents as Record<string, unknown> | undefined)?.singleColumnBrowseResultsRenderer as
    | { tabs?: Array<{ tabRenderer?: { content?: { sectionListRenderer?: { contents?: Array<Record<string, unknown>> } } } }> }
    | undefined;
  const sections =
    twoCol?.secondaryContents?.sectionListRenderer?.contents ??
    singleCol?.tabs?.[0]?.tabRenderer?.content?.sectionListRenderer?.contents ??
    [];

  const out: OnlineTrackDto[] = [];
  const seen = new Set<string>();
  for (const sec of sections) {
    const items =
      (sec.musicPlaylistShelfRenderer as { contents?: Array<Record<string, unknown>> } | undefined)?.contents ??
      (sec.musicShelfRenderer as { contents?: Array<Record<string, unknown>> } | undefined)?.contents ??
      [];
    for (const item of items) {
      if (out.length >= 60) break;
      const track = parseYtTrackRenderer(item.musicResponsiveListItemRenderer as Record<string, unknown> | undefined);
      if (track && !seen.has(track.externalId)) {
        seen.add(track.externalId);
        out.push(track);
      }
    }
  }
  return out;
}

async function exploreYouTubeMusic(): Promise<OnlineExploreDto> {
  const [chartsData, exploreData, vnPlData] = await Promise.all([
    postYtMusic('browse', { browseId: 'FEmusic_charts' }),
    postYtMusic('browse', { browseId: 'FEmusic_explore' }),
    postYtMusic('search', { query: 'Top Hits Nhạc Việt', params: 'EgeKAQQoAEABagwQDhAKEAMQBRAJEAQ%3D' }),
  ]);

  const playlists: OnlinePlaylistDto[] = [];
  const seenPl = new Set<string>();
  const addPlaylist = (pl: OnlinePlaylistDto) => {
    if (!pl.externalId || !pl.title || seenPl.has(pl.externalId)) return;
    seenPl.add(pl.externalId);
    playlists.push(pl);
  };

  const charts: OnlineTrackDto[] = [];
  const seenTracks = new Set<string>();
  const addTrack = (tr: OnlineTrackDto | null) => {
    if (!tr || seenTracks.has(tr.externalId)) return;
    seenTracks.add(tr.externalId);
    charts.push(tr);
  };

  // 1) VN curated playlists from search
  const vnTabs = (
    (vnPlData?.contents as Record<string, unknown> | undefined)?.tabbedSearchResultsRenderer as
      | { tabs?: Array<Record<string, unknown>> }
      | undefined
  )?.tabs;
  const vnSecs =
    (
      vnTabs?.[0]?.tabRenderer as
        | { content?: { sectionListRenderer?: { contents?: Array<Record<string, unknown>> } } }
        | undefined
    )?.content?.sectionListRenderer?.contents ?? [];
  for (const sec of vnSecs) {
    const shelf = (sec.musicShelfRenderer as { contents?: Array<Record<string, unknown>> } | undefined)?.contents ?? [];
    for (const item of shelf.slice(0, 8)) {
      const ren = item.musicResponsiveListItemRenderer as Record<string, unknown> | undefined;
      if (!ren) continue;
      const bid = String(
        (ren.navigationEndpoint as { browseEndpoint?: { browseId?: string } } | undefined)?.browseEndpoint?.browseId ?? ''
      );
      if (!bid) continue;
      const flex = (ren.flexColumns as Array<Record<string, unknown>> | undefined) ?? [];
      const colText = (col?: Record<string, unknown>) =>
        readYtRuns((col?.musicResponsiveListItemFlexColumnRenderer as { text?: Record<string, unknown> } | undefined)?.text);
      addPlaylist({
        id: `ytmusic:${bid}`,
        source: 'ytmusic',
        externalId: bid,
        title: colText(flex[0]),
        subtitle: colText(flex[1]) || 'YouTube Music',
        artworkUrl: readYtThumbs(ren.thumbnail as Record<string, unknown> | undefined),
      });
    }
  }

  // 2) Official YouTube Music Charts (FEmusic_charts)
  const chartSecs =
    (
      (chartsData?.contents as Record<string, unknown> | undefined)?.singleColumnBrowseResultsRenderer as
        | { tabs?: Array<{ tabRenderer?: { content?: { sectionListRenderer?: { contents?: Array<Record<string, unknown>> } } } }> }
        | undefined
    )?.tabs?.[0]?.tabRenderer?.content?.sectionListRenderer?.contents ?? [];
  let firstChartPlaylistId = '';
  for (const sec of chartSecs) {
    const car = sec.musicCarouselShelfRenderer as { contents?: Array<Record<string, unknown>> } | undefined;
    if (!car?.contents) continue;
    for (const item of car.contents) {
      const two = item.musicTwoRowItemRenderer as Record<string, unknown> | undefined;
      if (two) {
        const bid = String(
          (two.navigationEndpoint as { browseEndpoint?: { browseId?: string } } | undefined)?.browseEndpoint?.browseId ?? ''
        );
        if (!bid) continue;
        if (!firstChartPlaylistId) firstChartPlaylistId = bid;
        addPlaylist({
          id: `ytmusic:${bid}`,
          source: 'ytmusic',
          externalId: bid,
          title: readYtRuns(two.title as Record<string, unknown> | undefined),
          subtitle: readYtRuns(two.subtitle as Record<string, unknown> | undefined) || 'Bảng xếp hạng YT Music',
          artworkUrl: readYtThumbs(two.thumbnailRenderer as Record<string, unknown> | undefined),
        });
      } else if (item.musicResponsiveListItemRenderer) {
        addTrack(parseYtTrackRenderer(item.musicResponsiveListItemRenderer as Record<string, unknown>));
      }
    }
  }

  // 3) Explore Trending tracks + new releases (FEmusic_explore)
  const expSecs =
    (
      (exploreData?.contents as Record<string, unknown> | undefined)?.singleColumnBrowseResultsRenderer as
        | { tabs?: Array<{ tabRenderer?: { content?: { sectionListRenderer?: { contents?: Array<Record<string, unknown>> } } } }> }
        | undefined
    )?.tabs?.[0]?.tabRenderer?.content?.sectionListRenderer?.contents ?? [];
  for (const sec of expSecs) {
    const car = sec.musicCarouselShelfRenderer as { contents?: Array<Record<string, unknown>> } | undefined;
    if (!car?.contents) continue;
    for (const item of car.contents) {
      if (item.musicResponsiveListItemRenderer) {
        addTrack(parseYtTrackRenderer(item.musicResponsiveListItemRenderer as Record<string, unknown>));
      } else if (item.musicTwoRowItemRenderer && playlists.length < 16) {
        const two = item.musicTwoRowItemRenderer as Record<string, unknown>;
        const bid = String(
          (two.navigationEndpoint as { browseEndpoint?: { browseId?: string } } | undefined)?.browseEndpoint?.browseId ?? ''
        );
        if (bid) {
          addPlaylist({
            id: `ytmusic:${bid}`,
            source: 'ytmusic',
            externalId: bid,
            title: readYtRuns(two.title as Record<string, unknown> | undefined),
            subtitle: readYtRuns(two.subtitle as Record<string, unknown> | undefined) || 'Đề xuất YT Music',
            artworkUrl: readYtThumbs(two.thumbnailRenderer as Record<string, unknown> | undefined),
          });
        }
      }
    }
  }

  if (charts.length < 15 && firstChartPlaylistId) {
    const extra = await fetchYouTubeMusicPlaylistTracks(firstChartPlaylistId);
    for (const tr of extra) {
      if (charts.length >= 30) break;
      addTrack(tr);
    }
  }

  return { charts: charts.slice(0, 30), playlists: playlists.slice(0, 18) };
}

const IOS_UA = 'com.google.ios.youtube/19.29.1 (iPhone16,2; U; CPU iOS 17_5_1 like Mac OS X)';
const YT_MUSIC_UA = 'com.google.android.apps.youtube.music/7.03.52 (Linux; U; Android 14) gzip';

async function probeStreamUrl(url: string, ua: string, referer?: string): Promise<boolean> {
  if (!url || !isAllowedRemoteUrl(url)) return false;
  try {
    const headers: Record<string, string> = {
      'User-Agent': ua,
      Accept: '*/*',
      Range: 'bytes=0-1023',
    };
    if (referer) headers.Referer = referer;
    const r = await fetch(url, { headers, signal: AbortSignal.timeout(5000) });
    if (!r.ok && r.status !== 206) return false;
    const ct = (r.headers.get('content-type') || '').toLowerCase();
    if (ct.startsWith('text/html') || ct.includes('mpegurl')) return false;
    try {
      const reader = r.body?.getReader();
      if (reader) {
        const { value } = await reader.read();
        await reader.cancel().catch(() => {});
        if (!value || value.length === 0) return false;
        const head = Buffer.from(value.subarray(0, 16)).toString('ascii').trim();
        if (head.startsWith('<') || head.startsWith('#EXTM3U')) return false;
      }
    } catch {
      // ignore body inspect cancel error
    }
    return true;
  } catch {
    return false;
  }
}

function pickAudioByQuality<T extends { bitrate?: number; mimeType?: string }>(
  list: T[],
  quality: string
): T[] {
  const sorted = [...list].sort((a, b) => {
    const ma = a.mimeType?.includes('audio/mp4') || a.mimeType?.includes('audio/mpeg') ? 1 : 0;
    const mb = b.mimeType?.includes('audio/mp4') || b.mimeType?.includes('audio/mpeg') ? 1 : 0;
    if (ma !== mb) return mb - ma;
    const ba = a.bitrate ?? 0;
    const bb = b.bitrate ?? 0;
    if (quality === '128') {
      return Math.abs(ba - 128000) - Math.abs(bb - 128000);
    }
    return bb - ba;
  });
  return sorted;
}

async function resolveYouTubeMusic(videoId: string, title: string, artist: string, quality = '320') {
  let streamUrl = '';
  let mimeType = 'audio/mp4';
  let userAgent = ANDROID_VR_UA;
  let lyricsText = '';

  const ytClients: Array<{
    endpoint: string;
    ua: string;
    origin: string;
    client: Record<string, unknown>;
  }> = [
    {
      endpoint: 'https://music.youtube.com/youtubei/v1/player?prettyPrint=false',
      ua: ANDROID_VR_UA,
      origin: 'https://music.youtube.com',
      client: {
        clientName: 'ANDROID_VR',
        clientVersion: '1.60.19',
        deviceMake: 'Oculus',
        deviceModel: 'Quest 3',
        osName: 'Android',
        osVersion: '12L',
        androidSdkVersion: 32,
        hl: 'vi',
        gl: 'VN',
      },
    },
    {
      endpoint: 'https://music.youtube.com/youtubei/v1/player?prettyPrint=false',
      ua: YT_MUSIC_UA,
      origin: 'https://music.youtube.com',
      client: {
        clientName: 'ANDROID_MUSIC',
        clientVersion: '7.03.52',
        osName: 'Android',
        osVersion: '14',
        androidSdkVersion: 34,
        hl: 'vi',
        gl: 'VN',
      },
    },
    {
      endpoint: 'https://www.youtube.com/youtubei/v1/player?prettyPrint=false',
      ua: IOS_UA,
      origin: 'https://www.youtube.com',
      client: {
        clientName: 'IOS',
        clientVersion: '19.29.1',
        deviceMake: 'Apple',
        deviceModel: 'iPhone16,2',
        osName: 'iPhone',
        osVersion: '17.5.1.21F90',
        hl: 'vi',
        gl: 'VN',
      },
    },
  ];

  for (const cfg of ytClients) {
    if (streamUrl) break;
    try {
      const r = await fetch(cfg.endpoint, {
        method: 'POST',
        signal: AbortSignal.timeout(8000),
        headers: {
          'Content-Type': 'application/json',
          'User-Agent': cfg.ua,
          Origin: cfg.origin,
          Referer: `${cfg.origin}/`,
        },
        body: JSON.stringify({
          context: { client: cfg.client },
          videoId,
          racyCheckOk: true,
          contentCheckOk: true,
        }),
      });
      if (!r.ok) continue;
      const j = (await r.json()) as {
        playabilityStatus?: { status?: string };
        streamingData?: { adaptiveFormats?: Array<{ mimeType?: string; url?: string; bitrate?: number }> };
      };
      if (j.playabilityStatus?.status && j.playabilityStatus.status !== 'OK') continue;
      const formats = (j.streamingData?.adaptiveFormats ?? []).filter(
        (f) => typeof f.mimeType === 'string' && f.mimeType.startsWith('audio/') && typeof f.url === 'string' && f.url
      );
      const ordered = pickAudioByQuality(formats, quality);
      for (const cand of ordered.slice(0, 4)) {
        if (!cand.url) continue;
        if (await probeStreamUrl(cand.url, cfg.ua)) {
          streamUrl = cand.url;
          mimeType = (cand.mimeType || 'audio/mp4').split(';')[0].trim();
          userAgent = cfg.ua;
          break;
        }
      }
    } catch {
      // try next client
    }
  }

  if (!streamUrl) {
    const pipedMirrors = [
      'https://api.piped.private.coffee',
      'https://pipedapi.kavin.rocks',
      'https://pipedapi.adminforge.de',
      'https://pipedapi.leptons.xyz',
    ];
    for (const host of pipedMirrors) {
      if (streamUrl) break;
      try {
        const p = await fetch(`${host}/streams/${encodeURIComponent(videoId)}`, {
          signal: AbortSignal.timeout(6500),
          headers: { 'User-Agent': DESKTOP_UA },
        });
        if (!p.ok) continue;
        const pj = (await p.json()) as {
          audioStreams?: Array<{ url?: string; mimeType?: string; bitrate?: number }>;
        };
        const ordered = pickAudioByQuality(
          (pj.audioStreams ?? []).filter((x) => typeof x.url === 'string' && x.url),
          quality
        );
        for (const cand of ordered.slice(0, 2)) {
          if (cand.url && (await probeStreamUrl(cand.url, DESKTOP_UA))) {
            streamUrl = cand.url;
            mimeType = (cand.mimeType || 'audio/mp4').split(';')[0].trim();
            userAgent = DESKTOP_UA;
            break;
          }
        }
      } catch {
        // try next mirror
      }
    }
  }

  if (!streamUrl && title) {
    const cleanedTitle = title
      .replace(/\s*[\[(][^)\]]*(official|mv|video|lyric|audio|live|hd|4k)[^)\]]*[\])]/gi, '')
      .trim();
    const qStr = `${cleanedTitle || title} ${artist}`.trim();
    const nctHits = await searchNhacCuaTui(qStr);
    for (const hit of nctHits) {
      const candidateUrl = hit.streamUrl || (await resolveNhacCuaTui(hit.externalId, title, artist, quality)).streamUrl;
      if (candidateUrl && (await probeStreamUrl(candidateUrl, DESKTOP_UA, 'https://www.nhaccuatui.com/'))) {
        streamUrl = candidateUrl;
        mimeType = 'audio/mpeg';
        userAgent = DESKTOP_UA;
        break;
      }
    }
    if (!streamUrl) {
      const zHits = await searchZingMp3(qStr);
      if (zHits[0]) {
        const st = await callZingApi('/api/v2/song/get/streaming', { id: zHits[0].externalId }).catch(() => null);
        const d = st?.err === 0 && st.data && typeof st.data === 'object' ? (st.data as Record<string, unknown>) : null;
        const chosen =
          quality === '128'
            ? (typeof d?.['128'] === 'string' && d['128'].startsWith('http') ? d['128'] : '') ||
              (typeof d?.['320'] === 'string' && d['320'].startsWith('http') ? d['320'] : '')
            : (typeof d?.['320'] === 'string' && d['320'].startsWith('http') ? d['320'] : '') ||
              (typeof d?.['128'] === 'string' && d['128'].startsWith('http') ? d['128'] : '');
        if (chosen && (await probeStreamUrl(chosen, DESKTOP_UA, 'https://zingmp3.vn/'))) {
          streamUrl = chosen;
          mimeType = 'audio/mpeg';
          userAgent = DESKTOP_UA;
        }
      }
    }
  }

  if (title) {
    try {
      const lr = await fetch(
        `https://lrclib.net/api/search?q=${encodeURIComponent(`${title} ${artist}`.trim())}`,
        { signal: AbortSignal.timeout(8000) }
      );
      if (lr.ok) {
        const arr = (await lr.json()) as Array<{ syncedLyrics?: string; plainLyrics?: string }>;
        const syn = arr.find((x) => x.syncedLyrics?.trim())?.syncedLyrics?.trim();
        const pl = arr.find((x) => x.plainLyrics?.trim())?.plainLyrics?.trim();
        lyricsText = syn || pl || '';
      }
    } catch {
      // ignore
    }
  }

  return { streamUrl, mimeType, userAgent, lyricsText };
}

async function ensureZingCookies(): Promise<string> {
  const now = Date.now();
  if (cachedZingCookie && now - cachedZingCookieAt < 10 * 60 * 1000) return cachedZingCookie;
  try {
    const r = await fetch('https://zingmp3.vn/', {
      signal: AbortSignal.timeout(10000),
      headers: { 'User-Agent': DESKTOP_UA },
    });
    const setCookies = typeof r.headers.getSetCookie === 'function' ? r.headers.getSetCookie() : [];
    if (setCookies.length > 0) {
      cachedZingCookie = setCookies.map((c) => c.split(';')[0]).join('; ');
      cachedZingCookieAt = now;
    }
  } catch {
    // ignore
  }
  return cachedZingCookie;
}

async function callZingApi(apiPath: string, extra: Record<string, string>) {
  const cookies = await ensureZingCookies();
  const ctime = String(Math.floor(Date.now() / 1000));
  const params: Record<string, string> = { ...extra, ctime, version: ZING_VERSION };
  const allowed = ['ctime', 'id', 'type', 'page', 'count', 'version'];
  const str = allowed
    .filter((k) => params[k] !== undefined && params[k] !== '')
    .sort()
    .map((k) => `${k}=${params[k]}`)
    .join('');
  const h256 = crypto.createHash('sha256').update(str).digest('hex');
  params.sig = crypto.createHmac('sha512', ZING_SECRET).update(apiPath + h256).digest('hex');
  params.apiKey = ZING_API_KEY;
  const qs = new URLSearchParams(params).toString();
  const res = await fetch(`https://zingmp3.vn${apiPath}?${qs}`, {
    signal: AbortSignal.timeout(10000),
    headers: {
      'User-Agent': DESKTOP_UA,
      Referer: 'https://zingmp3.vn/',
      ...(cookies ? { Cookie: cookies } : {}),
    },
  });
  return (await res.json()) as Record<string, unknown>;
}

function mapZingSong(it: Record<string, unknown>): OnlineTrackDto {
  return {
    id: `zingmp3:${String(it.encodeId ?? '')}`,
    source: 'zingmp3',
    externalId: String(it.encodeId ?? ''),
    title: String(it.title ?? ''),
    artist: String(it.artistsNames ?? ''),
    album: String((it.album as { title?: string } | undefined)?.title ?? ''),
    durationMs: Number(it.duration ?? 0) * 1000,
    artworkUrl: String(it.thumbnailM ?? it.thumbnail ?? ''),
    streamUrl: '',
  };
}

async function searchZingMp3(query: string): Promise<OnlineTrackDto[]> {
  try {
    const j = await callZingApi('/api/v2/search', { q: query, type: 'song', page: '1', count: '15' });
    if (j.err !== 0) return [];
    const items = (j.data as { items?: Array<Record<string, unknown>> } | undefined)?.items ?? [];
    return items
      .filter((it) => typeof it.encodeId === 'string' && it.encodeId)
      .map(mapZingSong);
  } catch {
    return [];
  }
}

async function fetchZingPlaylistTracks(id: string): Promise<OnlineTrackDto[]> {
  try {
    const j = await callZingApi('/api/v2/page/get/playlist', { id });
    if (j.err !== 0) return [];
    const songObj = (j.data as { song?: { items?: Array<Record<string, unknown>> } } | undefined)?.song;
    const items = songObj?.items ?? [];
    return items
      .filter((it) => typeof it.encodeId === 'string' && it.encodeId)
      .slice(0, 60)
      .map(mapZingSong);
  } catch {
    return [];
  }
}

async function exploreZingMp3(): Promise<OnlineExploreDto> {
  const [chartRes, homeRes] = await Promise.all([
    callZingApi('/api/v2/page/get/chart-home', {}).catch(() => null),
    callZingApi('/api/v2/page/get/home', { page: '1', count: '30' }).catch(() => null),
  ]);

  const charts: OnlineTrackDto[] = [];
  const playlists: OnlinePlaylistDto[] = [];
  const seenPl = new Set<string>();
  const addPl = (pl: OnlinePlaylistDto) => {
    if (!pl.externalId || !pl.title || seenPl.has(pl.externalId)) return;
    seenPl.add(pl.externalId);
    playlists.push(pl);
  };

  if (chartRes && chartRes.err === 0 && chartRes.data && typeof chartRes.data === 'object') {
    const d = chartRes.data as Record<string, unknown>;
    const rtItems = ((d.RTChart as { items?: Array<Record<string, unknown>> } | undefined)?.items ?? []).slice(0, 40);
    for (const it of rtItems) {
      if (typeof it.encodeId === 'string' && it.encodeId) charts.push(mapZingSong(it));
    }
    const wc = d.weekChart as Record<string, { playlistId?: string; items?: Array<Record<string, unknown>> }> | undefined;
    if (wc) {
      const labels: Array<[string, string]> = [
        ['vn', 'BXH Tuần Nhạc Việt'],
        ['us', 'BXH Tuần Âu Mỹ'],
        ['korea', 'BXH Tuần K-Pop'],
      ];
      for (const [k, label] of labels) {
        const blk = wc[k];
        if (blk?.playlistId) {
          const thumb = String(blk.items?.[0]?.thumbnailM ?? blk.items?.[0]?.thumbnail ?? '');
          addPl({
            id: `zingmp3:${blk.playlistId}`,
            source: 'zingmp3',
            externalId: blk.playlistId,
            title: label,
            subtitle: 'Bảng xếp hạng Zing MP3',
            artworkUrl: thumb,
          });
        }
      }
    }
  }

  if (homeRes && homeRes.err === 0 && homeRes.data && typeof homeRes.data === 'object') {
    const sections = ((homeRes.data as { items?: Array<Record<string, unknown>> }).items ?? []);
    for (const sec of sections) {
      if (sec.sectionType !== 'playlist') continue;
      const secTitle = String(sec.title ?? 'Gợi ý Zing MP3');
      const items = (sec.items as Array<Record<string, unknown>> | undefined) ?? [];
      for (const it of items) {
        const pid = String(it.encodeId ?? '');
        const title = String(it.title ?? '');
        if (!pid || !title) continue;
        addPl({
          id: `zingmp3:${pid}`,
          source: 'zingmp3',
          externalId: pid,
          title,
          subtitle: String(it.artistsNames ?? '') || secTitle,
          artworkUrl: String(it.thumbnailM ?? it.thumbnail ?? ''),
        });
      }
    }
  }

  return { charts: charts.slice(0, 30), playlists: playlists.slice(0, 18) };
}

function parseNctNuxtTracks(html: string, limit = 25): OnlineTrackDto[] {
  const m = html.match(/<script[^>]+id="__NUXT_DATA__"[^>]*>([\s\S]*?)<\/script>/);
  if (!m) return [];
  const pool = JSON.parse(m[1]) as unknown[];
  const deref = (v: unknown, depth = 0): unknown => {
    if (depth > 6) return v;
    if (typeof v === 'number' && Number.isInteger(v) && v >= 0 && v < pool.length) {
      return deref(pool[v], depth + 1);
    }
    return v;
  };
  const out: OnlineTrackDto[] = [];
  const seen = new Set<string>();
  for (const raw of pool) {
    if (out.length >= limit) break;
    if (!raw || typeof raw !== 'object' || Array.isArray(raw)) continue;
    const obj = raw as Record<string, unknown>;
    if (!('key' in obj && 'name' in obj && 'streamURL' in obj)) continue;
    const key = String(deref(obj.key) ?? '');
    const title = String(deref(obj.name) ?? '');
    if (!key || !title || seen.has(key)) continue;
    seen.add(key);
    const artist = String(deref(obj.artistName) ?? '');
    const image = String(deref(obj.image) ?? '');
    const durVal = deref(obj.duration);
    const durationMs =
      typeof durVal === 'number' ? durVal * 1000 : typeof durVal === 'string' ? parseDurStrMs(durVal) : 0;

    let streamUrl = '';
    const sArr = deref(obj.streamURL);
    if (Array.isArray(sArr)) {
      for (const entryRef of sArr) {
        const entry = deref(entryRef) as Record<string, unknown> | undefined;
        if (!entry || typeof entry !== 'object') continue;
        const st = String(deref(entry.stream) ?? '');
        const dl = String(deref(entry.download) ?? '');
        const u = st.startsWith('http') ? st : dl.startsWith('http') ? dl : '';
        if (!u) continue;
        if (u.includes('_hq.mp3')) {
          streamUrl = u;
          break;
        }
        if (!streamUrl) streamUrl = u;
      }
    }
    out.push({
      id: `nhaccuatui:${key}`,
      source: 'nhaccuatui',
      externalId: key,
      title,
      artist: artist === 'null' ? '' : artist,
      album: 'NhacCuaTui',
      durationMs,
      artworkUrl: image.startsWith('http') ? image : '',
      streamUrl,
    });
  }
  return out;
}

async function searchNhacCuaTui(query: string): Promise<OnlineTrackDto[]> {
  try {
    const res = await fetch(`https://www.nhaccuatui.com/tim-kiem/bai-hat?q=${encodeURIComponent(query)}`, {
      signal: AbortSignal.timeout(10000),
      headers: { 'User-Agent': DESKTOP_UA },
    });
    if (!res.ok) return [];
    const html = await res.text();
    return parseNctNuxtTracks(html, 15);
  } catch {
    return [];
  }
}

async function fetchNctPlaylistTracks(id: string): Promise<OnlineTrackDto[]> {
  try {
    const cleanId = id.trim();
    if (!cleanId) return [];
    const url = cleanId.startsWith('chart:')
      ? `https://www.nhaccuatui.com/bai-hat/${cleanId.slice(6)}.html`
      : `https://www.nhaccuatui.com/playlist/p.${encodeURIComponent(cleanId)}.html`;
    const res = await fetch(url, {
      redirect: 'follow',
      signal: AbortSignal.timeout(10000),
      headers: { 'User-Agent': DESKTOP_UA },
    });
    if (!res.ok) return [];
    const html = await res.text();
    return parseNctNuxtTracks(html, 60);
  } catch {
    return [];
  }
}

async function exploreNhacCuaTui(): Promise<OnlineExploreDto> {
  try {
    const [chartRes, homeRes] = await Promise.all([
      fetch('https://www.nhaccuatui.com/bai-hat/top-20.nhac-viet.html', {
        signal: AbortSignal.timeout(10000),
        headers: { 'User-Agent': DESKTOP_UA },
      }).catch(() => null),
      fetch('https://www.nhaccuatui.com/', {
        signal: AbortSignal.timeout(10000),
        headers: { 'User-Agent': DESKTOP_UA },
      }).catch(() => null),
    ]);

    const charts = chartRes?.ok ? parseNctNuxtTracks(await chartRes.text(), 30) : [];
    const playlists: OnlinePlaylistDto[] = [];
    const seenPl = new Set<string>();
    const addPl = (pl: OnlinePlaylistDto) => {
      if (!pl.externalId || !pl.title || seenPl.has(pl.externalId)) return;
      seenPl.add(pl.externalId);
      playlists.push(pl);
    };

    const vnThumb = charts[0]?.artworkUrl || '';
    addPl({
      id: 'nhaccuatui:chart:top-20.nhac-viet',
      source: 'nhaccuatui',
      externalId: 'chart:top-20.nhac-viet',
      title: 'BXH Nhạc Việt',
      subtitle: 'Top bài hát nổi bật NCT',
      artworkUrl: vnThumb,
    });
    addPl({
      id: 'nhaccuatui:chart:top-20.au-my',
      source: 'nhaccuatui',
      externalId: 'chart:top-20.au-my',
      title: 'BXH Âu Mỹ',
      subtitle: 'Top US-UK nổi bật NCT',
      artworkUrl: charts[1]?.artworkUrl || vnThumb,
    });
    addPl({
      id: 'nhaccuatui:chart:top-20.nhac-han',
      source: 'nhaccuatui',
      externalId: 'chart:top-20.nhac-han',
      title: 'BXH Nhạc Hàn',
      subtitle: 'Top K-Pop nổi bật NCT',
      artworkUrl: charts[2]?.artworkUrl || vnThumb,
    });
    addPl({
      id: 'nhaccuatui:chart:top-20.nhac-hoa',
      source: 'nhaccuatui',
      externalId: 'chart:top-20.nhac-hoa',
      title: 'BXH Nhạc Hoa',
      subtitle: 'Top C-Pop nổi bật NCT',
      artworkUrl: charts[3]?.artworkUrl || vnThumb,
    });

    if (homeRes?.ok) {
      const html = await homeRes.text();
      const m = html.match(/<script[^>]+id="__NUXT_DATA__"[^>]*>([\s\S]*?)<\/script>/);
      if (m) {
        const pool = JSON.parse(m[1]) as unknown[];
        const deref = (v: unknown, depth = 0): unknown => {
          if (depth > 6) return v;
          if (typeof v === 'number' && Number.isInteger(v) && v >= 0 && v < pool.length) {
            return deref(pool[v], depth + 1);
          }
          return v;
        };
        for (const raw of pool) {
          if (playlists.length >= 18) break;
          if (!raw || typeof raw !== 'object' || Array.isArray(raw)) continue;
          const obj = raw as Record<string, unknown>;
          if (String(deref(obj.type) ?? '').toLowerCase() !== 'playlist') continue;
          const key = String(deref(obj.key) ?? '');
          const title = String(deref(obj.name) ?? '');
          const img = String(deref(obj.image) ?? '');
          if (!key || !title) continue;
          addPl({
            id: `nhaccuatui:${key}`,
            source: 'nhaccuatui',
            externalId: key,
            title,
            subtitle: 'Playlist NhacCuaTui',
            artworkUrl: img.startsWith('http') ? img : '',
          });
        }
      }
    }
    return { charts, playlists };
  } catch {
    return { charts: [], playlists: [] };
  }
}

async function resolveNhacCuaTui(key: string, title: string, artist: string, quality = '320') {
  let streamUrl = '';
  let lyricsText = '';
  try {
    const res = await fetch(`https://www.nhaccuatui.com/song/${encodeURIComponent(key)}`, {
      signal: AbortSignal.timeout(10000),
      headers: { 'User-Agent': DESKTOP_UA },
    });
    if (res.ok) {
      const html = await res.text();
      const m = html.match(/<script[^>]+id="__NUXT_DATA__"[^>]*>([\s\S]*?)<\/script>/);
      if (m) {
        const pool = JSON.parse(m[1]) as unknown[];
        const deref = (v: unknown, depth = 0): unknown => {
          if (depth > 6) return v;
          if (typeof v === 'number' && Number.isInteger(v) && v >= 0 && v < pool.length) {
            return deref(pool[v], depth + 1);
          }
          return v;
        };
        let lrcUrl = '';
        for (const item of pool) {
          if (typeof item === 'string' && item.startsWith('https://') && item.includes('.lrc') && !lrcUrl) {
            lrcUrl = item;
          } else if (item && typeof item === 'object' && !Array.isArray(item)) {
            const o = item as Record<string, unknown>;
            if ('key' in o && 'streamURL' in o && String(deref(o.key)) === key) {
              const sArr = deref(o.streamURL);
              if (Array.isArray(sArr)) {
                let hq = '';
                let std = '';
                for (const ref of sArr) {
                  const ent = deref(ref) as Record<string, unknown> | undefined;
                  if (!ent || typeof ent !== 'object') continue;
                  const st = String(deref(ent.stream) ?? '');
                  const dl = String(deref(ent.download) ?? '');
                  const u = st.startsWith('http') ? st : dl.startsWith('http') ? dl : '';
                  if (!u) continue;
                  if (u.includes('_hq.mp3')) hq = u;
                  else if (!std) std = u;
                }
                streamUrl = quality === '128' ? std || hq : hq || std;
              }
            }
          }
        }
        if (lrcUrl && isAllowedRemoteUrl(lrcUrl)) {
          const lr = await fetch(lrcUrl, { signal: AbortSignal.timeout(8000), headers: { 'User-Agent': DESKTOP_UA } });
          if (lr.ok) lyricsText = (await lr.text()).trim();
        }
      }
    }
  } catch {
    // ignore
  }
  if (!lyricsText && title) {
    try {
      const lr = await fetch(
        `https://lrclib.net/api/search?q=${encodeURIComponent(`${title} ${artist}`.trim())}`,
        { signal: AbortSignal.timeout(8000) }
      );
      if (lr.ok) {
        const arr = (await lr.json()) as Array<{ syncedLyrics?: string; plainLyrics?: string }>;
        lyricsText = arr.find((x) => x.syncedLyrics?.trim())?.syncedLyrics?.trim() || '';
      }
    } catch {
      // ignore
    }
  }
  return { streamUrl, mimeType: 'audio/mpeg', userAgent: DESKTOP_UA, lyricsText };
}

async function resolveZingMp3(id: string, title: string, artist: string, quality = '320') {
  let streamUrl = '';
  let mimeType = 'audio/mpeg';
  let userAgent = DESKTOP_UA;
  let lyricsText = '';

  try {
    const [st, ly] = await Promise.all([
      callZingApi('/api/v2/song/get/streaming', { id }),
      callZingApi('/api/v2/lyric/get/lyric', { id }),
    ]);
    if (st.err === 0 && st.data && typeof st.data === 'object') {
      const d = st.data as Record<string, unknown>;
      const s320 = typeof d['320'] === 'string' ? d['320'] : '';
      const s128 = typeof d['128'] === 'string' ? d['128'] : '';
      const chosen =
        quality === '128'
          ? s128.startsWith('http')
            ? s128
            : s320.startsWith('http')
              ? s320
              : ''
          : s320.startsWith('http')
            ? s320
            : s128.startsWith('http')
              ? s128
              : '';
      if (chosen) streamUrl = chosen;
    }
    if (ly.err === 0 && ly.data && typeof ly.data === 'object') {
      const lrcFile = String((ly.data as Record<string, unknown>).file ?? '');
      if (lrcFile.startsWith('http') && isAllowedRemoteUrl(lrcFile)) {
        const lr = await fetch(lrcFile, { signal: AbortSignal.timeout(8000), headers: { 'User-Agent': DESKTOP_UA } });
        if (lr.ok) lyricsText = (await lr.text()).trim();
      }
    }
  } catch {
    // ignore
  }

  // Fallback audio from NCT or YTM if server IP is geo-blocked by Zing
  if (!streamUrl && title) {
    const nctHits = await searchNhacCuaTui(`${title} ${artist}`.trim());
    const nctWithUrl = nctHits.find((x) => x.streamUrl);
    if (nctWithUrl) {
      streamUrl = nctWithUrl.streamUrl;
    } else {
      const ytmHits = await searchYouTubeMusic(`${title} ${artist}`.trim());
      if (ytmHits[0]) {
        const yRes = await resolveYouTubeMusic(ytmHits[0].externalId, title, artist, quality);
        if (yRes.streamUrl) {
          streamUrl = yRes.streamUrl;
          mimeType = yRes.mimeType;
          userAgent = yRes.userAgent;
        }
      }
    }
  }

  return { streamUrl, mimeType, userAgent, lyricsText };
}

async function startServer() {
  const app = express();
  app.use(express.json({ limit: '2mb' }));

  // iTunes Search API proxy
  app.get('/api/itunes', async (req, res) => {
    const term = String(req.query.term ?? '').trim();
    if (!term) {
      res.json({ results: [] });
      return;
    }
    try {
      const url = `https://itunes.apple.com/search?term=${encodeURIComponent(term)}&media=music&entity=song&limit=15`;
      const { text } = await fetchTextWithTimeout(url, 10000);
      if (!text) {
        res.json({ results: [] });
        return;
      }
      const data = JSON.parse(text) as { results?: Array<Record<string, unknown>> };
      const results = (data.results ?? []).map((o) => {
        const thumb = typeof o.artworkUrl100 === 'string' && o.artworkUrl100 ? o.artworkUrl100 : null;
        const artUrl = thumb ? thumb.replace('100x100bb', '600x600bb') : null;
        return {
          title: String(o.trackName ?? ''),
          artist: String(o.artistName ?? ''),
          album: String(o.collectionName ?? ''),
          artUrl,
          thumbUrl: thumb,
        };
      });
      res.json({ results });
    } catch {
      res.json({ results: [] });
    }
  });

  // LRCLIB API proxy
  app.get('/api/lrclib', async (req, res) => {
    const title = String(req.query.title ?? '').trim();
    const artist = String(req.query.artist ?? '').trim();
    const album = String(req.query.album ?? '').trim();
    const duration = Number(req.query.duration ?? 0) || 0;
    if (!title) {
      res.json({ lyric: null });
      return;
    }
    const toLyr = (o: Record<string, unknown> | null) => {
      if (!o) return null;
      const syn = typeof o.syncedLyrics === 'string' ? o.syncedLyrics : '';
      if (syn.trim()) return { text: syn, synced: true, source: 'LRCLIB' };
      const pl = typeof o.plainLyrics === 'string' ? o.plainLyrics : '';
      if (pl.trim()) return { text: pl, synced: false, source: 'LRCLIB' };
      return null;
    };
    try {
      if (artist && duration > 0) {
        const getUrl =
          `https://lrclib.net/api/get?track_name=${encodeURIComponent(title)}` +
          `&artist_name=${encodeURIComponent(artist)}` +
          `&album_name=${encodeURIComponent(album)}` +
          `&duration=${Math.round(duration)}`;
        const { text: g } = await fetchTextWithTimeout(getUrl, 10000);
        if (g) {
          const hit = toLyr(JSON.parse(g) as Record<string, unknown>);
          if (hit) {
            res.json({ lyric: hit });
            return;
          }
        }
      }
      const searchUrl = `https://lrclib.net/api/search?q=${encodeURIComponent(`${title} ${artist}`.trim())}`;
      const { text: s } = await fetchTextWithTimeout(searchUrl, 10000);
      if (s) {
        const arr = JSON.parse(s) as Array<Record<string, unknown>>;
        let plain: { text: string; synced: boolean; source: string } | null = null;
        for (const item of arr) {
          const l = toLyr(item);
          if (!l) continue;
          if (l.synced) {
            res.json({ lyric: l });
            return;
          }
          if (!plain) plain = l;
        }
        res.json({ lyric: plain });
        return;
      }
    } catch {
      // ignore
    }
    res.json({ lyric: null });
  });

  // Kugeci + Lyricsify fallback proxy (matching LyricsWeb.kt)
  app.get('/api/lyricsweb', async (req, res) => {
    const title = String(req.query.title ?? '').trim();
    const artist = String(req.query.artist ?? '').trim();
    if (!title) {
      res.json({ lyric: null, notes: '' });
      return;
    }
    const notes: string[] = [];
    const q = encodeURIComponent(`${title} ${artist}`.trim());
    const han = Array.from(`${title}${artist}`).some(isHan);
    const order = han ? ['kugeci', 'lyricsify'] : ['lyricsify', 'kugeci'];

    for (const src of order) {
      const r =
        src === 'kugeci'
          ? await tryWebSource(
              'Kugeci',
              'https://www.kugeci.com',
              `https://www.kugeci.com/search?q=${q}`,
              /\/(song|lrc|lyric)s?\//,
              title,
              notes
            )
          : await tryWebSource(
              'Lyricsify',
              'https://www.lyricsify.com',
              `https://www.lyricsify.com/search?q=${q}`,
              /\/lyrics?\//,
              title,
              notes
            );
      if (r) {
        res.json({
          lyric: { text: r, synced: true, source: src === 'kugeci' ? 'Kugeci' : 'Lyricsify' },
          notes: notes.join('; '),
        });
        return;
      }
    }
    res.json({ lyric: null, notes: notes.join('; ') });
  });

  // Free translation + pinyin romanization proxy (Chinese -> Vietnamese, no API key required)
  app.get('/api/translate', async (req, res) => {
    const q = String(req.query.q ?? '').trim();
    const sl = String(req.query.sl ?? 'zh-CN').trim() || 'zh-CN';
    const tl = String(req.query.tl ?? 'vi').trim() || 'vi';
    const wantRm = String(req.query.rm ?? '') === '1';
    if (!q) {
      res.json({ translated: '', romanized: '' });
      return;
    }
    try {
      const dtParam = wantRm ? 'dt=t&dt=rm' : 'dt=t';
      const url = `https://translate.googleapis.com/translate_a/single?client=gtx&sl=${encodeURIComponent(sl)}&tl=${encodeURIComponent(tl)}&${dtParam}&q=${encodeURIComponent(q)}`;
      const upstream = await fetch(url, {
        signal: AbortSignal.timeout(8000),
        headers: { 'User-Agent': DESKTOP_UA },
      });
      if (!upstream.ok) {
        res.status(upstream.status).json({ translated: '', romanized: '' });
        return;
      }
      const data = (await upstream.json()) as unknown[];
      const segs = Array.isArray(data[0]) ? (data[0] as unknown[]) : [];
      const translated = segs
        .map((s) => (Array.isArray(s) && typeof s[0] === 'string' ? s[0] : ''))
        .join('')
        .trim();
      const romanized = segs
        .map((s) => (Array.isArray(s) && s[0] === null && typeof s[3] === 'string' ? s[3] : ''))
        .filter(Boolean)
        .join('\n')
        .trim();
      res.json({ translated, romanized });
    } catch {
      res.status(502).json({ translated: '', romanized: '' });
    }
  });

  // Image proxy to avoid CORS issues when saving covers into ID3 or extracting palette colors
  app.get('/api/image', async (req, res) => {
    const url = String(req.query.url ?? '').trim();
    if (!url || !isAllowedRemoteUrl(url)) {
      res.status(400).send('Invalid image URL');
      return;
    }
    try {
      const ctrl = new AbortController();
      const timer = setTimeout(() => ctrl.abort(), 12000);
      const upstream = await fetch(url, {
        signal: ctrl.signal,
        headers: { 'User-Agent': UA },
      });
      clearTimeout(timer);
      if (!upstream.ok) {
        res.status(upstream.status).send('Image fetch failed');
        return;
      }
      const ct = upstream.headers.get('content-type') || 'image/jpeg';
      if (!ct.startsWith('image/')) {
        res.status(400).send('Not an image');
        return;
      }
      const buf = Buffer.from(await upstream.arrayBuffer());
      if (buf.length > 10 * 1024 * 1024) {
        res.status(413).send('Image too large');
        return;
      }
      res.setHeader('Content-Type', ct);
      res.setHeader('Cache-Control', 'public, max-age=3600');
      res.send(buf);
    } catch {
      res.status(502).send('Failed to proxy image');
    }
  });

  // DeepSeek Chinese pinyin + Vietnamese translation proxy (only when user supplies key)
  app.post('/api/deepseek', async (req, res) => {
    const body = req.body as { key?: string; lines?: string[] };
    const apiKey = (body.key || '').trim();
    const lines = Array.isArray(body.lines) ? body.lines : [];
    if (!apiKey) {
      res.status(400).json({ error: 'Chưa nhập DeepSeek API key (Cài đặt > Nâng cao > Lời bài hát)' });
      return;
    }
    if (lines.length === 0) {
      res.json({ lines: [] });
      return;
    }
    const sys =
      'Bạn là chuyên gia dịch lời bài hát tiếng Trung sang tiếng Việt. Bạn nhận một mảng JSON gồm các dòng lời. ' +
      'Với MỖI dòng, trả về pinyin có dấu thanh (các âm tiết cách nhau bằng khoảng trắng, viết thường) ' +
      'và bản dịch tiếng Việt mượt mà, tự nhiên, giữ ý thơ và cảm xúc của lời hát. ' +
      'Chỉ trả về JSON đúng dạng {"lines":[{"pinyin":"...","vi":"..."}]} ' +
      'với số phần tử đúng bằng số dòng đầu vào và đúng thứ tự.';
    const user = `Các dòng lời (JSON): ${JSON.stringify(lines)}`;
    try {
      const ctrl = new AbortController();
      const timer = setTimeout(() => ctrl.abort(), 120000);
      const upstream = await fetch('https://api.deepseek.com/chat/completions', {
        method: 'POST',
        signal: ctrl.signal,
        headers: {
          'Content-Type': 'application/json',
          Authorization: `Bearer ${apiKey}`,
        },
        body: JSON.stringify({
          model: 'deepseek-chat',
          temperature: 1.0,
          stream: false,
          response_format: { type: 'json_object' },
          messages: [
            { role: 'system', content: sys },
            { role: 'user', content: user },
          ],
        }),
      });
      clearTimeout(timer);
      const txt = await upstream.text();
      if (!upstream.ok) {
        const suffix =
          upstream.status === 401
            ? ' (API key sai)'
            : upstream.status === 402
              ? ' (hết số dư tài khoản)'
              : upstream.status === 429
                ? ' (gửi quá nhanh, thử lại sau)'
                : '';
        res.status(upstream.status).json({ error: `DeepSeek: HTTP ${upstream.status}${suffix}` });
        return;
      }
      const parsed = JSON.parse(txt) as {
        choices?: Array<{ message?: { content?: string } }>;
      };
      const content = parsed.choices?.[0]?.message?.content ?? '{}';
      const inner = JSON.parse(content) as { lines?: Array<{ pinyin?: string; vi?: string }> };
      const out = inner.lines ?? [];
      if (out.length !== lines.length) {
        res.status(502).json({
          error: `DeepSeek trả về sai số dòng (${out.length}/${lines.length}), thử lại`,
        });
        return;
      }
      res.json({
        lines: out.map((x) => ({
          pinyin: String(x.pinyin ?? ''),
          vi: String(x.vi ?? ''),
        })),
      });
    } catch (err) {
      const msg = err instanceof Error ? err.message : 'Unknown error';
      res.status(502).json({ error: `DeepSeek: lỗi ${msg}` });
    }
  });

  // Online music search: YouTube Music, Zing MP3, NhacCuaTui
  app.get('/api/online/search', async (req, res) => {
    const source = String(req.query.source ?? 'all');
    const q = String(req.query.q ?? '').trim();
    if (!q) {
      res.json({ results: [] });
      return;
    }
    try {
      const buckets: OnlineTrackDto[][] = await Promise.all([
        source === 'all' || source === 'ytmusic' ? searchYouTubeMusic(q) : Promise.resolve([]),
        source === 'all' || source === 'zingmp3' ? searchZingMp3(q) : Promise.resolve([]),
        source === 'all' || source === 'nhaccuatui' ? searchNhacCuaTui(q) : Promise.resolve([]),
      ]);
      const nonEmpty = buckets.filter((b) => b.length > 0);
      const merged: OnlineTrackDto[] = [];
      const maxLen = Math.max(0, ...nonEmpty.map((b) => b.length));
      for (let i = 0; i < maxLen; i++) {
        for (const b of nonEmpty) {
          if (i < b.length) merged.push(b[i]);
        }
      }
      res.json({ results: merged });
    } catch {
      res.json({ results: [] });
    }
  });

  // Suggested playlists & charts for YouTube Music, Zing MP3, NhacCuaTui
  app.get('/api/online/explore', async (req, res) => {
    const source = String(req.query.source ?? 'all');
    try {
      const buckets: OnlineExploreDto[] = await Promise.all([
        source === 'all' || source === 'ytmusic'
          ? exploreYouTubeMusic()
          : Promise.resolve({ charts: [], playlists: [] }),
        source === 'all' || source === 'zingmp3'
          ? exploreZingMp3()
          : Promise.resolve({ charts: [], playlists: [] }),
        source === 'all' || source === 'nhaccuatui'
          ? exploreNhacCuaTui()
          : Promise.resolve({ charts: [], playlists: [] }),
      ]);
      const nonEmptyCharts = buckets.map((b) => b.charts).filter((c) => c.length > 0);
      const nonEmptyPls = buckets.map((b) => b.playlists).filter((p) => p.length > 0);
      const charts: OnlineTrackDto[] = [];
      const playlists: OnlinePlaylistDto[] = [];
      const maxC = Math.max(0, ...nonEmptyCharts.map((c) => c.length));
      for (let i = 0; i < maxC && charts.length < 40; i++) {
        for (const b of nonEmptyCharts) {
          if (i < b.length) charts.push(b[i]);
        }
      }
      const maxP = Math.max(0, ...nonEmptyPls.map((p) => p.length));
      for (let i = 0; i < maxP && playlists.length < 24; i++) {
        for (const b of nonEmptyPls) {
          if (i < b.length) playlists.push(b[i]);
        }
      }
      res.json({ charts, playlists });
    } catch {
      res.json({ charts: [], playlists: [] });
    }
  });

  // Tracks inside a specific playlist/chart card
  app.get('/api/online/playlist', async (req, res) => {
    const source = String(req.query.source ?? '');
    const id = String(req.query.id ?? '').trim();
    if (!id) {
      res.json({ results: [] });
      return;
    }
    try {
      const results =
        source === 'ytmusic'
          ? await fetchYouTubeMusicPlaylistTracks(id)
          : source === 'zingmp3'
            ? await fetchZingPlaylistTracks(id)
            : source === 'nhaccuatui'
              ? await fetchNctPlaylistTracks(id)
              : [];
      res.json({ results });
    } catch {
      res.json({ results: [] });
    }
  });

  // Resolve playable stream URL & synced lyrics for an online track
  app.get('/api/online/resolve', async (req, res) => {
    const source = String(req.query.source ?? '');
    const id = String(req.query.id ?? '');
    const title = String(req.query.title ?? '');
    const artist = String(req.query.artist ?? '');
    const quality = String(req.query.quality ?? '320');
    if (!id) {
      res.status(400).json({ error: 'Missing id' });
      return;
    }
    try {
      const resolved =
        source === 'ytmusic'
          ? await resolveYouTubeMusic(id, title, artist, quality)
          : source === 'zingmp3'
            ? await resolveZingMp3(id, title, artist, quality)
            : source === 'nhaccuatui'
              ? await resolveNhacCuaTui(id, title, artist, quality)
              : null;
      if (!resolved || !resolved.streamUrl) {
        res.status(404).json({ error: 'Không tìm được link phát cho bài hát này' });
        return;
      }
      res.json(resolved);
    } catch {
      res.status(502).json({ error: 'Lỗi lấy link phát nhạc' });
    }
  });

  // Range-capable CORS-free audio stream & download proxy
  app.get('/api/online/proxy', async (req, res) => {
    const url = String(req.query.url ?? '').trim();
    const ua = String(req.query.ua ?? '').trim() || DESKTOP_UA;
    const isDl = req.query.dl === '1';
    const rawFile = String(req.query.filename ?? 'amusic-track.mp3').replace(/[\\/:*?"<>|\r\n]/g, '_');
    if (!url || !isAllowedRemoteUrl(url)) {
      res.status(400).send('Invalid stream URL');
      return;
    }
    try {
      const host = new URL(url).hostname.toLowerCase();
      const headers: Record<string, string> = { 'User-Agent': ua };
      if (host.includes('nct.vn') || host.includes('nhaccuatui')) {
        headers.Referer = 'https://www.nhaccuatui.com/';
      } else if (host.includes('zmdcdn') || host.includes('zingmp3')) {
        headers.Referer = 'https://zingmp3.vn/';
      } else if (host.includes('googlevideo.com') || host.includes('youtube.com')) {
        headers.Referer = 'https://www.youtube.com/';
      }
      if (typeof req.headers.range === 'string' && req.headers.range) {
        headers.Range = req.headers.range;
      }
      const controller = new AbortController();
      req.on('close', () => {
        controller.abort();
      });
      const upstream = await fetch(url, { headers, signal: controller.signal });
      if (!upstream.ok && upstream.status !== 206) {
        res.status(upstream.status).send('Upstream error');
        return;
      }
      const ct = upstream.headers.get('content-type') || 'audio/mpeg';
      if (ct.startsWith('text/html')) {
        res.status(400).send('Unexpected upstream type');
        return;
      }
      res.status(upstream.status);
      res.setHeader('Access-Control-Allow-Origin', '*');
      res.setHeader('Access-Control-Expose-Headers', 'Content-Length, Content-Range, Accept-Ranges, Content-Type');
      res.setHeader('Content-Type', ct);
      res.setHeader('Accept-Ranges', 'bytes');
      const cl = upstream.headers.get('content-length');
      if (cl) res.setHeader('Content-Length', cl);
      const cr = upstream.headers.get('content-range');
      if (cr) res.setHeader('Content-Range', cr);
      if (isDl) {
        res.setHeader('Content-Disposition', `attachment; filename="${encodeURIComponent(rawFile)}"`);
      }
      if (!upstream.body) {
        res.end();
        return;
      }
      const reader = upstream.body.getReader();
      while (true) {
        const { done, value } = await reader.read();
        if (done) break;
        if (value) res.write(Buffer.from(value));
      }
      res.end();
    } catch {
      if (!res.headersSent) res.status(502).send('Failed to proxy stream');
      else res.end();
    }
  });

  if (process.env.NODE_ENV !== 'production') {
    app.get('/@vite/client', (_req, res) => {
      res.type('application/javascript');
      res.setHeader('Cache-Control', 'no-cache');
      res.send(`import '/@vite/env';
const sheetsMap = new Map();
if ("document" in globalThis) {
  document.querySelectorAll("style[data-vite-dev-id]").forEach((el) => {
    sheetsMap.set(el.getAttribute("data-vite-dev-id"), el);
  });
}
export function updateStyle(id, content) {
  let style = sheetsMap.get(id);
  if (!style) {
    style = document.createElement("style");
    style.setAttribute("type", "text/css");
    style.setAttribute("data-vite-dev-id", id);
    style.textContent = content;
    document.head.appendChild(style);
  } else {
    style.textContent = content;
  }
  sheetsMap.set(id, style);
}
export function removeStyle(id) {
  const style = sheetsMap.get(id);
  if (style && style.parentNode) {
    style.parentNode.removeChild(style);
    sheetsMap.delete(id);
  }
}
export function createHotContext() {
  return {
    data: {},
    accept() {},
    acceptExports() {},
    dispose() {},
    prune() {},
    decline() {},
    invalidate() {},
    on() {},
    off() {},
    send() {},
  };
}
export function injectQuery(url, queryToInject) {
  if (url[0] !== "." && url[0] !== "/") return url;
  const pathname = url.replace(/[?#].*$/, "");
  const { search, hash } = new URL(url, "http://vite.dev");
  return \`\${pathname}?\${queryToInject}\${search ? "&" + search.slice(1) : ""}\${hash || ""}\`;
}
const BaseEl = globalThis.HTMLElement || class {};
export class ErrorOverlay extends BaseEl {}
`);
    });
    const vite = await createViteServer({
      server: { middlewareMode: true, hmr: false, ws: false },
      appType: 'spa',
    });
    app.use(vite.middlewares);
  } else {
    const distDir = path.join(__dirname, 'dist');
    app.use(express.static(distDir));
    app.get('*', (_req, res) => {
      res.sendFile(path.join(distDir, 'index.html'));
    });
  }

  app.listen(3000, '0.0.0.0', () => {
    console.log('AA Music server running at http://0.0.0.0:3000');
  });
}

startServer();
