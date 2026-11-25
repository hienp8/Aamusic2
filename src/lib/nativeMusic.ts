import { Capacitor, registerPlugin, type PluginListenerHandle } from '@capacitor/core';

export interface NativeScannedSong {
  uri: string;
  name: string;
  path: string;
  title: string;
  artist: string;
  album: string;
  durationMs: number;
  mtime: number;
  hasCover: boolean;
  lrcText: string;
}

export interface ScanProgressEvent {
  scanned: number;
  total: number;
}

export interface InspectTrackResult {
  uri: string;
  title: string;
  artist: string;
  album: string;
  hasCover: boolean;
  lyrics: string;
}

export interface NativePlaybackStateEvent {
  uri: string;
  playing: boolean;
  positionMs: number;
  durationMs: number;
  ended: boolean;
  error: boolean;
}

export interface LocalMusicPluginInterface {
  getServerUrl(): Promise<{ url: string }>;
  pickFolder(): Promise<{
    treeUri: string;
    folderName: string;
    serverUrl: string;
    songs: NativeScannedSong[];
  }>;
  rescanFolders(): Promise<{
    serverUrl: string;
    folders: string[];
    songs: NativeScannedSong[];
  }>;
  removeFolderTree(opts: {
    path?: string;
    remainingPaths?: string[];
    clearAll?: boolean;
  }): Promise<{ removed: number; remaining: number }>;
  readTrackBase64(opts: { uri: string }): Promise<{ base64: string }>;
  writeTrackBase64(opts: { uri: string; base64: string }): Promise<void>;
  renameTrack(opts: { uri: string; newName: string }): Promise<{
    uri: string;
    name: string;
    renamed: boolean;
  }>;
  inspectTracks(opts: {
    tracks: Array<{ uri: string; name?: string }>;
  }): Promise<{ results: InspectTrackResult[] }>;
  nativePlay(opts: { uri: string; posMs?: number }): Promise<void>;
  nativePause(): Promise<void>;
  nativeResume(): Promise<void>;
  nativeSeek(opts: { posMs: number }): Promise<void>;
  nativeStop(): Promise<void>;
  readClipboard(): Promise<{ text: string }>;
  addListener(
    eventName: 'scanProgress',
    listenerFunc: (event: ScanProgressEvent) => void
  ): Promise<PluginListenerHandle>;
  addListener(
    eventName: 'nativePlaybackState',
    listenerFunc: (event: NativePlaybackStateEvent) => void
  ): Promise<PluginListenerHandle>;
}

const LocalMusic = registerPlugin<LocalMusicPluginInterface>('LocalMusic');

export function isNativeAndroid(): boolean {
  return Capacitor.isNativePlatform() && Capacitor.getPlatform() === 'android';
}

export function base64ToBytes(b64: string): Uint8Array {
  const bin = atob(b64);
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
  return out;
}

export function bytesToBase64(bytes: Uint8Array): string {
  let bin = '';
  const chunk = 0x2000;
  for (let i = 0; i < bytes.length; i += chunk) {
    bin += String.fromCharCode(...bytes.subarray(i, i + chunk));
  }
  return btoa(bin);
}

export { LocalMusic };
