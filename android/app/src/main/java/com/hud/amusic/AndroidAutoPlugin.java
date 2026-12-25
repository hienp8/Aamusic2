package com.hud.amusic;

import android.app.Activity;
import android.content.Intent;
import android.os.Build;
import android.util.Base64;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import org.json.JSONArray;
import org.json.JSONObject;

@CapacitorPlugin(name = "AndroidAuto")
public class AndroidAutoPlugin extends Plugin implements AutoBridge.Listener {

    @Override
    public void load() {
        super.load();
        AutoBridge.get().init(getContext());
        AutoBridge.get().setJsReady(true);
        AutoBridge.get().setAppInForeground(true);
        AutoBridge.get().addListener(this);
        try {
            Intent svc = new Intent(getContext(), MusicService.class);
            getContext().startService(svc);
        } catch (Exception ignored) {
        }
    }

    @Override
    protected void handleOnResume() {
        super.handleOnResume();
        AutoBridge.get().setJsReady(true);
        AutoBridge.get().setAppInForeground(true);
    }

    private void ensureMusicServiceForeground() {
        try {
            Intent svc = new Intent(getContext(), MusicService.class);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                getContext().startForegroundService(svc);
            } else {
                getContext().startService(svc);
            }
        } catch (Exception ignored) {
            try {
                Intent svc = new Intent(getContext(), MusicService.class);
                getContext().startService(svc);
            } catch (Exception ignored2) {
            }
        }
    }

    @Override
    protected void handleOnPause() {
        if (AutoBridge.get().getPlaybackCopy().isPlaying && !MusicService.isForegroundActive()) {
            ensureMusicServiceForeground();
        }
        AutoBridge.get().setAppInForeground(false);
        super.handleOnPause();
    }

    @Override
    protected void handleOnDestroy() {
        AutoBridge.get().setAppInForeground(false);
        AutoBridge.get().setJsReady(false);
        AutoBridge.get().removeListener(this);
        super.handleOnDestroy();
    }

    @PluginMethod
    public void getState(PluginCall call) {
        AutoBridge.StateSnapshot cur = AutoBridge.get().getPlaybackCopy();
        JSObject ret = new JSObject();
        ret.put("aaConnected", AutoBridge.get().isAaConnected());
        ret.put("reason", AutoBridge.get().getAaReason());
        ret.put("songId", cur.songId);
        ret.put("isFav", cur.isFav);
        ret.put("shuffle", cur.shuffle);
        ret.put("repeatMode", cur.repeatMode);
        ret.put("toggleEpoch", AutoBridge.get().getAutoToggleEpoch());
        call.resolve(ret);
    }

    @PluginMethod
    public void syncPlayback(PluginCall call) {
        AutoBridge.StateSnapshot snap = new AutoBridge.StateSnapshot();
        snap.songId = call.getString("songId", "");
        snap.title = call.getString("title", "");
        snap.artist = call.getString("artist", "");
        snap.album = call.getString("album", "");
        snap.coverUri = call.getString("coverUri", "");
        snap.artworkUrl = call.getString("artworkUrl", "");
        Long dur = call.getLong("durationMs");
        snap.durationMs = dur != null ? dur : 0L;
        Long pos = call.getLong("positionMs");
        snap.positionMs = pos != null ? pos : 0L;
        Boolean playing = call.getBoolean("isPlaying");
        snap.isPlaying = playing != null && playing;
        Boolean fav = call.getBoolean("isFav");
        snap.isFav = fav != null && fav;
        Boolean shuf = call.getBoolean("shuffle");
        snap.shuffle = shuf != null && shuf;
        snap.repeatMode = call.getString("repeatMode", "off");
        Boolean lockLyr = call.getBoolean("lockLyrics");
        snap.lockLyrics = lockLyr == null || lockLyr;
        snap.lyricLine = call.getString("lyricLine", "");
        snap.lrcText = call.getString("lrcText", "");
        Integer lyrOff = call.getInt("lyricOffsetMs");
        snap.lyricOffsetMs = lyrOff != null ? lyrOff : 0;
        Boolean nPin = call.getBoolean("notifPinyin");
        snap.notifPinyin = nPin == null || nPin;
        snap.updatedAtMs = System.currentTimeMillis();
        snap.notifExtra = call.getString("notifExtra", "shuffle");
        snap.aaHudMode = call.getString("aaHudMode", "off");
        snap.trafficMode = call.getString("trafficMode", "off");
        Boolean fullLim = call.getBoolean("aaFullLimitCover");
        snap.aaFullLimitCover = fullLim != null && fullLim;
        Boolean adasEn = call.getBoolean("adasEnabled");
        snap.adasEnabled = adasEn != null && adasEn;
        Boolean capEn = call.getBoolean("capEnabled");
        snap.capEnabled = capEn == null || capEn;
        Boolean capAlw = call.getBoolean("capAlways");
        snap.capAlways = capAlw != null && capAlw;
        Boolean capPriv = call.getBoolean("capPrivate");
        snap.capPrivate = capPriv == null || capPriv;
        String rawCapPkg = call.getString("capPkg", "");
        snap.capPkg = rawCapPkg != null ? rawCapPkg.trim() : "";
        Boolean capBand = call.getBoolean("capBand");
        snap.capBand = capBand == null || capBand;
        Double capX = call.getDouble("capX");
        snap.capX = capX != null ? capX : 26.0;
        Double capY = call.getDouble("capY");
        snap.capY = capY != null ? capY : 14.0;
        Double capS = call.getDouble("capS");
        snap.capS = capS != null ? capS : 72.0;
        Double capRx = call.getDouble("capRx");
        snap.capRx = capRx != null ? capRx : 26.0;
        Double capRy = call.getDouble("capRy");
        snap.capRy = capRy != null ? capRy : 14.0;
        Double capRw = call.getDouble("capRw");
        snap.capRw = capRw != null ? capRw : 70.0;
        Double capBandPos = call.getDouble("capBandPos");
        snap.capBandPos = capBandPos != null ? capBandPos : 50.0;
        snap.fromFallback = false;

        String prevBridgePkg = AutoBridge.get().getPlaybackCopy().capPkg;
        AutoBridge.get().updatePlayback(snap);
        HudCaptureManager capMgr = HudCaptureManager.get(getContext());
        String curActivePkg = capMgr.getActivePkg();
        String prevTrim = prevBridgePkg != null ? prevBridgePkg.trim() : "";
        if (!snap.capPkg.equals(prevTrim) || !snap.capPkg.equals(curActivePkg)) {
            capMgr.syncConfiguredPkgFromBridge(prevTrim, snap.capPkg);
        }
        if ("share_overlay".equals(snap.aaHudMode)) {
            HudTelemetryHub hub = HudTelemetryHub.get(getContext());
            hub.ensureInitialized();
            hub.setStandaloneArtEnabled(true);
        } else if ("screen_capture".equals(snap.aaHudMode)) {
            HudTelemetryHub.get(getContext()).setStandaloneArtEnabled(false);
        }
        if (snap.isPlaying && !MusicService.isForegroundActive()) {
            ensureMusicServiceForeground();
        }
        call.resolve();
    }

    @PluginMethod
    public void syncLibrary(PluginCall call) {
        JSONArray tracks = call.getArray("tracks");
        JSONArray favorites = call.getArray("favorites");
        JSObject playlistsObj = call.getObject("playlists");
        JSONObject pls = playlistsObj != null ? playlistsObj : new JSONObject();
        JSONArray streams = call.getArray("streams");
        JSONArray queueIds = call.getArray("queueIds");
        AutoBridge.get().setLibrary(tracks, favorites, pls, streams, queueIds);
        JSONArray onlineHistory = call.getArray("onlineHistory");
        if (onlineHistory != null) {
            AutoBridge.get().setOnlineHistory(onlineHistory);
        }
        call.resolve();
    }

    @PluginMethod
    public void syncOnlineHistory(PluginCall call) {
        JSONArray history = call.getArray("history");
        AutoBridge.get().setOnlineHistory(history != null ? history : new JSONArray());
        call.resolve();
    }

    @PluginMethod
    public void syncQueue(PluginCall call) {
        JSONArray queueIds = call.getArray("queueIds");
        AutoBridge.get().setQueueIds(queueIds != null ? queueIds : new JSArray());
        call.resolve();
    }

    @PluginMethod
    public void updateWynArt(PluginCall call) {
        String sqDataUrl = call.getString("squareDataUrl", "");
        String bandDataUrl = call.getString("bandDataUrl", "");
        byte[] sq = decodeDataUrl(sqDataUrl);
        byte[] bd = decodeDataUrl(bandDataUrl);
        if (sq == null && bd == null) {
            AutoBridge.get().clearWynArt();
        } else {
            AutoBridge.get().setWynArtJpeg(sq, bd);
        }
        call.resolve();
    }

    @PluginMethod
    public void stopService(PluginCall call) {
        try {
            Intent svc = new Intent(getContext(), MusicService.class);
            svc.setAction(MusicService.ACTION_STOP_SERVICE);
            getContext().startService(svc);
        } catch (Exception ignored) {
        }
        call.resolve();
    }

    private static byte[] decodeDataUrl(String s) {
        if (s == null || s.isEmpty()) return null;
        int comma = s.indexOf(',');
        String b64 = comma >= 0 ? s.substring(comma + 1) : s;
        try {
            return Base64.decode(b64, Base64.DEFAULT);
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    public void onConnectionChanged(boolean connected, String reason) {
        JSObject ev = new JSObject();
        ev.put("connected", connected);
        ev.put("reason", reason);
        notifyListeners("aaConnectionChanged", ev);
    }

    @Override
    public void onActionFromAuto(
            String action,
            String mediaId,
            long seekPosMs,
            String contextId,
            boolean isFav,
            boolean shuffle,
            String repeatMode
    ) {
        JSObject ev = new JSObject();
        ev.put("action", action);
        ev.put("mediaId", mediaId);
        ev.put("seekPosMs", seekPosMs);
        ev.put("contextId", contextId != null ? contextId : "");
        ev.put("songId", AutoBridge.get().getPlaybackCopy().songId);
        ev.put("isFav", isFav);
        ev.put("shuffle", shuffle);
        ev.put("repeatMode", repeatMode != null ? repeatMode : "off");
        ev.put("aaFullLimitCover", AutoBridge.get().getPlaybackCopy().aaFullLimitCover);
        if ("playMediaId".equals(action) && mediaId != null && !mediaId.isEmpty()) {
            String cleanId = mediaId.startsWith("song:") ? mediaId.substring(5) : mediaId;
            AutoBridge.TrackEntry hit = AutoBridge.get().findTrackById(cleanId);
            if (hit != null && hit.externalId != null && !hit.externalId.isEmpty()) {
                JSObject tr = new JSObject();
                tr.put("id", hit.id);
                tr.put("source", hit.source);
                tr.put("externalId", hit.externalId);
                tr.put("title", hit.title);
                tr.put("artist", hit.artist);
                tr.put("album", hit.album);
                tr.put("durationMs", hit.durationMs);
                tr.put("artworkUrl", hit.artworkUrl);
                ev.put("track", tr);

                java.util.List<AutoBridge.TrackEntry> ctxList = AutoBridge.get().getOnlineContextTracksCopy(contextId);
                if (ctxList != null && !ctxList.isEmpty()) {
                    JSArray arr = new JSArray();
                    int limit = Math.min(ctxList.size(), 40);
                    for (int i = 0; i < limit; i++) {
                        AutoBridge.TrackEntry ct = ctxList.get(i);
                        if (ct == null) continue;
                        JSObject o = new JSObject();
                        o.put("id", ct.id);
                        o.put("source", ct.source);
                        o.put("externalId", ct.externalId);
                        o.put("title", ct.title);
                        o.put("artist", ct.artist);
                        o.put("album", ct.album);
                        o.put("durationMs", ct.durationMs);
                        o.put("artworkUrl", ct.artworkUrl);
                        arr.put(o);
                    }
                    ev.put("contextTracks", arr);
                }
            }
        }
        notifyListeners("aaAction", ev);
    }

    @Override
    public void onPlaybackSnapshotUpdated() {
    }

    @Override
    public void onLibraryUpdated() {
    }

    @Override
    public void onWynArtUpdated() {
    }

    @Override
    public void onExitRequested() {
        LocalMusicPlugin.stopAllNativePlayback();
        DimActivity.finishIfRunning();
        JSObject ev = new JSObject();
        ev.put("action", "disconnectExit");
        ev.put("mediaId", "");
        ev.put("seekPosMs", -1);
        ev.put("contextId", "");
        notifyListeners("aaAction", ev);
        MainActivity.finishIfRunning();
        Activity act = getActivity();
        if (act != null) {
            act.runOnUiThread(() -> {
                try {
                    DimActivity.finishIfRunning();
                    act.finishAndRemoveTask();
                } catch (Exception ignored) {
                }
            });
        }
    }
}
