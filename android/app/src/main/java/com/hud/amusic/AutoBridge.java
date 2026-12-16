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
    private static final String KEY_ONLINE_HIST_JSON = "online_hist_json";

    public static class TrackEntry {
        public String id = "";
        public String title = "";
        public String artist = "";
        public String album = "";
        public String folder = "";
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
        public boolean notifPinyin = true;
        public String notifExtra = "shuffle";
        public String aaHudMode = "off";
        public String trafficMode = "off";
        public boolean aaFullLimitCover = false;
        public boolean adasEnabled = false;
        public boolean capEnabled = true;
        public boolean capAlways = false;
        public boolean capPrivate = true;
        public String capPkg = "";
        public boolean capBand = true;
        public double capX = 26;
        public double capY = 14;
        public double capS = 72;
        public double capRx = 26;
        public double capRy = 14;
        public double capRw = 70;
        public double capBandPos = 50;
        public boolean fromFallback = false;
    }

    public interface Listener {
        void onConnectionChanged(boolean connected, String reason);
        void onActionFromAuto(String action, String mediaId, long seekPosMs, String contextId, boolean isFav, boolean shuffle, String repeatMode);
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
    private volatile boolean uiModeCarActive = false;
    private volatile boolean carBrowserBound = false;
    private volatile boolean carBrowserActive = false;
    private volatile long carBrowserAtMs = 0L;
    private volatile long lastCarConnTrueAtMs = 0L;
    private volatile boolean everHadCarConn = false;
    private volatile String aaReason = "disconnected";

    private final Object stateLock = new Object();
    private StateSnapshot state = new StateSnapshot();

    // Prevent stale 500ms JS sync ticks from immediately overwriting an authoritative Android Auto toggle
    private long favOverrideUntilMs = 0L;
    private String favOverrideSongId = "";
    private boolean favOverrideVal = false;
    private long shuffleOverrideUntilMs = 0L;
    private boolean shuffleOverrideVal = false;
    private long repeatOverrideUntilMs = 0L;
    private String repeatOverrideVal = "off";
    private long fullLimitOverrideUntilMs = 0L;
    private boolean fullLimitOverrideVal = false;
    private long autoToggleEpoch = 0L;

    private String lastPersistedSig = "";
    private long lastPersistedAtMs = 0L;

    private final Object libraryLock = new Object();
    private List<TrackEntry> tracks = new ArrayList<>();
    private List<TrackEntry> radioTracks = new ArrayList<>();
    private List<String> queueIds = new ArrayList<>();
    private List<String> favoriteIds = new ArrayList<>();
    private Map<String, List<String>> playlists = new HashMap<>();
    private Map<String, String> trackLyrics = new HashMap<>();
    private List<String> onlineHistory = new ArrayList<>();
    private final Map<String, TrackEntry> onlineTracksCache = new java.util.LinkedHashMap<>(128, 0.75f, true);
    private final Map<String, List<TrackEntry>> onlineContextTracks = new java.util.LinkedHashMap<>(32, 0.75f, true);

    private final Object artLock = new Object();
    private byte[] wynSquareJpeg = null;
    private byte[] wynBandJpeg = null;
    private volatile long wynArtSeq = 0L;
    private volatile boolean captureActive = false;
    private String originalCoverKey = "";
    private Bitmap originalCoverBitmap = null;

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

    public long getWynArtSeq() {
        return wynArtSeq;
    }

    /**
     * Unique key for the current art frame. The counter alone restarts at 1 every time the
     * process restarts, so Android Auto (which caches artwork by URI) kept showing an old
     * frame from a previous drive. The per-process nonce makes every URI globally unique.
     */
    private final String artNonce = Long.toString(System.currentTimeMillis(), 36)
            + Integer.toString((int) (Math.random() * 1679616), 36);

    public String getWynArtKey() {
        return artNonce + "-" + wynArtSeq;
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
        updateAllConnectionSignals(carConn, null, browserActive, null, reason);
    }

    public synchronized void updateUiModeCar(boolean isCarMode, String reason) {
        updateAllConnectionSignals(null, isCarMode, null, null, reason);
    }

    public synchronized void setCarBrowserBound(boolean bound, String reason) {
        Boolean nextActive = bound
                ? (this.carConnActive || this.uiModeCarActive ? Boolean.TRUE : Boolean.FALSE)
                : Boolean.FALSE;
        updateAllConnectionSignals(null, null, nextActive, bound ? Boolean.TRUE : Boolean.FALSE, reason);
    }

    public synchronized void markCarBrowserHeartbeat(String reason) {
        if (!this.carConnActive && !this.uiModeCarActive) {
            return;
        }
        this.carBrowserAtMs = System.currentTimeMillis();
        if (!this.carBrowserActive) {
            this.carBrowserActive = true;
            recomputeConnectionLocked(reason);
        }
    }

    public synchronized boolean isCarConnOrUiModeActive() {
        return this.carConnActive || this.uiModeCarActive;
    }

    public synchronized boolean isCarBrowserBound() {
        return this.carBrowserBound;
    }

    public synchronized long getLastCarActivityMs() {
        return Math.max(this.carBrowserAtMs, this.lastCarConnTrueAtMs);
    }

    public synchronized void updateAllConnectionSignals(
            Boolean carConn,
            Boolean uiModeCar,
            Boolean browserActive,
            Boolean browserBound,
            String reason
    ) {
        long now = System.currentTimeMillis();
        boolean prevCarOrUi = this.carConnActive || this.uiModeCarActive;
        if (carConn != null) {
            this.carConnActive = carConn;
            if (carConn) {
                this.everHadCarConn = true;
                this.lastCarConnTrueAtMs = now;
            }
        }
        if (uiModeCar != null) {
            this.uiModeCarActive = uiModeCar;
            if (uiModeCar) {
                this.lastCarConnTrueAtMs = now;
            }
        }
        if (browserBound != null) {
            this.carBrowserBound = browserBound;
        }
        if (browserActive != null) {
            this.carBrowserActive = browserActive;
            if (browserActive) {
                this.carBrowserAtMs = now;
            }
        }

        // Only CarConnection (projection/native) or UiModeManager (UI_MODE_TYPE_CAR) indicates a real car session.
        // MediaBrowser bindings from Android Auto (gearhead) often persist or re-bind in the background after disconnect.
        boolean nowCarOrUi = this.carConnActive || this.uiModeCarActive;
        if (!nowCarOrUi) {
            this.carBrowserActive = false;
            if (prevCarOrUi) {
                this.carBrowserBound = false;
            }
        }
        recomputeConnectionLocked(reason);
    }

    private void recomputeConnectionLocked(String reason) {
        boolean next = this.carConnActive || this.uiModeCarActive;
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

    public void dispatchActionFromAuto(String action, String mediaId, long seekPosMs, String contextId) {
        StateSnapshot cur = getPlaybackCopy();
        for (Listener l : listeners) {
            try {
                l.onActionFromAuto(
                        action,
                        mediaId,
                        seekPosMs,
                        contextId == null ? "" : contextId,
                        cur.isFav,
                        cur.shuffle,
                        cur.repeatMode == null ? "off" : cur.repeatMode
                );
            } catch (Exception ignored) {
            }
        }
    }

    public StateSnapshot toggleFavoriteFromAuto() {
        long now = System.currentTimeMillis();
        StateSnapshot snap;
        String targetSongId;
        boolean nextFav;
        synchronized (stateLock) {
            nextFav = !state.isFav;
            state.isFav = nextFav;
            targetSongId = state.songId == null ? "" : state.songId;
            favOverrideSongId = targetSongId;
            favOverrideVal = nextFav;
            favOverrideUntilMs = now + 3000L;
            autoToggleEpoch++;
            snap = copyStateLocked();
        }
        if (!targetSongId.isEmpty()) {
            synchronized (libraryLock) {
                if (nextFav) {
                    if (!favoriteIds.contains(targetSongId)) {
                        favoriteIds.add(targetSongId);
                    }
                } else {
                    favoriteIds.remove(targetSongId);
                }
            }
            for (Listener l : listeners) {
                try {
                    l.onLibraryUpdated();
                } catch (Exception ignored) {
                }
            }
        }
        if (appContext != null) {
            lastPersistedSig = "";
            persistState(appContext, snap);
        }
        for (Listener l : listeners) {
            try {
                l.onPlaybackSnapshotUpdated();
            } catch (Exception ignored) {
            }
        }
        return snap;
    }

    public StateSnapshot setShuffleFromAuto(Boolean explicitVal) {
        long now = System.currentTimeMillis();
        StateSnapshot snap;
        synchronized (stateLock) {
            boolean nextShuf = explicitVal != null ? explicitVal : !state.shuffle;
            state.shuffle = nextShuf;
            shuffleOverrideVal = nextShuf;
            shuffleOverrideUntilMs = now + 3000L;
            autoToggleEpoch++;
            snap = copyStateLocked();
        }
        if (appContext != null) {
            lastPersistedSig = "";
            persistState(appContext, snap);
        }
        for (Listener l : listeners) {
            try {
                l.onPlaybackSnapshotUpdated();
            } catch (Exception ignored) {
            }
        }
        return snap;
    }

    public StateSnapshot setRepeatFromAuto(String explicitMode) {
        long now = System.currentTimeMillis();
        StateSnapshot snap;
        synchronized (stateLock) {
            String nextMode;
            if (explicitMode != null && ("off".equals(explicitMode) || "all".equals(explicitMode) || "one".equals(explicitMode))) {
                nextMode = explicitMode;
            } else {
                String cur = state.repeatMode == null ? "off" : state.repeatMode;
                nextMode = "off".equals(cur) ? "all" : ("all".equals(cur) ? "one" : "off");
            }
            state.repeatMode = nextMode;
            repeatOverrideVal = nextMode;
            repeatOverrideUntilMs = now + 3000L;
            autoToggleEpoch++;
            snap = copyStateLocked();
        }
        if (appContext != null) {
            lastPersistedSig = "";
            persistState(appContext, snap);
        }
        for (Listener l : listeners) {
            try {
                l.onPlaybackSnapshotUpdated();
            } catch (Exception ignored) {
            }
        }
        return snap;
    }

    public StateSnapshot setFullLimitCover(Boolean explicitVal, boolean fromAuto) {
        long now = System.currentTimeMillis();
        StateSnapshot snap;
        synchronized (stateLock) {
            boolean nextVal = explicitVal != null ? explicitVal : !state.aaFullLimitCover;
            state.aaFullLimitCover = nextVal;
            if (fromAuto) {
                fullLimitOverrideVal = nextVal;
                fullLimitOverrideUntilMs = now + 3000L;
                autoToggleEpoch++;
            }
            snap = copyStateLocked();
        }
        if (appContext != null) {
            lastPersistedSig = "";
            persistState(appContext, snap);
        }
        for (Listener l : listeners) {
            try {
                l.onPlaybackSnapshotUpdated();
            } catch (Exception ignored) {
            }
        }
        return snap;
    }

    public long getAutoToggleEpoch() {
        synchronized (stateLock) {
            return autoToggleEpoch;
        }
    }

    public void updatePlayback(StateSnapshot next) {
        long now = System.currentTimeMillis();
        if (!next.fromFallback) {
            jsSyncSeq++;
        }
        if (next.updatedAtMs <= 0L) {
            next.updatedAtMs = now;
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
        boolean shouldPersist = false;
        synchronized (stateLock) {
            if (next.fromFallback) {
                next.lockLyrics = state.lockLyrics;
                next.notifPinyin = state.notifPinyin;
                next.notifExtra = state.notifExtra;
                next.aaHudMode = state.aaHudMode;
                next.trafficMode = state.trafficMode;
                next.aaFullLimitCover = state.aaFullLimitCover;
                next.adasEnabled = state.adasEnabled;
                next.capEnabled = state.capEnabled;
                next.capAlways = state.capAlways;
                next.capPrivate = state.capPrivate;
                next.capPkg = state.capPkg;
                next.capBand = state.capBand;
                next.capX = state.capX;
                next.capY = state.capY;
                next.capS = state.capS;
                next.capRx = state.capRx;
                next.capRy = state.capRy;
                next.capRw = state.capRw;
                next.capBandPos = state.capBandPos;
            } else {
                if (now < favOverrideUntilMs && next.songId != null && next.songId.equals(favOverrideSongId)) {
                    if (next.isFav == favOverrideVal) {
                        favOverrideUntilMs = 0L;
                    } else {
                        next.isFav = favOverrideVal;
                    }
                }
                if (now < shuffleOverrideUntilMs) {
                    if (next.shuffle == shuffleOverrideVal) {
                        shuffleOverrideUntilMs = 0L;
                    } else {
                        next.shuffle = shuffleOverrideVal;
                    }
                }
                if (now < repeatOverrideUntilMs) {
                    if (repeatOverrideVal.equals(next.repeatMode)) {
                        repeatOverrideUntilMs = 0L;
                    } else {
                        next.repeatMode = repeatOverrideVal;
                    }
                }
                if (now < fullLimitOverrideUntilMs) {
                    if (next.aaFullLimitCover == fullLimitOverrideVal) {
                        fullLimitOverrideUntilMs = 0L;
                    } else {
                        next.aaFullLimitCover = fullLimitOverrideVal;
                    }
                }
            }
            state = next;
            String sig = buildPersistSig(next);
            if (!sig.equals(lastPersistedSig) || (now - lastPersistedAtMs) >= 12000L) {
                lastPersistedSig = sig;
                lastPersistedAtMs = now;
                shouldPersist = true;
            }
        }
        if (shouldPersist && appContext != null) {
            persistState(appContext, next);
        }
        for (Listener l : listeners) {
            try {
                l.onPlaybackSnapshotUpdated();
            } catch (Exception ignored) {
            }
        }
    }

    private static String buildPersistSig(StateSnapshot s) {
        return (s.songId == null ? "" : s.songId)
                + "|" + (s.title == null ? "" : s.title)
                + "|" + (s.artist == null ? "" : s.artist)
                + "|" + (s.isFav ? 1 : 0)
                + "|" + (s.shuffle ? 1 : 0)
                + "|" + (s.repeatMode == null ? "off" : s.repeatMode)
                + "|" + (s.lockLyrics ? 1 : 0)
                + "|" + s.lyricOffsetMs
                + "|" + (s.notifPinyin ? 1 : 0)
                + "|" + (s.notifExtra == null ? "shuffle" : s.notifExtra)
                + "|" + (s.aaHudMode == null ? "off" : s.aaHudMode)
                + "|" + (s.trafficMode == null ? "off" : s.trafficMode)
                + "|" + (s.aaFullLimitCover ? 1 : 0)
                + "|" + (s.adasEnabled ? 1 : 0)
                + "|" + (s.capEnabled ? 1 : 0)
                + "|" + (s.capAlways ? 1 : 0)
                + "|" + (s.capPrivate ? 1 : 0)
                + "|" + (s.capPkg == null ? "" : s.capPkg)
                + "|" + (s.capBand ? 1 : 0)
                + "|" + s.capBandPos;
    }

    public void saveHudConfig(
            String pkg,
            boolean capPrivate,
            boolean capBand,
            double capX,
            double capY,
            double capS,
            double capRx,
            double capRy,
            double capRw,
            double capBandPos
    ) {
        StateSnapshot snap;
        synchronized (stateLock) {
            state.capPrivate = capPrivate;
            if (pkg != null) state.capPkg = pkg.trim();
            state.capBand = capBand;
            state.capX = capX;
            state.capY = capY;
            state.capS = capS;
            state.capRx = capRx;
            state.capRy = capRy;
            state.capRw = capRw;
            state.capBandPos = capBandPos;
            lastPersistedSig = "";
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
        s.aaHudMode = state.aaHudMode;
        s.trafficMode = state.trafficMode;
        s.aaFullLimitCover = state.aaFullLimitCover;
        s.adasEnabled = state.adasEnabled;
        s.capEnabled = state.capEnabled;
        s.capAlways = state.capAlways;
        s.capPrivate = state.capPrivate;
        s.capPkg = state.capPkg;
        s.capBand = state.capBand;
        s.capX = state.capX;
        s.capY = state.capY;
        s.capS = state.capS;
        s.capRx = state.capRx;
        s.capRy = state.capRy;
        s.capRw = state.capRw;
        s.capBandPos = state.capBandPos;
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

    public void setLibrary(JSONArray tracksArr, JSONArray favArr, JSONObject playlistsObj, JSONArray streamsArr, JSONArray queueArr) {
        List<TrackEntry> parsed = parseTracks(tracksArr);
        List<TrackEntry> parsedStreams = parseTracks(streamsArr);
        List<String> favs = parseStringList(favArr);
        Map<String, List<String>> pls = parsePlaylists(playlistsObj);
        List<String> qIds = queueArr != null ? parseStringList(queueArr) : null;
        Map<String, String> lyrMap = new HashMap<>();
        for (TrackEntry e : parsed) {
            if (e.lrc != null && !e.lrc.isEmpty()) {
                lyrMap.put(e.id, e.lrc);
            }
        }

        long now = System.currentTimeMillis();
        synchronized (stateLock) {
            if (now < favOverrideUntilMs && !favOverrideSongId.isEmpty()) {
                if (favOverrideVal && !favs.contains(favOverrideSongId)) {
                    favs.add(favOverrideSongId);
                } else if (!favOverrideVal) {
                    favs.remove(favOverrideSongId);
                }
            }
        }

        synchronized (libraryLock) {
            this.tracks = parsed;
            if (streamsArr != null) {
                this.radioTracks = parsedStreams;
            }
            if (qIds != null) {
                this.queueIds = qIds;
            }
            this.favoriteIds = favs;
            this.playlists = pls;
            for (Map.Entry<String, String> entry : lyrMap.entrySet()) {
                this.trackLyrics.put(entry.getKey(), entry.getValue());
            }
        }
        if (appContext != null) {
            persistLibrary(appContext, tracksArr, favArr, playlistsObj, streamsArr);
        }
        for (Listener l : listeners) {
            try {
                l.onLibraryUpdated();
            } catch (Exception ignored) {
            }
        }
    }

    public void setQueueIds(JSONArray queueArr) {
        List<String> qIds = parseStringList(queueArr);
        synchronized (libraryLock) {
            this.queueIds = qIds;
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
                e.folder = o.optString("folder", "");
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

    private void persistLibrary(Context ctx, JSONArray tracksArr, JSONArray favArr, JSONObject playlistsObj, JSONArray streamsArr) {
        try {
            JSONObject root = new JSONObject();
            root.put("tracks", tracksArr != null ? tracksArr : new JSONArray());
            root.put("favorites", favArr != null ? favArr : new JSONArray());
            root.put("playlists", playlistsObj != null ? playlistsObj : new JSONObject());
            if (streamsArr != null) {
                root.put("streams", streamsArr);
            }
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
            o.put("aaHudMode", s.aaHudMode != null ? s.aaHudMode : "off");
            o.put("trafficMode", s.trafficMode != null ? s.trafficMode : "off");
            o.put("aaFullLimitCover", s.aaFullLimitCover);
            o.put("adasEnabled", s.adasEnabled);
            o.put("capEnabled", s.capEnabled);
            o.put("capAlways", s.capAlways);
            o.put("capPrivate", s.capPrivate);
            o.put("capPkg", s.capPkg);
            o.put("capBand", s.capBand);
            o.put("capX", s.capX);
            o.put("capY", s.capY);
            o.put("capS", s.capS);
            o.put("capRx", s.capRx);
            o.put("capRy", s.capRy);
            o.put("capRw", s.capRw);
            o.put("capBandPos", s.capBandPos);
            SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            sp.edit().putString(KEY_STATE_JSON, o.toString()).commit();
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
                List<TrackEntry> parsedStreams = parseTracks(root.optJSONArray("streams"));
                List<String> favs = parseStringList(root.optJSONArray("favorites"));
                Map<String, List<String>> pls = parsePlaylists(root.optJSONObject("playlists"));
                synchronized (libraryLock) {
                    if (this.tracks.isEmpty() && !parsed.isEmpty()) {
                        this.tracks = parsed;
                        this.radioTracks = parsedStreams;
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
                        state.notifPinyin = o.optBoolean("notifPinyin", true);
                        state.notifExtra = o.optString("notifExtra", "shuffle");
                        state.aaHudMode = o.optString("aaHudMode", "off");
                        state.trafficMode = o.optString("trafficMode", "off");
                        state.aaFullLimitCover = o.optBoolean("aaFullLimitCover", false);
                        state.adasEnabled = o.optBoolean("adasEnabled", false);
                        state.capEnabled = o.optBoolean("capEnabled", true);
                        state.capAlways = o.optBoolean("capAlways", false);
                        state.capPrivate = o.optBoolean("capPrivate", true);
                        state.capPkg = o.optString("capPkg", "");
                        state.capBand = o.optBoolean("capBand", true);
                        state.capX = o.optDouble("capX", 26);
                        state.capY = o.optDouble("capY", 14);
                        state.capS = o.optDouble("capS", 72);
                        state.capRx = o.optDouble("capRx", 26);
                        state.capRy = o.optDouble("capRy", 14);
                        state.capRw = o.optDouble("capRw", 70);
                        state.capBandPos = o.optDouble("capBandPos", 50);
                    }
                }
            }
            String histStr = sp.getString(KEY_ONLINE_HIST_JSON, "");
            if (histStr != null && !histStr.isEmpty()) {
                List<String> parsedHist = parseStringList(new JSONArray(histStr));
                synchronized (libraryLock) {
                    if (this.onlineHistory.isEmpty() && !parsedHist.isEmpty()) {
                        this.onlineHistory = parsedHist;
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    public void setOnlineHistory(JSONArray histArr) {
        if (histArr == null) return;
        List<String> list = parseStringList(histArr);
        if (list.size() > 15) {
            list = new ArrayList<>(list.subList(0, 15));
        }
        synchronized (libraryLock) {
            this.onlineHistory = list;
        }
        if (appContext != null) {
            try {
                SharedPreferences sp = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                sp.edit().putString(KEY_ONLINE_HIST_JSON, histArr.toString()).apply();
            } catch (Exception ignored) {
            }
        }
        for (Listener l : listeners) {
            try {
                l.onLibraryUpdated();
            } catch (Exception ignored) {
            }
        }
    }

    public void addOnlineSearchHistory(String term) {
        String clean = term == null ? "" : term.trim();
        if (clean.isEmpty()) return;
        JSONArray arr = new JSONArray();
        synchronized (libraryLock) {
            List<String> next = new ArrayList<>();
            next.add(clean);
            for (String s : this.onlineHistory) {
                if (!s.equalsIgnoreCase(clean)) {
                    next.add(s);
                }
                if (next.size() >= 12) break;
            }
            this.onlineHistory = next;
            for (String s : next) arr.put(s);
        }
        if (appContext != null) {
            try {
                SharedPreferences sp = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                sp.edit().putString(KEY_ONLINE_HIST_JSON, arr.toString()).apply();
            } catch (Exception ignored) {
            }
        }
        for (Listener l : listeners) {
            try {
                l.onLibraryUpdated();
            } catch (Exception ignored) {
            }
        }
    }

    public List<String> getOnlineHistoryCopy() {
        synchronized (libraryLock) {
            return new ArrayList<>(onlineHistory);
        }
    }

    public void upsertOnlineTracks(List<TrackEntry> list) {
        if (list == null || list.isEmpty()) return;
        synchronized (libraryLock) {
            for (TrackEntry t : list) {
                if (t == null || t.id == null || t.id.isEmpty()) continue;
                onlineTracksCache.put(t.id, t);
            }
            while (onlineTracksCache.size() > 600) {
                String oldestKey = onlineTracksCache.keySet().iterator().next();
                onlineTracksCache.remove(oldestKey);
            }
        }
    }

    public void setOnlineContextTracks(String ctxId, List<TrackEntry> list) {
        if (ctxId == null || ctxId.isEmpty() || list == null) return;
        upsertOnlineTracks(list);
        synchronized (libraryLock) {
            onlineContextTracks.put(ctxId, new ArrayList<>(list));
            while (onlineContextTracks.size() > 30) {
                String oldestKey = onlineContextTracks.keySet().iterator().next();
                onlineContextTracks.remove(oldestKey);
            }
        }
    }

    public List<TrackEntry> getOnlineContextTracksCopy(String ctxId) {
        if (ctxId == null || ctxId.isEmpty()) return new ArrayList<>();
        synchronized (libraryLock) {
            List<TrackEntry> hit = onlineContextTracks.get(ctxId);
            return hit != null ? new ArrayList<>(hit) : new ArrayList<>();
        }
    }

    public List<TrackEntry> getTracksCopy() {
        synchronized (libraryLock) {
            return new ArrayList<>(tracks);
        }
    }

    public List<TrackEntry> getRadioTracksCopy() {
        synchronized (libraryLock) {
            return new ArrayList<>(radioTracks);
        }
    }

    public List<String> getQueueIdsCopy() {
        synchronized (libraryLock) {
            return new ArrayList<>(queueIds);
        }
    }

    public TrackEntry findTrackById(String id) {
        if (id == null || id.isEmpty()) return null;
        synchronized (libraryLock) {
            for (TrackEntry t : tracks) {
                if (id.equals(t.id)) return t;
            }
            for (TrackEntry t : radioTracks) {
                if (id.equals(t.id)) return t;
            }
            TrackEntry online = onlineTracksCache.get(id);
            if (online != null) return online;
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
            this.wynArtSeq++;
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
            this.wynArtSeq++;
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

    public byte[] getWynSquareJpegCopy() {
        synchronized (artLock) {
            return wynSquareJpeg;
        }
    }

    public byte[] getWynBandJpegCopy() {
        synchronized (artLock) {
            return wynBandJpeg;
        }
    }

    public static Bitmap decodeSampledBitmap(byte[] b, int maxSidePx) {
        if (b == null || b.length == 0) return null;
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(b, 0, b.length, bounds);
            int w = bounds.outWidth;
            int h = bounds.outHeight;
            if (w <= 0 || h <= 0) return null;
            int sample = 1;
            int maxDim = Math.max(w, h);
            while (maxDim / sample > maxSidePx * 2) {
                sample *= 2;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap raw = BitmapFactory.decodeByteArray(b, 0, b.length, opts);
            if (raw == null) return null;
            int rw = raw.getWidth();
            int rh = raw.getHeight();
            if (Math.max(rw, rh) <= maxSidePx) {
                return raw;
            }
            float scale = (float) maxSidePx / (float) Math.max(rw, rh);
            int nw = Math.max(1, Math.round(rw * scale));
            int nh = Math.max(1, Math.round(rh * scale));
            Bitmap scaled = Bitmap.createScaledBitmap(raw, nw, nh, true);
            if (scaled != raw && !raw.isRecycled()) {
                raw.recycle();
            }
            return scaled;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public Bitmap decodeWynSquare() {
        byte[] b;
        synchronized (artLock) {
            b = wynSquareJpeg;
        }
        return decodeSampledBitmap(b, 512);
    }

    public Bitmap decodeWynBand() {
        byte[] b;
        synchronized (artLock) {
            b = wynBandJpeg;
        }
        return decodeSampledBitmap(b, 512);
    }

    public void setOriginalCoverBitmap(String key, Bitmap bmp) {
        if (bmp == null || bmp.isRecycled()) return;
        String safeKey = key != null ? key : "";
        Bitmap copy;
        try {
            copy = bmp.copy(Bitmap.Config.ARGB_8888, false);
        } catch (Throwable t) {
            return;
        }
        if (copy == null) return;
        synchronized (artLock) {
            if (originalCoverBitmap != null && !originalCoverBitmap.isRecycled()) {
                originalCoverBitmap.recycle();
            }
            originalCoverBitmap = copy;
            originalCoverKey = safeKey;
        }
    }

    public Bitmap getOriginalCoverBitmapCopy() {
        synchronized (artLock) {
            if (originalCoverBitmap != null && !originalCoverBitmap.isRecycled()) {
                try {
                    return originalCoverBitmap.copy(Bitmap.Config.ARGB_8888, false);
                } catch (Throwable ignored) {
                }
            }
            return null;
        }
    }

    public String getOriginalCoverKey() {
        synchronized (artLock) {
            return originalCoverKey;
        }
    }
}
