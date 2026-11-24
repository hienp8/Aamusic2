import { registerPlugin } from '@capacitor/core';
import type { DownloadQuality, OnlineExploreData, OnlineSource, OnlineTrack } from '../types';
import { isNativeAndroid, LocalMusic } from './nativeMusic';

export interface OnlineResolveResult {
  streamUrl: string;
  mimeType: string;
  userAgent?: string;
  lyricsText?: string;
}

export interface OnlineDownloadNativeResult {
  uri: string;
  name: string;
  path: string;
  mimeType: string;
  lrcText: string;
  artworkUrl: string;
  hasCover?: boolean;
}

interface OnlineMusicPluginInterface {
  search(opts: { source: string; query: string }): Promise<{ results: OnlineTrack[] }>;
  explore(opts: { source: string }): Promise<OnlineExploreData>;
  playlistTracks(opts: { source: string; id: string }): Promise<{ results: OnlineTrack[] }>;
  resolve(opts: {
    source: string;
    id: string;
    title: string;
    artist: string;
    quality?: DownloadQuality;
  }): Promise<OnlineResolveResult>;
  downloadTrack(opts: {
    source: string;
    id: string;
    title: string;
    artist: string;
    album: string;
    artworkUrl: string;
    lyricsText?: string;
    streamUrl?: string;
    userAgent?: string;
    mimeType?: string;
    quality?: DownloadQuality;
    fileBaseName?: string;
  }): Promise<OnlineDownloadNativeResult>;
}

const OnlineMusicNative = registerPlugin<OnlineMusicPluginInterface>('OnlineMusic');

let cachedNativeServerUrl = '';

async function getNativeServerBase(): Promise<string> {
  if (cachedNativeServerUrl) return cachedNativeServerUrl;
  try {
    const res = await LocalMusic.getServerUrl();
    if (res.url) cachedNativeServerUrl = res.url;
  } catch {
    // ignore
  }
  return cachedNativeServerUrl;
}

export async function searchOnlineTracks(
  source: OnlineSource | 'all',
  query: string
): Promise<OnlineTrack[]> {
  const q = query.trim();
  if (!q) return [];
  if (isNativeAndroid()) {
    const res = await OnlineMusicNative.search({ source, query: q });
    return res.results ?? [];
  }
  const res = await fetch(
    `/api/online/search?source=${encodeURIComponent(source)}&q=${encodeURIComponent(q)}`
  );
  if (!res.ok) return [];
  const data = (await res.json()) as { results?: OnlineTrack[] };
  return data.results ?? [];
}

export async function fetchOnlineExplore(
  source: OnlineSource | 'all'
): Promise<OnlineExploreData> {
  if (isNativeAndroid()) {
    const res = await OnlineMusicNative.explore({ source });
    return {
      charts: res.charts ?? [],
      playlists: res.playlists ?? [],
    };
  }
  const res = await fetch(`/api/online/explore?source=${encodeURIComponent(source)}`);
  if (!res.ok) return { charts: [], playlists: [] };
  const data = (await res.json()) as Partial<OnlineExploreData>;
  return {
    charts: data.charts ?? [],
    playlists: data.playlists ?? [],
  };
}

export async function fetchOnlinePlaylistTracks(
  source: OnlineSource,
  playlistId: string
): Promise<OnlineTrack[]> {
  if (!playlistId) return [];
  if (isNativeAndroid()) {
    const res = await OnlineMusicNative.playlistTracks({ source, id: playlistId });
    return res.results ?? [];
  }
  const res = await fetch(
    `/api/online/playlist?source=${encodeURIComponent(source)}&id=${encodeURIComponent(playlistId)}`
  );
  if (!res.ok) return [];
  const data = (await res.json()) as { results?: OnlineTrack[] };
  return data.results ?? [];
}

export async function resolveOnlineTrack(
  track: OnlineTrack,
  quality: DownloadQuality = '320'
): Promise<OnlineResolveResult> {
  if (isNativeAndroid()) {
    return OnlineMusicNative.resolve({
      source: track.source,
      id: track.externalId,
      title: track.title,
      artist: track.artist,
      quality,
    });
  }
  const url =
    `/api/online/resolve?source=${encodeURIComponent(track.source)}` +
    `&id=${encodeURIComponent(track.externalId)}` +
    `&title=${encodeURIComponent(track.title)}` +
    `&artist=${encodeURIComponent(track.artist)}` +
    `&quality=${encodeURIComponent(quality)}`;
  const res = await fetch(url);
  if (!res.ok) {
    const err = (await res.json().catch(() => ({}))) as { error?: string };
    throw new Error(err.error || 'Không thể tải link phát nhạc');
  }
  return (await res.json()) as OnlineResolveResult;
}

export async function buildPlayableStreamUrl(
  rawUrl: string,
  userAgent?: string
): Promise<string> {
  if (isNativeAndroid()) {
    const base = await getNativeServerBase();
    if (base) {
      return (
        `${base}/online-proxy?url=${encodeURIComponent(rawUrl)}` +
        (userAgent ? `&ua=${encodeURIComponent(userAgent)}` : '')
      );
    }
    return rawUrl;
  }
  return (
    `/api/online/proxy?url=${encodeURIComponent(rawUrl)}` +
    (userAgent ? `&ua=${encodeURIComponent(userAgent)}` : '')
  );
}

export async function downloadOnlineNative(
  track: OnlineTrack,
  resolved: OnlineResolveResult,
  quality: DownloadQuality = '320',
  tagTitle?: string,
  tagArtist?: string,
  fileBaseName?: string
): Promise<OnlineDownloadNativeResult> {
  return OnlineMusicNative.downloadTrack({
    source: track.source,
    id: track.externalId,
    title: tagTitle || track.title,
    artist: tagArtist || track.artist,
    album: track.album || 'Amusic Online',
    artworkUrl: track.artworkUrl || '',
    lyricsText: resolved.lyricsText || '',
    streamUrl: resolved.streamUrl,
    userAgent: resolved.userAgent || '',
    mimeType: resolved.mimeType || '',
    quality,
    fileBaseName,
  });
}

export async function downloadOnlineWebBlob(
  track: OnlineTrack,
  resolved: OnlineResolveResult,
  fileBaseName?: string
): Promise<{ blob: Blob; filename: string }> {
  const proxyUrl =
    `/api/online/proxy?url=${encodeURIComponent(resolved.streamUrl)}` +
    (resolved.userAgent ? `&ua=${encodeURIComponent(resolved.userAgent)}` : '');
  const res = await fetch(proxyUrl);
  if (!res.ok) throw new Error('Tải file thất bại');
  const blob = await res.blob();
  const isMp4 = resolved.mimeType.includes('mp4') || blob.type.includes('mp4');
  const ext = isMp4 ? 'm4a' : 'mp3';
  const cleanName = (fileBaseName || `${track.title}${track.artist ? ` - ${track.artist}` : ''}`)
    .replace(/[\\/:*?"<>|]/g, '_')
    .trim();
  return { blob, filename: `${cleanName || 'amusic-track'}.${ext}` };
}
