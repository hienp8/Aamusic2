export type RepeatMode = 'off' | 'all' | 'one';

export type ScreenId = 0 | 1 | 2 | 3 | 4 | 5;
// 0 = Đang phát, 1 = Thư viện, 2 = Âm thanh, 3 = Cài đặt, 4 = Hàng đợi, 5 = Online

export type OnlineSource = 'ytmusic' | 'zingmp3' | 'nhaccuatui';

export type LibrarySubTab = 0 | 1 | 2 | 3 | 4 | 5 | 6 | 7;
// 0 = Bài hát, 1 = Online, 2 = Thư mục, 3 = Yêu thích, 4 = Playlist, 5 = Album, 6 = Nghệ sĩ, 7 = Radio

export interface OnlineTrack {
  id: string;
  source: OnlineSource;
  externalId: string;
  title: string;
  artist: string;
  album: string;
  durationMs: number;
  artworkUrl: string;
  streamUrl?: string;
}

export interface OnlinePlaylist {
  id: string;
  source: OnlineSource;
  externalId: string;
  title: string;
  subtitle?: string;
  artworkUrl: string;
}

export interface OnlineExploreData {
  charts: OnlineTrack[];
  playlists: OnlinePlaylist[];
}

export interface Song {
  id: string;
  title: string;
  artist: string;
  album: string;
  durationMs: number;
  streaming?: boolean;
  source?: OnlineSource | 'local' | 'radio';
  externalId?: string;
  artworkUrl?: string;
  path: string;
  streamUrl?: string;
  nativeUri?: string;
  hasNativeCover?: boolean;
  hasLocalBlob?: boolean;
  mtime?: number;
  isStarter?: boolean;
}

export interface LrcLine {
  timeMs: number;
  text: string;
  extras: string[];
}

export interface EqInfo {
  min: number;
  max: number;
  freqsHz: number[];
  presets: string[];
}

/** lyricKind: 0 = chưa có lời, 1 = lời thường, 2 = lời đồng bộ */
export interface TagState {
  id: string;
  path: string;
  title: string;
  artist: string;
  album: string;
  hasCover: boolean;
  lyricKind: 0 | 1 | 2;
  ok: boolean;
  mtime: number;
}

export interface TrackSearchResult {
  title: string;
  artist: string;
  album: string;
  artUrl: string | null;
  thumbUrl: string | null;
}

export interface LyricResult {
  text: string;
  synced: boolean;
  source: string;
}

export interface Proposal {
  songId: string;
  label: string;
  title: string | null;
  artist: string | null;
  album: string | null;
  artUrl: string | null;
  lyrics: LyricResult | null;
  path: string;
}

export interface TagEditEntry {
  title: string;
  artist: string;
  album: string;
}

export type DownloadQuality = '320' | '128' | 'best';

export type AaHudMode = 'off' | 'share_overlay' | 'screen_capture';
export type TrafficSourceMode = 'off' | 'auto' | 'waze' | 'wyn';
export type AdasRuleMode = 'law_max' | 'law_speed' | 'ttc_2s';

export interface AppSettings {
  aaHudMode: AaHudMode;
  lockLyrics: boolean;
  notifPinyin: boolean;
  notifExtra: 'shuffle' | 'repeat';
  deepseekKey: string;
  dsAuto: boolean;
  webSrc: boolean;
  streams: string;
  dlQuality: DownloadQuality;
  capEnabled: boolean;
  capAlways: boolean;
  capPrivate: boolean;
  capPkg: string;
  capLabel: string;
  capX: number;
  capY: number;
  capS: number;
  capBand: boolean;
  capRx: number;
  capRy: number;
  capRw: number;
  capBandPos: number;
  trafficMode: TrafficSourceMode;
  trafficStandaloneArt: boolean;
  aaFullLimitCover: boolean;
  adasEnabled: boolean;
  adasRtspUrl: string;
  adasRule: AdasRuleMode;
  adasDistanceScale: number;
  adasLaneCenterX: number;
  adasLaneWidthScale: number;
  adasVoiceAlert: boolean;
}
