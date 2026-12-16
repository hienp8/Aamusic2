import { registerPlugin, type PluginListenerHandle } from '@capacitor/core';

export interface AndroidAutoState {
  aaConnected: boolean;
  reason?: string;
  songId?: string;
  isFav?: boolean;
  shuffle?: boolean;
  repeatMode?: 'off' | 'all' | 'one' | string;
  toggleEpoch?: number;
}

export interface AndroidAutoOnlineTrackPayload {
  id: string;
  source: 'ytmusic' | 'zingmp3' | 'nhaccuatui';
  externalId: string;
  title: string;
  artist: string;
  album: string;
  durationMs: number;
  artworkUrl: string;
}

export interface AndroidAutoActionEvent {
  action:
    | 'play'
    | 'pause'
    | 'togglePlay'
    | 'next'
    | 'prev'
    | 'seek'
    | 'fav'
    | 'shuffle'
    | 'repeat'
    | 'speedFullCover'
    | 'playMediaId'
    | 'disconnectExit';
  mediaId?: string;
  seekPosMs?: number;
  contextId?: string;
  songId?: string;
  isFav?: boolean;
  shuffle?: boolean;
  repeatMode?: 'off' | 'all' | 'one' | string;
  aaFullLimitCover?: boolean;
  track?: AndroidAutoOnlineTrackPayload;
  contextTracks?: AndroidAutoOnlineTrackPayload[];
}

export interface AndroidAutoConnectionEvent {
  connected: boolean;
  reason?: string;
}

export interface AndroidAutoLibraryTrack {
  id: string;
  title: string;
  artist: string;
  album: string;
  folder?: string;
  durationMs: number;
  uri: string;
  artworkUrl?: string;
  source?: string;
  externalId?: string;
  lrc?: string;
}

export interface AndroidAutoPluginInterface {
  getState(): Promise<AndroidAutoState>;
  syncPlayback(opts: {
    songId: string;
    title: string;
    artist: string;
    album: string;
    coverUri?: string;
    artworkUrl?: string;
    durationMs: number;
    positionMs: number;
    isPlaying: boolean;
    isFav: boolean;
    shuffle: boolean;
    repeatMode: string;
    lockLyrics: boolean;
    lyricLine: string;
    lrcText?: string;
    lyricOffsetMs?: number;
    notifPinyin?: boolean;
    notifExtra: string;
    aaHudMode?: string;
    trafficMode?: string;
    aaFullLimitCover?: boolean;
    adasEnabled?: boolean;
    capEnabled: boolean;
    capAlways: boolean;
    capPrivate?: boolean;
    capPkg?: string;
    capBand?: boolean;
    capX?: number;
    capY?: number;
    capS?: number;
    capRx?: number;
    capRy?: number;
    capRw?: number;
    capBandPos?: number;
  }): Promise<void>;
  syncLibrary(opts: {
    tracks: AndroidAutoLibraryTrack[];
    favorites: string[];
    playlists: Record<string, string[]>;
    streams?: AndroidAutoLibraryTrack[];
    queueIds?: string[];
    onlineHistory?: string[];
  }): Promise<void>;
  syncOnlineHistory(opts: { history: string[] }): Promise<void>;
  syncQueue(opts: { queueIds: string[] }): Promise<void>;
  updateWynArt(opts: { squareDataUrl?: string; bandDataUrl?: string }): Promise<void>;
  stopService(): Promise<void>;
  addListener(
    eventName: 'aaConnectionChanged',
    listenerFunc: (event: AndroidAutoConnectionEvent) => void
  ): Promise<PluginListenerHandle>;
  addListener(
    eventName: 'aaAction',
    listenerFunc: (event: AndroidAutoActionEvent) => void
  ): Promise<PluginListenerHandle>;
}

export const AndroidAuto = registerPlugin<AndroidAutoPluginInterface>('AndroidAuto');
