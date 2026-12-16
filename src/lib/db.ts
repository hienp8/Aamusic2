import type { AppSettings, Proposal, RepeatMode, Song, TagEditEntry, TagState } from '../types';

const DB_NAME = 'aa-music-hud-db';
const DB_VERSION = 1;

function openDb(): Promise<IDBDatabase> {
  return new Promise((resolve, reject) => {
    const req = indexedDB.open(DB_NAME, DB_VERSION);
    req.onupgradeneeded = () => {
      const db = req.result;
      if (!db.objectStoreNames.contains('songs')) db.createObjectStore('songs', { keyPath: 'id' });
      if (!db.objectStoreNames.contains('blobs')) db.createObjectStore('blobs');
      if (!db.objectStoreNames.contains('covers')) db.createObjectStore('covers');
      if (!db.objectStoreNames.contains('lyrics')) db.createObjectStore('lyrics');
      if (!db.objectStoreNames.contains('kv')) db.createObjectStore('kv');
    };
    req.onsuccess = () => resolve(req.result);
    req.onerror = () => reject(req.error);
  });
}

async function idbGet<T>(store: string, key: string): Promise<T | undefined> {
  const db = await openDb();
  return new Promise((resolve, reject) => {
    const tx = db.transaction(store, 'readonly');
    const req = tx.objectStore(store).get(key);
    req.onsuccess = () => resolve(req.result as T | undefined);
    req.onerror = () => reject(req.error);
  });
}

async function idbPut(store: string, val: unknown, key?: string): Promise<void> {
  const db = await openDb();
  return new Promise((resolve, reject) => {
    const tx = db.transaction(store, 'readwrite');
    const st = tx.objectStore(store);
    if (key !== undefined) st.put(val, key);
    else st.put(val);
    tx.oncomplete = () => resolve();
    tx.onerror = () => reject(tx.error);
  });
}

async function idbDelete(store: string, key: string): Promise<void> {
  const db = await openDb();
  return new Promise((resolve, reject) => {
    const tx = db.transaction(store, 'readwrite');
    tx.objectStore(store).delete(key);
    tx.oncomplete = () => resolve();
    tx.onerror = () => reject(tx.error);
  });
}

async function idbGetAll<T>(store: string): Promise<T[]> {
  const db = await openDb();
  return new Promise((resolve, reject) => {
    const tx = db.transaction(store, 'readonly');
    const req = tx.objectStore(store).getAll();
    req.onsuccess = () => resolve((req.result as T[]) ?? []);
    req.onerror = () => reject(req.error);
  });
}

export const dbStore = {
  getAllSongs: () => idbGetAll<Song>('songs'),
  saveSong: (s: Song) => idbPut('songs', s),
  saveSongsBatch: async (songs: Song[], lyricsMap?: Record<string, string>): Promise<void> => {
    const db = await openDb();
    return new Promise((resolve, reject) => {
      const storeNames = lyricsMap && Object.keys(lyricsMap).length > 0 ? ['songs', 'lyrics'] : ['songs'];
      const tx = db.transaction(storeNames, 'readwrite');
      const songStore = tx.objectStore('songs');
      for (const s of songs) {
        songStore.put(s);
      }
      if (lyricsMap && storeNames.includes('lyrics')) {
        const lyrStore = tx.objectStore('lyrics');
        for (const [id, text] of Object.entries(lyricsMap)) {
          if (text.trim()) lyrStore.put(text, id);
        }
      }
      tx.oncomplete = () => resolve();
      tx.onerror = () => reject(tx.error);
    });
  },
  deleteSongsBatch: async (ids: string[]): Promise<void> => {
    if (ids.length === 0) return;
    const db = await openDb();
    return new Promise((resolve, reject) => {
      const tx = db.transaction(['songs', 'blobs', 'covers', 'lyrics'], 'readwrite');
      for (const id of ids) {
        tx.objectStore('songs').delete(id);
        tx.objectStore('blobs').delete(id);
        tx.objectStore('covers').delete(id);
        tx.objectStore('lyrics').delete(id);
      }
      tx.oncomplete = () => resolve();
      tx.onerror = () => reject(tx.error);
    });
  },
  getAllCoversMap: async (): Promise<Record<string, Blob>> => {
    const db = await openDb();
    return new Promise((resolve, reject) => {
      const tx = db.transaction('covers', 'readonly');
      const req = tx.objectStore('covers').openCursor();
      const map: Record<string, Blob> = {};
      req.onsuccess = () => {
        const cursor = req.result;
        if (cursor) {
          if (typeof cursor.key === 'string' && cursor.value instanceof Blob) {
            map[cursor.key] = cursor.value;
          }
          cursor.continue();
        } else {
          resolve(map);
        }
      };
      req.onerror = () => reject(req.error);
    });
  },
  getAllLyricsMap: async (): Promise<Record<string, string>> => {
    const db = await openDb();
    return new Promise((resolve, reject) => {
      const tx = db.transaction('lyrics', 'readonly');
      const req = tx.objectStore('lyrics').openCursor();
      const map: Record<string, string> = {};
      req.onsuccess = () => {
        const cursor = req.result;
        if (cursor) {
          if (typeof cursor.key === 'string' && typeof cursor.value === 'string') {
            map[cursor.key] = cursor.value;
          }
          cursor.continue();
        } else {
          resolve(map);
        }
      };
      req.onerror = () => reject(req.error);
    });
  },
  deleteSongRecord: async (id: string) => {
    await Promise.all([
      idbDelete('songs', id),
      idbDelete('blobs', id),
      idbDelete('covers', id),
      idbDelete('lyrics', id),
    ]);
  },
  getAudioBlob: (id: string) => idbGet<Blob>('blobs', id),
  saveAudioBlob: (id: string, blob: Blob) => idbPut('blobs', blob, id),
  getCoverBlob: (id: string) => idbGet<Blob>('covers', id),
  saveCoverBlob: (id: string, blob: Blob) => idbPut('covers', blob, id),
  getLyricsText: (id: string) => idbGet<string>('lyrics', id),
  saveLyricsText: (id: string, text: string) => idbPut('lyrics', text, id),
  getKv: <T>(key: string) => idbGet<T>('kv', key),
  setKv: (key: string, val: unknown) => idbPut('kv', val, key),
};

