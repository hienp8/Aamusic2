import { registerPlugin, type PluginListenerHandle } from '@capacitor/core';

export interface AndroidAutoState {
  aaConnected: boolean;
  reason?: string;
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
    | 'playMediaId'
    | 'disconnectExit';
  mediaId?: string;
  seekPosMs?: number;
}

export interface AndroidAutoConnectionEvent {
  connected: boolean;
  reason?: string;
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
    capEnabled: boolean;
    capAlways: boolean;
    capPrivate?: boolean;
    capPkg?: string;
    capBand?: boolean;
    capCoolwalk?: boolean;
    capX?: number;
    capY?: number;
    capS?: number;
    capRx?: number;
    capRy?: number;
    capRw?: number;
  }): Promise<void>;
  syncLibrary(opts: {
    tracks: Array<{
      id: string;
      title: string;
      artist: string;
      album: string;
      durationMs: number;
      uri: string;
      artworkUrl?: string;
      source?: string;
      externalId?: string;
      lrc?: string;
    }>;
    favorites: string[];
    playlists: Record<string, string[]>;
  }): Promise<void>;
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
