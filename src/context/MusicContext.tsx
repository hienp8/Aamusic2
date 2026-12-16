import React, { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState } from 'react';
import type {
  AppSettings,
  EqInfo,
  LibrarySubTab,
  LrcLine,
  OnlineTrack,
  Proposal,
  RepeatMode,
  ScreenId,
  Song,
  TagEditEntry,
  TagState,
} from '../types';
import { EQ_FREQS, EQ_PRESETS, WebAudioEngine } from '../lib/audioEngine';
import { dbStore, prefsStore, type EqSettingsData, type ListsData } from '../lib/db';
import { extractDominantTint, probeAudioDuration, readAudioTags, writeId3ToMp3Blob } from '../lib/id3';
import { Lrc, guessFromPath, hasHan, missingTagsOf, sanitizeAudioFileBase, splitViCnTag, toTitleCaseWords } from '../lib/lrc';
import { AndroidAuto, type AndroidAutoActionEvent } from '../lib/nativeAuto';
import { LocalMusic, base64ToBytes, bytesToBase64, isNativeAndroid, type NativeScannedSong } from '../lib/nativeMusic';
import {
  ScreenCapture,
  type CaptureConfigInput,
  type InstalledAppInfo,
  type TelemetryStatusEvent,
} from '../lib/nativeCapture';
import { Net } from '../lib/net';
import { ensurePinyinInLyrics, isPinyinLine, zhToPinyinLine } from '../lib/pinyinLyrics';
import {
  buildPlayableStreamUrl,
  downloadOnlineNative,
  downloadOnlineWebBlob,
  resolveOnlineTrack,
  searchOnlineTracks,
} from '../lib/onlineMusic';
import { cleanupDemoTracks } from '../lib/starterTracks';

export type LibraryFilterState = { kind: 'pl' | 'folder' | 'album' | 'artist'; value: string } | null;

interface MusicContextValue {
  // Navigation & overlays
  screen: ScreenId;
  setScreen: (s: ScreenId) => void;
  librarySub: LibrarySubTab;
  setLibrarySub: (t: LibrarySubTab) => void;
  libraryFilter: LibraryFilterState;
  setLibraryFilter: (f: LibraryFilterState) => void;
  topChromeCollapsed: boolean;
  handleListScroll: (el: HTMLElement) => void;
  resetTopChrome: () => void;
  registerOverlayBackHandler: (fn: (() => boolean) | null) => void;
  scanVisible: boolean;
  setScanVisible: (v: boolean) => void;
  lockLyricsOpen: boolean;
  setLockLyricsOpen: (v: boolean) => void;
  editingSong: Song | null;
  setEditingSong: (s: Song | null) => void;
  pickForPlaylist: Song | null;
  setPickForPlaylist: (s: Song | null) => void;
  confirmDeleteSong: Song | null;
  setConfirmDeleteSong: (s: Song | null) => void;
  creatingPlaylist: boolean;
  setCreatingPlaylist: (v: boolean) => void;

  // Library & songs
  songs: Song[];
  allSongs: Song[];
  streams: Song[];
  libraryMsg: string;
  importFiles: (files: FileList | File[]) => Promise<void>;
  pickNativeFolder: () => Promise<boolean>;
  refreshLibrary: () => Promise<void>;
  getTitle: (s: Song) => string;
  getArtist: (s: Song) => string;
  getAlbum: (s: Song) => string;
  songById: (id: string) => Song | undefined;
  coverUrls: Record<string, string>;
  artVersion: number;
  editsVersion: number;
  dominantTint: string;

  // Playback & Queue
  current: Song | null;
  isPlaying: boolean;
  positionMs: number;
  durationMs: number;
  playbackError: string;
  clearPlaybackError: () => void;
  seeking: boolean;
  setSeeking: (v: boolean) => void;
  setPreviewPositionMs: (ms: number) => void;
  shuffle: boolean;
  repeatMode: RepeatMode;
  queue: Song[];
  queueOrder: number[];
  currentQueueIndex: number;
  playList: (list: Song[], startIndex: number) => void;
  playShuffled: (list: Song[]) => void;
  togglePlay: () => void;
  playNextTrack: () => void;
  playPrevTrack: () => void;
  seekTo: (ms: number) => void;
  getLivePositionMs: () => number;
  toggleShuffle: () => void;
  cycleRepeat: () => void;
  playNextInQueue: (s: Song) => void;
  addToQueue: (s: Song) => void;
  removeFromQueue: (index: number) => void;
  moveInQueue: (from: number, to: number) => void;
  jumpToQueue: (index: number) => void;
  clearQueue: () => void;
  quitApp: () => void;

  // Lyrics
  lyricLines: LrcLine[];
  plainLyrics: string;
  lyricOffsetMs: number;
  lyricSaveMsg: string;
  adjustLyricOffset: (delta: number) => void;
  resetLyricOffset: () => void;
  bakeLyricOffset: () => Promise<void>;
  loadSongLyricsText: (s: Song) => Promise<string>;

  // Lists (favorites, playlists, hidden, folders)
  lists: ListsData;
  isFav: (s: Song) => boolean;
  toggleFav: (s: Song) => void;
  favSongs: () => Song[];
  createPlaylist: (name: string, first?: Song | null) => void;
  addToPlaylist: (name: string, s: Song) => void;
  removeFromPlaylist: (name: string, s: Song) => void;
  deletePlaylist: (name: string) => void;
  songsOfPlaylist: (name: string) => Song[];
  hideSong: (s: Song) => void;
  unhideAll: () => void;
  addFolder: (folderPath: string) => void;
  removeFolder: (folderPath: string) => void;
  deleteFolderFromLibrary: (folderDir: string) => Promise<void>;
  deleteSongFromDevice: (s: Song) => Promise<string | null>;

  // Tag Editing & Scanning (LibraryCheck)
  applyTags: (
    s: Song,
    title: string | null,
    artist: string | null,
    album: string | null,
    lyrics: string | null,
    coverBytes: Uint8Array | null
  ) => Promise<{ err: string | null; updatedBlob?: Blob }>;
  downloadTaggedFile: (s: Song) => Promise<void>;
  scanStates: TagState[];
  proposals: Proposal[];
  scanning: boolean;
  suggesting: boolean;
  applyingScan: boolean;
  scanProgress: number;
  scanTotal: number;
  scanMessage: string;
  startScan: () => Promise<void>;
  suggestAll: () => Promise<void>;
  stopScan: () => void;
  applyProposal: (p: Proposal) => Promise<void>;
  applyAllProposals: () => Promise<void>;
  dismissProposal: (p: Proposal) => void;

  // Equalizer
  eqInfo: EqInfo;
  eqState: EqSettingsData;
  setEqEnabled: (on: boolean) => void;
  setEqBand: (band: number, level: number) => void;
  useEqPreset: (idx: number) => void;
  resetEqBands: () => void;
  setBassStrength: (v: number) => void;
  setPreamp: (v: number) => void;
  setVirtualizer: (v: number) => void;
  setLoudness: (v: number) => void;
  setLimiter: (on: boolean) => void;

  // Online streaming & downloads
  downloadingIds: Record<string, boolean>;
  downloadedIds: Record<string, boolean>;
  playOnlineTrack: (track: OnlineTrack, suggestions?: OnlineTrack[]) => Promise<void>;
  enqueueOnlineTrack: (track: OnlineTrack) => Promise<void>;
  downloadOnlineTrack: (track: OnlineTrack) => Promise<string | null>;

  // Settings & HUD preview
  settings: AppSettings;
  updateSettings: (patch: Partial<AppSettings>) => void;
  aaConnected: boolean;
  capPreviewUrl: string | null;
  capArtUrl: string | null;
  capBandUrl: string | null;
  capDiag: string;
  capRunning: boolean;
  capPixelInfo: string;
  installedApps: InstalledAppInfo[];
  loadInstalledApps: () => Promise<InstalledAppInfo[]>;
  checkNativeRoot: () => Promise<void>;
  startNativeCapture: (autoLaunch?: boolean, allowPrompt?: boolean) => Promise<void>;
  startProjectionCapture: () => Promise<void>;
  triggerMockCapture: (customImageUrl?: string) => void;
  stopCapture: () => void;
  telemetryStatus: TelemetryStatusEvent;
  requestTrafficAccess: (source: 'waze' | 'wyn') => Promise<void>;
  pairA500s: () => Promise<{ ok: boolean; message: string }>;
  refreshTelemetryStatus: () => Promise<void>;
}

const MusicContext = createContext<MusicContextValue | null>(null);

function songKey(s: Song): string {
  return s.path || s.id;
}

function stablePathId(path: string): string {
  let h1 = 0x811c9dc5;
  let h2 = 0x9e3779b9;
  for (let i = 0; i < path.length; i++) {
    const ch = path.charCodeAt(i);
    h1 ^= ch;
    h1 = Math.imul(h1, 0x01000193);
    h2 ^= ch + i;
    h2 = Math.imul(h2, 0x85ebca6b);
  }
  return `N:${(h1 >>> 0).toString(36)}_${(h2 >>> 0).toString(36)}`;
}

function isDirtyMeta(s: string): boolean {
  const t = s.trim();
  if (!t) return false;
  if (t.includes('\ufffd') || t.toLowerCase() === '<unknown>') return true;
  if (/[\u0000-\u001F\u007F-\u009F]/.test(t)) return true;
  if (/[\u2200-\u27BF\uE000-\uF8FF]/.test(t)) return true;
  if (/^[+%\\<>]/.test(t) || /[<>]$/.test(t)) return true;
  if (/(?:[A-Z]{2}[\u00E0-\u00FF]|[a-z][A-Z](?:\s|$).*[\u0080-\u00FF]|\+[\u4E00-\u9FFF])/.test(t)) return true;
  if (
    t.includes('??') ||
    /\?[A-Za-z\u00C0-\u1EF9]{1,3}/.test(t) ||
    /%[A-Za-z\u00C0-\u1EF9]/.test(t) ||
    /[¿¡¬»«£¤¥¦§¨©ª±µ¶·¸¹º¼½¾×÷ØøÞþðÐ]/.test(t)
  ) {
    return true;
  }
  return false;
}

function songRichness(s: Song): number {
  let score = 0;
  if (s.title && !isDirtyMeta(s.title)) score += 2;
  if (s.artist && !isDirtyMeta(s.artist)) score += 2;
  if (s.album && !isDirtyMeta(s.album)) score += 1;
  if (s.durationMs > 0) score += 1;
  if (s.hasNativeCover) score += 1;
  return score;
}

function dedupeSongList(list: Song[]): { uniqueSongs: Song[]; duplicateIds: string[] } {
  const byKey = new Map<string, Song>();
  const duplicateIds: string[] = [];

  for (const s of list) {
    const key = s.path ? `p:${s.path}` : s.nativeUri ? `u:${s.nativeUri}` : `id:${s.id}`;
    const prev = byKey.get(key);
    if (!prev) {
      byKey.set(key, s);
      continue;
    }
    const prevScore = songRichness(prev);
    const curScore = songRichness(s);
    const keepCur = curScore > prevScore || (curScore === prevScore && (s.mtime ?? 0) > (prev.mtime ?? 0));
    if (keepCur) {
      if (prev.id !== s.id) duplicateIds.push(prev.id);
      byKey.set(key, s);
    } else if (s.id !== prev.id) {
      duplicateIds.push(s.id);
    }
  }

  return { uniqueSongs: Array.from(byKey.values()), duplicateIds };
}

function buildShuffleOrder(count: number, currentIdx: number): number[] {
  const indices = Array.from({ length: count }, (_, i) => i);
  if (count <= 1) return indices;
  const others = indices.filter((i) => i !== currentIdx);
  for (let i = others.length - 1; i > 0; i--) {
    const j = Math.floor(Math.random() * (i + 1));
    [others[i], others[j]] = [others[j], others[i]];
  }
  return currentIdx >= 0 && currentIdx < count ? [currentIdx, ...others] : others;
}