// localStorage helpers matching SharedPreferences / lists.json / tags.json / queue.json / scan.json
const LS_PREFIX = 'aa_';

function lsGet<T>(key: string, fallback: T): T {
  try {
    const raw = localStorage.getItem(LS_PREFIX + key);
    if (raw === null) return fallback;
    return JSON.parse(raw) as T;
  } catch {
    return fallback;
  }
}

function lsSet(key: string, val: unknown): void {
  try {
    localStorage.setItem(LS_PREFIX + key, JSON.stringify(val));
  } catch {
    // ignore storage quota errors
  }
}

export interface ListsData {
  favorites: string[];
  playlists: Record<string, string[]>;
  hidden: string[];
  folders: string[];
}

export interface EqSettingsData {
  enabled: boolean;
  bands: number[]; // 10 bands in 1/100 dB (-1200..1200)
  bassStrength: number; // 0..1000
  preamp: number; // -1200..1200
  virtStrength: number; // 0..1000
  loudGain: number; // 0..1200
  limiterOn: boolean;
}

export interface PlaybackSaveState {
  queueIds: string[];
  lastId: string;
  lastPosMs: number;
  shuffle: boolean;
  repeatMode: RepeatMode;
}

export const DEFAULT_SETTINGS: AppSettings = {
  aaHudMode: 'off',
  lockLyrics: true,
  notifPinyin: true,
  notifExtra: 'shuffle',
  deepseekKey: '',
  dsAuto: false,
  webSrc: true,
  streams: 'VOV Giao thông HN|https://stream.vovmedia.vn/vovgt-hn\nLofi Chill Radio|https://stream.zeno.fm/0r0xa792kwzuv',
  dlQuality: '320',
  capEnabled: true,
  capAlways: false,
  capPrivate: true,
  capPkg: '',
  capLabel: '',
  capX: 26,
  capY: 14,
  capS: 72,
  capBand: true,
  capRx: 26,
  capRy: 14,
  capRw: 70,
  capBandPos: 50,
  trafficMode: 'off',
  trafficStandaloneArt: true,
  aaFullLimitCover: false,
  adasEnabled: false,
  adasRtspUrl: 'rtsp://192.168.0.1:554/livestream/12',
  adasRule: 'law_max',
  adasDistanceScale: 100,
  adasLaneCenterX: 50,
  adasLaneWidthScale: 100,
  adasVoiceAlert: true,
};

export const prefsStore = {
  getLists: (): ListsData =>
    lsGet<ListsData>('lists', { favorites: [], playlists: {}, hidden: [], folders: [] }),
  saveLists: (d: ListsData) => lsSet('lists', d),

  getEdits: (): Record<string, TagEditEntry> => lsGet('edits', {}),
  saveEdits: (e: Record<string, TagEditEntry>) => lsSet('edits', e),

  getOffsets: (): Record<string, number> => lsGet('lyric_offsets', {}),
  saveOffsets: (o: Record<string, number>) => lsSet('lyric_offsets', o),

  getSettings: (): AppSettings => {
    const raw = lsGet<Partial<AppSettings>>('settings', {});
    const merged: AppSettings = { ...DEFAULT_SETTINGS, ...raw };
    if (!raw.aaHudMode) {
      if (merged.capEnabled && (merged.capPkg || merged.capAlways)) {
        merged.aaHudMode = 'screen_capture';
      } else if ((merged.trafficMode && merged.trafficMode !== 'off') || merged.adasEnabled) {
        merged.aaHudMode = 'share_overlay';
      } else {
        merged.aaHudMode = 'off';
      }
    }
    return merged;
  },
  saveSettings: (s: AppSettings) => lsSet('settings', s),

  getEq: (): EqSettingsData => ({
    enabled: false,
    bands: [0, 0, 0, 0, 0, 0, 0, 0, 0, 0],
    bassStrength: 0,
    preamp: 0,
    virtStrength: 0,
    loudGain: 0,
    limiterOn: true,
    ...lsGet<Partial<EqSettingsData>>('eq', {}),
  }),
  saveEq: (eq: EqSettingsData) => lsSet('eq', eq),

  getPlayback: (): PlaybackSaveState => ({
    queueIds: [],
    lastId: '',
    lastPosMs: 0,
    shuffle: false,
    repeatMode: 'off',
    ...lsGet<Partial<PlaybackSaveState>>('playback', {}),
  }),
  savePlayback: (p: PlaybackSaveState) => lsSet('playback', p),

  getScan: (): { states: TagState[]; proposals: Proposal[] } =>
    lsGet('scan', { states: [], proposals: [] }),
  saveScan: (states: TagState[], proposals: Proposal[]) => lsSet('scan', { states, proposals }),

  getOnlineHistory: (): string[] => lsGet<string[]>('online_history', []),
  saveOnlineHistory: (items: string[]) => lsSet('online_history', items.slice(0, 12)),
};
