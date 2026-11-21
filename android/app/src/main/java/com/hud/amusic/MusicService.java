package com.hud.amusic;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.UiModeManager;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.media.AudioAttributes;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.support.v4.media.MediaBrowserCompat;
import android.support.v4.media.MediaDescriptionCompat;
import android.support.v4.media.MediaMetadataCompat;
import android.support.v4.media.session.MediaSessionCompat;
import android.support.v4.media.session.PlaybackStateCompat;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.car.app.connection.CarConnection;
import androidx.core.app.NotificationCompat;
import androidx.lifecycle.Observer;
import androidx.media.MediaBrowserServiceCompat;
import androidx.media.session.MediaButtonReceiver;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MusicService extends MediaBrowserServiceCompat implements AutoBridge.Listener {
    public static final String CHANNEL_ID = "amusic_playback";
    public static final int NOTIF_ID = 4101;

    public static final String ACTION_PLAY_PAUSE = "com.hud.amusic.ACTION_PLAY_PAUSE";
    public static final String ACTION_NEXT = "com.hud.amusic.ACTION_NEXT";
    public static final String ACTION_PREV = "com.hud.amusic.ACTION_PREV";
    public static final String ACTION_FAV = "com.hud.amusic.ACTION_FAV";
    public static final String ACTION_EXTRA = "com.hud.amusic.ACTION_EXTRA";
    public static final String ACTION_STOP_SERVICE = "com.hud.amusic.ACTION_STOP";

    private static final String ROOT_ID = "root";
    private static final String NODE_ALL = "node:all";
    private static final String NODE_FAV = "node:fav";
    private static final String NODE_PLAYLISTS = "node:playlists";
    private static final String NODE_ARTISTS = "node:artists";

    private MediaSessionCompat mediaSession;
    private Handler mainHandler;
    private ExecutorService ioPool;
    private MediaPlayer fallbackPlayer;
    private volatile boolean fallbackActive = false;
    private volatile String fallbackSongId = "";

    private final Object coverCacheLock = new Object();
    private String cachedCoverKey = "";
    private Bitmap cachedCoverBitmap = null;
    private Bitmap defaultArtBitmap = null;

    private Observer<Integer> carConnectionObserver;
    private final List<AutoBridge.TrackEntry> fallbackStoreTracks = new ArrayList<>();

    @Override
    public void onCreate() {
        super.onCreate();
        mainHandler = new Handler(Looper.getMainLooper());
        ioPool = Executors.newCachedThreadPool();

        createNotificationChannel();

        mediaSession = new MediaSessionCompat(this, "AmusicSession");
        mediaSession.setFlags(
                MediaSessionCompat.FLAG_HANDLES_MEDIA_BUTTONS
                        | MediaSessionCompat.FLAG_HANDLES_TRANSPORT_CONTROLS
        );
        mediaSession.setCallback(new SessionCallback());
        setSessionToken(mediaSession.getSessionToken());

        AutoBridge.get().addListener(this);
        observeCarConnection();
        refreshSessionAndNotification();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        MediaButtonReceiver.handleIntent(mediaSession, intent);
        if (intent != null && intent.getAction() != null) {
            String act = intent.getAction();
            if (ACTION_PLAY_PAUSE.equals(act)) {
                dispatchTransport("togglePlay", "", -1);
            } else if (ACTION_NEXT.equals(act)) {
                dispatchTransport("next", "", -1);
            } else if (ACTION_PREV.equals(act)) {
                dispatchTransport("prev", "", -1);
            } else if (ACTION_FAV.equals(act)) {
                dispatchTransport("fav", "", -1);
            } else if (ACTION_EXTRA.equals(act)) {
                AutoBridge.StateSnapshot st = AutoBridge.get().getPlaybackCopy();
                dispatchTransport("repeat".equals(st.notifExtra) ? "repeat" : "shuffle", "", -1);
            } else if (ACTION_STOP_SERVICE.equals(act)) {
                stopForegroundSafe(true);
                stopSelf();
            }
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        AutoBridge.get().removeListener(this);
        if (carConnectionObserver != null) {
            try {
                new CarConnection(this).getType().removeObserver(carConnectionObserver);
            } catch (Exception ignored) {
            }
        }
        releaseFallbackPlayer();
        if (mediaSession != null) {
            mediaSession.setActive(false);
            mediaSession.release();
        }
        if (ioPool != null) ioPool.shutdownNow();
        super.onDestroy();
    }

    private void observeCarConnection() {
        try {
            carConnectionObserver = type -> {
                boolean connected = type != null && type != CarConnection.CONNECTION_TYPE_NOT_CONNECTED;
                String label = "disconnected";
                if (type != null) {
                    if (type == CarConnection.CONNECTION_TYPE_NATIVE) label = "car-native";
                    else if (type == CarConnection.CONNECTION_TYPE_PROJECTION) label = "android-auto";
                }
                AutoBridge.get().updateConnectionSignals(connected, null, label);
            };
            new CarConnection(this).getType().observeForever(carConnectionObserver);
        } catch (Exception ignored) {
        }

        try {
            UiModeManager ui = (UiModeManager) getSystemService(Context.UI_MODE_SERVICE);
            if (ui != null && ui.getCurrentModeType() == Configuration.UI_MODE_TYPE_CAR) {
                AutoBridge.get().updateConnectionSignals(true, null, "ui-mode-car");
            }
        } catch (Exception ignored) {
        }
    }

    private boolean isCarPackage(String pkg) {
        if (pkg == null) return false;
        String lower = pkg.toLowerCase(Locale.ROOT);
        return lower.contains("gearhead")
                || lower.contains("projection")
                || lower.contains("android.car")
                || lower.contains("automotive");
    }

    @Nullable
    @Override
    public BrowserRoot onGetRoot(@NonNull String clientPackageName, int clientUid, @Nullable Bundle rootHints) {
        if (isCarPackage(clientPackageName)) {
            AutoBridge.get().updateConnectionSignals(null, true, "browser:" + clientPackageName);
        }
        Bundle extras = new Bundle();
        extras.putBoolean("android.media.browse.SEARCH_SUPPORTED", true);
        extras.putBoolean("android.media.browse.CONTENT_STYLE_SUPPORTED", true);
        extras.putInt("android.media.browse.CONTENT_STYLE_BROWSABLE_HINT", 1);
        extras.putInt("android.media.browse.CONTENT_STYLE_PLAYABLE_HINT", 1);
        return new BrowserRoot(ROOT_ID, extras);
    }

    @Override
    public void onLoadChildren(@NonNull String parentId, @NonNull Result<List<MediaBrowserCompat.MediaItem>> result) {
        result.detach();
        ioPool.execute(() -> {
            try {
                List<MediaBrowserCompat.MediaItem> items = buildChildren(parentId);
                result.sendResult(items);
            } catch (Exception e) {
                result.sendResult(Collections.emptyList());
            }
        });
    }

    @Override
    public void onSearch(@NonNull String query, Bundle extras, @NonNull Result<List<MediaBrowserCompat.MediaItem>> result) {
        result.detach();
        ioPool.execute(() -> {
            String q = query.trim().toLowerCase(Locale.ROOT);
            List<MediaBrowserCompat.MediaItem> out = new ArrayList<>();
            for (AutoBridge.TrackEntry t : getEffectiveTracks()) {
                String hay = (t.title + " " + t.artist + " " + t.album).toLowerCase(Locale.ROOT);
                if (q.isEmpty() || hay.contains(q)) {
                    out.add(toPlayableItem(t));
                    if (out.size() >= 40) break;
                }
            }
            result.sendResult(out);
        });
    }

    private List<AutoBridge.TrackEntry> getEffectiveTracks() {
        List<AutoBridge.TrackEntry> fromJs = AutoBridge.get().getTracksCopy();
        if (!fromJs.isEmpty()) return fromJs;
        synchronized (fallbackStoreTracks) {
            if (fallbackStoreTracks.isEmpty()) {
                fallbackStoreTracks.addAll(queryDeviceMediaStore());
            }
            return new ArrayList<>(fallbackStoreTracks);
        }
    }

    private List<AutoBridge.TrackEntry> queryDeviceMediaStore() {
        List<AutoBridge.TrackEntry> out = new ArrayList<>();
        ContentResolver cr = getContentResolver();
        Uri uri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
        String[] proj = new String[]{
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.ALBUM,
                MediaStore.Audio.Media.DURATION
        };
        try (Cursor c = cr.query(uri, proj, MediaStore.Audio.Media.IS_MUSIC + "!=0", null,
                MediaStore.Audio.Media.TITLE + " ASC")) {
            if (c == null) return out;
            int idIdx = c.getColumnIndex(MediaStore.Audio.Media._ID);
            int titleIdx = c.getColumnIndex(MediaStore.Audio.Media.TITLE);
            int artIdx = c.getColumnIndex(MediaStore.Audio.Media.ARTIST);
            int albIdx = c.getColumnIndex(MediaStore.Audio.Media.ALBUM);
            int durIdx = c.getColumnIndex(MediaStore.Audio.Media.DURATION);
            while (c.moveToNext() && out.size() < 400) {
                long id = idIdx >= 0 ? c.getLong(idIdx) : 0L;
                if (id <= 0) continue;
                AutoBridge.TrackEntry e = new AutoBridge.TrackEntry();
                e.id = "ms_" + id;
                e.title = titleIdx >= 0 && c.getString(titleIdx) != null ? c.getString(titleIdx) : "Không rõ tên";
                e.artist = artIdx >= 0 && c.getString(artIdx) != null ? c.getString(artIdx) : "Không rõ nghệ sĩ";
                e.album = albIdx >= 0 && c.getString(albIdx) != null ? c.getString(albIdx) : "";
                e.durationMs = durIdx >= 0 ? c.getLong(durIdx) : 0L;
                e.uri = ContentUris.withAppendedId(uri, id).toString();
                out.add(e);
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private List<MediaBrowserCompat.MediaItem> buildChildren(String parentId) {
        List<MediaBrowserCompat.MediaItem> out = new ArrayList<>();
        if (ROOT_ID.equals(parentId)) {
            out.add(toBrowsableItem(NODE_ALL, "Tất cả bài hát", "Thư viện nhạc trên máy"));
            out.add(toBrowsableItem(NODE_FAV, "Yêu thích", "Các bài hát đã thả tim"));
            out.add(toBrowsableItem(NODE_PLAYLISTS, "Playlist", "Danh sách phát đã tạo"));
            out.add(toBrowsableItem(NODE_ARTISTS, "Nghệ sĩ", "Duyệt theo ca sĩ"));
            return out;
        }

        List<AutoBridge.TrackEntry> all = getEffectiveTracks();
        if (NODE_ALL.equals(parentId)) {
            int limit = Math.min(all.size(), 250);
            for (int i = 0; i < limit; i++) {
                out.add(toPlayableItem(all.get(i)));
            }
            return out;
        }

        if (NODE_FAV.equals(parentId)) {
            List<String> favs = AutoBridge.get().getFavoriteIdsCopy();
            for (AutoBridge.TrackEntry t : all) {
                if (favs.contains(t.id)) {
                    out.add(toPlayableItem(t));
                }
            }
            return out;
        }

        if (NODE_PLAYLISTS.equals(parentId)) {
            Map<String, List<String>> pls = AutoBridge.get().getPlaylistsCopy();
            for (Map.Entry<String, List<String>> e : pls.entrySet()) {
                out.add(toBrowsableItem("pl:" + e.getKey(), e.getKey(), e.getValue().size() + " bài hát"));
            }
            return out;
        }

        if (NODE_ARTISTS.equals(parentId)) {
            Map<String, Integer> counts = new LinkedHashMap<>();
            for (AutoBridge.TrackEntry t : all) {
                String art = t.artist != null && !t.artist.trim().isEmpty() ? t.artist.trim() : "Không rõ nghệ sĩ";
                Integer prev = counts.get(art);
                counts.put(art, prev == null ? 1 : prev + 1);
            }
            for (Map.Entry<String, Integer> e : counts.entrySet()) {
                out.add(toBrowsableItem("art:" + e.getKey(), e.getKey(), e.getValue() + " bài"));
                if (out.size() >= 150) break;
            }
            return out;
        }

        if (parentId.startsWith("pl:")) {
            String plName = parentId.substring(3);
            List<String> ids = AutoBridge.get().getPlaylistsCopy().get(plName);
            if (ids != null) {
                for (String id : ids) {
                    for (AutoBridge.TrackEntry t : all) {
                        if (id.equals(t.id)) {
                            out.add(toPlayableItem(t));
                            break;
                        }
                    }
                }
            }
            return out;
        }

        if (parentId.startsWith("art:")) {
            String artist = parentId.substring(4);
            for (AutoBridge.TrackEntry t : all) {
                String a = t.artist != null && !t.artist.trim().isEmpty() ? t.artist.trim() : "Không rõ nghệ sĩ";
                if (artist.equals(a)) {
                    out.add(toPlayableItem(t));
                }
            }
            return out;
        }

        return out;
    }

    private MediaBrowserCompat.MediaItem toBrowsableItem(String id, String title, String subtitle) {
        MediaDescriptionCompat desc = new MediaDescriptionCompat.Builder()
                .setMediaId(id)
                .setTitle(title)
                .setSubtitle(subtitle)
                .build();
        return new MediaBrowserCompat.MediaItem(desc, MediaBrowserCompat.MediaItem.FLAG_BROWSABLE);
    }

    private MediaBrowserCompat.MediaItem toPlayableItem(AutoBridge.TrackEntry t) {
        MediaDescriptionCompat.Builder b = new MediaDescriptionCompat.Builder()
                .setMediaId("song:" + t.id)
                .setTitle(t.title.isEmpty() ? "Không rõ tên" : t.title)
                .setSubtitle(t.artist.isEmpty() ? "Không rõ nghệ sĩ" : t.artist);
        if (t.artworkUrl != null && t.artworkUrl.startsWith("http")) {
            b.setIconUri(Uri.parse(t.artworkUrl));
        }
        return new MediaBrowserCompat.MediaItem(b.build(), MediaBrowserCompat.MediaItem.FLAG_PLAYABLE);
    }

    private void dispatchTransport(String action, String mediaId, long seekPosMs) {
        if (AutoBridge.get().isJsReady()) {
            AutoBridge.get().dispatchActionFromAuto(action, mediaId, seekPosMs);
            return;
        }
        handleFallbackAction(action, mediaId, seekPosMs);
    }

    private void handleFallbackAction(String action, String mediaId, long seekPosMs) {
        ioPool.execute(() -> {
            List<AutoBridge.TrackEntry> tracks = getEffectiveTracks();
            if ("playMediaId".equals(action) && mediaId != null) {
                String cleanId = mediaId.startsWith("song:") ? mediaId.substring(5) : mediaId;
                for (AutoBridge.TrackEntry t : tracks) {
                    if (cleanId.equals(t.id)) {
                        playFallbackTrack(t);
                        return;
                    }
                }
            } else if ("play".equals(action) || "togglePlay".equals(action)) {
                if (fallbackPlayer != null) {
                    if (fallbackPlayer.isPlaying()) {
                        fallbackPlayer.pause();
                        updateFallbackSnapshot(false);
                    } else {
                        fallbackPlayer.start();
                        updateFallbackSnapshot(true);
                    }
                    return;
                }
                if (!tracks.isEmpty()) {
                    playFallbackTrack(tracks.get(0));
                }
            } else if ("pause".equals(action)) {
                if (fallbackPlayer != null && fallbackPlayer.isPlaying()) {
                    fallbackPlayer.pause();
                    updateFallbackSnapshot(false);
                }
            } else if ("next".equals(action) || "prev".equals(action)) {
                if (tracks.isEmpty()) return;
                int idx = 0;
                for (int i = 0; i < tracks.size(); i++) {
                    if (tracks.get(i).id.equals(fallbackSongId)) {
                        idx = i;
                        break;
                    }
                }
                int nextIdx = "next".equals(action)
                        ? (idx + 1) % tracks.size()
                        : (idx - 1 + tracks.size()) % tracks.size();
                playFallbackTrack(tracks.get(nextIdx));
            } else if ("seek".equals(action) && fallbackPlayer != null && seekPosMs >= 0) {
                try {
                    fallbackPlayer.seekTo((int) seekPosMs);
                    updateFallbackSnapshot(fallbackPlayer.isPlaying());
                } catch (Exception ignored) {
                }
            }
        });
    }

    private synchronized void playFallbackTrack(AutoBridge.TrackEntry t) {
        if (t.uri == null || t.uri.isEmpty()) return;
        releaseFallbackPlayer();
        try {
            MediaPlayer mp = new MediaPlayer();
            mp.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build());
            mp.setDataSource(getApplicationContext(), Uri.parse(t.uri));
            mp.prepare();
            mp.setOnCompletionListener(player -> handleFallbackAction("next", "", -1));
            mp.start();
            fallbackPlayer = mp;
            fallbackActive = true;
            fallbackSongId = t.id;

            AutoBridge.StateSnapshot snap = new AutoBridge.StateSnapshot();
            snap.songId = t.id;
            snap.title = t.title;
            snap.artist = t.artist;
            snap.album = t.album;
            snap.coverUri = t.uri;
            snap.artworkUrl = t.artworkUrl;
            snap.durationMs = mp.getDuration();
            snap.positionMs = 0L;
            snap.isPlaying = true;
            AutoBridge.get().updatePlayback(snap);
        } catch (Exception ignored) {
        }
    }

    private synchronized void updateFallbackSnapshot(boolean playing) {
        if (!fallbackActive || fallbackPlayer == null) return;
        AutoBridge.StateSnapshot snap = AutoBridge.get().getPlaybackCopy();
        snap.isPlaying = playing;
        try {
            snap.positionMs = fallbackPlayer.getCurrentPosition();
        } catch (Exception ignored) {
        }
        AutoBridge.get().updatePlayback(snap);
    }

    private synchronized void releaseFallbackPlayer() {
        fallbackActive = false;
        if (fallbackPlayer != null) {
            try {
                fallbackPlayer.stop();
            } catch (Exception ignored) {
            }
            try {
                fallbackPlayer.release();
            } catch (Exception ignored) {
            }
            fallbackPlayer = null;
        }
    }

    private class SessionCallback extends MediaSessionCompat.Callback {
        @Override
        public void onPlay() {
            dispatchTransport("play", "", -1);
        }

        @Override
        public void onPause() {
            dispatchTransport("pause", "", -1);
        }

        @Override
        public void onSkipToNext() {
            dispatchTransport("next", "", -1);
        }

        @Override
        public void onSkipToPrevious() {
            dispatchTransport("prev", "", -1);
        }

        @Override
        public void onSeekTo(long pos) {
            dispatchTransport("seek", "", pos);
        }

        @Override
        public void onStop() {
            dispatchTransport("pause", "", -1);
        }

        @Override
        public void onPlayFromMediaId(String mediaId, Bundle extras) {
            dispatchTransport("playMediaId", mediaId == null ? "" : mediaId, -1);
        }

        @Override
        public void onPlayFromSearch(String query, Bundle extras) {
            ioPool.execute(() -> {
                String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
                for (AutoBridge.TrackEntry t : getEffectiveTracks()) {
                    String hay = (t.title + " " + t.artist).toLowerCase(Locale.ROOT);
                    if (q.isEmpty() || hay.contains(q)) {
                        dispatchTransport("playMediaId", "song:" + t.id, -1);
                        return;
                    }
                }
            });
        }

        @Override
        public void onCustomAction(String action, Bundle extras) {
            if (ACTION_FAV.equals(action)) {
                dispatchTransport("fav", "", -1);
            } else if (ACTION_EXTRA.equals(action)) {
                AutoBridge.StateSnapshot st = AutoBridge.get().getPlaybackCopy();
                dispatchTransport("repeat".equals(st.notifExtra) ? "repeat" : "shuffle", "", -1);
            }
        }
    }

    @Override
    public void onConnectionChanged(boolean connected, String reason) {
        refreshSessionAndNotification();
    }

    @Override
    public void onActionFromAuto(String action, String mediaId, long seekPosMs) {
        // Handled by AndroidAutoPlugin -> WebView JS
    }

    @Override
    public void onPlaybackSnapshotUpdated() {
        refreshSessionAndNotification();
    }

    @Override
    public void onLibraryUpdated() {
        mainHandler.post(() -> {
            notifyChildrenChanged(ROOT_ID);
            notifyChildrenChanged(NODE_ALL);
            notifyChildrenChanged(NODE_FAV);
            notifyChildrenChanged(NODE_PLAYLISTS);
            notifyChildrenChanged(NODE_ARTISTS);
        });
    }

    @Override
    public void onWynArtUpdated() {
        refreshSessionAndNotification();
    }

    private void refreshSessionAndNotification() {
        ioPool.execute(() -> {
            AutoBridge.StateSnapshot st = AutoBridge.get().getPlaybackCopy();
            boolean useWyn = (st.capAlways || (st.capEnabled && AutoBridge.get().isAaConnected()));
            Bitmap wynSq = useWyn ? AutoBridge.get().decodeWynSquare() : null;
            Bitmap wynBand = useWyn ? AutoBridge.get().decodeWynBand() : null;

            Bitmap trackCover = resolveTrackCoverBitmap(st);
            Bitmap sqArt = wynSq != null ? wynSq : trackCover;
            Bitmap bandArt = wynBand != null ? wynBand : sqArt;

            String title = st.title != null && !st.title.isEmpty() ? st.title : "Amusic";
            String artistText = (st.lockLyrics && st.lyricLine != null && !st.lyricLine.isEmpty())
                    ? st.lyricLine
                    : (st.artist != null && !st.artist.isEmpty() ? st.artist : "Sẵn sàng phát nhạc");

            long actions = PlaybackStateCompat.ACTION_PLAY
                    | PlaybackStateCompat.ACTION_PAUSE
                    | PlaybackStateCompat.ACTION_PLAY_PAUSE
                    | PlaybackStateCompat.ACTION_SKIP_TO_NEXT
                    | PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS
                    | PlaybackStateCompat.ACTION_SEEK_TO
                    | PlaybackStateCompat.ACTION_STOP;

            int pbState = st.isPlaying
                    ? PlaybackStateCompat.STATE_PLAYING
                    : (st.songId != null && !st.songId.isEmpty()
                    ? PlaybackStateCompat.STATE_PAUSED
                    : PlaybackStateCompat.STATE_NONE);

            PlaybackStateCompat.Builder pb = new PlaybackStateCompat.Builder()
                    .setActions(actions)
                    .setState(pbState, Math.max(0L, st.positionMs), st.isPlaying ? 1.0f : 0.0f);

            pb.addCustomAction(new PlaybackStateCompat.CustomAction.Builder(
                    ACTION_FAV,
                    st.isFav ? "Bỏ yêu thích" : "Yêu thích",
                    st.isFav ? R.drawable.ic_n_heart_on : R.drawable.ic_n_heart_off
            ).build());

            if ("repeat".equals(st.notifExtra)) {
                int repIcon = "one".equals(st.repeatMode)
                        ? R.drawable.ic_n_repeat_one
                        : ("all".equals(st.repeatMode) ? R.drawable.ic_n_repeat_all : R.drawable.ic_n_repeat_off);
                pb.addCustomAction(new PlaybackStateCompat.CustomAction.Builder(
                        ACTION_EXTRA,
                        "Lặp lại",
                        repIcon
                ).build());
            } else {
                pb.addCustomAction(new PlaybackStateCompat.CustomAction.Builder(
                        ACTION_EXTRA,
                        "Ngẫu nhiên",
                        st.shuffle ? R.drawable.ic_n_shuffle_on : R.drawable.ic_n_shuffle_off
                ).build());
            }

            MediaMetadataCompat.Builder mb = new MediaMetadataCompat.Builder()
                    .putString(MediaMetadataCompat.METADATA_KEY_MEDIA_ID, st.songId == null ? "" : st.songId)
                    .putString(MediaMetadataCompat.METADATA_KEY_TITLE, title)
                    .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, artistText)
                    .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, st.album == null ? "" : st.album)
                    .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, Math.max(0L, st.durationMs))
                    .putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, sqArt)
                    .putBitmap(MediaMetadataCompat.METADATA_KEY_DISPLAY_ICON, bandArt);

            Notification notification = buildNotification(title, artistText, st, bandArt);

            mainHandler.post(() -> {
                if (mediaSession == null) return;
                mediaSession.setMetadata(mb.build());
                mediaSession.setPlaybackState(pb.build());
                mediaSession.setActive(st.isPlaying || (st.songId != null && !st.songId.isEmpty()));

                if (st.isPlaying) {
                    try {
                        startForeground(NOTIF_ID, notification);
                    } catch (Exception ignored) {
                        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
                        if (nm != null) nm.notify(NOTIF_ID, notification);
                    }
                } else if (st.songId != null && !st.songId.isEmpty()) {
                    NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
                    if (nm != null) nm.notify(NOTIF_ID, notification);
                    stopForegroundSafe(false);
                } else {
                    stopForegroundSafe(true);
                }
            });
        });
    }

    private Notification buildNotification(String title, String subtitle, AutoBridge.StateSnapshot st, Bitmap largeIcon) {
        Intent openIntent = new Intent(this, MainActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent contentPi = PendingIntent.getActivity(
                this, 0, openIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        PendingIntent favPi = serviceActionPi(ACTION_FAV, 1);
        PendingIntent prevPi = serviceActionPi(ACTION_PREV, 2);
        PendingIntent playPausePi = serviceActionPi(ACTION_PLAY_PAUSE, 3);
        PendingIntent nextPi = serviceActionPi(ACTION_NEXT, 4);
        PendingIntent extraPi = serviceActionPi(ACTION_EXTRA, 5);

        int extraIcon;
        String extraTitle;
        if ("repeat".equals(st.notifExtra)) {
            extraTitle = "Lặp lại";
            extraIcon = "one".equals(st.repeatMode)
                    ? R.drawable.ic_n_repeat_one
                    : ("all".equals(st.repeatMode) ? R.drawable.ic_n_repeat_all : R.drawable.ic_n_repeat_off);
        } else {
            extraTitle = "Ngẫu nhiên";
            extraIcon = st.shuffle ? R.drawable.ic_n_shuffle_on : R.drawable.ic_n_shuffle_off;
        }

        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_music)
                .setContentTitle(title)
                .setContentText(subtitle)
                .setLargeIcon(largeIcon)
                .setContentIntent(contentPi)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setOnlyAlertOnce(true)
                .setOngoing(st.isPlaying)
                .addAction(st.isFav ? R.drawable.ic_n_heart_on : R.drawable.ic_n_heart_off, "Yêu thích", favPi)
                .addAction(R.drawable.ic_n_prev, "Bài trước", prevPi)
                .addAction(st.isPlaying ? R.drawable.ic_n_pause : R.drawable.ic_n_play,
                        st.isPlaying ? "Tạm dừng" : "Phát", playPausePi)
                .addAction(R.drawable.ic_n_next, "Bài tiếp", nextPi)
                .addAction(extraIcon, extraTitle, extraPi)
                .setStyle(new androidx.media.app.NotificationCompat.MediaStyle()
                        .setMediaSession(mediaSession.getSessionToken())
                        .setShowActionsInCompactView(1, 2, 3))
                .build();
    }

    private PendingIntent serviceActionPi(String action, int reqCode) {
        Intent i = new Intent(this, MusicService.class);
        i.setAction(action);
        return PendingIntent.getService(
                this,
                reqCode,
                i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );
    }

    private Bitmap resolveTrackCoverBitmap(AutoBridge.StateSnapshot st) {
        String key = (st.coverUri != null && !st.coverUri.isEmpty()) ? st.coverUri : st.artworkUrl;
        if (key == null) key = "";
        synchronized (coverCacheLock) {
            if (key.equals(cachedCoverKey) && cachedCoverBitmap != null && !cachedCoverBitmap.isRecycled()) {
                return cachedCoverBitmap;
            }
        }
        Bitmap loaded = null;
        if (st.coverUri != null && !st.coverUri.isEmpty()) {
            MediaMetadataRetriever mmr = new MediaMetadataRetriever();
            try {
                mmr.setDataSource(getApplicationContext(), Uri.parse(st.coverUri));
                byte[] pic = mmr.getEmbeddedPicture();
                if (pic != null && pic.length > 0) {
                    loaded = BitmapFactory.decodeByteArray(pic, 0, pic.length);
                }
            } catch (Exception ignored) {
            } finally {
                try {
                    mmr.release();
                } catch (Exception ignored) {
                }
            }
        }
        if (loaded == null && st.artworkUrl != null && st.artworkUrl.startsWith("http")) {
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(st.artworkUrl).openConnection();
                conn.setConnectTimeout(6000);
                conn.setReadTimeout(6000);
                conn.setRequestProperty("User-Agent", "Mozilla/5.0");
                if (conn.getResponseCode() == 200) {
                    try (InputStream is = conn.getInputStream()) {
                        loaded = BitmapFactory.decodeStream(is);
                    }
                }
            } catch (Exception ignored) {
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        if (loaded == null) loaded = getDefaultArtBitmap();
        synchronized (coverCacheLock) {
            cachedCoverKey = key;
            cachedCoverBitmap = loaded;
        }
        return loaded;
    }

    private synchronized Bitmap getDefaultArtBitmap() {
        if (defaultArtBitmap != null && !defaultArtBitmap.isRecycled()) return defaultArtBitmap;
        Bitmap bmp = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Paint bg = new Paint();
        bg.setShader(new LinearGradient(0, 0, 512, 512, 0xFF1A1F2E, 0xFF090B10, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, 512, 512, bg);
        Paint accent = new Paint();
        accent.setShader(new LinearGradient(120, 120, 392, 392, 0xFFFF7A18, 0xFFFF3D81, Shader.TileMode.CLAMP));
        c.drawCircle(256, 256, 130, accent);
        defaultArtBitmap = bmp;
        return bmp;
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null && nm.getNotificationChannel(CHANNEL_ID) == null) {
                NotificationChannel ch = new NotificationChannel(
                        CHANNEL_ID,
                        "Phát nhạc Amusic",
                        NotificationManager.IMPORTANCE_LOW
                );
                ch.setShowBadge(false);
                ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
                nm.createNotificationChannel(ch);
            }
        }
    }

    private void stopForegroundSafe(boolean removeNotification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(removeNotification ? STOP_FOREGROUND_REMOVE : STOP_FOREGROUND_DETACH);
        } else {
            stopForeground(removeNotification);
        }
    }
}
