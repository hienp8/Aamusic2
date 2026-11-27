package com.hud.amusic;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

public final class AutoBridge {
    private static final String PREFS_NAME = "amusic_auto_bridge";
    private static final String KEY_LIB_JSON = "lib_json";
    private static final String KEY_STATE_JSON = "state_json";

    public static class TrackEntry {
        public String id = "";
        public String title = "";
        public String artist = "";
        public String album = "";
        public long durationMs = 0L;
        public String uri = "";
        public String artworkUrl = "";
        public String source = "local";
        public String externalId = "";
        public String lrc = "";
    }

    public static class StateSnapshot {
        public String songId = "";
        public String title = "";
        public String artist = "";
        public String album = "";
        public String coverUri = "";
        public String artworkUrl = "";
        public long durationMs = 0L;
        public long positionMs = 0L;
        public long updatedAtMs = 0L;
        public boolean isPlaying = false;
        public boolean isFav = false;
        public boolean shuffle = false;
        public String repeatMode = "off";
        public boolean lockLyrics = true;
        public String lyricLine = "";
        public String lrcText = "";
        public int lyricOffsetMs = 0;
        public boolean notifPinyin = false;
        public String notifExtra = "shuffle";
        public boolean capEnabled = true;
        public boolean capAlways = false;
        public boolean capPrivate = true;
        public String capPkg = "";
        public boolean capBand = true;
        public boolean capCoolwalk = true;
        public double capX = 26;
        public double capY = 14;
        public double capS = 72;
        public double capRx = 26;
        public double capRy = 23;
        public double capRw = 70;
        public boolean fromFallback = false;
    }

    public interface Listener {
        void onConnectionChanged(boolean connected, String reason);
        void onActionFromAuto(String action, String mediaId, long seekPosMs);
        void onPlaybackSnapshotUpdated();
        void onLibraryUpdated();
        void onWynArtUpdated();
        void onExitRequested();
    }

    private static final AutoBridge INSTANCE = new AutoBridge();

    public static AutoBridge get() {
        return INSTANCE;
    }

    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private volatile Context appContext = null;
    private volatile boolean initializedFromDisk = false;
    private volatile boolean jsReady = false;
    private volatile boolean appInForeground = false;
    private volatile long jsSyncSeq = 0L;
    private volatile boolean aaConnected = false;
    private volatile boolean carConnActive = false;
    private volatile boolean carBrowserActive = false;
    private volatile long carBrowserAtMs = 0L;
    private volatile String aaReason = "disconnected";

    private final Object stateLock = new Object();
    private StateSnapshot state = new StateSnapshot();

    private final Object libraryLock = new Object();
    private List<TrackEntry> tracks = new ArrayList<>();
    private List<String> favoriteIds = new ArrayList<>();
    private Map<String, List<String>> playlists = new HashMap<>();
    private Map<String, String> trackLyrics = new HashMap<>();

    private final Object artLock = new Object();
    private byte[] wynSquareJpeg = null;
    private byte[] wynBandJpeg = null;
    private volatile boolean captureActive = false;

    private AutoBridge() {
    }

    public synchronized void init(Context ctx) {
        if (ctx != null && appContext == null) {
            appContext = ctx.getApplicationContext();
        }
        if (initializedFromDisk || appContext == null) return;
        initializedFromDisk = true;
        restoreFromPrefs(appContext);
    }

    public void addListener(Listener l) {
        if (l != null) listeners.addIfAbsent(l);
    }

    public void removeListener(Listener l) {
        if (l != null) listeners.remove(l);
    }

    public boolean isJsReady() {
        return jsReady;
    }

    public void setJsReady(boolean ready) {
        this.jsReady = ready;
    }

    public boolean isAppInForeground() {
        return appInForeground;
    }

    public void setAppInForeground(boolean fg) {
        this.appInForeground = fg;
    }

    public long getJsSyncSeq() {
        return jsSyncSeq;
    }

    public boolean isAaConnected() {
        return aaConnected;
    }

    public String getAaReason() {
        return aaReason;
    }

    public boolean isCaptureActive() {
        return captureActive;
    }

    public void setCaptureActive(boolean active) {
        this.captureActive = active;
    }

    public synchronized void updateConnectionSignals(Boolean carConn, Boolean browserActive, String reason) {
        boolean wasCarConn = this.carConnActive;
        if (carConn != null) {
            this.carConnActive = carConn;
            if (!carConn) {
                // CarConnection authoritative disconnect: clear stale carBrowserActive so aaConnected turns false
                if (wasCarConn || System.currentTimeMillis() - this.carBrowserAtMs > 2500L) {
                    this.carBrowserActive = false;
                }
            }
        }
        if (browserActive != null) {
            this.carBrowserActive = browserActive;
            if (browserActive) {
                this.carBrowserAtMs = System.currentTimeMillis();
            }
        }
        boolean next = this.carConnActive || this.carBrowserActive;
        if (reason != null && !reason.isEmpty()) {
            this.aaReason = next ? reason : "disconnected";
        } else if (!next) {
            this.aaReason = "disconnected";
        }
        boolean changed = next != this.aaConnected;
        this.aaConnected = next;
        if (changed) {
            for (Listener l : listeners) {
                try {
                    l.onConnectionChanged(next, this.aaReason);
                } catch (Exception ignored) {
                }
            }
        }
    }

