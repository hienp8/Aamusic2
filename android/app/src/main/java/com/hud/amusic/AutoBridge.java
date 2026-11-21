package com.hud.amusic;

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

    public static class TrackEntry {
        public String id = "";
        public String title = "";
        public String artist = "";
        public String album = "";
        public long durationMs = 0L;
        public String uri = "";
        public String artworkUrl = "";
        public String source = "local";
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
        public boolean isPlaying = false;
        public boolean isFav = false;
        public boolean shuffle = false;
        public String repeatMode = "off";
        public boolean lockLyrics = true;
        public String lyricLine = "";
        public String notifExtra = "shuffle";
        public boolean capEnabled = false;
        public boolean capAlways = false;
    }

    public interface Listener {
        void onConnectionChanged(boolean connected, String reason);
        void onActionFromAuto(String action, String mediaId, long seekPosMs);
        void onPlaybackSnapshotUpdated();
        void onLibraryUpdated();
        void onWynArtUpdated();
    }

    private static final AutoBridge INSTANCE = new AutoBridge();

    public static AutoBridge get() {
        return INSTANCE;
    }

    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private volatile boolean jsReady = false;
    private volatile boolean aaConnected = false;
    private volatile boolean carConnActive = false;
    private volatile boolean carBrowserActive = false;
    private volatile String aaReason = "disconnected";

    private final Object stateLock = new Object();
    private StateSnapshot state = new StateSnapshot();

    private final Object libraryLock = new Object();
    private List<TrackEntry> tracks = new ArrayList<>();
    private List<String> favoriteIds = new ArrayList<>();
    private Map<String, List<String>> playlists = new HashMap<>();

    private final Object artLock = new Object();
    private byte[] wynSquareJpeg = null;
    private byte[] wynBandJpeg = null;

    private AutoBridge() {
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

    public boolean isAaConnected() {
        return aaConnected;
    }

    public String getAaReason() {
        return aaReason;
    }

    public synchronized void updateConnectionSignals(Boolean carConn, Boolean browserActive, String reason) {
        if (carConn != null) this.carConnActive = carConn;
        if (browserActive != null) this.carBrowserActive = browserActive;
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

    public void dispatchActionFromAuto(String action, String mediaId, long seekPosMs) {
        for (Listener l : listeners) {
            try {
                l.onActionFromAuto(action, mediaId, seekPosMs);
            } catch (Exception ignored) {
            }
        }
    }

    public void updatePlayback(StateSnapshot next) {
        synchronized (stateLock) {
            state = next;
        }
        for (Listener l : listeners) {
            try {
                l.onPlaybackSnapshotUpdated();
            } catch (Exception ignored) {
            }
        }
    }

    public StateSnapshot getPlaybackCopy() {
        synchronized (stateLock) {
            StateSnapshot s = new StateSnapshot();
            s.songId = state.songId;
            s.title = state.title;
            s.artist = state.artist;
            s.album = state.album;
            s.coverUri = state.coverUri;
            s.artworkUrl = state.artworkUrl;
            s.durationMs = state.durationMs;
            s.positionMs = state.positionMs;
            s.isPlaying = state.isPlaying;
            s.isFav = state.isFav;
            s.shuffle = state.shuffle;
            s.repeatMode = state.repeatMode;
            s.lockLyrics = state.lockLyrics;
            s.lyricLine = state.lyricLine;
            s.notifExtra = state.notifExtra;
            s.capEnabled = state.capEnabled;
            s.capAlways = state.capAlways;
            return s;
        }
    }

    public void setLibrary(JSONArray tracksArr, JSONArray favArr, JSONObject playlistsObj) {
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
                if (!e.id.isEmpty()) parsed.add(e);
            }
        }
        List<String> favs = new ArrayList<>();
        if (favArr != null) {
            for (int i = 0; i < favArr.length(); i++) {
                String id = favArr.optString(i, "");
                if (!id.isEmpty()) favs.add(id);
            }
        }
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
        synchronized (libraryLock) {
            this.tracks = parsed;
            this.favoriteIds = favs;
            this.playlists = pls;
        }
        for (Listener l : listeners) {
            try {
                l.onLibraryUpdated();
            } catch (Exception ignored) {
            }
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