export const MusicProvider: React.FC<{ children: React.ReactNode }> = ({ children }) => {
  const engineRef = useRef<WebAudioEngine | null>(null);
  if (!engineRef.current) {
    engineRef.current = new WebAudioEngine();
  }

  const [screen, _setScreen] = useState<ScreenId>(0);
  const screenHistoryRef = useRef<ScreenId[]>([]);
  const setScreen = useCallback((next: ScreenId) => {
    _setScreen((prev) => {
      if (prev !== next) {
        const hist = screenHistoryRef.current;
        if (hist[hist.length - 1] !== prev) {
          hist.push(prev);
          if (hist.length > 12) hist.shift();
        }
      }
      return next;
    });
  }, []);
  const [librarySub, setLibrarySub] = useState<LibrarySubTab>(0);
  const [libraryFilter, setLibraryFilter] = useState<LibraryFilterState>(null);
  const [topChromeCollapsed, setTopChromeCollapsed] = useState(false);
  const topChromeCollapsedRef = useRef(false);
  const lastScrollTopRef = useRef(0);
  const scrollCooldownUntilRef = useRef(0);

  const resetTopChrome = useCallback(() => {
    topChromeCollapsedRef.current = false;
    lastScrollTopRef.current = 0;
    scrollCooldownUntilRef.current = 0;
    setTopChromeCollapsed(false);
  }, []);

  const handleListScroll = useCallback((el: HTMLElement) => {
    const now = performance.now();
    const st = Math.max(0, el.scrollTop);
    if (now < scrollCooldownUntilRef.current) {
      lastScrollTopRef.current = st;
      return;
    }
    const dy = st - lastScrollTopRef.current;
    lastScrollTopRef.current = st;
    const maxScroll = Math.max(0, el.scrollHeight - el.clientHeight);

    if (!topChromeCollapsedRef.current) {
      if (maxScroll > 120 && st > 56 && dy > 6) {
        topChromeCollapsedRef.current = true;
        scrollCooldownUntilRef.current = now + 260;
        setTopChromeCollapsed(true);
      }
    } else {
      const awayFromBottom = st < maxScroll - 12 || maxScroll <= 120;
      if (st <= 16 || (dy < -12 && awayFromBottom)) {
        topChromeCollapsedRef.current = false;
        scrollCooldownUntilRef.current = now + 260;
        setTopChromeCollapsed(false);
      }
    }
  }, []);

  useEffect(() => {
    resetTopChrome();
  }, [screen, librarySub, libraryFilter, resetTopChrome]);

  const overlayBackHandlerRef = useRef<(() => boolean) | null>(null);
  const registerOverlayBackHandler = useCallback((fn: (() => boolean) | null) => {
    overlayBackHandlerRef.current = fn;
  }, []);
  const [scanVisible, setScanVisible] = useState(false);
  const [lockLyricsOpen, setLockLyricsOpen] = useState(false);
  const [editingSong, setEditingSong] = useState<Song | null>(null);
  const [pickForPlaylist, setPickForPlaylist] = useState<Song | null>(null);
  const [confirmDeleteSong, setConfirmDeleteSong] = useState<Song | null>(null);
  const [creatingPlaylist, setCreatingPlaylist] = useState(false);

  const [allSongs, setAllSongs] = useState<Song[]>([]);
  const [lists, setLists] = useState<ListsData>(() => prefsStore.getLists());
  const [edits, setEdits] = useState<Record<string, TagEditEntry>>(() => prefsStore.getEdits());
  const [editsVersion, setEditsVersion] = useState(0);
  const [artVersion, setArtVersion] = useState(0);
  const [coverUrls, setCoverUrls] = useState<Record<string, string>>({});
  const [dominantTint, setDominantTint] = useState('#1E2430');
  const [libraryMsg, setLibraryMsg] = useState('');
  const nativeServerUrlRef = useRef('');
  const pickingFolderRef = useRef(false);
  const aaActionHandlerRef = useRef<((ev: AndroidAutoActionEvent) => void) | null>(null);
  const lastKnownAutoEpochRef = useRef<number>(-1);
  const lastSentLrcSigRef = useRef<string>('');
  const autoCapKeyRef = useRef('');
  const startingCaptureRef = useRef(false);
  const disconnectStoppedRef = useRef(false);
  const updateConfigTimerRef = useRef<number | null>(null);
  const prevCapPkgRef = useRef<string | null>(null);

  const [settings, setSettings] = useState<AppSettings>(() => prefsStore.getSettings());
  const settingsRef = useRef(settings);
  settingsRef.current = settings;
  const [eqState, setEqState] = useState<EqSettingsData>(() => prefsStore.getEq());
  const [offsets, setOffsets] = useState<Record<string, number>>(() => prefsStore.getOffsets());

  // Playback state
  const [queue, setQueue] = useState<Song[]>([]);
  const [currentQueueIndex, setCurrentQueueIndex] = useState(-1);
  const [shuffle, setShuffle] = useState<boolean>(() => prefsStore.getPlayback().shuffle);
  const [shuffleOrder, setShuffleOrder] = useState<number[]>([]);
  const [repeatMode, setRepeatMode] = useState<RepeatMode>(() => prefsStore.getPlayback().repeatMode);
  const [isPlaying, setIsPlaying] = useState(false);
  const [positionMs, setPositionMs] = useState(0);
  const [durationMs, setDurationMs] = useState(0);
  const [seeking, setSeeking] = useState(false);
  const [playbackError, setPlaybackError] = useState('');
  const clearPlaybackError = useCallback(() => setPlaybackError(''), []);
  const onlineRetryRef = useRef<{ id: string; stage: number }>({ id: '', stage: 0 });
  const localRetryIdRef = useRef('');
  const usingNativeFallbackRef = useRef(false);
  const nativeFallbackUriRef = useRef('');
  const playNextTrackRef = useRef<() => void>(() => {});
  const playOnlineTrackRef = useRef<(track: OnlineTrack, suggestions?: OnlineTrack[]) => Promise<void>>(async () => {});
  const playSeqRef = useRef(0);
  const currentRef = useRef<Song | null>(null);
  const positionMsRef = useRef(0);
  positionMsRef.current = positionMs;

  // Lyrics state
  const [lyricLines, setLyricLines] = useState<LrcLine[]>([]);
  const [plainLyrics, setPlainLyrics] = useState('');
  const [rawLyricsText, setRawLyricsText] = useState('');
  const [lyricsVersion, setLyricsVersion] = useState(0);
  const [lyricOffsetMs, setLyricOffsetMs] = useState(0);
  const [lyricSaveMsg, setLyricSaveMsg] = useState('');

  // Tag scan state
  const initialScan = useMemo(() => prefsStore.getScan(), []);
  const [scanStates, setScanStates] = useState<TagState[]>(initialScan.states);
  const [proposals, setProposals] = useState<Proposal[]>(initialScan.proposals);
  const [scanning, setScanning] = useState(false);
  const [suggesting, setSuggesting] = useState(false);
  const [applyingScan, setApplyingScan] = useState(false);
  const [scanProgress, setScanProgress] = useState(0);
  const [scanTotal, setScanTotal] = useState(0);
  const [scanMessage, setScanMessage] = useState(
    initialScan.states.length > 0 ? `Đã nạp kết quả quét lần trước (${initialScan.states.length} file).` : ''
  );
  const cancelScanRef = useRef(false);

  // Android Auto & Wyn HUD capture preview state
  const [aaConnected, setAaConnected] = useState(false);
  const [downloadingIds, setDownloadingIds] = useState<Record<string, boolean>>({});
  const [downloadedIds, setDownloadedIds] = useState<Record<string, boolean>>({});
  const [capPreviewUrl, setCapPreviewUrl] = useState<string | null>(null);
  const [capArtUrl, setCapArtUrl] = useState<string | null>(null);
  const [capBandUrl, setCapBandUrl] = useState<string | null>(null);
  const [capRunning, setCapRunning] = useState(false);
  const [capPixelInfo, setCapPixelInfo] = useState('');
  const [installedApps, setInstalledApps] = useState<InstalledAppInfo[]>([]);
  const [telemetryStatus, setTelemetryStatus] = useState<TelemetryStatusEvent>({});
  const [capDiag, setCapDiag] = useState(
    isNativeAndroid()
      ? 'Chụp hình HUD: tự động bật khi kết nối Android Auto'
      : 'Chụp màn hình: đang dùng chế độ mô phỏng xem trước vùng cắt trên trình duyệt'
  );

  const streams = useMemo<Song[]>(() => {
    const out: Song[] = [];
    settings.streams.split(/\r?\n/).forEach((line, idx) => {
      const sep = line.indexOf('|');
      if (sep <= 0) return;
      const name = line.slice(0, sep).trim();
      const url = line.slice(sep + 1).trim();
      if (!url) return;
      out.push({
        id: `R:${idx}`,
        title: name || 'Radio',
        artist: 'Radio',
        album: 'Radio',
        durationMs: 0,
        streaming: true,
        path: '',
        streamUrl: url,
      });
    });
    return out;
  }, [settings.streams]);

  const isVisible = useCallback(
    (s: Song) => {
      if (lists.hidden.includes(songKey(s))) return false;
      if (lists.folders.length === 0 || !s.path) return true;
      return lists.folders.some((f) => s.path.startsWith(f.replace(/\/+$/, '') + '/'));
    },
    [lists.hidden, lists.folders]
  );

  const songs = useMemo(() => allSongs.filter(isVisible), [allSongs, isVisible]);

  const current = useMemo(
    () => (currentQueueIndex >= 0 && currentQueueIndex < queue.length ? queue[currentQueueIndex] : null),
    [queue, currentQueueIndex]
  );
  currentRef.current = current;

  const getTitle = useCallback(
    (s: Song) => {
      const e = edits[s.id];
      if (e?.title?.trim() && !isDirtyMeta(e.title)) return e.title;
      if (s.title.trim() && !isDirtyMeta(s.title)) return s.title;
      const g = guessFromPath(s.path);
      return g.title || s.path.split('/').pop()?.replace(/\.[^.]+$/, '') || 'Không rõ tên';
    },
    [edits, editsVersion]
  );

  const getArtist = useCallback(
    (s: Song) => {
      const e = edits[s.id];
      if (e?.artist?.trim() && !isDirtyMeta(e.artist)) return e.artist;
      if (s.artist.trim() && !isDirtyMeta(s.artist)) return s.artist;
      const g = guessFromPath(s.path);
      return g.artist && !isDirtyMeta(g.artist) ? g.artist : 'Không rõ nghệ sĩ';
    },
    [edits, editsVersion]
  );

  const getAlbum = useCallback(
    (s: Song) => {
      const e = edits[s.id];
      if (e?.album?.trim() && !isDirtyMeta(e.album)) return e.album;
      if (s.album.trim() && !isDirtyMeta(s.album)) return s.album;
      return 'Không rõ album';
    },
    [edits, editsVersion]
  );

  const songById = useCallback(
    (id: string) => allSongs.find((s) => s.id === id) ?? streams.find((s) => s.id === id),
    [allSongs, streams]
  );

  // Sync EQ settings to WebAudioEngine
  useEffect(() => {
    engineRef.current?.applyEq(eqState);
    prefsStore.saveEq(eqState);
  }, [eqState]);

  // Save lists
  useEffect(() => {
    prefsStore.saveLists(lists);
  }, [lists]);

  const ensureNativeServerUrl = useCallback(async (): Promise<string> => {
    if (!isNativeAndroid()) return '';
    if (nativeServerUrlRef.current) return nativeServerUrlRef.current;
    try {
      const res = await LocalMusic.getServerUrl();
      nativeServerUrlRef.current = res.url || '';
    } catch {
      nativeServerUrlRef.current = '';
    }
    return nativeServerUrlRef.current;
  }, []);

  // Load cover URLs from IndexedDB (or native loopback HTTP cover endpoint)
  const reloadCoverUrl = useCallback(
    async (songId: string, songHint?: Song) => {
      const blob = await dbStore.getCoverBlob(songId);
      const srv = !blob && songHint?.nativeUri && songHint?.hasNativeCover ? await ensureNativeServerUrl() : '';
      setCoverUrls((prev) => {
        const old = prev[songId];
        if (old?.startsWith('blob:')) URL.revokeObjectURL(old);
        if (!blob) {
          if (srv && songHint?.nativeUri) {
            return { ...prev, [songId]: `${srv}/cover?uri=${encodeURIComponent(songHint.nativeUri)}` };
          }
          const next = { ...prev };
          delete next[songId];
          return next;
        }
        return { ...prev, [songId]: URL.createObjectURL(blob) };
      });
    },
    [ensureNativeServerUrl]
  );

  const loadAllCovers = useCallback(
    async (songList: Song[]) => {
      const hasAnyNative = songList.some((s) => s.nativeUri && s.hasNativeCover);
      const [coversMap, srv] = await Promise.all([
        dbStore.getAllCoversMap(),
        hasAnyNative ? ensureNativeServerUrl() : Promise.resolve(''),
      ]);
      const map: Record<string, string> = {};
      for (const s of songList) {
        const blob = coversMap[s.id];
        if (blob) {
          map[s.id] = URL.createObjectURL(blob);
        } else if (srv && s.nativeUri && s.hasNativeCover) {
          map[s.id] = `${srv}/cover?uri=${encodeURIComponent(s.nativeUri)}`;
        }
      }
      setCoverUrls((prev) => {
        Object.values(prev).forEach((u) => {
          if (u.startsWith('blob:')) URL.revokeObjectURL(u);
        });
        return map;
      });
    },
    [ensureNativeServerUrl]
  );

  // Load lyrics for current track
  const loadSongLyricsText = useCallback(async (s: Song): Promise<string> => {
    if (s.source === 'radio') return '';
    const syncScanLyricKind = (txt: string) => {
      const k = Lrc.kind(txt);
      if (k <= 0) return;
      setScanStates((prev) => {
        const idx = prev.findIndex((st) => st.id === s.id);
        if (idx < 0 || prev[idx].lyricKind >= k) return prev;
        const next = prev.map((st, i) => (i === idx ? { ...st, lyricKind: k } : st));
        prefsStore.saveScan(next, proposals);
        return next;
      });
    };
    const enrichAndReturn = async (raw: string, alreadyStored: boolean): Promise<string> => {
      const enriched = ensurePinyinInLyrics(raw);
      syncScanLyricKind(enriched);
      if (!alreadyStored || enriched !== raw) {
        await dbStore.saveLyricsText(s.id, enriched).catch(() => {});
        setLyricsVersion((v) => v + 1);
      }
      return enriched;
    };

    const stored = (await dbStore.getLyricsText(s.id)) ?? '';
    if (stored.trim()) {
      return enrichAndReturn(stored, true);
    }
    if (s.streaming) return '';
    if (s.nativeUri && isNativeAndroid()) {
      try {
        const res = await LocalMusic.inspectTracks({
          tracks: [{ uri: s.nativeUri, name: s.path || s.title }],
        });
        const lyr = res.results?.[0]?.lyrics?.trim() ?? '';
        if (lyr) {
          return enrichAndReturn(lyr, false);
        }
      } catch {
        // ignore fast header inspect failure
      }
    }
    return '';
  }, [proposals]);

  const refreshLyricsForCurrent = useCallback(
    async (s: Song | null) => {
      if (!s) {
        setLyricLines([]);
        setPlainLyrics('');
        setRawLyricsText('');
        setLyricOffsetMs(0);
        setLyricSaveMsg('');
        return;
      }
      setLyricOffsetMs(offsets[songKey(s)] ?? 0);
      setLyricSaveMsg('');
      const text = await loadSongLyricsText(s);
      if (!text.trim()) {
        setLyricLines([]);
        setPlainLyrics('');
        setRawLyricsText('');
        return;
      }
      const parsed = Lrc.parse(text);
      if (parsed.length > 0) {
        setLyricLines(parsed);
        setPlainLyrics('');
        setRawLyricsText(text);
      } else {
        setLyricLines([]);
        setPlainLyrics(text);
        setRawLyricsText('');
      }
    },
    [loadSongLyricsText, offsets]
  );

  // Extract dominant color tint when current track or cover changes
  useEffect(() => {
    if (!current) {
      setDominantTint('#1E2430');
      return;
    }
    const cover = coverUrls[current.id] || (current.artworkUrl ? `/api/image?url=${encodeURIComponent(current.artworkUrl)}` : '');
    if (!cover) {
      setDominantTint('#1E2430');
      return;
    }
    let cancelled = false;
    void extractDominantTint(cover).then((tint) => {
      if (!cancelled) setDominantTint(tint);
    });
    return () => {
      cancelled = true;
    };
  }, [current?.id, current?.artworkUrl, coverUrls, artVersion]);

  useEffect(() => {
    void refreshLyricsForCurrent(current);
  }, [current?.id]);

  // Load audio source into WebAudioEngine when queue item changes
  const startTrackAt = useCallback(
    async (list: Song[], idx: number, startPosMs = 0, autoPlay = true) => {
      if (idx < 0 || idx >= list.length) return;
      const reqId = ++playSeqRef.current;
      const target = list[idx];
      setCurrentQueueIndex(idx);
      setPositionMs(startPosMs);
      setDurationMs(target.durationMs || 0);
      setPlaybackError('');
      onlineRetryRef.current = { id: target.id, stage: 0 };
      localRetryIdRef.current = '';
      usingNativeFallbackRef.current = false;
      nativeFallbackUriRef.current = '';
      if (isNativeAndroid()) {
        void LocalMusic.nativeStop().catch(() => {});
      }
      engineRef.current?.setLocalDirectFallback(false);

      if (target.streaming) {
        if (target.source && target.source !== 'radio' && target.source !== 'local' && target.externalId) {
          let playUrl = target.streamUrl || '';
          let lyrText = '';
          let ua: string | undefined;
          if (!playUrl) {
            try {
              const resolved = await resolveOnlineTrack(
                {
                  id: target.id,
                  source: target.source,
                  externalId: target.externalId,
                  title: target.title,
                  artist: target.artist,
                  album: target.album,
                  durationMs: target.durationMs,
                  artworkUrl: target.artworkUrl || '',
                },
                settings.dlQuality
              );
              if (reqId !== playSeqRef.current) return;
              playUrl = resolved.streamUrl;
              ua = resolved.userAgent;
              lyrText = resolved.lyricsText || '';
            } catch (err) {
              if (reqId !== playSeqRef.current) return;
              playUrl = '';
              if (autoPlay) {
                setPlaybackError(err instanceof Error ? err.message : 'Không tìm được link phát cho bài hát này');
              }
            }
          }
          if (lyrText.trim()) {
            await dbStore.saveLyricsText(target.id, lyrText);
            if (reqId === playSeqRef.current) {
              await refreshLyricsForCurrent(target);
            }
          }
          if (reqId !== playSeqRef.current) return;
          if (playUrl) {
            const alreadyProxied =
              playUrl.startsWith('/api/online/proxy') || playUrl.includes('/online-proxy?');
            const finalUrl = alreadyProxied ? playUrl : await buildPlayableStreamUrl(playUrl, ua);
            if (reqId !== playSeqRef.current) return;
            await engineRef.current?.loadSource(finalUrl, true, startPosMs, autoPlay, true);
            return;
          }
          if (autoPlay) {
            setPlaybackError('Không tìm được link phát cho bài hát này. Thử bài hoặc nguồn khác.');
          }
          return;
        }
        if (target.streamUrl) {
          await engineRef.current?.loadSource(target.streamUrl, true, 0, autoPlay, false);
        }
      } else {
        const blob = await dbStore.getAudioBlob(target.id);
        if (reqId !== playSeqRef.current) return;
        if (blob) {
          const url = URL.createObjectURL(blob);
          await engineRef.current?.loadSource(url, false, startPosMs, autoPlay);
        } else if (target.nativeUri && isNativeAndroid()) {
          const srv = await ensureNativeServerUrl();
          if (reqId !== playSeqRef.current) return;
          if (srv) {
            const url = `${srv}/stream?uri=${encodeURIComponent(target.nativeUri)}&v=${target.mtime || 0}`;
            await engineRef.current?.loadSource(url, false, startPosMs, autoPlay);
          } else if (autoPlay) {
            setPlaybackError('Không kết nối được bộ phát nhạc nội bộ. Hãy thử chọn lại thư mục nhạc.');
          }
        } else if (autoPlay) {
          setPlaybackError('Không tìm thấy file âm thanh cho bài hát này.');
        }
      }
    },
    [ensureNativeServerUrl, refreshLyricsForCurrent, settings.dlQuality]
  );

  // Initial load & restore state (also cleans up any legacy duplicate records)
  useEffect(() => {
    let active = true;
    (async () => {
      await cleanupDemoTracks();
      const rawLoaded = await dbStore.getAllSongs();
      if (!active) return;
      const { uniqueSongs: deduped, duplicateIds } = dedupeSongList(rawLoaded);
      if (duplicateIds.length > 0) {
        await dbStore.deleteSongsBatch(duplicateIds);
      }
      // Clean any corrupted cached tag edits or dirty song metadata from older scans
      const storedEdits = prefsStore.getEdits();
      let editsChanged = false;
      const cleanEdits: Record<string, TagEditEntry> = {};
      for (const [id, ent] of Object.entries(storedEdits)) {
        const nextEnt: TagEditEntry = {
          title: ent.title && !isDirtyMeta(ent.title) ? ent.title : '',
          artist: ent.artist && !isDirtyMeta(ent.artist) ? ent.artist : '',
          album: ent.album && !isDirtyMeta(ent.album) ? ent.album : '',
        };
        if (nextEnt.title !== ent.title || nextEnt.artist !== ent.artist || nextEnt.album !== ent.album) {
          editsChanged = true;
        }
        if (nextEnt.title || nextEnt.artist || nextEnt.album) cleanEdits[id] = nextEnt;
      }
      if (editsChanged) {
        prefsStore.saveEdits(cleanEdits);
        setEdits(cleanEdits);
      }
      const repaired: Song[] = [];
      const loaded = deduped.map((s) => {
        if (!isDirtyMeta(s.title) && !isDirtyMeta(s.artist) && !isDirtyMeta(s.album)) return s;
        const g = guessFromPath(s.path);
        const cleanSong: Song = {
          ...s,
          title: s.title.trim() && !isDirtyMeta(s.title) ? s.title : (g.title || s.path.split('/').pop()?.replace(/\.[^.]+$/, '') || s.title),
          artist: s.artist.trim() && !isDirtyMeta(s.artist) ? s.artist : g.artist,
          album: s.album.trim() && !isDirtyMeta(s.album) ? s.album : '',
        };
        repaired.push(cleanSong);
        return cleanSong;
      });
      if (repaired.length > 0) {
        await dbStore.saveSongsBatch(repaired, {});
      }
      if (!active) return;
      setAllSongs(loaded);
      await loadAllCovers(loaded);

      const saved = prefsStore.getPlayback();
      const allMap = new Map<string, Song>();
      loaded.forEach((s) => allMap.set(s.id, s));
      streams.forEach((s) => allMap.set(s.id, s));

      const dedupeQueueIds = Array.from(new Set(saved.queueIds));
      const restoredQueue = dedupeQueueIds.map((id) => allMap.get(id)).filter((x): x is Song => Boolean(x));
      if (restoredQueue.length > 0) {
        const idx = Math.max(
          0,
          restoredQueue.findIndex((s) => s.id === saved.lastId)
        );
        const targetSong = restoredQueue[idx];
        const safePosMs =
          targetSong.durationMs > 0 && saved.lastPosMs >= targetSong.durationMs - 2000
            ? 0
            : Math.max(0, saved.lastPosMs || 0);
        setQueue(restoredQueue);
        setShuffleOrder(buildShuffleOrder(restoredQueue.length, idx));
        await startTrackAt(restoredQueue, idx, safePosMs, false);
      } else if (loaded.length > 0) {
        setQueue(loaded);
        setShuffleOrder(buildShuffleOrder(loaded.length, 0));
        await startTrackAt(loaded, 0, 0, false);
      }
    })();

    return () => {
      active = false;
      engineRef.current?.dispose();
    };
  }, []);

  // Playback order & next/prev helpers
  const queueOrder = useMemo(() => {
    if (queue.length === 0) return [];
    if (!shuffle) return queue.map((_, i) => i);
    const valid = shuffleOrder.filter((i) => i >= 0 && i < queue.length);
    if (valid.length !== queue.length) {
      return buildShuffleOrder(queue.length, currentQueueIndex);
    }
    return valid;
  }, [queue, shuffle, shuffleOrder, currentQueueIndex]);

  const playNextTrack = useCallback(() => {
    if (queue.length === 0) return;
    if (repeatMode === 'one') {
      if (usingNativeFallbackRef.current && isNativeAndroid()) {
        void LocalMusic.nativeSeek({ posMs: 0 })
          .then(() => LocalMusic.nativeResume())
          .catch(() => {});
        return;
      }
      engineRef.current?.seekTo(0);
      void engineRef.current?.play();
      return;
    }
    const posInOrder = queueOrder.indexOf(currentQueueIndex);
    const nextOrderPos = posInOrder + 1;
    if (nextOrderPos < queueOrder.length) {
      void startTrackAt(queue, queueOrder[nextOrderPos], 0, true);
    } else if (repeatMode === 'all' && queueOrder.length > 0) {
      void startTrackAt(queue, queueOrder[0], 0, true);
    } else {
      if (usingNativeFallbackRef.current && isNativeAndroid()) {
        void LocalMusic.nativePause().catch(() => {});
      }
      engineRef.current?.pause();
    }
  }, [queue, queueOrder, currentQueueIndex, repeatMode, startTrackAt]);
  playNextTrackRef.current = playNextTrack;

  const playPrevTrack = useCallback(() => {
    if (queue.length === 0) return;
    if (positionMs > 3000) {
      if (usingNativeFallbackRef.current && isNativeAndroid()) {
        void LocalMusic.nativeSeek({ posMs: 0 }).catch(() => {});
      } else {
        engineRef.current?.seekTo(0);
      }
      return;
    }
    const posInOrder = queueOrder.indexOf(currentQueueIndex);
    const prevOrderPos = posInOrder - 1;
    if (prevOrderPos >= 0) {
      void startTrackAt(queue, queueOrder[prevOrderPos], 0, true);
    } else if (repeatMode === 'all' && queueOrder.length > 0) {
      void startTrackAt(queue, queueOrder[queueOrder.length - 1], 0, true);
    } else {
      if (usingNativeFallbackRef.current && isNativeAndroid()) {
        void LocalMusic.nativeSeek({ posMs: 0 }).catch(() => {});
      } else {
        engineRef.current?.seekTo(0);
      }
    }
  }, [queue, queueOrder, currentQueueIndex, repeatMode, positionMs, startTrackAt]);

  // Wire WebAudioEngine callbacks + native MediaPlayer fallback state listener
  useEffect(() => {
    const eng = engineRef.current;
    if (!eng) return;
    eng.onTimeUpdate = (pos, dur) => {
      if (usingNativeFallbackRef.current) return;
      if (!seeking) setPositionMs(pos);
      if (dur > 0) setDurationMs(dur);
    };
    eng.onPlayState = (playing) => {
      if (usingNativeFallbackRef.current) return;
      setIsPlaying(playing);
      if (playing) setPlaybackError('');
    };
    eng.onEnded = () => {
      if (usingNativeFallbackRef.current) return;
      playNextTrack();
    };
    eng.onError = () => {
      if (usingNativeFallbackRef.current) return;
      const cur = currentRef.current;
      if (!cur) return;

      if (
        cur.streaming &&
        (cur.source === 'ytmusic' || cur.source === 'zingmp3' || cur.source === 'nhaccuatui') &&
        cur.externalId
      ) {
        const onlineSrc = cur.source;
        if (onlineRetryRef.current.id !== cur.id) {
          onlineRetryRef.current = { id: cur.id, stage: 0 };
        }

        if (onlineRetryRef.current.stage === 0) {
          onlineRetryRef.current.stage = 1;
          void (async () => {
            try {
              const resolved = await resolveOnlineTrack(
                {
                  id: cur.id,
                  source: onlineSrc,
                  externalId: cur.externalId!,
                  title: cur.title,
                  artist: cur.artist,
                  album: cur.album,
                  durationMs: cur.durationMs,
                  artworkUrl: cur.artworkUrl || '',
                },
                settings.dlQuality
              );
              if (currentRef.current?.id !== cur.id) return;
              const freshUrl = await buildPlayableStreamUrl(resolved.streamUrl, resolved.userAgent);
              if (currentRef.current?.id !== cur.id) return;
              await eng.loadSource(freshUrl, true, positionMsRef.current, true, true);
              return;
            } catch {
              // Advance to Stage 2 cross-source search mirror fallback
            }

            if (currentRef.current?.id !== cur.id) return;
            onlineRetryRef.current.stage = 2;
            try {
              const q = `${cur.title} ${cur.artist}`.trim();
              const hits = await searchOnlineTracks('all', q);
              const altHits = hits
                .filter((h) => h.id !== cur.id)
                .sort((a, b) => (a.source === onlineSrc ? 1 : 0) - (b.source === onlineSrc ? 1 : 0))
                .slice(0, 4);
              for (const alt of altHits) {
                try {
                  const resAlt = await resolveOnlineTrack(alt, settings.dlQuality);
                  if (currentRef.current?.id !== cur.id) return;
                  const altUrl = await buildPlayableStreamUrl(resAlt.streamUrl, resAlt.userAgent);
                  if (currentRef.current?.id !== cur.id) return;
                  await eng.loadSource(altUrl, true, 0, true, true);
                  return;
                } catch {
                  // try next candidate
                }
              }
            } catch {
              // ignore search error
            }
            if (currentRef.current?.id === cur.id) {
              setPlaybackError('Không phát được bài hát online này. Hãy thử chuyển nguồn hoặc bài khác.');
            }
          })();
          return;
        }

        if (onlineRetryRef.current.stage === 1) {
          onlineRetryRef.current.stage = 2;
          void (async () => {
            try {
              const q = `${cur.title} ${cur.artist}`.trim();
              const hits = await searchOnlineTracks('all', q);
              const altHits = hits
                .filter((h) => h.id !== cur.id)
                .sort((a, b) => (a.source === onlineSrc ? 1 : 0) - (b.source === onlineSrc ? 1 : 0))
                .slice(0, 4);
              for (const alt of altHits) {
                try {
                  const resAlt = await resolveOnlineTrack(alt, settings.dlQuality);
                  if (currentRef.current?.id !== cur.id) return;
                  const altUrl = await buildPlayableStreamUrl(resAlt.streamUrl, resAlt.userAgent);
                  if (currentRef.current?.id !== cur.id) return;
                  await eng.loadSource(altUrl, true, 0, true, true);
                  return;
                } catch {
                  // try next candidate
                }
              }
            } catch {
              // ignore
            }
            if (currentRef.current?.id === cur.id) {
              setPlaybackError('Không phát được bài hát online này (lỗi nguồn phát hoặc định dạng).');
            }
          })();
          return;
        }

        setPlaybackError('Không phát được bài hát online này (lỗi nguồn phát hoặc định dạng).');
        return;
      }

      // Local track fallback (1: bypass WebAudio graph with cache-busted stream; 2: Android native MediaPlayer fallback matching Samsung Music)
      if (!cur.streaming) {
        if (localRetryIdRef.current !== cur.id && localRetryIdRef.current !== `${cur.id}:native`) {
          localRetryIdRef.current = cur.id;
          void (async () => {
            if (cur.nativeUri && isNativeAndroid()) {
              nativeServerUrlRef.current = '';
              const srv = await ensureNativeServerUrl();
              if (srv && currentRef.current?.id === cur.id) {
                eng.setLocalDirectFallback(true);
                const url = `${srv}/stream?uri=${encodeURIComponent(cur.nativeUri)}&v=${Date.now()}`;
                await eng.loadSource(url, false, positionMsRef.current, true);
                return;
              }
            } else if (cur.hasLocalBlob) {
              const blob = await dbStore.getAudioBlob(cur.id);
              if (blob && currentRef.current?.id === cur.id) {
                try {
                  await blob.slice(0, 16).arrayBuffer();
                  eng.setLocalDirectFallback(true);
                  await eng.loadSource(URL.createObjectURL(blob), false, positionMsRef.current, true);
                  return;
                } catch {
                  if (currentRef.current?.id === cur.id) {
                    setPlaybackError('Tệp nhạc vừa thêm đã hết quyền truy cập sau khi mở lại ứng dụng. Hãy dùng "Chọn thư mục nguồn" hoặc nhập lại bài hát.');
                  }
                  return;
                }
              }
            }
            if (currentRef.current?.id === cur.id) {
              setPlaybackError('Không thể phát file nhạc này từ thiết bị.');
            }
          })();
          return;
        }

        if (localRetryIdRef.current === cur.id && cur.nativeUri && isNativeAndroid()) {
          localRetryIdRef.current = `${cur.id}:native`;
          usingNativeFallbackRef.current = true;
          nativeFallbackUriRef.current = cur.nativeUri;
          eng.stop();
          setPlaybackError('');
          void LocalMusic.nativePlay({
            uri: cur.nativeUri,
            posMs: Math.max(0, positionMsRef.current),
          }).catch(() => {
            if (currentRef.current?.id === cur.id) {
              usingNativeFallbackRef.current = false;
              nativeFallbackUriRef.current = '';
              setIsPlaying(false);
              setPlaybackError('Không thể phát file nhạc này (định dạng hoặc tệp bị lỗi).');
            }
          });
          return;
        }
        setPlaybackError('Không thể phát file nhạc này (định dạng hoặc tệp bị lỗi).');
      }
    };
  }, [seeking, playNextTrack, settings.dlQuality, ensureNativeServerUrl]);

  useEffect(() => {
    if (!isNativeAndroid()) return;
    const subPromise = LocalMusic.addListener('nativePlaybackState', (ev) => {
      if (!usingNativeFallbackRef.current || ev.uri !== nativeFallbackUriRef.current) return;
      if (ev.error) {
        usingNativeFallbackRef.current = false;
        nativeFallbackUriRef.current = '';
        setIsPlaying(false);
        setPlaybackError('Không thể phát file nhạc này (định dạng hoặc tệp bị lỗi).');
        return;
      }
      if (ev.durationMs > 0) setDurationMs(ev.durationMs);
      if (!seeking) setPositionMs(Math.max(0, ev.positionMs));
      setIsPlaying(Boolean(ev.playing));
      if (ev.playing) setPlaybackError('');
      if (ev.ended) {
        usingNativeFallbackRef.current = false;
        nativeFallbackUriRef.current = '';
        playNextTrackRef.current();
      }
    });
    return () => {
      void subPromise.then((h) => h.remove());
    };
  }, [seeking]);

  // Register Android / Web Back navigation handler
  useEffect(() => {
    const w = window as unknown as { __amusicHandleBack?: () => boolean };
    w.__amusicHandleBack = () => {
      if (confirmDeleteSong) {
        setConfirmDeleteSong(null);
        return true;
      }
      if (pickForPlaylist) {
        setPickForPlaylist(null);
        return true;
      }
      if (creatingPlaylist) {
        setCreatingPlaylist(false);
        return true;
      }
      if (editingSong) {
        setEditingSong(null);
        return true;
      }
      if (lockLyricsOpen) {
        setLockLyricsOpen(false);
        return true;
      }
      if (scanVisible) {
        setScanVisible(false);
        return true;
      }
      if (overlayBackHandlerRef.current?.()) {
        return true;
      }
      if (screen === 1 && libraryFilter) {
        setLibraryFilter(null);
        return true;
      }
      const prev = screenHistoryRef.current.pop();
      if (prev !== undefined && prev !== screen) {
        _setScreen(prev);
        return true;
      }
      if (screen !== 0) {
        _setScreen(0);
        return true;
      }
      return false;
    };
    return () => {
      delete w.__amusicHandleBack;
    };
  }, [
    confirmDeleteSong,
    pickForPlaylist,
    creatingPlaylist,
    editingSong,
    lockLyricsOpen,
    scanVisible,
    screen,
    libraryFilter,
  ]);

  // Persist playback state periodically
  useEffect(() => {
    if (queue.length === 0) return;
    prefsStore.savePlayback({
      queueIds: queue.map((s) => s.id),
      lastId: current?.id ?? '',
      lastPosMs: positionMs,
      shuffle,
      repeatMode,
    });
  }, [queue, current?.id, shuffle, repeatMode, Math.floor(positionMs / 2000)]);

  // Browser MediaSession API & Android Auto / Notification (shows synced lyric line or pinyin if available & notifPinyin enabled)
  const activeLyricLine = useMemo(() => {
    if (!settings.lockLyrics || lyricLines.length === 0) return '';
    const pos = positionMs + lyricOffsetMs;
    let activeGroup: string[] = [];
    let i = 0;
    while (i < lyricLines.length) {
      const baseTime = lyricLines[i].timeMs;
      if (baseTime > pos + 150) break;
      const bucket: string[] = [];
      while (i < lyricLines.length && Math.abs(lyricLines[i].timeMs - baseTime) < 100) {
        const line = lyricLines[i];
        if (line.text && line.text.trim()) bucket.push(line.text.trim());
        if (line.extras && line.extras.length > 0) {
          for (const ex of line.extras) {
            if (ex && ex.trim()) bucket.push(ex.trim());
          }
        }
        i++;
      }
      if (bucket.length > 0) {
        activeGroup = bucket;
      }
    }
    if (activeGroup.length === 0) return '';
    const hanLine = activeGroup.find((t) => hasHan(t));
    if (hanLine) {
      if (settings.notifPinyin) {
        const pyLine = activeGroup.find((t) => isPinyinLine(t));
        if (pyLine) return pyLine;
        const genPy = zhToPinyinLine(hanLine);
        if (genPy) return genPy;
      }
      return hanLine;
    }
    return activeGroup[0];
  }, [settings.lockLyrics, settings.notifPinyin, lyricLines, positionMs, lyricOffsetMs]);

  useEffect(() => {
    if (isNativeAndroid() || !('mediaSession' in navigator) || !current) return;
    const title = getTitle(current);
    const baseArtist = getArtist(current);
    const artist = activeLyricLine || baseArtist;
    const useWynArt = Boolean((settings.capAlways || (settings.capEnabled && aaConnected)) && capArtUrl);
    const cover = useWynArt ? capArtUrl! : (coverUrls[current.id] || current.artworkUrl);
    try {
      navigator.mediaSession.metadata = new MediaMetadata({
        title,
        artist,
        album: getAlbum(current),
        artwork: cover ? [{ src: cover, sizes: '512x512', type: 'image/jpeg' }] : [],
      });
      navigator.mediaSession.playbackState = isPlaying ? 'playing' : 'paused';
      navigator.mediaSession.setActionHandler('play', () => {
        if (usingNativeFallbackRef.current && isNativeAndroid()) void LocalMusic.nativeResume().catch(() => {});
        else void engineRef.current?.play();
      });
      navigator.mediaSession.setActionHandler('pause', () => {
        if (usingNativeFallbackRef.current && isNativeAndroid()) void LocalMusic.nativePause().catch(() => {});
        else engineRef.current?.pause();
      });
      navigator.mediaSession.setActionHandler('previoustrack', () => playPrevTrack());
      navigator.mediaSession.setActionHandler('nexttrack', () => playNextTrack());
      navigator.mediaSession.setActionHandler('seekto', (d) => {
        if (typeof d.seekTime === 'number') {
          if (usingNativeFallbackRef.current && isNativeAndroid()) {
            void LocalMusic.nativeSeek({ posMs: d.seekTime * 1000 }).catch(() => {});
          } else {
            engineRef.current?.seekTo(d.seekTime * 1000);
          }
        }
      });
    } catch {
      // ignore unsupported MediaSession handlers
    }
  }, [
    current,
    activeLyricLine,
    coverUrls,
    capArtUrl,
    settings.capEnabled,
    settings.capAlways,
    aaConnected,
    isPlaying,
    getTitle,
    getArtist,
    getAlbum,
    playPrevTrack,
    playNextTrack,
  ]);

  // Actions
  const playList = useCallback(
    (list: Song[], startIndex: number) => {
      if (list.length === 0) return;
      const idx = Math.max(0, Math.min(startIndex, list.length - 1));
      setQueue(list);
      setShuffleOrder(buildShuffleOrder(list.length, idx));
      void startTrackAt(list, idx, 0, true);
    },
    [startTrackAt]
  );

  const playShuffled = useCallback(
    (list: Song[]) => {
      if (list.length === 0) return;
      const idx = Math.floor(Math.random() * list.length);
      setShuffle(true);
      setQueue(list);
      setShuffleOrder(buildShuffleOrder(list.length, idx));
      void startTrackAt(list, idx, 0, true);
    },
    [startTrackAt]
  );

  const togglePlay = useCallback(() => {
    if (usingNativeFallbackRef.current && isNativeAndroid()) {
      if (isPlaying) void LocalMusic.nativePause().catch(() => {});
      else void LocalMusic.nativeResume().catch(() => {});
      return;
    }
    if (engineRef.current?.isPlaying) engineRef.current.pause();
    else void engineRef.current?.play();
  }, [isPlaying]);

  const seekTo = useCallback((ms: number) => {
    setPositionMs(ms);
    if (usingNativeFallbackRef.current && isNativeAndroid()) {
      void LocalMusic.nativeSeek({ posMs: ms }).catch(() => {});
      return;
    }
    engineRef.current?.seekTo(ms);
  }, []);

  const getLivePositionMs = useCallback(() => {
    if (usingNativeFallbackRef.current) return positionMsRef.current;
    return engineRef.current?.positionMs ?? positionMsRef.current;
  }, []);

  const toggleShuffle = useCallback(() => {
    setShuffle((prev) => {
      const next = !prev;
      if (next) setShuffleOrder(buildShuffleOrder(queue.length, currentQueueIndex));
      return next;
    });
  }, [queue.length, currentQueueIndex]);

  const cycleRepeat = useCallback(() => {
    setRepeatMode((prev) => (prev === 'off' ? 'all' : prev === 'all' ? 'one' : 'off'));
  }, []);

  const playNextInQueue = useCallback(
    (s: Song) => {
      if (queue.length === 0) {
        playList([s], 0);
        return;
      }
      const insertAt = Math.max(0, currentQueueIndex + 1);
      setQueue((prev) => {
        const next = [...prev];
        next.splice(insertAt, 0, s);
        return next;
      });
      setShuffleOrder((prev) => {
        const shifted = prev.map((idx) => (idx >= insertAt ? idx + 1 : idx));
        const curPos = shifted.indexOf(currentQueueIndex);
        if (curPos >= 0) {
          shifted.splice(curPos + 1, 0, insertAt);
          return shifted;
        }
        return [...shifted, insertAt];
      });
    },
    [queue.length, currentQueueIndex, playList]
  );

  const addToQueue = useCallback(
    (s: Song) => {
      if (queue.length === 0) {
        playList([s], 0);
        return;
      }
      setQueue((prev) => {
        const newIdx = prev.length;
        setShuffleOrder((ord) => [...ord, newIdx]);
        return [...prev, s];
      });
    },
    [queue.length, playList]
  );

  const removeFromQueue = useCallback(
    (idx: number) => {
      if (idx < 0 || idx >= queue.length) return;
      const wasCurrent = idx === currentQueueIndex;
      const nextQueue = queue.filter((_, i) => i !== idx);
      setQueue(nextQueue);
      setShuffleOrder((prev) =>
        prev.filter((i) => i !== idx).map((i) => (i > idx ? i - 1 : i))
      );
      if (nextQueue.length === 0) {
        setCurrentQueueIndex(-1);
        engineRef.current?.stop();
      } else if (wasCurrent) {
        const nextIdx = Math.min(idx, nextQueue.length - 1);
        void startTrackAt(nextQueue, nextIdx, 0, isPlaying);
      } else if (idx < currentQueueIndex) {
        setCurrentQueueIndex((c) => c - 1);
      }
    },
    [queue, currentQueueIndex, isPlaying, startTrackAt]
  );

  const moveInQueue = useCallback(
    (from: number, to: number) => {
      if (from < 0 || from >= queue.length || to < 0 || to >= queue.length || from === to) return;
      setQueue((prev) => {
        const next = [...prev];
        const [item] = next.splice(from, 1);
        next.splice(to, 0, item);
        return next;
      });
      if (currentQueueIndex === from) setCurrentQueueIndex(to);
      else if (from < currentQueueIndex && to >= currentQueueIndex) setCurrentQueueIndex((c) => c - 1);
      else if (from > currentQueueIndex && to <= currentQueueIndex) setCurrentQueueIndex((c) => c + 1);
    },
    [queue.length, currentQueueIndex]
  );

  const jumpToQueue = useCallback(
    (idx: number) => {
      void startTrackAt(queue, idx, 0, true);
    },
    [queue, startTrackAt]
  );

  const clearQueue = useCallback(() => {
    if (current) {
      setQueue([current]);
      setCurrentQueueIndex(0);
      setShuffleOrder([0]);
    } else {
      setQueue([]);
      setCurrentQueueIndex(-1);
      setShuffleOrder([]);
    }
  }, [current]);

  const quitApp = useCallback(() => {
    usingNativeFallbackRef.current = false;
    nativeFallbackUriRef.current = '';
    if (isNativeAndroid()) {
      void LocalMusic.nativeStop().catch(() => {});
    }
    engineRef.current?.stop();
    setIsPlaying(false);
    setPositionMs(0);
    setScreen(0);
  }, []);

  const mergeNativeScannedSongs = useCallback(
    async (items: NativeScannedSong[]) => {
      const dbSongs = await dbStore.getAllSongs();
      const { uniqueSongs, duplicateIds } = dedupeSongList(dbSongs);

      const existingByPath = new Map<string, Song>();
      const existingByUri = new Map<string, Song>();
      for (const s of uniqueSongs) {
        if (s.path) existingByPath.set(s.path, s);
        if (s.nativeUri) existingByUri.set(s.nativeUri, s);
      }

      const dedupedItems = new Map<string, NativeScannedSong>();
      for (const item of items) {
        const key = item.path || item.uri;
        if (!dedupedItems.has(key)) {
          dedupedItems.set(key, item);
        }
      }

      const toSave: Song[] = [];
      const lyricsToSave: Record<string, string> = {};
      const seenSavedIds = new Set<string>();
      let added = 0;

      for (const item of dedupedItems.values()) {
        const existing = existingByPath.get(item.path) ?? existingByUri.get(item.uri);
        const id = existing?.id ?? stablePathId(item.path || item.uri);
        if (seenSavedIds.has(id)) continue;
        seenSavedIds.add(id);

        const guessed = guessFromPath(item.path);
        const pickClean = (a?: string, b?: string, fb = '') => {
          if (a && !isDirtyMeta(a)) return a;
          if (b && !isDirtyMeta(b)) return b;
          if (fb && !isDirtyMeta(fb)) return fb;
          return a || b || fb;
        };
        const song: Song = {
          id,
          title: pickClean(item.title, existing?.title, guessed.title || item.name.replace(/\.[^.]+$/, '')),
          artist: pickClean(item.artist, existing?.artist, guessed.artist),
          album: pickClean(item.album, existing?.album, ''),
          durationMs: item.durationMs || existing?.durationMs || 0,
          path: item.path,
          nativeUri: item.uri,
          hasNativeCover: item.hasCover,
          mtime: item.mtime || existing?.mtime || Date.now(),
        };
        toSave.push(song);
        if (item.lrcText?.trim()) {
          lyricsToSave[id] = item.lrcText;
        }
        if (!existing) added++;
      }

      if (duplicateIds.length > 0) {
        await dbStore.deleteSongsBatch(duplicateIds);
      }
      await dbStore.saveSongsBatch(toSave, lyricsToSave);

      const rawAfter = await dbStore.getAllSongs();
      const finalCheck = dedupeSongList(rawAfter);
      if (finalCheck.duplicateIds.length > 0) {
        await dbStore.deleteSongsBatch(finalCheck.duplicateIds);
      }
      const refreshed = finalCheck.uniqueSongs;
      setAllSongs(refreshed);
      await loadAllCovers(refreshed);

      // Reconcile cached scanStates with freshly scanned metadata & lyrics
      const refreshedById = new Map(refreshed.map((s) => [s.id, s]));
      const refreshedByPath = new Map(refreshed.map((s) => [s.path, s]));
      setScanStates((prev) => {
        if (prev.length === 0) return prev;
        const nextStates = prev
          .filter((st) => refreshedById.has(st.id) || refreshedByPath.has(st.path))
          .map((st) => {
            const match = refreshedById.get(st.id) ?? refreshedByPath.get(st.path);
            if (!match) return st;
            const lyr = lyricsToSave[match.id];
            return {
              ...st,
              id: match.id,
              path: match.path,
              title: match.title || st.title,
              artist: match.artist || st.artist,
              album: match.album || st.album,
              hasCover: Boolean(st.hasCover || match.hasNativeCover),
              lyricKind: lyr ? Lrc.kind(lyr) : st.lyricKind,
            };
          });
        prefsStore.saveScan(nextStates, proposals);
        return nextStates;
      });
      return { added, refreshed };
    },
    [loadAllCovers, proposals]
  );

  const pickNativeFolder = useCallback(async (): Promise<boolean> => {
    if (!isNativeAndroid()) return false;
    if (pickingFolderRef.current) {
      setLibraryMsg('Đang quét thư mục, vui lòng chờ giây lát...');
      return true;
    }
    pickingFolderRef.current = true;
    const progressSubPromise = LocalMusic.addListener('scanProgress', (ev) => {
      if (ev.total > 0) {
        setLibraryMsg(`Đang đọc thông tin bài hát: ${ev.scanned}/${ev.total}...`);
      }
    });

    try {
      setLibraryMsg('Đang mở trình chọn thư mục...');
      const res = await LocalMusic.pickFolder();
      if (res.serverUrl) nativeServerUrlRef.current = res.serverUrl;
      setLibraryMsg(`Đang lưu ${res.songs.length} bài từ "${res.folderName}"...`);
      const { added, refreshed } = await mergeNativeScannedSongs(res.songs);
      if (res.songs.length > 0 && queue.length === 0) {
        playList(refreshed, 0);
      }
      setLibraryMsg(
        res.songs.length > 0
          ? `Đã quét thư mục "${res.folderName}": ${res.songs.length} bài (${added} mới), tổng ${refreshed.length} bài`
          : `Thư mục "${res.folderName}" không có file nhạc (.mp3, .flac, .m4a, .wav, .ogg)`
      );
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      if (msg.includes('CANCELLED')) {
        setLibraryMsg('');
      } else {
        setLibraryMsg(`Không thể đọc thư mục: ${msg}`);
      }
    } finally {
      pickingFolderRef.current = false;
      void progressSubPromise.then((h) => h.remove());
    }
    return true;
  }, [mergeNativeScannedSongs, playList, queue.length]);

  // Import local files & folders (preserving folder paths and reading ID3/FLAC tags + .lrc sidecar)
  const importFiles = useCallback(
    async (files: FileList | File[]) => {
      const list = Array.from(files);
      if (list.length === 0) return;
      setLibraryMsg(`Đang kiểm tra ${list.length} tệp...`);

      const audioExts = new Set(['mp3', 'flac', 'm4a', 'aac', 'ogg', 'opus', 'wav', 'wma']);
      const lrcFiles = new Map<string, File>();
      const audioFiles: File[] = [];

      for (const f of list) {
        const rel = (f as File & { webkitRelativePath?: string }).webkitRelativePath || f.name;
        const ext = f.name.split('.').pop()?.toLowerCase() ?? '';
        if (ext === 'lrc') {
          const base = rel.replace(/\.lrc$/i, '');
          lrcFiles.set(base, f);
        } else if (audioExts.has(ext) || f.type.startsWith('audio/')) {
          audioFiles.push(f);
        }
      }

      if (audioFiles.length === 0) {
        setLibraryMsg('Không tìm thấy file nhạc hợp lệ (.mp3, .flac, .m4a, .wav, .ogg)');
        return;
      }

      const existingMap = new Map(allSongs.map((x) => [x.path, x]));
      const probeDuration = audioFiles.length <= 20;
      let added = 0;
      let failed = 0;
      const newSongs: Song[] = [];

      for (let i = 0; i < audioFiles.length; i++) {
        const f = audioFiles[i];
        setLibraryMsg(`Đang nhập ${i + 1}/${audioFiles.length} bài...`);
        try {
          const rel = (f as File & { webkitRelativePath?: string }).webkitRelativePath || f.name;
          const fullPath = rel.startsWith('/') ? rel : `/${rel}`;
          const existing = existingMap.get(fullPath);
          const id = existing?.id ?? `U:${Date.now()}_${i}_${Math.random().toString(36).slice(2, 7)}`;

          const rawBuf = await f.arrayBuffer();
          const ownedBlob = new Blob([rawBuf], { type: f.type || 'audio/mpeg' });
          const tags = await readAudioTags(ownedBlob, f.name);
          const duration = probeDuration ? await probeAudioDuration(ownedBlob) : existing?.durationMs || 0;
          const baseNoExt = rel.replace(/\.[^.]+$/, '');
          const sidecarLrc = lrcFiles.get(baseNoExt);
          let lyrics = tags.lyrics;
          if (!lyrics && sidecarLrc) {
            try {
              lyrics = await sidecarLrc.text();
            } catch {
              // ignore lrc read failure
            }
          }
          if (lyrics) {
            lyrics = ensurePinyinInLyrics(lyrics);
          }

          const guessed = guessFromPath(fullPath);
          const song: Song = {
            id,
            title: tags.title || guessed.title || f.name.replace(/\.[^.]+$/, ''),
            artist: tags.artist || guessed.artist,
            album: tags.album,
            durationMs: duration || existing?.durationMs || 0,
            path: fullPath,
            hasLocalBlob: true,
            mtime: f.lastModified || Date.now(),
          };

          await dbStore.saveSong(song);
          await dbStore.saveAudioBlob(id, ownedBlob);
          if (tags.coverBytes) {
            await dbStore.saveCoverBlob(id, new Blob([tags.coverBytes as BlobPart], { type: tags.coverMime }));
            await reloadCoverUrl(id);
          }
          if (lyrics) {
            await dbStore.saveLyricsText(id, lyrics);
          }
          newSongs.push(song);
          existingMap.set(fullPath, song);
          added++;
        } catch {
          failed++;
        }

        if ((i + 1) % 10 === 0) {
          const batchSongs = await dbStore.getAllSongs();
          setAllSongs(batchSongs);
          await new Promise((r) => setTimeout(r, 0));
        }
      }

      const refreshed = await dbStore.getAllSongs();
      setAllSongs(refreshed);
      if (newSongs.length > 0 && queue.length === 0) {
        playList(refreshed, 0);
      }
      setLibraryMsg(
        added > 0
          ? `Đã thêm ${added} bài${failed > 0 ? ` (${failed} lỗi)` : ''}, tổng ${refreshed.length} bài`
          : 'Không nhập được file nhạc nào.'
      );
    },
    [allSongs, queue.length, playList, reloadCoverUrl]
  );

  const refreshLibrary = useCallback(async () => {
    if (pickingFolderRef.current) return;
    setLibraryMsg('Đang làm mới thư viện...');
    if (isNativeAndroid()) {
      const progressSubPromise = LocalMusic.addListener('scanProgress', (ev) => {
        if (ev.total > 0) {
          setLibraryMsg(`Đang làm mới: ${ev.scanned}/${ev.total} bài...`);
        }
      });
      try {
        const res = await LocalMusic.rescanFolders();
        if (res.serverUrl) nativeServerUrlRef.current = res.serverUrl;
        if (res.songs.length > 0) {
          const { added, refreshed } = await mergeNativeScannedSongs(res.songs);
          setLibraryMsg(`Thư viện đã mới nhất (${refreshed.length} bài${added > 0 ? `, +${added} mới` : ''})`);
          return;
        }
      } catch {
        // fallback to IndexedDB refresh
      } finally {
        void progressSubPromise.then((h) => h.remove());
      }
    }
    const rawLoaded = await dbStore.getAllSongs();
    const { uniqueSongs: refreshed, duplicateIds } = dedupeSongList(rawLoaded);
    if (duplicateIds.length > 0) {
      await dbStore.deleteSongsBatch(duplicateIds);
    }
    setAllSongs(refreshed);
    await loadAllCovers(refreshed);
    setLibraryMsg(`Thư viện đã mới nhất (${refreshed.length} bài)`);
  }, [loadAllCovers, mergeNativeScannedSongs]);

  // Lists CRUD
  const isFav = useCallback((s: Song) => lists.favorites.includes(songKey(s)), [lists.favorites]);

  const toggleFav = useCallback((s: Song) => {
    const k = songKey(s);
    setLists((prev) => ({
      ...prev,
      favorites: prev.favorites.includes(k)
        ? prev.favorites.filter((x) => x !== k)
        : [...prev.favorites, k],
    }));
  }, []);

  const favSongs = useCallback(() => {
    const map = new Map(songs.map((s) => [songKey(s), s]));
    return lists.favorites.map((k) => map.get(k)).filter((s): s is Song => Boolean(s));
  }, [songs, lists.favorites]);

  const createPlaylist = useCallback((name: string, first?: Song | null) => {
    const n = name.trim();
    if (!n) return;
    setLists((prev) => {
      const cur = prev.playlists[n] ?? [];
      const k = first ? songKey(first) : null;
      const next = k && !cur.includes(k) ? [...cur, k] : cur;
      return { ...prev, playlists: { ...prev.playlists, [n]: next } };
    });
  }, []);

  const addToPlaylist = useCallback((name: string, s: Song) => {
    const k = songKey(s);
    setLists((prev) => {
      const cur = prev.playlists[name] ?? [];
      if (cur.includes(k)) return prev;
      return { ...prev, playlists: { ...prev.playlists, [name]: [...cur, k] } };
    });
  }, []);

  const removeFromPlaylist = useCallback((name: string, s: Song) => {
    const k = songKey(s);
    setLists((prev) => ({
      ...prev,
      playlists: {
        ...prev.playlists,
        [name]: (prev.playlists[name] ?? []).filter((x) => x !== k),
      },
    }));
  }, []);

  const deletePlaylist = useCallback((name: string) => {
    setLists((prev) => {
      const next = { ...prev.playlists };
      delete next[name];
      return { ...prev, playlists: next };
    });
  }, []);

  const songsOfPlaylist = useCallback(
    (name: string) => {
      const map = new Map(songs.map((s) => [songKey(s), s]));
      return (lists.playlists[name] ?? []).map((k) => map.get(k)).filter((s): s is Song => Boolean(s));
    },
    [songs, lists.playlists]
  );

  const hideSong = useCallback((s: Song) => {
    const k = songKey(s);
    setLists((prev) => (prev.hidden.includes(k) ? prev : { ...prev, hidden: [...prev.hidden, k] }));
  }, []);

  const unhideAll = useCallback(() => {
    setLists((prev) => ({ ...prev, hidden: [] }));
  }, []);

  const addFolder = useCallback((folderPath: string) => {
    setLists((prev) =>
      prev.folders.includes(folderPath) ? prev : { ...prev, folders: [...prev.folders, folderPath] }
    );
  }, []);

  const removeFolder = useCallback((folderPath: string) => {
    setLists((prev) => ({ ...prev, folders: prev.folders.filter((f) => f !== folderPath) }));
  }, []);

  const deleteFolderFromLibrary = useCallback(
    async (folderDir: string) => {
      const target =
        folderDir.endsWith('/') && folderDir.length > 1 ? folderDir.slice(0, -1) : folderDir;
      const matchesFolder = (p: string) => {
        if (!p) return false;
        const idx = p.lastIndexOf('/');
        const dir = idx > 0 ? p.slice(0, idx) : '/';
        if (dir === target) return true;
        return target !== '/' && p.startsWith(`${target}/`);
      };

      const removedSongs = allSongs.filter((s) => matchesFolder(s.path));
      const keptSongs = allSongs.filter((s) => !matchesFolder(s.path));
      const removedIds = new Set(removedSongs.map((s) => s.id));
      const removedKeys = new Set(removedSongs.map((s) => songKey(s)));

      if (removedSongs.length > 0) {
        await dbStore.deleteSongsBatch(Array.from(removedIds));
      }
      setAllSongs(keptSongs);

      setCoverUrls((prev) => {
        const next = { ...prev };
        for (const id of removedIds) {
          const u = next[id];
          if (u && u.startsWith('blob:')) URL.revokeObjectURL(u);
          delete next[id];
        }
        return next;
      });

      // Clean queue cleanly
      const curId = currentRef.current?.id;
      const nextQueue = queue.filter((s) => !removedIds.has(s.id));
      const wasCurRemoved = Boolean(curId && removedIds.has(curId));
      setQueue(nextQueue);
      setShuffleOrder(buildShuffleOrder(nextQueue.length, 0));
      if (nextQueue.length === 0) {
        setCurrentQueueIndex(-1);
        usingNativeFallbackRef.current = false;
        nativeFallbackUriRef.current = '';
        if (isNativeAndroid()) void LocalMusic.nativeStop().catch(() => {});
        engineRef.current?.stop();
        setIsPlaying(false);
        setPositionMs(0);
      } else if (wasCurRemoved) {
        await startTrackAt(nextQueue, 0, 0, isPlaying);
      } else if (curId) {
        const newIdx = nextQueue.findIndex((s) => s.id === curId);
        if (newIdx >= 0) setCurrentQueueIndex(newIdx);
      }

      setLists((prev) => ({
        ...prev,
        folders: prev.folders.filter((f) => f !== target && (target === '/' || !f.startsWith(`${target}/`))),
        favorites: prev.favorites.filter((k) => !removedKeys.has(k)),
        hidden: prev.hidden.filter((k) => !removedKeys.has(k)),
        playlists: Object.fromEntries(
          Object.entries(prev.playlists).map(([pn, arr]) => [pn, arr.filter((k) => !removedKeys.has(k))])
        ),
      }));

      setScanStates((prev) => {
        const nextStates = prev.filter((st) => !removedIds.has(st.id) && !matchesFolder(st.path));
        const nextProps = proposals.filter((pr) => !removedIds.has(pr.songId) && !matchesFolder(pr.path));
        setProposals(nextProps);
        prefsStore.saveScan(nextStates, nextProps);
        return nextStates;
      });

      if (libraryFilter?.kind === 'folder' && matchesFolder(`${libraryFilter.value}/_`)) {
        setLibraryFilter(null);
      } else if (libraryFilter?.kind === 'folder' && libraryFilter.value === folderDir) {
        setLibraryFilter(null);
      }

      if (isNativeAndroid()) {
        try {
          await LocalMusic.removeFolderTree({
            path: target,
            remainingPaths: keptSongs.map((s) => s.path).filter(Boolean),
          });
        } catch {
          // ignore native tree cleanup failure
        }
      }

      const name = target.split('/').filter(Boolean).pop() || target;
      setLibraryMsg(`Đã xoá thư mục "${name}" (${removedSongs.length} bài) khỏi thư viện.`);
    },
    [allSongs, queue, isPlaying, startTrackAt, proposals, libraryFilter]
  );

  const deleteSongFromDevice = useCallback(
    async (s: Song): Promise<string | null> => {
      try {
        const idx = queue.findIndex((x) => x.id === s.id);
        if (idx >= 0) removeFromQueue(idx);
        await dbStore.deleteSongRecord(s.id);
        setAllSongs((prev) => prev.filter((x) => x.id !== s.id));
        const k = songKey(s);
        setLists((prev) => ({
          ...prev,
          favorites: prev.favorites.filter((x) => x !== k),
          hidden: prev.hidden.filter((x) => x !== k),
          playlists: Object.fromEntries(
            Object.entries(prev.playlists).map(([pn, arr]) => [pn, arr.filter((x) => x !== k)])
          ),
        }));
        await reloadCoverUrl(s.id);
        return null;
      } catch (err) {
        return err instanceof Error ? err.message : 'Không xoá được bài hát';
      }
    },
    [queue, removeFromQueue, reloadCoverUrl]
  );

  // Tag Editing, Chinese->Vietnamese localization, ID3 Writing & File Renaming
  const applyTags = useCallback(
    async (
      s: Song,
      title: string | null,
      artist: string | null,
      album: string | null,
      lyrics: string | null,
      coverBytes: Uint8Array | null
    ): Promise<{ err: string | null; updatedBlob?: Blob }> => {
      const prevEdit = edits[s.id];
      const rawTitle = title?.trim() || prevEdit?.title || s.title;
      const rawArtist = artist?.trim() || prevEdit?.artist || s.artist;
      const nextAlbum = album?.trim() || prevEdit?.album || s.album;

      // Auto-localize Chinese track title & artist into "Việt (Trung)" for tags and pure Vietnamese for filename
      // Capitalize every word's first letter when updating/renaming track title, artist, and filename
      const loc =
        hasHan(rawTitle) || hasHan(rawArtist)
          ? await Net.localizeZhTrackMeta(rawTitle, rawArtist)
          : {
              isChinese: false,
              tagTitle: toTitleCaseWords(rawTitle),
              tagArtist: toTitleCaseWords(rawArtist),
              fileTitle: toTitleCaseWords(rawTitle),
              fileArtist: toTitleCaseWords(rawArtist),
            };

      const nextTitle = loc.tagTitle;
      const nextArtist = loc.tagArtist;

      const normalizedLyrics =
        lyrics !== null && lyrics.trim() !== '' ? ensurePinyinInLyrics(lyrics) : lyrics;

      // Write audio tags BEFORE renaming native URI so document URI remains stable during write
      let updatedBlob: Blob | undefined;
      if (!s.streaming && s.path.toLowerCase().endsWith('.mp3')) {
        let origBlob: Blob | undefined = await dbStore.getAudioBlob(s.id);
        if (!origBlob && s.nativeUri && isNativeAndroid()) {
          try {
            const { base64 } = await LocalMusic.readTrackBase64({ uri: s.nativeUri });
            origBlob = new Blob([base64ToBytes(base64) as BlobPart], { type: 'audio/mpeg' });
          } catch {
            // ignore native read failure
          }
        }
        if (origBlob) {
          updatedBlob = await writeId3ToMp3Blob(origBlob, {
            title: nextTitle,
            artist: nextArtist,
            album: nextAlbum,
            lyrics: normalizedLyrics,
            cover: coverBytes,
          });
          if (s.nativeUri && isNativeAndroid()) {
            try {
              const outBytes = new Uint8Array(await updatedBlob.arrayBuffer());
              await LocalMusic.writeTrackBase64({
                uri: s.nativeUri,
                base64: bytesToBase64(outBytes),
              });
            } catch {
              await dbStore.saveAudioBlob(s.id, updatedBlob);
            }
          } else {
            await dbStore.saveAudioBlob(s.id, updatedBlob);
          }
        }
      }

      // Compute desired filename: "<Tên bài hát> - <Ca sĩ>.<ext>"
      let nextPath = s.path;
      let nextNativeUri = s.nativeUri;
      const fileBase = sanitizeAudioFileBase(
        loc.fileArtist ? `${loc.fileTitle} - ${loc.fileArtist}` : loc.fileTitle
      );
      if (!s.streaming && s.path && fileBase) {
        const oldName = s.path.split('/').pop() || 'track.mp3';
        const extMatch = oldName.match(/\.[^.]+$/);
        const ext = extMatch ? extMatch[0] : '.mp3';
        const targetFileName = `${fileBase}${ext}`;
        if (oldName !== targetFileName) {
          if (s.nativeUri && isNativeAndroid()) {
            try {
              const ren = await LocalMusic.renameTrack({ uri: s.nativeUri, newName: targetFileName });
              if (ren?.renamed && ren?.name) {
                const dir = s.path.includes('/') ? s.path.slice(0, s.path.lastIndexOf('/')) : '/Music';
                nextPath = `${dir}/${ren.name}`;
              }
              if (ren?.uri) nextNativeUri = ren.uri;
            } catch {
              // ignore rename failure (e.g. read-only SD card), keep tags saved
            }
          } else {
            const dir = s.path.includes('/') ? s.path.slice(0, s.path.lastIndexOf('/')) : '/Music';
            nextPath = `${dir}/${targetFileName}`;
          }
        }
      }

      const updatedEdits = {
        ...edits,
        [s.id]: { title: nextTitle, artist: nextArtist, album: nextAlbum },
      };
      setEdits(updatedEdits);
      prefsStore.saveEdits(updatedEdits);
      setEditsVersion((v) => v + 1);

      const updatedSong: Song = {
        ...s,
        title: nextTitle,
        artist: nextArtist,
        album: nextAlbum,
        path: nextPath,
        nativeUri: nextNativeUri,
        hasNativeCover: Boolean(s.hasNativeCover || (coverBytes && coverBytes.length > 0 && s.nativeUri)),
        mtime: Date.now(),
      };
      await dbStore.saveSong(updatedSong);
      setAllSongs((prev) => prev.map((x) => (x.id === s.id ? updatedSong : x)));
      setQueue((prev) => prev.map((x) => (x.id === s.id ? updatedSong : x)));

      // Migrate songKey-indexed lists & offsets if path changed after rename
      const oldKey = songKey(s);
      const newKey = songKey(updatedSong);
      if (oldKey !== newKey) {
        setLists((prev) => ({
          ...prev,
          favorites: prev.favorites.map((k) => (k === oldKey ? newKey : k)),
          hidden: prev.hidden.map((k) => (k === oldKey ? newKey : k)),
          playlists: Object.fromEntries(
            Object.entries(prev.playlists).map(([pn, arr]) => [
              pn,
              arr.map((k) => (k === oldKey ? newKey : k)),
            ])
          ),
        }));
        setOffsets((prev) => {
          if (!(oldKey in prev)) return prev;
          const next = { ...prev, [newKey]: prev[oldKey] };
          delete next[oldKey];
          prefsStore.saveOffsets(next);
          return next;
        });
      }

      if (coverBytes && coverBytes.length > 0) {
        await dbStore.saveCoverBlob(s.id, new Blob([coverBytes as BlobPart], { type: 'image/jpeg' }));
        await reloadCoverUrl(s.id, updatedSong);
        setArtVersion((v) => v + 1);
      }

      if (normalizedLyrics !== null && normalizedLyrics.trim() !== '') {
        await dbStore.saveLyricsText(s.id, normalizedLyrics);
        setLyricsVersion((v) => v + 1);
        if (current?.id === s.id) {
          const parsed = Lrc.parse(normalizedLyrics);
          if (parsed.length > 0) {
            setLyricLines(parsed);
            setPlainLyrics('');
            setRawLyricsText(normalizedLyrics);
          } else {
            setLyricLines([]);
            setPlainLyrics(normalizedLyrics);
            setRawLyricsText('');
          }
        }
      }

      const lyrText = normalizedLyrics ?? (await dbStore.getLyricsText(s.id)) ?? '';
      const hasCov = Boolean(coverBytes || (await dbStore.getCoverBlob(s.id)) || updatedSong.hasNativeCover);
      setScanStates((prev) => {
        const exists = prev.some((st) => st.id === s.id || st.path === s.path);
        const nextEntry: TagState = {
          id: s.id,
          path: nextPath,
          title: nextTitle,
          artist: nextArtist,
          album: nextAlbum,
          hasCover: hasCov,
          lyricKind: Lrc.kind(lyrText),
          ok: true,
          mtime: Date.now(),
        };
        const next = exists
          ? prev.map((st) => (st.id === s.id || st.path === s.path ? nextEntry : st))
          : [...prev, nextEntry];
        prefsStore.saveScan(next, proposals);
        return next;
      });

      // Refresh active engine source if the currently loaded song was rewritten/renamed on disk
      if (currentRef.current?.id === s.id && !s.streaming) {
        localRetryIdRef.current = '';
        setPlaybackError('');
        const resumePosMs = Math.max(0, positionMsRef.current);
        const wasPlayingNow = isPlaying || Boolean(engineRef.current?.isPlaying);
        if (updatedSong.nativeUri && isNativeAndroid()) {
          if (usingNativeFallbackRef.current) {
            nativeFallbackUriRef.current = updatedSong.nativeUri;
            if (wasPlayingNow) {
              void LocalMusic.nativePlay({ uri: updatedSong.nativeUri, posMs: resumePosMs }).catch(() => {});
            } else {
              usingNativeFallbackRef.current = false;
              void LocalMusic.nativeStop().catch(() => {});
              const srv = await ensureNativeServerUrl();
              if (srv && currentRef.current?.id === s.id) {
                const url = `${srv}/stream?uri=${encodeURIComponent(updatedSong.nativeUri)}&v=${updatedSong.mtime || Date.now()}`;
                await engineRef.current?.loadSource(url, false, resumePosMs, false);
              }
            }
          } else {
            const srv = await ensureNativeServerUrl();
            if (srv && currentRef.current?.id === s.id) {
              const url = `${srv}/stream?uri=${encodeURIComponent(updatedSong.nativeUri)}&v=${updatedSong.mtime || Date.now()}`;
              await engineRef.current?.loadSource(url, false, resumePosMs, wasPlayingNow);
            }
          }
        } else if (updatedBlob && currentRef.current?.id === s.id) {
          await engineRef.current?.loadSource(
            URL.createObjectURL(updatedBlob),
            false,
            resumePosMs,
            wasPlayingNow
          );
        }
      }

      return { err: null, updatedBlob };
    },
    [edits, current?.id, reloadCoverUrl, proposals, isPlaying, ensureNativeServerUrl]
  );

  const downloadTaggedFile = useCallback(async (s: Song) => {
    let blob: Blob | undefined = await dbStore.getAudioBlob(s.id);
    if (!blob && s.nativeUri && isNativeAndroid()) {
      try {
        const { base64 } = await LocalMusic.readTrackBase64({ uri: s.nativeUri });
        blob = new Blob([base64ToBytes(base64) as BlobPart], { type: 'audio/mpeg' });
      } catch {
        return;
      }
    }
    if (!blob) return;
    const filename = s.path.split('/').pop() || `${s.title}.mp3`;
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = filename;
    document.body.appendChild(a);
    a.click();
    a.remove();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
  }, []);

  // Lyric offsets
  const adjustLyricOffset = useCallback(
    (delta: number) => {
      if (!current) return;
      const v = Math.max(-15000, Math.min(15000, lyricOffsetMs + delta));
      setLyricOffsetMs(v);
      const k = songKey(current);
      setOffsets((prev) => {
        const next = { ...prev };
        if (v === 0) delete next[k];
        else next[k] = v;
        prefsStore.saveOffsets(next);
        return next;
      });
    },
    [current, lyricOffsetMs]
  );

  const resetLyricOffset = useCallback(() => {
    adjustLyricOffset(-lyricOffsetMs);
  }, [adjustLyricOffset, lyricOffsetMs]);

  const bakeLyricOffset = useCallback(async () => {
    if (!current || lyricOffsetMs === 0) return;
    if (current.streaming) {
      setLyricSaveMsg('Không lưu được cho radio');
      return;
    }
    setLyricSaveMsg('Đang lưu...');
    const text = (await loadSongLyricsText(current)) || '';
    if (!text.trim() || Lrc.parse(text).length === 0) {
      setLyricSaveMsg('Chưa có lời đồng bộ để lưu');
      return;
    }
    const shifted = Lrc.shift(text, -lyricOffsetMs);
    await applyTags(current, null, null, null, shifted, null);
    setLyricOffsetMs(0);
    const k = songKey(current);
    setOffsets((prev) => {
      const next = { ...prev };
      delete next[k];
      prefsStore.saveOffsets(next);
      return next;
    });
    setLyricSaveMsg('Đã lưu vào file (thời gian các dòng đã được điều chỉnh)');
  }, [current, lyricOffsetMs, loadSongLyricsText, applyTags]);

  // LibraryCheck: Scan & Suggest
  const stopScan = useCallback(() => {
    cancelScanRef.current = true;
  }, []);

  const startScan = useCallback(async () => {
    if (scanning || suggesting || applyingScan) return;
    const list = songs.filter((s) => !s.streaming);
    setScanning(true);
    cancelScanRef.current = false;
    setScanProgress(0);
    setScanTotal(list.length);
    setScanMessage(list.length === 0 ? 'Chưa có bài hát nào.' : 'Đang kiểm tra tag và lời nhúng trong file...');

    const [coversMap, lyricsMap] = await Promise.all([
      dbStore.getAllCoversMap(),
      dbStore.getAllLyricsMap(),
    ]);

    const probedById = new Map<
      string,
      { title: string; artist: string; album: string; hasCover: boolean; lyrics: string }
    >();
    const toSaveSongs: Song[] = [];
    const newLyricsMap: Record<string, string> = {};

    // Probe ALL native Android audio files so fixed tag/lyric parser repairs previously misread cache
    const nativeTargets = isNativeAndroid()
      ? list.filter((s) => Boolean(s.nativeUri))
      : [];

    // Also probe local IndexedDB blobs that might be missing cover/lyrics/metadata
    const blobTargets = list.filter((s) => {
      if (s.nativeUri || !s.hasLocalBlob) return false;
      const curLyr = lyricsMap[s.id] ?? '';
      return (
        !coversMap[s.id] ||
        Lrc.kind(curLyr) < 2 ||
        !s.title.trim() ||
        !s.artist.trim() ||
        !s.album.trim() ||
        isDirtyMeta(s.title) ||
        isDirtyMeta(s.artist) ||
        isDirtyMeta(s.album)
      );
    });

    const totalProbes = nativeTargets.length + blobTargets.length;
    let doneProbes = 0;

    if (nativeTargets.length > 0) {
      const BATCH = 35;
      for (let off = 0; off < nativeTargets.length; off += BATCH) {
        if (cancelScanRef.current) break;
        const chunk = nativeTargets.slice(off, off + BATCH);
        try {
          const res = await LocalMusic.inspectTracks({
            tracks: chunk.map((s) => ({ uri: s.nativeUri!, name: s.path || s.title })),
          });
          const byUri = new Map((res.results ?? []).map((r) => [r.uri, r]));
          for (const s of chunk) {
            const hit = s.nativeUri ? byUri.get(s.nativeUri) : undefined;
            if (!hit) continue;
            const guessed = guessFromPath(s.path);
            const cleanField = (cand: string | undefined, prev: string, fb: string) => {
              if (cand && !isDirtyMeta(cand)) return cand;
              if (prev && !isDirtyMeta(prev)) return prev;
              if (fb && !isDirtyMeta(fb)) return fb;
              return '';
            };
            const hitLyr = hit.lyrics?.trim() ?? '';
            if (hitLyr && Lrc.kind(hitLyr) >= Lrc.kind(lyricsMap[s.id] ?? '')) {
              lyricsMap[s.id] = hitLyr;
              newLyricsMap[s.id] = hitLyr;
            }
            const nextTitle = cleanField(hit.title, s.title, guessed.title) || s.title;
            const nextArtist = cleanField(hit.artist, s.artist, guessed.artist);
            const nextAlbum = cleanField(hit.album, s.album, '');
            const nextHasCover = Boolean(hit.hasCover || s.hasNativeCover);
            probedById.set(s.id, {
              title: nextTitle,
              artist: nextArtist,
              album: nextAlbum,
              hasCover: nextHasCover,
              lyrics: lyricsMap[s.id] ?? '',
            });
            if (
              nextHasCover !== Boolean(s.hasNativeCover) ||
              nextTitle !== s.title ||
              nextArtist !== s.artist ||
              nextAlbum !== s.album
            ) {
              toSaveSongs.push({
                ...s,
                title: nextTitle,
                artist: nextArtist,
                album: nextAlbum,
                hasNativeCover: nextHasCover,
              });
            }
          }
        } catch {
          // ignore batch inspect errors and continue with DB metadata
        }
        doneProbes += chunk.length;
        if (totalProbes > 0) {
          setScanProgress(Math.min(list.length, Math.round((doneProbes / totalProbes) * list.length * 0.9)));
        }
      }
    }

    for (const s of blobTargets) {
      if (cancelScanRef.current) break;
      try {
        const blob = await dbStore.getAudioBlob(s.id);
        if (blob) {
          const parsed = await readAudioTags(blob, s.path || s.title);
          let hasCov = Boolean(coversMap[s.id]);
          if (!hasCov && parsed.coverBytes && parsed.coverBytes.length > 0) {
            const covBlob = new Blob([parsed.coverBytes as BlobPart], { type: parsed.coverMime });
            await dbStore.saveCoverBlob(s.id, covBlob);
            coversMap[s.id] = covBlob;
            hasCov = true;
          }
          const hitLyr = parsed.lyrics.trim();
          if (hitLyr && Lrc.kind(hitLyr) >= Lrc.kind(lyricsMap[s.id] ?? '')) {
            lyricsMap[s.id] = hitLyr;
            newLyricsMap[s.id] = hitLyr;
          }
          const guessed = guessFromPath(s.path);
          const pickClean = (a: string, b: string, fb: string) => {
            if (a.trim() && !isDirtyMeta(a)) return a.trim();
            if (b.trim() && !isDirtyMeta(b)) return b.trim();
            if (fb.trim() && !isDirtyMeta(fb)) return fb.trim();
            return '';
          };
          const nextTitle = pickClean(s.title, parsed.title, guessed.title) || s.title;
          const nextArtist = pickClean(s.artist, parsed.artist, guessed.artist);
          const nextAlbum = pickClean(s.album, parsed.album, '');
          probedById.set(s.id, {
            title: nextTitle,
            artist: nextArtist,
            album: nextAlbum,
            hasCover: hasCov,
            lyrics: lyricsMap[s.id] ?? '',
          });
          if (nextTitle !== s.title || nextArtist !== s.artist || nextAlbum !== s.album) {
            toSaveSongs.push({ ...s, title: nextTitle, artist: nextArtist, album: nextAlbum });
          }
        }
      } catch {
        // ignore blob tag read failure
      }
      doneProbes++;
      if (totalProbes > 0 && doneProbes % 10 === 0) {
        setScanProgress(Math.min(list.length, Math.round((doneProbes / totalProbes) * list.length * 0.9)));
      }
    }

    if (toSaveSongs.length > 0 || Object.keys(newLyricsMap).length > 0) {
      await dbStore.saveSongsBatch(toSaveSongs, newLyricsMap);
      if (toSaveSongs.length > 0) {
        const updatedMap = new Map(toSaveSongs.map((s) => [s.id, s]));
        const nextAll = allSongs.map((s) => updatedMap.get(s.id) ?? s);
        setAllSongs((prev) => prev.map((s) => updatedMap.get(s.id) ?? s));
        await loadAllCovers(nextAll);
      }
      if (currentRef.current && newLyricsMap[currentRef.current.id]) {
        void refreshLyricsForCurrent(currentRef.current);
      }
    }

    const out: TagState[] = [];
    for (let i = 0; i < list.length; i++) {
      if (cancelScanRef.current) break;
      const s = list[i];
      const probe = probedById.get(s.id);
      const cov = coversMap[s.id];
      const lyr = (lyricsMap[s.id]?.trim() ? lyricsMap[s.id] : '') || probe?.lyrics || '';
      const hasCover = Boolean(cov || (probe ? probe.hasCover : s.hasNativeCover) || s.artworkUrl);
      const e = edits[s.id];
      const safeTitle = (e?.title?.trim() && !isDirtyMeta(e.title) ? e.title.trim() : '') || probe?.title || (isDirtyMeta(s.title) ? guessFromPath(s.path).title : s.title);
      const safeArtist = (e?.artist?.trim() && !isDirtyMeta(e.artist) ? e.artist.trim() : '') || probe?.artist || (isDirtyMeta(s.artist) ? guessFromPath(s.path).artist : s.artist);
      const safeAlbum = (e?.album?.trim() && !isDirtyMeta(e.album) ? e.album.trim() : '') || probe?.album || (isDirtyMeta(s.album) ? '' : s.album);
      out.push({
        id: s.id,
        path: s.path,
        title: safeTitle,
        artist: safeArtist,
        album: safeAlbum,
        hasCover,
        lyricKind: Lrc.kind(lyr),
        ok: true,
        mtime: s.mtime ?? Date.now(),
      });
      if (i % 50 === 0 || i === list.length - 1) setScanProgress(i + 1);
    }

    setScanStates(out);
    setScanning(false);
    const bad = out.filter((st) => st.ok && missingTagsOf(st).length > 0).length;
    setScanMessage(`Đã quét ${out.length} file, ${bad} file còn thiếu thông tin.`);
    prefsStore.saveScan(out, proposals);
  }, [scanning, suggesting, applyingScan, songs, allSongs, edits, proposals, loadAllCovers]);

  const suggestAll = useCallback(async () => {
    if (scanning || suggesting || applyingScan) return;
    const targets = scanStates.filter((st) => st.ok && missingTagsOf(st).length > 0);
    if (targets.length === 0) {
      setScanMessage('Không có bài nào thiếu thông tin.');
      return;
    }
    setSuggesting(true);
    cancelScanRef.current = false;
    setScanProgress(0);
    setScanTotal(targets.length);
    setProposals([]);

    const created: Proposal[] = [];
    for (let i = 0; i < targets.length; i++) {
      if (cancelScanRef.current) break;
      const st = targets[i];
      const song = songById(st.id);
      if (song) {
        const guessed = guessFromPath(st.path);
        const rawTitle = st.title.trim() && !isDirtyMeta(st.title) ? st.title.trim() : guessed.title;
        const rawArtist = st.artist.trim() && !isDirtyMeta(st.artist) ? st.artist.trim() : guessed.artist;
        const baseTitle = isDirtyMeta(rawTitle) ? '' : rawTitle;
        const baseArtist = isDirtyMeta(rawArtist) ? '' : rawArtist;
        const needMeta =
          !st.title.trim() ||
          !st.artist.trim() ||
          !st.album.trim() ||
          !st.hasCover ||
          isDirtyMeta(st.title) ||
          isDirtyMeta(st.artist) ||
          isDirtyMeta(st.album);

        let hit = null;
        let outcomeConfidence: 'high' | 'medium' | 'none' = 'none';
        let hanTitleHint = '';
        let hanArtistHint = '';
        let verifiedChinese = hasHan(st.title) || hasHan(st.artist) || hasHan(guessed.title) || hasHan(guessed.artist);
        if ((needMeta || st.lyricKind !== 2) && (baseTitle || baseArtist)) {
          const outcome = await Net.suggestForTrack({
            title: baseTitle,
            artist: baseArtist,
            album: st.album,
            path: st.path,
          });
          hit = outcome.best;
          outcomeConfidence = outcome.confidence;
          if (outcome.verifiedChinese || verifiedChinese) {
            verifiedChinese = true;
            hanTitleHint = outcome.hanTitleHint || '';
            hanArtistHint = outcome.hanArtistHint || '';
          }
        }

        const prefViTitle = splitViCnTag(baseTitle).vi || splitViCnTag(guessed.title).vi;
        const prefViArtist = splitViCnTag(baseArtist).vi || splitViCnTag(guessed.artist).vi;

        let rawCandT = '';
        let rawCandA = '';
        if (hit) {
          rawCandT = verifiedChinese && !hasHan(hit.title) && hanTitleHint ? hanTitleHint : hit.title || baseTitle;
          rawCandA = verifiedChinese && !hasHan(hit.artist) && hanArtistHint ? hanArtistHint : hit.artist || baseArtist;
        } else {
          rawCandT = baseTitle;
          rawCandA = baseArtist;
        }

        let locTagT = '';
        let locTagA = '';
        if (
          verifiedChinese &&
          ((rawCandT && hasHan(rawCandT) && !isDirtyMeta(rawCandT)) ||
            (rawCandA && hasHan(rawCandA) && !isDirtyMeta(rawCandA)))
        ) {
          const loc = await Net.localizeZhTrackMeta(rawCandT, rawCandA, prefViTitle, prefViArtist);
          locTagT = loc.tagTitle;
          locTagA = loc.tagArtist;
        } else {
          locTagT = hasHan(rawCandT) && !verifiedChinese && baseTitle ? toTitleCaseWords(baseTitle) : toTitleCaseWords(rawCandT);
          locTagA = hasHan(rawCandA) && !verifiedChinese && baseArtist ? toTitleCaseWords(baseArtist) : toTitleCaseWords(rawCandA);
        }

        const allowBilingualOverwrite = verifiedChinese && outcomeConfidence === 'high';
        const newTitle =
          !st.title.trim() ||
          isDirtyMeta(st.title) ||
          (allowBilingualOverwrite && locTagT && hasHan(locTagT) && !hasHan(st.title))
            ? locTagT && !isDirtyMeta(locTagT) && locTagT !== st.title && (!hasHan(locTagT) || verifiedChinese)
              ? locTagT
              : null
            : null;
        const newArtist =
          !st.artist.trim() ||
          isDirtyMeta(st.artist) ||
          (allowBilingualOverwrite && locTagA && hasHan(locTagA) && !hasHan(st.artist))
            ? locTagA && !isDirtyMeta(locTagA) && locTagA !== st.artist && (!hasHan(locTagA) || verifiedChinese)
              ? locTagA
              : null
            : null;
        const newAlbum = !st.album.trim() || isDirtyMeta(st.album) ? (hit?.album || null) : null;
        const artUrl = !st.hasCover ? (hit?.artUrl ?? null) : null;

        let lyr = null;
        if (st.lyricKind !== 2) {
          const t =
            hanTitleHint ||
            splitViCnTag((newTitle || locTagT || baseTitle)).cn ||
            splitViCnTag((newTitle || locTagT || baseTitle)).vi ||
            baseTitle;
          const a =
            hanArtistHint ||
            splitViCnTag((newArtist || locTagA || baseArtist)).cn ||
            splitViCnTag((newArtist || locTagA || baseArtist)).vi ||
            baseArtist;
          if (t) {
            const r = await Net.lyricsAll(t, a, newAlbum || st.album, Math.round(song.durationMs / 1000), settings.webSrc);
            if (r && (r.synced || st.lyricKind === 0)) lyr = r;
          }
        }

        if (newTitle || newArtist || newAlbum || artUrl || lyr) {
          const p: Proposal = {
            songId: st.id,
            label: newTitle || getTitle(song),
            title: newTitle,
            artist: newArtist,
            album: newAlbum,
            artUrl,
            lyrics: lyr,
            path: st.path,
          };
          created.push(p);
          setProposals([...created]);
        }
      }
      setScanProgress(i + 1);
      await new Promise((r) => setTimeout(r, 250));
    }

    setSuggesting(false);
    setScanMessage(`Đã tạo ${created.length} đề xuất. Kiểm tra rồi bấm Áp dụng.`);
    prefsStore.saveScan(scanStates, created);
  }, [scanning, suggesting, applyingScan, scanStates, songById, settings.webSrc, getTitle]);

  const applyOneProposal = useCallback(
    async (p: Proposal): Promise<boolean> => {
      const song = songById(p.songId);
      if (!song) return false;
      const cover = p.artUrl ? await Net.fetchImageBytes(p.artUrl) : null;
      await applyTags(song, p.title, p.artist, p.album, p.lyrics?.text ?? null, cover);
      setProposals((prev) => {
        const next = prev.filter((x) => x.songId !== p.songId);
        prefsStore.saveScan(scanStates, next);
        return next;
      });
      return true;
    },
    [songById, applyTags, scanStates]
  );

  const applyProposal = useCallback(
    async (p: Proposal) => {
      if (applyingScan) return;
      setApplyingScan(true);
      const ok = await applyOneProposal(p);
      setApplyingScan(false);
      setScanMessage(ok ? 'Đã ghi tag vào file.' : 'Không tìm thấy bài hát.');
    },
    [applyingScan, applyOneProposal]
  );

  const applyAllProposals = useCallback(async () => {
    if (applyingScan || proposals.length === 0) return;
    setApplyingScan(true);
    const list = [...proposals];
    let ok = 0;
    for (const p of list) {
      if (await applyOneProposal(p)) ok++;
    }
    setApplyingScan(false);
    setScanMessage(`Đã ghi ${ok}/${list.length} bài.`);
  }, [applyingScan, proposals, applyOneProposal]);

  const dismissProposal = useCallback(
    (p: Proposal) => {
      setProposals((prev) => {
        const next = prev.filter((x) => x.songId !== p.songId);
        prefsStore.saveScan(scanStates, next);
        return next;
      });
    },
    [scanStates]
  );

  // Equalizer controls
  const eqInfo: EqInfo = useMemo(
    () => ({
      min: -1200,
      max: 1200,
      freqsHz: [...EQ_FREQS],
      presets: EQ_PRESETS.map((p) => p.name),
    }),
    []
  );

  const setEqEnabled = useCallback((enabled: boolean) => {
    setEqState((prev) => ({ ...prev, enabled }));
  }, []);

  const setEqBand = useCallback((band: number, level: number) => {
    setEqState((prev) => {
      const next = [...prev.bands];
      next[band] = Math.max(-1200, Math.min(1200, level));
      return { ...prev, bands: next };
    });
  }, []);

  const useEqPreset = useCallback((idx: number) => {
    const preset = EQ_PRESETS[idx];
    if (!preset) return;
    setEqState((prev) => ({
      ...prev,
      enabled: true,
      bands: preset.gainsDb.map((g) => g * 100),
    }));
  }, []);

  const resetEqBands = useCallback(() => {
    setEqState((prev) => ({ ...prev, bands: [0, 0, 0, 0, 0, 0, 0, 0, 0, 0] }));
  }, []);

  const setBassStrength = useCallback((v: number) => {
    setEqState((prev) => ({ ...prev, bassStrength: Math.max(0, Math.min(1000, v)) }));
  }, []);

  const setPreamp = useCallback((v: number) => {
    setEqState((prev) => ({ ...prev, preamp: Math.max(-1200, Math.min(1200, v)) }));
  }, []);

  const setVirtualizer = useCallback((v: number) => {
    setEqState((prev) => ({ ...prev, virtStrength: Math.max(0, Math.min(1000, v)) }));
  }, []);

  const setLoudness = useCallback((v: number) => {
    setEqState((prev) => ({ ...prev, loudGain: Math.max(0, Math.min(1200, v)) }));
  }, []);

  const setLimiter = useCallback((on: boolean) => {
    setEqState((prev) => ({ ...prev, limiterOn: on }));
  }, []);

  // Settings & Wyn HUD preview generator
  const updateSettings = useCallback((patch: Partial<AppSettings>) => {
    if (
      patch.capAlways === true ||
      patch.capEnabled === true ||
      patch.capPkg !== undefined ||
      patch.aaHudMode === 'screen_capture'
    ) {
      disconnectStoppedRef.current = false;
    }
    setSettings((prev) => {
      const next: AppSettings = { ...prev, ...patch };
      if (patch.aaHudMode === 'share_overlay') {
        if (next.trafficMode === 'off' && !next.adasEnabled) {
          next.trafficMode = 'auto';
        }
        next.trafficStandaloneArt = true;
      } else if (patch.aaHudMode === 'screen_capture') {
        next.capEnabled = true;
        next.trafficStandaloneArt = false;
      } else if (patch.aaHudMode === 'off') {
        next.capAlways = false;
      }
      prefsStore.saveSettings(next);
      return next;
    });
  }, []);

  const buildCaptureConfig = useCallback(
    (s: AppSettings, autoLaunch = false): CaptureConfigInput => ({
      pkg: s.capPkg || '',
      capBand: s.capBand,
      capPrivate: s.capPrivate,
      capX: s.capX,
      capY: s.capY,
      capS: s.capS,
      capRx: s.capRx,
      capRy: s.capRy,
      capRw: s.capRw,
      capBandPos: s.capBandPos ?? 50,
      includeRaw: true,
      intervalMs: 550,
      autoLaunch,
    }),
    []
  );

  const renderPreviewCrop = useCallback(
    (sourceCanvas: HTMLCanvasElement, updateRawPreview = false) => {
      if (updateRawPreview) {
        setCapPreviewUrl(sourceCanvas.toDataURL('image/jpeg', 0.85));
      }
      const w = Math.max(2, sourceCanvas.width);
      const h = Math.max(2, sourceCanvas.height);

      const sqOut = document.createElement('canvas');
      sqOut.width = 640;
      sqOut.height = 640;
      const sqCtx = sqOut.getContext('2d')!;

      const bandOut = document.createElement('canvas');
      bandOut.width = 640;
      bandOut.height = 320;
      const bandCtx = bandOut.getContext('2d')!;

      const s = settingsRef.current;
      if (s.capBand) {
        const side = Math.max(32, Math.min(w, h, Math.floor((w * s.capRw) / 100)));
        const sqX = Math.max(0, Math.min(w - side, Math.floor((w * s.capRx) / 100)));
        const sqY = Math.max(0, Math.min(h - side, Math.floor((h * s.capRy) / 100)));
        const bh = Math.max(16, Math.floor(side / 2));
        const posFrac = Math.max(0, Math.min(100, s.capBandPos ?? 50)) / 100;
        const by = Math.max(0, Math.min(h - bh, Math.round(sqY + (side - bh) * posFrac)));
        sqCtx.drawImage(sourceCanvas, sqX, sqY, side, side, 0, 0, 640, 640);
        bandOut.height = 320;
        bandCtx.drawImage(sourceCanvas, sqX, by, side, bh, 0, 0, 640, 320);
        setCapPixelInfo(`Vuông 1:1: ${side}×${side}px · Ngang 2:1 (1/2): ${side}×${bh}px`);
      } else {
        const cw = Math.max(32, Math.min(w, h, Math.floor((w * s.capS) / 100)));
        const x0 = Math.max(0, Math.min(w - cw, Math.floor((w * s.capX) / 100)));
        const y0 = Math.max(0, Math.min(h - cw, Math.floor((h * s.capY) / 100)));
        sqCtx.drawImage(sourceCanvas, x0, y0, cw, cw, 0, 0, 640, 640);
        const bh = Math.max(16, Math.floor(cw / 2));
        const by = Math.max(0, Math.min(h - bh, Math.floor(y0 + cw / 4)));
        bandCtx.drawImage(sourceCanvas, x0, by, cw, bh, 0, 0, 640, 320);
        setCapPixelInfo(`Vuông 1:1: ${cw}×${cw}px · Ngang 2:1 (1/2): ${cw}×${bh}px`);
      }

      setCapArtUrl(sqOut.toDataURL('image/jpeg', 0.86));
      setCapBandUrl(bandOut.toDataURL('image/jpeg', 0.86));
    },
    []
  );

  // Listen for native Android capture frames & telemetry updates
  useEffect(() => {
    if (!isNativeAndroid()) return;
    const subPromise = ScreenCapture.addListener('captureFrame', (ev) => {
      if (ev.rawDataUrl) setCapPreviewUrl(ev.rawDataUrl);
      if (ev.squareDataUrl) setCapArtUrl(ev.squareDataUrl);
      if (ev.bandDataUrl) setCapBandUrl(ev.bandDataUrl);
      if (ev.status) setCapDiag(ev.status);
      if (ev.ok === true) setCapRunning(true);
      else if (ev.ok === false && ev.mode === 'stopped') setCapRunning(false);
      if (ev.squareWidthPx && ev.bandWidthPx && ev.bandHeightPx) {
        setCapPixelInfo(
          `Vuông 1:1: ${ev.squareWidthPx}×${ev.squareWidthPx}px · Ngang 2:1 (1/2): ${ev.bandWidthPx}×${ev.bandHeightPx}px`
        );
      }
    });
    const telPromise = ScreenCapture.addListener('telemetryStatus', (st) => {
      setTelemetryStatus(st || {});
    });
    return () => {
      void subPromise.then((h) => h.remove());
      void telPromise.then((h) => h.remove());
    };
  }, []);

  const refreshTelemetryStatus = useCallback(async () => {
    if (!isNativeAndroid()) return;
    try {
      const st = await ScreenCapture.getTelemetryStatus();
      setTelemetryStatus(st || {});
    } catch {
    }
  }, []);

  const requestTrafficAccess = useCallback(async (source: 'waze' | 'wyn') => {
    if (!isNativeAndroid()) return;
    try {
      await ScreenCapture.requestTrafficAccess({ source });
      const st = await ScreenCapture.getTelemetryStatus();
      setTelemetryStatus(st || {});
    } catch {
    }
  }, []);

  const pairA500s = useCallback(async () => {
    if (!isNativeAndroid()) {
      return { ok: false, message: 'Tính năng kết nối 70mai A500S chỉ chạy trên Android.' };
    }
    try {
      return await ScreenCapture.pairA500s();
    } catch {
      return { ok: false, message: 'Không gọi được mô-đun kết nối 70mai A500S.' };
    }
  }, []);

  // Push Waze/Wyn share + 70mai A500S ADAS configuration to native bridge (active only in Cách 1: share_overlay)
  useEffect(() => {
    if (!isNativeAndroid()) return;
    const shareActive = settings.aaHudMode === 'share_overlay';
    const effectiveTrafficMode = shareActive ? (settings.trafficMode ?? 'auto') : 'off';
    const effectiveAdasEnabled = shareActive && Boolean(settings.adasEnabled);
    void ScreenCapture.configureTelemetry({
      trafficMode: effectiveTrafficMode,
      standaloneArt: shareActive,
      aaFullLimitCover: shareActive && Boolean(settings.aaFullLimitCover),
      adasEnabled: effectiveAdasEnabled,
      adasRtspUrl: settings.adasRtspUrl || 'rtsp://192.168.0.1:554/livestream/12',
      adasRule: settings.adasRule ?? 'law_max',
      adasDistanceScale: (settings.adasDistanceScale ?? 100) / 100,
      adasLaneCenterX: (settings.adasLaneCenterX ?? 50) / 100,
      adasLaneWidthScale: (settings.adasLaneWidthScale ?? 100) / 100,
      adasVoiceAlert: settings.adasVoiceAlert !== false,
      emitPreview: screen === 3 && effectiveAdasEnabled,
    })
      .then((st) => setTelemetryStatus(st || {}))
      .catch(() => {});
  }, [
    screen,
    settings.aaHudMode,
    settings.trafficMode,
    settings.trafficStandaloneArt,
    settings.aaFullLimitCover,
    settings.adasEnabled,
    settings.adasRtspUrl,
    settings.adasRule,
    settings.adasDistanceScale,
    settings.adasLaneCenterX,
    settings.adasLaneWidthScale,
    settings.adasVoiceAlert,
  ]);

  const loadInstalledApps = useCallback(async (): Promise<InstalledAppInfo[]> => {
    const defaults: InstalledAppInfo[] = [
      { pkg: 'com.google.android.apps.maps', label: 'Google Maps' },
      { pkg: 'com.vietmap.s2', label: 'Vietmap Live' },
      { pkg: 'com.navitel', label: 'Navitel Navigator' },
    ];
    if (!isNativeAndroid()) {
      setInstalledApps(defaults);
      return defaults;
    }
    try {
      const res = await ScreenCapture.getInstalledApps();
      const list = res.apps && res.apps.length > 0 ? res.apps : defaults;
      setInstalledApps(list);
      return list;
    } catch {
      setInstalledApps(defaults);
      return defaults;
    }
  }, []);

  const checkNativeRoot = useCallback(async () => {
    if (!isNativeAndroid()) {
      setCapDiag('Trình duyệt web không có quyền root Android; dùng khung xem trước để chỉnh vùng cắt.');
      return;
    }
    try {
      const res = await ScreenCapture.checkRoot();
      setCapDiag(
        res.granted
          ? `Đã có quyền Root (${res.detail || 'uid=0'}). Có thể chạy màn hình ảo ẩn.`
          : `Chưa cấp quyền Root (${res.detail || 'bị từ chối'}). Bạn vẫn có thể dùng "Chụp màn hình (Không Root)".`
      );
    } catch (err) {
      setCapDiag(`Không kiểm tra được root: ${err instanceof Error ? err.message : String(err)}`);
    }
  }, []);

  const pendingStartArgsRef = useRef<{ autoLaunch: boolean; allowPrompt: boolean } | null>(null);

  const startNativeCapture = useCallback(
    async (autoLaunch = false, allowPrompt = false) => {
      if (!isNativeAndroid()) return;
      disconnectStoppedRef.current = false;
      if (startingCaptureRef.current) {
        const prev = pendingStartArgsRef.current;
        pendingStartArgsRef.current = {
          autoLaunch: Boolean(prev?.autoLaunch || autoLaunch),
          allowPrompt: Boolean(prev?.allowPrompt || allowPrompt),
        };
        return;
      }
      startingCaptureRef.current = true;
      try {
        const cfg = buildCaptureConfig(settingsRef.current, autoLaunch);
        const res = await ScreenCapture.startCapture(cfg);
        if (res.started) {
          setCapRunning(true);
          if (res.message) setCapDiag(res.message);
          return;
        }
        if (res.needProjection && allowPrompt) {
          if (res.message) setCapDiag(res.message);
          try {
            const projRes = await ScreenCapture.requestProjectionCapture(cfg);
            setCapRunning(Boolean(projRes.started));
            if (projRes.message) setCapDiag(projRes.message);
            return;
          } catch (projErr) {
            const pMsg = projErr instanceof Error ? projErr.message : String(projErr);
            setCapRunning(false);
            setCapDiag(
              pMsg.includes('CANCELLED')
                ? 'Đã huỷ cấp quyền quay màn hình (cần cho máy chưa Root).'
                : `Không thể cấp quyền quay màn hình: ${pMsg}`
            );
            return;
          }
        }
        setCapRunning(false);
        if (res.message) setCapDiag(res.message);
      } catch (err) {
        setCapRunning(false);
        setCapDiag(`Lỗi chụp hình HUD: ${err instanceof Error ? err.message : String(err)}`);
      } finally {
        startingCaptureRef.current = false;
        const queued = pendingStartArgsRef.current;
        pendingStartArgsRef.current = null;
        if (queued) {
          void startNativeCapture(queued.autoLaunch, queued.allowPrompt);
        }
      }
    },
    [buildCaptureConfig]
  );

  const startProjectionCapture = useCallback(async () => {
    if (!isNativeAndroid()) return;
    try {
      const res = await ScreenCapture.requestProjectionCapture(buildCaptureConfig(settings, false));
      setCapRunning(Boolean(res.started));
      if (res.message) setCapDiag(res.message);
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      if (!msg.includes('CANCELLED')) {
        setCapDiag(`Không thể cấp quyền quay màn hình: ${msg}`);
      }
    }
  }, [settings, buildCaptureConfig]);

  // Track Android Auto connection state natively & reconcile any background toggles on resume
  useEffect(() => {
    if (!isNativeAndroid()) return;
    const reconcileAutoState = () => {
      void AndroidAuto.getState()
        .then((st) => {
          setAaConnected(Boolean(st.aaConnected));
          const epoch = typeof st.toggleEpoch === 'number' ? st.toggleEpoch : -1;
          if (lastKnownAutoEpochRef.current < 0) {
            lastKnownAutoEpochRef.current = Math.max(0, epoch);
            return;
          }
          if (epoch > lastKnownAutoEpochRef.current) {
            lastKnownAutoEpochRef.current = epoch;
            if (typeof st.shuffle === 'boolean') {
              const nextShuf = st.shuffle;
              setShuffle(nextShuf);
              if (nextShuf) {
                setShuffleOrder(buildShuffleOrder(queue.length, currentQueueIndex));
              }
            }
            if (st.repeatMode === 'off' || st.repeatMode === 'all' || st.repeatMode === 'one') {
              setRepeatMode(st.repeatMode);
            }
            if (st.songId && typeof st.isFav === 'boolean') {
              const target = songById(st.songId) ?? currentRef.current;
              if (target && target.id === st.songId) {
                const k = songKey(target);
                const nextFav = st.isFav;
                setLists((prev) => {
                  const has = prev.favorites.includes(k);
                  if (has === nextFav) return prev;
                  return {
                    ...prev,
                    favorites: nextFav ? [...prev.favorites, k] : prev.favorites.filter((x) => x !== k),
                  };
                });
              }
            }
          }
        })
        .catch(() => {});
    };
    reconcileAutoState();
    const onVis = () => {
      if (document.visibilityState === 'visible') reconcileAutoState();
    };
    document.addEventListener('visibilitychange', onVis);
    const subPromise = AndroidAuto.addListener('aaConnectionChanged', (ev) => {
      const conn = Boolean(ev.connected);
      if (conn) {
        disconnectStoppedRef.current = false;
      } else if (!settingsRef.current.capAlways) {
        disconnectStoppedRef.current = true;
        autoCapKeyRef.current = '';
        pendingStartArgsRef.current = null;
        void ScreenCapture.stopCapture().catch(() => {});
        setCapRunning(false);
      }
      setAaConnected(conn);
    });
    return () => {
      document.removeEventListener('visibilitychange', onVis);
      void subPromise.then((h) => h.remove());
    };
  }, [queue.length, currentQueueIndex, songById]);

  // Sync current playback metadata, synced lyric line, and state to native MusicService / Android Auto
  useEffect(() => {
    if (!isNativeAndroid()) return;
    const cur = current;
    const fav = cur ? lists.favorites.includes(songKey(cur)) : false;
    const lrcSig = `${cur?.id ?? ''}|${rawLyricsText.length}|${rawLyricsText.slice(0, 32)}`;
    const includeLrc = lrcSig !== lastSentLrcSigRef.current;
    if (includeLrc) {
      lastSentLrcSigRef.current = lrcSig;
    }
    void AndroidAuto.syncPlayback({
      songId: cur?.id ?? '',
      title: cur ? getTitle(cur) : 'Amusic',
      artist: cur ? getArtist(cur) : '',
      album: cur ? getAlbum(cur) : '',
      coverUri: cur?.nativeUri ?? '',
      artworkUrl: cur?.artworkUrl ?? '',
      durationMs: durationMs || cur?.durationMs || 0,
      positionMs,
      isPlaying,
      isFav: fav,
      shuffle,
      repeatMode,
      lockLyrics: settings.lockLyrics,
      lyricLine: activeLyricLine,
      lrcText: includeLrc ? rawLyricsText : '',
      lyricOffsetMs,
      notifPinyin: settings.notifPinyin,
      notifExtra: settings.notifExtra,
      aaHudMode: settings.aaHudMode ?? 'off',
      trafficMode: settings.trafficMode ?? 'off',
      aaFullLimitCover: Boolean(settings.aaFullLimitCover),
      adasEnabled: Boolean(settings.adasEnabled),
      capEnabled: settings.aaHudMode === 'screen_capture' && settings.capEnabled,
      capAlways: settings.aaHudMode === 'screen_capture' && settings.capAlways,
      capPrivate: settings.capPrivate,
      capPkg: settings.capPkg,
      capBand: settings.capBand,
      capX: settings.capX,
      capY: settings.capY,
      capS: settings.capS,
      capRx: settings.capRx,
      capRy: settings.capRy,
      capRw: settings.capRw,
      capBandPos: settings.capBandPos ?? 50,
    }).catch(() => {});
  }, [
    current,
    isPlaying,
    durationMs,
    Math.floor(positionMs / 500),
    activeLyricLine,
    rawLyricsText,
    lyricOffsetMs,
    lists.favorites,
    shuffle,
    repeatMode,
    aaConnected,
    settings.aaHudMode,
    settings.trafficMode,
    settings.aaFullLimitCover,
    settings.adasEnabled,
    settings.lockLyrics,
    settings.notifPinyin,
    settings.notifExtra,
    settings.capEnabled,
    settings.capAlways,
    settings.capPrivate,
    settings.capPkg,
    settings.capBand,
    settings.capX,
    settings.capY,
    settings.capS,
    settings.capRx,
    settings.capRy,
    settings.capRw,
    settings.capBandPos,
    getTitle,
    getArtist,
    getAlbum,
  ]);

  // Sync browseable song library / favorites / playlists / folders / streams to MusicService for Android Auto browse tree
  useEffect(() => {
    if (!isNativeAndroid()) return;
    let cancelled = false;
    void (async () => {
      const lyricsMap = await dbStore.getAllLyricsMap().catch(() => ({} as Record<string, string>));
      if (cancelled) return;
      const tracksPayload = songs.slice(0, 1500).map((s) => {
        const rawLrc = lyricsMap[s.id];
        const enrichedLrc = rawLrc && rawLrc.includes('[') ? ensurePinyinInLyrics(rawLrc) : '';
        const timedLrc = enrichedLrc ? enrichedLrc.slice(0, 16384) : '';
        const slashIdx = s.path ? s.path.lastIndexOf('/') : -1;
        const folder = slashIdx > 0 ? s.path.slice(0, slashIdx) : s.path ? '/' : '';
        return {
          id: s.id,
          title: getTitle(s),
          artist: getArtist(s),
          album: getAlbum(s),
          folder,
          durationMs: s.durationMs || 0,
          uri: s.nativeUri || s.streamUrl || '',
          artworkUrl: s.artworkUrl || '',
          source: s.source || 'local',
          externalId: s.externalId || '',
          lrc: timedLrc,
        };
      });
      const streamsPayload = streams.map((s) => ({
        id: s.id,
        title: getTitle(s),
        artist: 'Radio',
        album: 'Radio',
        folder: '',
        durationMs: 0,
        uri: s.streamUrl || '',
        artworkUrl: s.artworkUrl || '',
        source: 'radio',
        externalId: '',
        lrc: '',
      }));
      const keyToId = new Map([...allSongs, ...streams].map((s) => [songKey(s), s.id]));
      const favIds = lists.favorites.map((k) => keyToId.get(k) || k);
      const playlistsIds: Record<string, string[]> = {};
      for (const [plName, keys] of Object.entries(lists.playlists)) {
        playlistsIds[plName] = keys.map((k) => keyToId.get(k) || k);
      }
      await AndroidAuto.syncLibrary({
        tracks: tracksPayload,
        favorites: favIds,
        playlists: playlistsIds,
        streams: streamsPayload,
        queueIds: queue.map((s) => s.id),
        onlineHistory: prefsStore.getOnlineHistory(),
      }).catch(() => {});
    })();
    return () => {
      cancelled = true;
    };
  }, [songs, allSongs, streams, lists.favorites, lists.playlists, editsVersion, lyricsVersion, getTitle, getArtist, getAlbum]);

  // Keep Android Auto queue node synced cleanly without re-sending library metadata
  useEffect(() => {
    if (!isNativeAndroid()) return;
    void AndroidAuto.syncQueue({ queueIds: queue.map((s) => s.id) }).catch(() => {});
  }, [queue]);

  // Keep latest handler ref so Android Auto commands are never missed during listener re-subscription
  aaActionHandlerRef.current = (ev) => {
    if (ev.action === 'play') {
      if (usingNativeFallbackRef.current && isNativeAndroid()) void LocalMusic.nativeResume().catch(() => {});
      else void engineRef.current?.play();
    } else if (ev.action === 'pause') {
      if (usingNativeFallbackRef.current && isNativeAndroid()) void LocalMusic.nativePause().catch(() => {});
      else engineRef.current?.pause();
    } else if (ev.action === 'togglePlay') {
      togglePlay();
    } else if (ev.action === 'next') {
      playNextTrack();
    } else if (ev.action === 'prev') {
      playPrevTrack();
    } else if (ev.action === 'seek' && typeof ev.seekPosMs === 'number' && ev.seekPosMs >= 0) {
      seekTo(ev.seekPosMs);
    } else if (ev.action === 'fav') {
      const target = (ev.songId ? songById(ev.songId) : undefined) ?? currentRef.current;
      if (!target) return;
      const k = songKey(target);
      setLists((prev) => {
        const has = prev.favorites.includes(k);
        const nextOn = typeof ev.isFav === 'boolean' ? ev.isFav : !has;
        if (nextOn === has) return prev;
        return { ...prev, favorites: nextOn ? [...prev.favorites, k] : prev.favorites.filter((x) => x !== k) };
      });
    } else if (ev.action === 'shuffle') {
      if (typeof ev.shuffle === 'boolean') {
        const nextShuf = ev.shuffle;
        setShuffle(nextShuf);
        if (nextShuf) {
          setShuffleOrder(buildShuffleOrder(queue.length, currentQueueIndex));
        }
      } else {
        toggleShuffle();
      }
    } else if (ev.action === 'repeat') {
      if (ev.repeatMode === 'off' || ev.repeatMode === 'all' || ev.repeatMode === 'one') {
        setRepeatMode(ev.repeatMode);
      } else {
        cycleRepeat();
      }
    } else if (ev.action === 'speedFullCover') {
      const nextVal =
        typeof ev.aaFullLimitCover === 'boolean'
          ? ev.aaFullLimitCover
          : !settingsRef.current.aaFullLimitCover;
      updateSettings({ aaFullLimitCover: nextVal });
    } else if (ev.action === 'disconnectExit') {
      disconnectStoppedRef.current = true;
      usingNativeFallbackRef.current = false;
      nativeFallbackUriRef.current = '';
      if (isNativeAndroid()) {
        void LocalMusic.nativeStop().catch(() => {});
        void ScreenCapture.stopCapture().catch(() => {});
      }
      engineRef.current?.pause();
      setIsPlaying(false);
      setAaConnected(false);
      setCapRunning(false);
      autoCapKeyRef.current = '';
      setCapDiag('Đã ngắt kết nối Android Auto — đã dừng nhạc và tắt app tốc độ');
    } else if (ev.action === 'playMediaId' && ev.mediaId) {
      if (
        ev.track &&
        ev.track.externalId &&
        (ev.track.source === 'ytmusic' || ev.track.source === 'zingmp3' || ev.track.source === 'nhaccuatui')
      ) {
        const ctxList =
          ev.contextTracks && ev.contextTracks.length > 0 ? ev.contextTracks : [ev.track];
        void playOnlineTrackRef.current(ev.track, ctxList);
        return;
      }
      const cleanId = ev.mediaId.startsWith('song:') ? ev.mediaId.slice(5) : ev.mediaId;
      const ctx = ev.contextId || '';
      const matchSong = (s: Song) => s.id === cleanId || s.nativeUri === cleanId || s.path === cleanId;

      if (ctx) {
        let ctxList: Song[] | null = null;
        if (ctx === 'node:fav') {
          const favSet = new Set(lists.favorites);
          ctxList = [...songs, ...streams].filter((s) => favSet.has(songKey(s)) || favSet.has(s.id));
        } else if (ctx.startsWith('pl:')) {
          const plKeys = new Set(lists.playlists[ctx.slice(3)] || []);
          ctxList = [...songs, ...streams].filter((s) => plKeys.has(songKey(s)) || plKeys.has(s.id));
        } else if (ctx.startsWith('alb:')) {
          const albName = ctx.slice(4);
          ctxList = songs.filter((s) => getAlbum(s) === albName);
        } else if (ctx.startsWith('art:')) {
          const artName = ctx.slice(4);
          ctxList = songs.filter((s) => getArtist(s) === artName);
        } else if (ctx.startsWith('dir:')) {
          const dirPath = ctx.slice(4);
          ctxList = songs.filter((s) => {
            const slashIdx = s.path ? s.path.lastIndexOf('/') : -1;
            const folder = slashIdx > 0 ? s.path.slice(0, slashIdx) : s.path ? '/' : '';
            return folder === dirPath;
          });
        } else if (ctx === 'node:radio') {
          ctxList = streams;
        } else if (ctx === 'node:all') {
          ctxList = songs;
        } else if (ctx === 'node:queue') {
          const idxQ = queue.findIndex(matchSong);
          if (idxQ >= 0) {
            void startTrackAt(queue, idxQ, 0, true);
            return;
          }
        }
        if (ctxList && ctxList.length > 0) {
          const idxInCtx = ctxList.findIndex(matchSong);
          if (idxInCtx >= 0) {
            playList(ctxList, idxInCtx);
            return;
          }
        }
      }

      const idxInQueue = queue.findIndex(matchSong);
      if (idxInQueue >= 0) {
        void startTrackAt(queue, idxInQueue, 0, true);
      } else {
        const idxInLib = songs.findIndex(matchSong);
        if (idxInLib >= 0) {
          playList(songs, idxInLib);
        } else {
          const hit = allSongs.find(matchSong) || streams.find(matchSong);
          if (hit) {
            playList([hit, ...songs.filter((x) => x.id !== hit.id)], 0);
          }
        }
      }
    }
  };

  // Receive transport controls from Android Auto / Lockscreen Notification (single stable subscription)
  useEffect(() => {
    if (!isNativeAndroid()) return;
    const subPromise = AndroidAuto.addListener('aaAction', (ev) => {
      if (ev.action === 'fav' || ev.action === 'shuffle' || ev.action === 'repeat') {
        if (lastKnownAutoEpochRef.current >= 0) {
          lastKnownAutoEpochRef.current += 1;
        }
      }
      aaActionHandlerRef.current?.(ev);
    });
    return () => {
      void subPromise.then((h) => h.remove());
    };
  }, []);

  // ONLY auto-launch speed app & capture silently when Cách 2 (screen_capture) is selected and connected to Android Auto
  useEffect(() => {
    if (!isNativeAndroid()) return;
    const screenCaptureMode = settings.aaHudMode === 'screen_capture';
    const effectiveCapEnabled = screenCaptureMode && settings.capEnabled;
    const effectiveCapAlways = screenCaptureMode && settings.capAlways;
    const shouldRun =
      !disconnectStoppedRef.current && Boolean(effectiveCapAlways || (effectiveCapEnabled && aaConnected));
    if (shouldRun) {
      const key = `${settings.capPkg || 'screen'}|${effectiveCapAlways ? 1 : 0}|${settings.capPrivate ? 1 : 0}|${aaConnected ? 1 : 0}`;
      if (autoCapKeyRef.current !== key) {
        autoCapKeyRef.current = key;
        void startNativeCapture(aaConnected, false);
      }
      return;
    }
    autoCapKeyRef.current = '';
    pendingStartArgsRef.current = null;
    if (!capRunning) return;
    void ScreenCapture.stopCapture().catch(() => {});
    setCapRunning(false);
    setCapDiag(
      !screenCaptureMode
        ? 'Chụp hình HUD: đang tắt (đang dùng chế độ khác)'
        : !effectiveCapEnabled && !effectiveCapAlways
          ? 'Chụp hình HUD: đã tắt'
          : 'Chụp hình HUD: chờ kết nối Android Auto'
    );
  }, [
    settings.aaHudMode,
    settings.capEnabled,
    settings.capAlways,
    settings.capPrivate,
    settings.capPkg,
    aaConnected,
    capRunning,
    startNativeCapture,
  ]);

  const triggerMockCapture = useCallback(
    (customImageUrl?: string) => {
      if (isNativeAndroid() && !customImageUrl) {
        void (async () => {
          try {
            const res = await ScreenCapture.captureOnce(buildCaptureConfig(settingsRef.current));
            if (res.ok) {
              if (res.rawDataUrl) setCapPreviewUrl(res.rawDataUrl);
              if (res.squareDataUrl) setCapArtUrl(res.squareDataUrl);
              if (res.bandDataUrl) setCapBandUrl(res.bandDataUrl);
              if (res.status) setCapDiag(res.status);
              return;
            }
            if (capRunning && res.message) {
              setCapDiag(res.message);
              return;
            }
          } catch {
            // fall through to startNativeCapture
          }
          await startNativeCapture();
        })();
        return;
      }

      const canvas = document.createElement('canvas');
      canvas.width = 540;
      canvas.height = 960;
      const ctx = canvas.getContext('2d')!;

      if (customImageUrl) {
        const img = new Image();
        img.onload = () => {
          ctx.drawImage(img, 0, 0, 540, 960);
          renderPreviewCrop(canvas, true);
          setCapDiag('Chụp màn hình: đang xem trước từ ảnh đã chọn');
        };
        img.src = customImageUrl;
        return;
      }

      // Draw a simulated navigation HUD screen matching Wyn band layout for visual crop preview
      const g = ctx.createLinearGradient(0, 0, 0, 960);
      g.addColorStop(0, '#0F172A');
      g.addColorStop(1, '#1E293B');
      ctx.fillStyle = g;
      ctx.fillRect(0, 0, 540, 960);

      // Simulated road & HUD band around 23%-45%
      ctx.strokeStyle = 'rgba(148,163,184,0.22)';
      ctx.lineWidth = 3;
      for (let y = 120; y < 900; y += 90) {
        ctx.beginPath();
        ctx.moveTo(0, y);
        ctx.lineTo(540, y + 60);
        ctx.stroke();
      }
      ctx.fillStyle = '#0B1220';
      ctx.fillRect(110, 210, 390, 210);
      ctx.strokeStyle = '#FF7A18';
      ctx.lineWidth = 3;
      ctx.strokeRect(110, 210, 390, 210);

      ctx.fillStyle = '#FFFFFF';
      ctx.font = 'bold 58px sans-serif';
      ctx.fillText('60 km/h', 145, 300);
      ctx.fillStyle = '#38BDF8';
      ctx.font = 'bold 28px sans-serif';
      ctx.fillText('Giới hạn 60 • 250m Rẽ phải', 145, 365);

      ctx.fillStyle = '#94A3B8';
      ctx.font = '20px sans-serif';
      ctx.fillText(settingsRef.current.capPkg || 'Xem trước khung cắt HUD (Web)', 145, 402);

      renderPreviewCrop(canvas, true);
      setCapDiag('Chụp màn hình: đang xem trước khung cắt (ảnh mẫu minh hoạ)');
    },
    [capRunning, buildCaptureConfig, startNativeCapture, renderPreviewCrop]
  );

  // Immediately clear stale preview/art and sync native config whenever speed app package changes
  useEffect(() => {
    if (prevCapPkgRef.current === null) {
      prevCapPkgRef.current = settings.capPkg;
      return;
    }
    if (prevCapPkgRef.current === settings.capPkg) return;
    prevCapPkgRef.current = settings.capPkg;
    setCapPreviewUrl(null);
    setCapArtUrl(null);
    setCapBandUrl(null);
    setCapPixelInfo('');
    if (!isNativeAndroid()) return;
    void AndroidAuto.updateWynArt({ squareDataUrl: '', bandDataUrl: '' }).catch(() => {});
    if (!capRunning) {
      void ScreenCapture.updateConfig(buildCaptureConfig(settingsRef.current)).catch(() => {});
    }
  }, [settings.capPkg, capRunning, buildCaptureConfig]);

  // Push updated crop bounds (debounced) to native service ONLY when sliders change
  useEffect(() => {
    if (!isNativeAndroid() || !capRunning) return;
    if (updateConfigTimerRef.current !== null) {
      window.clearTimeout(updateConfigTimerRef.current);
    }
    updateConfigTimerRef.current = window.setTimeout(() => {
      updateConfigTimerRef.current = null;
      void ScreenCapture.updateConfig(buildCaptureConfig(settingsRef.current)).catch(() => {});
    }, 90);
    return () => {
      if (updateConfigTimerRef.current !== null) {
        window.clearTimeout(updateConfigTimerRef.current);
        updateConfigTimerRef.current = null;
      }
    };
  }, [settings.capBand, settings.capRx, settings.capRy, settings.capRw, settings.capBandPos, settings.capX, settings.capY, settings.capS, capRunning, buildCaptureConfig]);

  // Re-compute local crop preview cleanly on slider drag
  useEffect(() => {
    if (!capPreviewUrl) return;
    let cancelled = false;
    const rafId = window.requestAnimationFrame(() => {
      if (cancelled) return;
      const img = new Image();
      img.onload = () => {
        if (cancelled) return;
        const c = document.createElement('canvas');
        c.width = img.width;
        c.height = img.height;
        c.getContext('2d')?.drawImage(img, 0, 0);
        renderPreviewCrop(c, false);
      };
      img.src = capPreviewUrl;
    });
    return () => {
      cancelled = true;
      window.cancelAnimationFrame(rafId);
    };
  }, [settings.capBand, settings.capRx, settings.capRy, settings.capRw, settings.capBandPos, settings.capX, settings.capY, settings.capS, renderPreviewCrop]);

  const stopCapture = useCallback(() => {
    disconnectStoppedRef.current = true;
    autoCapKeyRef.current = '';
    pendingStartArgsRef.current = null;
    if (isNativeAndroid()) {
      void ScreenCapture.stopCapture();
      void AndroidAuto.updateWynArt({ squareDataUrl: '', bandDataUrl: '' });
    }
    setCapRunning(false);
    setCapPreviewUrl(null);
    setCapArtUrl(null);
    setCapBandUrl(null);
    setCapPixelInfo('');
    setCapDiag('Chụp màn hình: đã dừng');
  }, []);

  // Online track streaming & download
  const onlineTrackToSong = useCallback(
    async (track: OnlineTrack): Promise<{ song: Song; resolvedUrl: string; userAgent?: string }> => {
      const resolved = await resolveOnlineTrack(track, settings.dlQuality);
      if (resolved.lyricsText?.trim()) {
        await dbStore.saveLyricsText(track.id, resolved.lyricsText.trim());
      }
      const playableUrl = await buildPlayableStreamUrl(resolved.streamUrl, resolved.userAgent);
      const song: Song = {
        id: track.id,
        title: track.title,
        artist: track.artist,
        album: track.album || track.source,
        durationMs: track.durationMs,
        streaming: true,
        source: track.source,
        externalId: track.externalId,
        artworkUrl: track.artworkUrl,
        path: '',
        streamUrl: resolved.streamUrl,
      };
      return { song, resolvedUrl: playableUrl, userAgent: resolved.userAgent };
    },
    [settings.dlQuality]
  );

  const onlineDtoToLazySong = useCallback(
    (t: OnlineTrack): Song => ({
      id: t.id,
      title: t.title,
      artist: t.artist,
      album: t.album || t.source,
      durationMs: t.durationMs,
      streaming: true,
      source: t.source,
      externalId: t.externalId,
      artworkUrl: t.artworkUrl,
      path: '',
      streamUrl: '',
    }),
    []
  );

  const playOnlineTrack = useCallback(
    async (track: OnlineTrack, suggestions: OnlineTrack[] = []) => {
      const reqId = ++playSeqRef.current;
      setPlaybackError('');
      setScreen(0);
      onlineRetryRef.current = { id: track.id, stage: 0 };
      localRetryIdRef.current = '';
      engineRef.current?.setLocalDirectFallback(false);

      const extraSongs: Song[] = [];
      const seenIds = new Set<string>([track.id]);
      for (const s of suggestions) {
        if (!seenIds.has(s.id) && extraSongs.length < 12) {
          seenIds.add(s.id);
          extraSongs.push(onlineDtoToLazySong(s));
        }
      }

      try {
        const { song, resolvedUrl } = await onlineTrackToSong(track);
        if (reqId !== playSeqRef.current) return;
        const playableSong: Song = { ...song, streamUrl: resolvedUrl };
        const initialQueue = [playableSong, ...extraSongs];
        setQueue(initialQueue);
        setShuffleOrder(buildShuffleOrder(initialQueue.length, 0));
        setCurrentQueueIndex(0);
        setPositionMs(0);
        setDurationMs(playableSong.durationMs || 0);
        await engineRef.current?.loadSource(resolvedUrl, true, 0, true, true);
        if (reqId !== playSeqRef.current) return;
        await refreshLyricsForCurrent(playableSong);

        if (extraSongs.length < 3) {
          const relatedQuery = (track.artist || track.title || '').trim();
          if (relatedQuery) {
            void searchOnlineTracks('all', relatedQuery)
              .then((hits) => {
                const more = hits
                  .filter((h) => !seenIds.has(h.id))
                  .slice(0, 10)
                  .map(onlineDtoToLazySong);
                if (more.length === 0) return;
                setQueue((prev) => {
                  const prevIds = new Set(prev.map((x) => x.id));
                  const append = more.filter((m) => !prevIds.has(m.id));
                  if (append.length === 0) return prev;
                  const next = [...prev, ...append];
                  setShuffleOrder((ord) => [
                    ...ord,
                    ...Array.from({ length: append.length }, (_, k) => prev.length + k),
                  ]);
                  return next;
                });
              })
              .catch(() => {});
          }
        }
      } catch (err) {
        const fallbackSong = onlineDtoToLazySong(track);
        const fallbackQueue = [fallbackSong, ...extraSongs];
        setQueue(fallbackQueue);
        setCurrentQueueIndex(0);
        setShuffleOrder(buildShuffleOrder(fallbackQueue.length, 0));
        setPlaybackError(
          err instanceof Error
            ? err.message
            : 'Không phát được bài hát online này. Hãy thử chuyển nguồn hoặc bài khác.'
        );
      }
    },
    [onlineTrackToSong, onlineDtoToLazySong, refreshLyricsForCurrent, setScreen]
  );
  playOnlineTrackRef.current = playOnlineTrack;

  const enqueueOnlineTrack = useCallback(
    async (track: OnlineTrack) => {
      const { song, resolvedUrl } = await onlineTrackToSong(track);
      addToQueue({ ...song, streamUrl: resolvedUrl });
    },
    [onlineTrackToSong, addToQueue]
  );

  const downloadOnlineTrack = useCallback(
    async (track: OnlineTrack): Promise<string | null> => {
      if (downloadingIds[track.id]) return null;
      setDownloadingIds((prev) => ({ ...prev, [track.id]: true }));
      try {
        const quality = settings.dlQuality || '320';
        const resolved = await resolveOnlineTrack(track, quality);
        const loc = await Net.localizeZhTrackMeta(track.title, track.artist);
        const tagTitle = loc.tagTitle || toTitleCaseWords(track.title);
        const tagArtist = loc.tagArtist || toTitleCaseWords(track.artist);
        const fileTitle = toTitleCaseWords(loc.fileTitle || track.title);
        const fileArtist = toTitleCaseWords(loc.fileArtist || track.artist);
        const fileBaseName = sanitizeAudioFileBase(
          fileArtist ? `${fileTitle} - ${fileArtist}` : fileTitle
        );

        if (isNativeAndroid()) {
          const dl = await downloadOnlineNative(
            track,
            resolved,
            quality,
            tagTitle,
            tagArtist,
            fileBaseName
          );
          const id = stablePathId(dl.path || dl.uri);
          const newSong: Song = {
            id,
            title: tagTitle,
            artist: tagArtist,
            album: track.album || 'Amusic Online',
            durationMs: track.durationMs,
            source: 'local',
            artworkUrl: track.artworkUrl,
            path: dl.path || `/Music/${dl.name}`,
            nativeUri: dl.uri,
            hasNativeCover: Boolean(dl.hasCover),
            mtime: Date.now(),
          };
          if (dl.lrcText?.trim()) {
            await dbStore.saveLyricsText(id, dl.lrcText.trim());
          }
          if (track.artworkUrl) {
            const covBytes = await Net.fetchImageBytes(track.artworkUrl);
            if (covBytes) {
              await dbStore.saveCoverBlob(id, new Blob([covBytes as BlobPart], { type: 'image/jpeg' }));
            }
          }
          await dbStore.saveSong(newSong);
          const { uniqueSongs } = dedupeSongList(await dbStore.getAllSongs());
          setAllSongs(uniqueSongs);
          await loadAllCovers(uniqueSongs);
          setDownloadedIds((prev) => ({ ...prev, [track.id]: true }));
          setLibraryMsg(`Đã tải "${tagTitle}" vào thư mục Music (${dl.name})`);
          return dl.name;
        } else {
          const { blob, filename } = await downloadOnlineWebBlob(track, resolved, fileBaseName);
          let finalBlob = blob;
          let coverBlob: Blob | null = null;
          let covBytes: Uint8Array | null = null;
          if (track.artworkUrl) {
            covBytes = await Net.fetchImageBytes(track.artworkUrl);
            if (covBytes) {
              coverBlob = new Blob([covBytes as BlobPart], { type: 'image/jpeg' });
            }
          }
          if (filename.toLowerCase().endsWith('.mp3')) {
            finalBlob = await writeId3ToMp3Blob(blob, {
              title: tagTitle,
              artist: tagArtist,
              album: track.album || 'Amusic Online',
              lyrics: resolved.lyricsText || '',
              cover: covBytes,
            });
          }
          const id = `DL:${track.source}_${track.externalId}`;
          const newSong: Song = {
            id,
            title: tagTitle,
            artist: tagArtist,
            album: track.album || 'Amusic Online',
            durationMs: track.durationMs,
            path: `/Music/${filename}`,
            hasLocalBlob: true,
            mtime: Date.now(),
          };
          await dbStore.saveSong(newSong);
          await dbStore.saveAudioBlob(id, finalBlob);
          if (coverBlob) await dbStore.saveCoverBlob(id, coverBlob);
          if (resolved.lyricsText?.trim()) {
            await dbStore.saveLyricsText(id, resolved.lyricsText.trim());
          }
          const { uniqueSongs } = dedupeSongList(await dbStore.getAllSongs());
          setAllSongs(uniqueSongs);
          await loadAllCovers(uniqueSongs);

          const url = URL.createObjectURL(finalBlob);
          const a = document.createElement('a');
          a.href = url;
          a.download = filename;
          a.click();
          setTimeout(() => URL.revokeObjectURL(url), 4000);

          setDownloadedIds((prev) => ({ ...prev, [track.id]: true }));
          setLibraryMsg(`Đã tải "${tagTitle}" về máy và thêm vào thư viện`);
          return filename;
        }
      } finally {
        setDownloadingIds((prev) => ({ ...prev, [track.id]: false }));
      }
    },
    [downloadingIds, loadAllCovers, settings.dlQuality]
  );

  const value: MusicContextValue = {
    screen,
    setScreen,
    librarySub,
    setLibrarySub,
    libraryFilter,
    setLibraryFilter,
    topChromeCollapsed,
    handleListScroll,
    resetTopChrome,
    registerOverlayBackHandler,
    scanVisible,
    setScanVisible,
    lockLyricsOpen,
    setLockLyricsOpen,
    editingSong,
    setEditingSong,
    pickForPlaylist,
    setPickForPlaylist,
    confirmDeleteSong,
    setConfirmDeleteSong,
    creatingPlaylist,
    setCreatingPlaylist,

    songs,
    allSongs,
    streams,
    libraryMsg,
    importFiles,
    pickNativeFolder,
    refreshLibrary,
    getTitle,
    getArtist,
    getAlbum,
    songById,
    coverUrls,
    artVersion,
    editsVersion,
    dominantTint,

    current,
    isPlaying,
    positionMs,
    durationMs,
    playbackError,
    clearPlaybackError,
    seeking,
    setSeeking,
    setPreviewPositionMs: setPositionMs,
    shuffle,
    repeatMode,
    queue,
    queueOrder,
    currentQueueIndex,
    playList,
    playShuffled,
    togglePlay,
    playNextTrack,
    playPrevTrack,
    seekTo,
    getLivePositionMs,
    toggleShuffle,
    cycleRepeat,
    playNextInQueue,
    addToQueue,
    removeFromQueue,
    moveInQueue,
    jumpToQueue,
    clearQueue,
    quitApp,

    lyricLines,
    plainLyrics,
    lyricOffsetMs,
    lyricSaveMsg,
    adjustLyricOffset,
    resetLyricOffset,
    bakeLyricOffset,
    loadSongLyricsText,

    lists,
    isFav,
    toggleFav,
    favSongs,
    createPlaylist,
    addToPlaylist,
    removeFromPlaylist,
    deletePlaylist,
    songsOfPlaylist,
    hideSong,
    unhideAll,
    addFolder,
    removeFolder,
    deleteFolderFromLibrary,
    deleteSongFromDevice,

    applyTags,
    downloadTaggedFile,
    scanStates,
    proposals,
    scanning,
    suggesting,
    applyingScan,
    scanProgress,
    scanTotal,
    scanMessage,
    startScan,
    suggestAll,
    stopScan,
    applyProposal,
    applyAllProposals,
    dismissProposal,

    eqInfo,
    eqState,
    setEqEnabled,
    setEqBand,
    useEqPreset,
    resetEqBands,
    setBassStrength,
    setPreamp,
    setVirtualizer,
    setLoudness,
    setLimiter,

    downloadingIds,
    downloadedIds,
    playOnlineTrack,
    enqueueOnlineTrack,
    downloadOnlineTrack,

    settings,
    updateSettings,
    aaConnected,
    capPreviewUrl,
    capArtUrl,
    capBandUrl,
    capDiag,
    capRunning,
    capPixelInfo,
    installedApps,
    loadInstalledApps,
    checkNativeRoot,
    startNativeCapture,
    startProjectionCapture,
    triggerMockCapture,
    stopCapture,
    telemetryStatus,
    requestTrafficAccess,
    pairA500s,
    refreshTelemetryStatus,
  };

  return <MusicContext.Provider value={value}>{children}</MusicContext.Provider>;
};

export function useMusic(): MusicContextValue {
  const ctx = useContext(MusicContext);
  if (!ctx) throw new Error('useMusic must be used inside MusicProvider');
  return ctx;
}