    public void requestAppExit() {
        for (Listener l : listeners) {
            try {
                l.onExitRequested();
            } catch (Exception ignored) {
            }
        }
    }

    public void dispatchActionFromAuto(String action, String mediaId, long seekPosMs) {
        for (Listener l : listeners) {
            try {
                l.onActionFromAuto(action, mediaId, seekPosMs);
            } catch (Exception ignored) {
            }
        }
    }

    public void updatePlayback(StateSnapshot next) {
        if (!next.fromFallback) {
            jsSyncSeq++;
        }
        if (next.updatedAtMs <= 0L) {
            next.updatedAtMs = System.currentTimeMillis();
        }
        if (next.songId != null && !next.songId.isEmpty()) {
            if (next.lrcText != null && !next.lrcText.isEmpty()) {
                synchronized (libraryLock) {
                    trackLyrics.put(next.songId, next.lrcText);
                }
            } else {
                String cachedLrc = getTrackLyrics(next.songId);
                if (!cachedLrc.isEmpty()) {
                    next.lrcText = cachedLrc;
                }
            }
        }
        synchronized (stateLock) {
            state = next;
        }
        if (appContext != null) {
            persistState(appContext, next);
        }
        for (Listener l : listeners) {
            try {
                l.onPlaybackSnapshotUpdated();
            } catch (Exception ignored) {
            }
        }
    }

    public void saveHudConfig(
            String pkg,
            boolean capPrivate,
            boolean capBand,
            boolean capCoolwalk,
            double capX,
            double capY,
            double capS,
            double capRx,
            double capRy,
            double capRw
    ) {
        StateSnapshot snap;
        synchronized (stateLock) {
            state.capPrivate = capPrivate;
            if (pkg != null) state.capPkg = pkg;
            state.capBand = capBand;
            state.capCoolwalk = capCoolwalk;
            state.capX = capX;
            state.capY = capY;
            state.capS = capS;
            state.capRx = capRx;
            state.capRy = capRy;
            state.capRw = capRw;
            snap = copyStateLocked();
        }
        if (appContext != null) {
            persistState(appContext, snap);
        }
    }

    private StateSnapshot copyStateLocked() {
        StateSnapshot s = new StateSnapshot();
        s.songId = state.songId;
        s.title = state.title;
        s.artist = state.artist;
        s.album = state.album;
        s.coverUri = state.coverUri;
        s.artworkUrl = state.artworkUrl;
        s.durationMs = state.durationMs;
        s.positionMs = state.positionMs;
        s.updatedAtMs = state.updatedAtMs;
        s.isPlaying = state.isPlaying;
        s.isFav = state.isFav;
        s.shuffle = state.shuffle;
        s.repeatMode = state.repeatMode;
        s.lockLyrics = state.lockLyrics;
        s.lyricLine = state.lyricLine;
        s.lrcText = state.lrcText;
        s.lyricOffsetMs = state.lyricOffsetMs;
        s.notifPinyin = state.notifPinyin;
        s.notifExtra = state.notifExtra;
        s.capEnabled = state.capEnabled;
        s.capAlways = state.capAlways;
        s.capPrivate = state.capPrivate;
        s.capPkg = state.capPkg;
        s.capBand = state.capBand;
        s.capCoolwalk = state.capCoolwalk;
        s.capX = state.capX;
        s.capY = state.capY;
        s.capS = state.capS;
        s.capRx = state.capRx;
        s.capRy = state.capRy;
        s.capRw = state.capRw;
        s.fromFallback = state.fromFallback;
        return s;
    }

    public StateSnapshot getPlaybackCopy() {
        synchronized (stateLock) {
            return copyStateLocked();
        }
    }

    public String getTrackLyrics(String songId) {
        if (songId == null || songId.isEmpty()) return "";
        synchronized (libraryLock) {
            String l = trackLyrics.get(songId);
            return l != null ? l : "";
        }
    }

    public void setLibrary(JSONArray tracksArr, JSONArray favArr, JSONObject playlistsObj) {
        List<TrackEntry> parsed = parseTracks(tracksArr);
        List<String> favs = parseStringList(favArr);
        Map<String, List<String>> pls = parsePlaylists(playlistsObj);
        Map<String, String> lyrMap = new HashMap<>();
        for (TrackEntry e : parsed) {
            if (e.lrc != null && !e.lrc.isEmpty()) {
                lyrMap.put(e.id, e.lrc);
            }
        }

        synchronized (libraryLock) {
            this.tracks = parsed;
            this.favoriteIds = favs;
            this.playlists = pls;
            for (Map.Entry<String, String> entry : lyrMap.entrySet()) {
                this.trackLyrics.put(entry.getKey(), entry.getValue());
            }
        }
        if (appContext != null) {
            persistLibrary(appContext, tracksArr, favArr, playlistsObj);
        }
        for (Listener l : listeners) {
            try {
                l.onLibraryUpdated();
            } catch (Exception ignored) {
            }
        }
    }

    private static List<TrackEntry> parseTracks(JSONArray tracksArr) {
        List<TrackEntry> parsed = new ArrayList<>();
        if (tracksArr != null) {
            for (int i = 0; i < tracksArr.length(); i++) {
                JSONObject o = tracksArr.optJSONObject(i);
                if (o == null) continue;
                TrackEntry e = new TrackEntry();
                e.id = o.optString("id", "");
                e.title = o.optString("title", "");
                e.artist = o.optString("artist", "");
                e.album = o.optString("album", "");
                e.durationMs = o.optLong("durationMs", 0L);
                e.uri = o.optString("uri", "");
                e.artworkUrl = o.optString("artworkUrl", "");
                e.source = o.optString("source", "local");
                e.externalId = o.optString("externalId", "");
                e.lrc = o.optString("lrc", "");
                if (!e.id.isEmpty()) parsed.add(e);
            }
        }
        return parsed;
    }

    private static List<String> parseStringList(JSONArray arr) {
        List<String> out = new ArrayList<>();
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                String id = arr.optString(i, "");
                if (!id.isEmpty()) out.add(id);
            }
        }
        return out;
    }

    private static Map<String, List<String>> parsePlaylists(JSONObject playlistsObj) {
        Map<String, List<String>> pls = new HashMap<>();
        if (playlistsObj != null) {
            JSONArray names = playlistsObj.names();
            if (names != null) {
                for (int i = 0; i < names.length(); i++) {
                    String name = names.optString(i, "");
                    JSONArray ids = playlistsObj.optJSONArray(name);
                    if (name.isEmpty() || ids == null) continue;
                    List<String> idList = new ArrayList<>();
                    for (int j = 0; j < ids.length(); j++) {
                        String id = ids.optString(j, "");
                        if (!id.isEmpty()) idList.add(id);
                    }
                    pls.put(name, idList);
                }
            }
        }
        return pls;
    }

    private void persistLibrary(Context ctx, JSONArray tracksArr, JSONArray favArr, JSONObject playlistsObj) {
        try {
            JSONObject root = new JSONObject();
            root.put("tracks", tracksArr != null ? tracksArr : new JSONArray());
            root.put("favorites", favArr != null ? favArr : new JSONArray());
            root.put("playlists", playlistsObj != null ? playlistsObj : new JSONObject());
            SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            sp.edit().putString(KEY_LIB_JSON, root.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    private void persistState(Context ctx, StateSnapshot s) {
        try {
            JSONObject o = new JSONObject();
            o.put("songId", s.songId);
            o.put("title", s.title);
            o.put("artist", s.artist);
            o.put("album", s.album);
            o.put("coverUri", s.coverUri);
            o.put("artworkUrl", s.artworkUrl);
            o.put("durationMs", s.durationMs);
            o.put("isFav", s.isFav);
            o.put("shuffle", s.shuffle);
            o.put("repeatMode", s.repeatMode);
            o.put("lockLyrics", s.lockLyrics);
            o.put("lrcText", s.lrcText != null ? s.lrcText : "");
            o.put("lyricOffsetMs", s.lyricOffsetMs);
            o.put("notifPinyin", s.notifPinyin);
            o.put("notifExtra", s.notifExtra);
            o.put("capEnabled", s.capEnabled);
            o.put("capAlways", s.capAlways);
            o.put("capPrivate", s.capPrivate);
            o.put("capPkg", s.capPkg);
            o.put("capBand", s.capBand);
            o.put("capCoolwalk", s.capCoolwalk);
            o.put("capX", s.capX);
            o.put("capY", s.capY);
            o.put("capS", s.capS);
            o.put("capRx", s.capRx);
            o.put("capRy", s.capRy);
            o.put("capRw", s.capRw);
            SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            sp.edit().putString(KEY_STATE_JSON, o.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    private void restoreFromPrefs(Context ctx) {
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            String libStr = sp.getString(KEY_LIB_JSON, "");
            if (libStr != null && !libStr.isEmpty()) {
                JSONObject root = new JSONObject(libStr);
                List<TrackEntry> parsed = parseTracks(root.optJSONArray("tracks"));
                List<String> favs = parseStringList(root.optJSONArray("favorites"));
                Map<String, List<String>> pls = parsePlaylists(root.optJSONObject("playlists"));
                synchronized (libraryLock) {
                    if (this.tracks.isEmpty() && !parsed.isEmpty()) {
                        this.tracks = parsed;
                        this.favoriteIds = favs;
                        this.playlists = pls;
                        for (TrackEntry e : parsed) {
                            if (e.lrc != null && !e.lrc.isEmpty()) {
                                this.trackLyrics.put(e.id, e.lrc);
                            }
                        }
                    }
                }
            }
            String stStr = sp.getString(KEY_STATE_JSON, "");
            if (stStr != null && !stStr.isEmpty()) {
                JSONObject o = new JSONObject(stStr);
                synchronized (stateLock) {
                    if (state.songId.isEmpty()) {
                        state.songId = o.optString("songId", "");
                        state.title = o.optString("title", "");
                        state.artist = o.optString("artist", "");
                        state.album = o.optString("album", "");
                        state.coverUri = o.optString("coverUri", "");
                        state.artworkUrl = o.optString("artworkUrl", "");
                        state.durationMs = o.optLong("durationMs", 0L);
                        state.isFav = o.optBoolean("isFav", false);
                        state.shuffle = o.optBoolean("shuffle", false);
                        state.repeatMode = o.optString("repeatMode", "off");
                        state.lockLyrics = o.optBoolean("lockLyrics", true);
                        state.lrcText = o.optString("lrcText", "");
                        state.lyricOffsetMs = o.optInt("lyricOffsetMs", 0);
                        state.notifPinyin = o.optBoolean("notifPinyin", false);
                        state.notifExtra = o.optString("notifExtra", "shuffle");
                        state.capEnabled = o.optBoolean("capEnabled", true);
                        state.capAlways = o.optBoolean("capAlways", false);
                        state.capPrivate = o.optBoolean("capPrivate", true);
                        state.capPkg = o.optString("capPkg", "");
                        state.capBand = o.optBoolean("capBand", true);
                        state.capCoolwalk = o.optBoolean("capCoolwalk", true);
                        state.capX = o.optDouble("capX", 26);
                        state.capY = o.optDouble("capY", 14);
                        state.capS = o.optDouble("capS", 72);
                        state.capRx = o.optDouble("capRx", 26);
                        state.capRy = o.optDouble("capRy", 23);
                        state.capRw = o.optDouble("capRw", 70);
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    public List<TrackEntry> getTracksCopy() {
        synchronized (libraryLock) {
            return new ArrayList<>(tracks);
        }
    }

    public TrackEntry findTrackById(String id) {
        if (id == null || id.isEmpty()) return null;
        synchronized (libraryLock) {
            for (TrackEntry t : tracks) {
                if (id.equals(t.id)) return t;
            }
        }
        return null;
    }

    public List<String> getFavoriteIdsCopy() {
        synchronized (libraryLock) {
            return new ArrayList<>(favoriteIds);
        }
    }

    public Map<String, List<String>> getPlaylistsCopy() {
        synchronized (libraryLock) {
            Map<String, List<String>> copy = new HashMap<>();
            for (Map.Entry<String, List<String>> e : playlists.entrySet()) {
                copy.put(e.getKey(), new ArrayList<>(e.getValue()));
            }
            return copy;
        }
    }

    public void setWynArtJpeg(byte[] squareBytes, byte[] bandBytes) {
        synchronized (artLock) {
            this.wynSquareJpeg = squareBytes;
            this.wynBandJpeg = bandBytes;
        }
        for (Listener l : listeners) {
            try {
                l.onWynArtUpdated();
            } catch (Exception ignored) {
            }
        }
    }

    public void clearWynArt() {
        synchronized (artLock) {
            this.wynSquareJpeg = null;
            this.wynBandJpeg = null;
        }
        for (Listener l : listeners) {
            try {
                l.onWynArtUpdated();
            } catch (Exception ignored) {
            }
        }
    }

    public boolean hasWynArt() {
        synchronized (artLock) {
            return (wynSquareJpeg != null && wynSquareJpeg.length > 0)
                    || (wynBandJpeg != null && wynBandJpeg.length > 0);
        }
    }

    public Bitmap decodeWynSquare() {
        byte[] b;
        synchronized (artLock) {
            b = wynSquareJpeg;
        }
        if (b == null || b.length == 0) return null;
        return BitmapFactory.decodeByteArray(b, 0, b.length);
    }

    public Bitmap decodeWynBand() {
        byte[] b;
        synchronized (artLock) {
            b = wynBandJpeg;
        }
        if (b == null || b.length == 0) return null;
        return BitmapFactory.decodeByteArray(b, 0, b.length);
    }
}
