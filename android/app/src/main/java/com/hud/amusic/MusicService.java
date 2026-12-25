package com.hud.amusic;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.UiModeManager;
import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.PowerManager;
import android.provider.MediaStore;
import android.support.v4.media.MediaBrowserCompat;
import android.support.v4.media.MediaDescriptionCompat;
import android.support.v4.media.MediaMetadataCompat;
import android.support.v4.media.session.MediaSessionCompat;
import android.support.v4.media.session.PlaybackStateCompat;
import android.view.KeyEvent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.car.app.connection.CarConnection;
import androidx.core.app.NotificationCompat;
import androidx.lifecycle.Observer;
import androidx.media.MediaBrowserServiceCompat;
import androidx.media.session.MediaButtonReceiver;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MusicService extends MediaBrowserServiceCompat implements AutoBridge.Listener {
    public static final String CHANNEL_ID = "amusic_playback";
    public static final int NOTIF_ID = 4101;

    public static final String ACTION_PLAY_PAUSE = "com.hud.amusic.ACTION_PLAY_PAUSE";
    public static final String ACTION_NEXT = "com.hud.amusic.ACTION_NEXT";
    public static final String ACTION_PREV = "com.hud.amusic.ACTION_PREV";
    public static final String ACTION_FAV = "com.hud.amusic.ACTION_FAV";
    public static final String ACTION_SHUFFLE = "com.hud.amusic.ACTION_SHUFFLE";
    public static final String ACTION_REPEAT = "com.hud.amusic.ACTION_REPEAT";
    public static final String ACTION_EXTRA = "com.hud.amusic.ACTION_EXTRA";
    public static final String ACTION_SPEED_FULL = "com.hud.amusic.ACTION_SPEED_FULL";
    public static final String ACTION_STOP_SERVICE = "com.hud.amusic.ACTION_STOP";

    private static final String ROOT_ID = "root";
    private static final String NODE_ALL = "node:all";
    private static final String NODE_FAV = "node:fav";
    private static final String NODE_ONLINE = "node:online";
    private static final String NODE_PLAYLISTS = "node:playlists";
    private static final String NODE_ALBUMS = "node:albums";
    private static final String NODE_ARTISTS = "node:artists";
    private static final String NODE_FOLDERS = "node:folders";
    private static final String NODE_RADIO = "node:radio";
    private static final String NODE_QUEUE = "node:queue";
    private static final int PAGE_SIZE = 70;
    private static final int DIRECT_ITEM_LIMIT = 90;

    private static volatile boolean foregroundActive = false;

    public static boolean isForegroundActive() {
        return foregroundActive;
    }

    private MediaSessionCompat mediaSession;
    private Handler mainHandler;
    private ExecutorService ioPool;
    private ExecutorService sessionPool;
    private final AtomicInteger refreshSeq = new AtomicInteger(0);
    private MediaPlayer fallbackPlayer;
    private volatile boolean fallbackActive = false;
    private volatile boolean fallbackPreparing = false;
    private volatile String fallbackSongId = "";
    private volatile String activeFallbackContextId = "";
    private volatile Runnable pendingVerifyTask = null;
    private volatile String lastErrorMessage = "";
    private final Random random = new Random();

    private final ConcurrentHashMap<String, String> browsedContextBySongId = new ConcurrentHashMap<>();

    // Cached session / notification signatures to avoid sending bitmaps on every 500ms position tick
    private String lastMetaSig = "";
    private String lastNotifSig = "";
    private MediaMetadataCompat cachedSessionMeta = null;
    private Notification cachedNotif = null;

    private AudioManager audioManager;
    private AudioFocusRequest focusRequest;
    private volatile boolean holdingAudioFocus = false;
    private BroadcastReceiver audioMuteReceiver;
    private volatile boolean pausedByMute = false;
    private volatile boolean lastSystemMusicMuted = false;
    private final AudioManager.OnAudioFocusChangeListener focusChangeListener = focusChange -> {
        if (focusChange == AudioManager.AUDIOFOCUS_LOSS
                || focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
            if (fallbackActive && fallbackPlayer != null) {
                try {
                    if (fallbackPlayer.isPlaying()) {
                        fallbackPlayer.pause();
                        updateFallbackSnapshot(false);
                    }
                } catch (Exception ignored) {
                }
            }
        }
    };

    private PowerManager.WakeLock wakeLock;
    private volatile long lastWakeLockAcquireMs = 0L;
    private final Object coverCacheLock = new Object();
    private String cachedCoverKey = "";
    private Bitmap cachedCoverBitmap = null;
    private Bitmap defaultArtBitmap = null;

    private CarConnection carConnection;
    private Observer<Integer> carConnectionObserver;
    private BroadcastReceiver carModeReceiver;
    private volatile boolean wasAaConnected = false;
    private Runnable pendingDisconnectTask = null;
    private Runnable pendingConnectHudTask = null;
    private final List<AutoBridge.TrackEntry> fallbackStoreTracks = new ArrayList<>();

    private boolean isSystemCarModeActive() {
        try {
            UiModeManager ui = (UiModeManager) getSystemService(Context.UI_MODE_SERVICE);
            return ui != null && ui.getCurrentModeType() == Configuration.UI_MODE_TYPE_CAR;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private boolean isCarConnectionLive() {
        try {
            if (carConnection != null) {
                Integer type = carConnection.getType().getValue();
                if (type != null) {
                    return type != CarConnection.CONNECTION_TYPE_NOT_CONNECTED;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private boolean isLiveCarConnected() {
        return isCarConnectionLive() || isSystemCarModeActive();
    }

    private final Runnable carWatchdogRunnable = new Runnable() {
        @Override
        public void run() {
            boolean uiCar = isSystemCarModeActive();
            boolean carConn = isCarConnectionLive();
            if (!uiCar && !carConn) {
                if (AutoBridge.get().isAaConnected()) {
                    AutoBridge.get().updateAllConnectionSignals(false, false, false, false, "watchdog-disconnected");
                } else if (wasAaConnected || DimActivity.isVisible()) {
                    onConnectionChanged(false, "watchdog-disconnected");
                }
                return;
            }
            if (mainHandler != null && (wasAaConnected || AutoBridge.get().isAaConnected() || DimActivity.isVisible())) {
                mainHandler.postDelayed(this, 2000L);
            }
        }
    };

    private static class LrcItem {
        final long timeMs;
        final String text;
        LrcItem(long timeMs, String text) {
            this.timeMs = timeMs;
            this.text = text;
        }
    }

    private static final Pattern LRC_LINE_PATTERN = Pattern.compile("\\[(\\d{1,3}):(\\d{2})(?:[.:](\\d{1,3}))?\\]");
    private String cachedLrcSource = "";
    private List<LrcItem> cachedLrcItems = Collections.emptyList();
    private volatile String lastDispatchedLyric = "";

    private String resolveEffectiveLrc(AutoBridge.StateSnapshot st) {
        if (st == null) return "";
        if (st.lrcText != null && !st.lrcText.isEmpty()) return st.lrcText;
        if (st.songId != null && !st.songId.isEmpty()) {
            String cached = AutoBridge.get().getTrackLyrics(st.songId);
            if (cached != null && !cached.isEmpty()) return cached;
        }
        return "";
    }

    private final Runnable lyricTicker = new Runnable() {
        @Override
        public void run() {
            AutoBridge.StateSnapshot st = AutoBridge.get().getPlaybackCopy();
            String rawLrc = resolveEffectiveLrc(st);
            if (!st.isPlaying || !st.lockLyrics || rawLrc.isEmpty() || st.fromFallback) {
                return;
            }
            long effPos = st.positionMs;
            if (st.updatedAtMs > 0L) {
                long delta = Math.max(0L, System.currentTimeMillis() - st.updatedAtMs);
                if (delta > 250L && delta < 3600000L) {
                    effPos += delta;
                    if (st.durationMs > 0L && effPos > st.durationMs) {
                        effPos = st.durationMs;
                    }
                }
            }
            String nextLine = computeActiveLyricLine(rawLrc, effPos + st.lyricOffsetMs, st.notifPinyin);
            if (!nextLine.equals(lastDispatchedLyric)) {
                refreshSessionAndNotification();
            }
            if (mainHandler != null) {
                mainHandler.postDelayed(this, 500L);
            }
        }
    };

    private final Runnable fallbackTicker = new Runnable() {
        @Override
        public void run() {
            if (fallbackActive && fallbackPlayer != null) {
                try {
                    if (fallbackPlayer.isPlaying()) {
                        updateFallbackSnapshot(true);
                        mainHandler.postDelayed(this, 500L);
                    }
                } catch (Exception ignored) {
                }
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        AutoBridge.get().init(getApplicationContext());
        mainHandler = new Handler(Looper.getMainLooper());
        ioPool = Executors.newCachedThreadPool();
        sessionPool = Executors.newSingleThreadExecutor();
        audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);

        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Amusic::PlaybackLock");
                wakeLock.setReferenceCounted(false);
            }
        } catch (Exception ignored) {
        }

        createNotificationChannel();

        mediaSession = new MediaSessionCompat(this, "AmusicSession");
        mediaSession.setFlags(
                MediaSessionCompat.FLAG_HANDLES_MEDIA_BUTTONS
                        | MediaSessionCompat.FLAG_HANDLES_TRANSPORT_CONTROLS
        );
        mediaSession.setCallback(new SessionCallback());
        setSessionToken(mediaSession.getSessionToken());

        HudCaptureManager.get(getApplicationContext());
        AutoBridge.get().addListener(this);
        observeCarConnection();
        registerMuteReceiver();
        if (AutoBridge.get().isAaConnected()) {
            wasAaConnected = true;
            triggerAutoHudOnConnect();
            if (mainHandler != null) {
                mainHandler.removeCallbacks(carWatchdogRunnable);
                mainHandler.postDelayed(carWatchdogRunnable, 2000L);
            }
        }
        refreshSessionAndNotification();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (mediaSession != null) {
            try {
                MediaButtonReceiver.handleIntent(mediaSession, intent);
            } catch (Exception ignored) {
            }
        }
        String act = intent != null ? intent.getAction() : null;
        if (ACTION_STOP_SERVICE.equals(act)) {
            DimActivity.finishIfRunning();
            LocalMusicPlugin.stopAllNativePlayback();
            stopAutoHudAndTrafficApps(AutoBridge.get().getPlaybackCopy(), null);
            cancelPendingVerify();
            releaseFallbackPlayer();
            abandonAudioFocus();
            releaseWakeLock();
            stopForegroundSafe(true);
            stopSelf();
            return START_NOT_STICKY;
        }

        // Satisfy Android O+ startForegroundService() contract synchronously even during brief track transitions
        AutoBridge.StateSnapshot st = AutoBridge.get().getPlaybackCopy();
        boolean hasTrack = st.songId != null && !st.songId.isEmpty();
        if (!foregroundActive && (st.isPlaying || hasTrack || fallbackActive || AutoBridge.get().isAaConnected())) {
            try {
                String title = st.title != null && !st.title.isEmpty() ? st.title : "Amusic";
                String sub = st.artist != null && !st.artist.isEmpty() ? st.artist : "Đang phát nhạc";
                if (st.lockLyrics) {
                    String quickLyric = safe(st.lyricLine);
                    if (quickLyric.isEmpty()) {
                        String rawLrc = resolveEffectiveLrc(st);
                        if (!rawLrc.isEmpty()) {
                            quickLyric = computeActiveLyricLine(rawLrc, st.positionMs + st.lyricOffsetMs, st.notifPinyin);
                        }
                    }
                    if (!quickLyric.isEmpty()) {
                        sub = quickLyric;
                    }
                }
                Notification quick = cachedNotif != null ? cachedNotif : buildNotification(title, sub, st, null);
                startForegroundMedia(quick);
                foregroundActive = true;
            } catch (Throwable ignored) {
            }
            refreshSessionAndNotification();
        }

        if (act != null) {
            if (ACTION_PLAY_PAUSE.equals(act)) {
                pausedByMute = false;
                dispatchTransport("togglePlay", "", -1);
            } else if (ACTION_NEXT.equals(act)) {
                pausedByMute = false;
                dispatchTransport("next", "", -1);
            } else if (ACTION_PREV.equals(act)) {
                pausedByMute = false;
                dispatchTransport("prev", "", -1);
            } else if (ACTION_FAV.equals(act)) {
                dispatchTransport("fav", "", -1);
            } else if (ACTION_SHUFFLE.equals(act)) {
                dispatchTransport("shuffle", "", -1);
            } else if (ACTION_REPEAT.equals(act)) {
                dispatchTransport("repeat", "", -1);
            } else if (ACTION_EXTRA.equals(act)) {
                dispatchTransport("repeat".equals(st.notifExtra) ? "repeat" : "shuffle", "", -1);
            }
        }
        return st.isPlaying ? START_STICKY : START_NOT_STICKY;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        if (!AutoBridge.get().isAaConnected()) {
            DimActivity.finishIfRunning();
            AutoBridge.StateSnapshot st = AutoBridge.get().getPlaybackCopy();
            stopAutoHudAndTrafficApps(st, null);
            if (!st.isPlaying && !fallbackActive) {
                stopForegroundSafe(true);
                stopSelf();
            }
        }
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        foregroundActive = false;
        cancelPendingVerify();
        if (!AutoBridge.get().isAaConnected()) {
            DimActivity.finishIfRunning();
            stopAutoHudAndTrafficApps(AutoBridge.get().getPlaybackCopy(), null);
        }
        if (mainHandler != null) {
            mainHandler.removeCallbacks(fallbackTicker);
            mainHandler.removeCallbacks(lyricTicker);
            mainHandler.removeCallbacks(carWatchdogRunnable);
            if (pendingDisconnectTask != null) {
                mainHandler.removeCallbacks(pendingDisconnectTask);
                pendingDisconnectTask = null;
            }
            if (pendingConnectHudTask != null) {
                mainHandler.removeCallbacks(pendingConnectHudTask);
                pendingConnectHudTask = null;
            }
        }
        AutoBridge.get().removeListener(this);
        unregisterMuteReceiver();
        if (carModeReceiver != null) {
            try {
                unregisterReceiver(carModeReceiver);
            } catch (Exception ignored) {
            }
            carModeReceiver = null;
        }
        if (carConnection != null && carConnectionObserver != null) {
            try {
                carConnection.getType().removeObserver(carConnectionObserver);
            } catch (Exception ignored) {
            }
        }
        releaseFallbackPlayer();
        abandonAudioFocus();
        releaseWakeLock();
        if (mediaSession != null) {
            try {
                mediaSession.setActive(false);
                mediaSession.release();
            } catch (Exception ignored) {
            }
        }
        if (sessionPool != null) sessionPool.shutdownNow();
        if (ioPool != null) ioPool.shutdownNow();
        super.onDestroy();
    }

    private void observeCarConnection() {
        try {
            carConnection = new CarConnection(this);
            carConnectionObserver = type -> {
                boolean connected = type != null && type != CarConnection.CONNECTION_TYPE_NOT_CONNECTED;
                boolean uiCar = isSystemCarModeActive();
                String label = "disconnected";
                if (type != null) {
                    if (type == CarConnection.CONNECTION_TYPE_NATIVE) label = "car-native";
                    else if (type == CarConnection.CONNECTION_TYPE_PROJECTION) label = "android-auto";
                }
                AutoBridge.get().updateAllConnectionSignals(connected, uiCar, null, null, label);
                if (!connected && uiCar && mainHandler != null) {
                    mainHandler.removeCallbacks(carWatchdogRunnable);
                    mainHandler.postDelayed(carWatchdogRunnable, 400L);
                }
            };
            carConnection.getType().observeForever(carConnectionObserver);
        } catch (Exception ignored) {
        }

        try {
            UiModeManager ui = (UiModeManager) getSystemService(Context.UI_MODE_SERVICE);
            if (ui != null && ui.getCurrentModeType() == Configuration.UI_MODE_TYPE_CAR) {
                AutoBridge.get().updateUiModeCar(true, "ui-mode-car");
            }
        } catch (Exception ignored) {
        }

        try {
            carModeReceiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    if (intent == null) return;
                    String act = intent.getAction();
                    if (UiModeManager.ACTION_ENTER_CAR_MODE.equals(act)) {
                        AutoBridge.get().updateUiModeCar(true, "ui-mode-enter");
                    } else if (UiModeManager.ACTION_EXIT_CAR_MODE.equals(act)) {
                        boolean carConn = isCarConnectionLive();
                        AutoBridge.get().updateAllConnectionSignals(carConn, Boolean.FALSE, Boolean.FALSE, null, "ui-mode-exit");
                        if (carConn && mainHandler != null) {
                            mainHandler.removeCallbacks(carWatchdogRunnable);
                            mainHandler.postDelayed(carWatchdogRunnable, 400L);
                        }
                    }
                }
            };
            IntentFilter filter = new IntentFilter();
            filter.addAction(UiModeManager.ACTION_ENTER_CAR_MODE);
            filter.addAction(UiModeManager.ACTION_EXIT_CAR_MODE);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(carModeReceiver, filter, Context.RECEIVER_EXPORTED);
            } else {
                registerReceiver(carModeReceiver, filter);
            }
        } catch (Exception ignored) {
        }
    }

    private boolean isFallbackActuallyPlaying() {
        try {
            return fallbackActive && fallbackPlayer != null && fallbackPlayer.isPlaying();
        } catch (Exception ignored) {
            return false;
        }
    }

    private void registerMuteReceiver() {
        try {
            if (audioManager != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                lastSystemMusicMuted = audioManager.isStreamMute(AudioManager.STREAM_MUSIC);
            }
        } catch (Throwable ignored) {
        }
        try {
            audioMuteReceiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    if (intent == null) return;
                    String act = intent.getAction();
                    if ("android.media.STREAM_MUTE_CHANGED_ACTION".equals(act)) {
                        int stream = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1);
                        if (stream == AudioManager.STREAM_MUSIC) {
                            boolean muted = intent.getBooleanExtra("android.media.EXTRA_STREAM_VOLUME_MUTED", false);
                            handleSystemMuteStateChanged(muted);
                        }
                    } else if ("android.media.VOLUME_CHANGED_ACTION".equals(act)) {
                        int stream = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1);
                        if (stream != AudioManager.STREAM_MUSIC) return;
                        int val = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_VALUE", -1);
                        int prev = intent.getIntExtra("android.media.EXTRA_PREV_VOLUME_STREAM_VALUE", -1);
                        boolean sysMuted = false;
                        try {
                            if (audioManager != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                                sysMuted = audioManager.isStreamMute(AudioManager.STREAM_MUSIC);
                            }
                        } catch (Throwable ignored) {
                        }
                        if (sysMuted) {
                            handleSystemMuteStateChanged(true);
                        } else if (val == 0 && prev > 1) {
                            handleSystemMuteStateChanged(true);
                        } else if (val > 0 && (pausedByMute || lastSystemMusicMuted)) {
                            handleSystemMuteStateChanged(false);
                        }
                    }
                }
            };
            IntentFilter filter = new IntentFilter();
            filter.addAction("android.media.STREAM_MUTE_CHANGED_ACTION");
            filter.addAction("android.media.VOLUME_CHANGED_ACTION");
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(audioMuteReceiver, filter, Context.RECEIVER_EXPORTED);
            } else {
                registerReceiver(audioMuteReceiver, filter);
            }
        } catch (Exception ignored) {
        }
    }

    private void unregisterMuteReceiver() {
        if (audioMuteReceiver != null) {
            try {
                unregisterReceiver(audioMuteReceiver);
            } catch (Exception ignored) {
            }
            audioMuteReceiver = null;
        }
    }

    private void handleSystemMuteStateChanged(boolean muted) {
        if (muted == lastSystemMusicMuted) {
            return;
        }
        lastSystemMusicMuted = muted;
        AutoBridge.StateSnapshot st = AutoBridge.get().getPlaybackCopy();
        boolean currentlyPlaying = st.isPlaying || isFallbackActuallyPlaying();
        if (muted) {
            if (currentlyPlaying) {
                pausedByMute = true;
                dispatchTransport("pause", "", -1);
            }
        } else {
            if (pausedByMute && !currentlyPlaying) {
                pausedByMute = false;
                dispatchTransport("play", "", -1);
            } else {
                pausedByMute = false;
            }
        }
    }

    private boolean isCarPackage(String pkg) {
        if (pkg == null) return false;
        String lower = pkg.toLowerCase(Locale.ROOT);
        return lower.contains("gearhead")
                || lower.contains("projection")
                || lower.contains("android.car")
                || lower.contains("automotive")
                || lower.contains("com.android.car");
    }

    @Nullable
    @Override
    public BrowserRoot onGetRoot(@NonNull String clientPackageName, int clientUid, @Nullable Bundle rootHints) {
        AutoBridge.get().init(getApplicationContext());
        if (isCarPackage(clientPackageName)) {
            boolean uiCar = isSystemCarModeActive();
            boolean carConn = isCarConnectionLive();
            boolean liveCar = uiCar || carConn;
            if (liveCar) {
                boolean wasAlreadyConnected = AutoBridge.get().isAaConnected();
                if (mainHandler != null && pendingDisconnectTask != null) {
                    mainHandler.removeCallbacks(pendingDisconnectTask);
                    pendingDisconnectTask = null;
                }
                AutoBridge.get().updateAllConnectionSignals(
                        carConn ? Boolean.TRUE : null,
                        uiCar ? Boolean.TRUE : null,
                        Boolean.TRUE,
                        Boolean.TRUE,
                        "browser:" + clientPackageName
                );
                if (AutoBridge.get().isAaConnected()) {
                    wasAaConnected = true;
                    acquireWakeLock();
                    if (!wasAlreadyConnected || !HudCaptureManager.get(getApplicationContext()).isCapturing()) {
                        triggerAutoHudOnConnect();
                    }
                }
            } else {
                // Background probe by Android Auto (gearhead) while NOT connected to any car:
                // return BrowserRoot normally, but do NOT mark connected or auto-launch speed app.
                AutoBridge.get().setCarBrowserBound(false, "browser-bg-probe");
            }
        }
        Bundle extras = new Bundle();
        extras.putBoolean("android.media.browse.SEARCH_SUPPORTED", true);
        extras.putBoolean("android.media.browse.CONTENT_STYLE_SUPPORTED", true);
        extras.putInt("android.media.browse.CONTENT_STYLE_BROWSABLE_HINT", 1);
        extras.putInt("android.media.browse.CONTENT_STYLE_PLAYABLE_HINT", 1);
        return new BrowserRoot(ROOT_ID, extras);
    }

    @Override
    public boolean onUnbind(Intent intent) {
        AutoBridge.get().setCarBrowserBound(false, "browser-unbind");
        return super.onUnbind(intent);
    }

    @Override
    public void onLoadChildren(@NonNull String parentId, @NonNull Result<List<MediaBrowserCompat.MediaItem>> result) {
        result.detach();
        if (AutoBridge.get().isAaConnected()) {
            AutoBridge.get().markCarBrowserHeartbeat("browse:" + parentId);
        }
        ioPool.execute(() -> {
            try {
                AutoBridge.get().init(getApplicationContext());
                List<MediaBrowserCompat.MediaItem> items = buildChildren(parentId);
                result.sendResult(items != null ? items : Collections.emptyList());
            } catch (Throwable e) {
                try {
                    result.sendResult(Collections.emptyList());
                } catch (Throwable ignored) {
                }
            }
        });
    }

    @Override
    public void onSearch(@NonNull String query, Bundle extras, @NonNull Result<List<MediaBrowserCompat.MediaItem>> result) {
        result.detach();
        if (AutoBridge.get().isAaConnected()) {
            AutoBridge.get().markCarBrowserHeartbeat("search");
        }
        ioPool.execute(() -> {
            try {
                String rawQ = query == null ? "" : query.trim();
                String q = rawQ.toLowerCase(Locale.ROOT);
                List<MediaBrowserCompat.MediaItem> out = new ArrayList<>();
                for (AutoBridge.TrackEntry t : getEffectiveTracks()) {
                    String hay = (safe(t.title) + " " + safe(t.artist) + " " + safe(t.album)).toLowerCase(Locale.ROOT);
                    if (q.isEmpty() || hay.contains(q)) {
                        out.add(toPlayableItem(t, NODE_ALL));
                        if (out.size() >= 18) break;
                    }
                }
                if (!rawQ.isEmpty()) {
                    AutoBridge.get().addOnlineSearchHistory(rawQ);
                    List<AutoBridge.TrackEntry> onlineHits = OnlineMusicPlugin.searchTracksForService("all", rawQ);
                    if (!onlineHits.isEmpty()) {
                        String searchCtx = "online:q:" + urlEncodeUtf8(rawQ);
                        AutoBridge.get().setOnlineContextTracks(searchCtx, onlineHits);
                        for (AutoBridge.TrackEntry t : onlineHits) {
                            out.add(toPlayableOnlineItem(t, searchCtx));
                            if (out.size() >= 45) break;
                        }
                    }
                }
                result.sendResult(out);
            } catch (Throwable e) {
                try {
                    result.sendResult(Collections.emptyList());
                } catch (Throwable ignored) {
                }
            }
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

    private List<AutoBridge.TrackEntry> getTracksForContext(String contextId) {
        if (contextId != null && contextId.startsWith("online:")) {
            List<AutoBridge.TrackEntry> cached = AutoBridge.get().getOnlineContextTracksCopy(contextId);
            if (!cached.isEmpty()) return cached;
            if (contextId.startsWith("online:charts:")) {
                String src = contextId.substring("online:charts:".length());
                OnlineMusicPlugin.OnlineExploreBundle b = OnlineMusicPlugin.exploreForService(src);
                if (!b.charts.isEmpty()) {
                    AutoBridge.get().setOnlineContextTracks(contextId, b.charts);
                    return b.charts;
                }
            } else if (contextId.startsWith("online:pl:")) {
                String rest = contextId.substring("online:pl:".length());
                int sep = rest.indexOf(':');
                if (sep > 0) {
                    String src = rest.substring(0, sep);
                    String plId = rest.substring(sep + 1);
                    List<AutoBridge.TrackEntry> list = OnlineMusicPlugin.playlistTracksForService(src, plId);
                    if (!list.isEmpty()) {
                        AutoBridge.get().setOnlineContextTracks(contextId, list);
                        return list;
                    }
                }
            } else if (contextId.startsWith("online:q:")) {
                String term = urlDecodeUtf8(contextId.substring("online:q:".length()));
                if (!term.isEmpty()) {
                    List<AutoBridge.TrackEntry> list = OnlineMusicPlugin.searchTracksForService("all", term);
                    if (!list.isEmpty()) {
                        AutoBridge.get().setOnlineContextTracks(contextId, list);
                        return list;
                    }
                }
            }
        }
        List<AutoBridge.TrackEntry> all = getEffectiveTracks();
        List<AutoBridge.TrackEntry> radios = AutoBridge.get().getRadioTracksCopy();
        if (contextId == null || contextId.isEmpty() || NODE_ALL.equals(contextId)) {
            return all;
        }
        if (NODE_FAV.equals(contextId)) {
            Set<String> favSet = new LinkedHashSet<>(AutoBridge.get().getFavoriteIdsCopy());
            List<AutoBridge.TrackEntry> list = new ArrayList<>();
            for (AutoBridge.TrackEntry t : all) {
                if (favSet.contains(t.id)) list.add(t);
            }
            for (AutoBridge.TrackEntry t : radios) {
                if (favSet.contains(t.id)) list.add(t);
            }
            return list.isEmpty() ? all : list;
        }
        if (NODE_RADIO.equals(contextId)) {
            return radios.isEmpty() ? all : radios;
        }
        if (NODE_QUEUE.equals(contextId)) {
            List<String> qIds = AutoBridge.get().getQueueIdsCopy();
            if (!qIds.isEmpty()) {
                Map<String, AutoBridge.TrackEntry> byId = buildTrackLookupMap(all, radios);
                List<AutoBridge.TrackEntry> qList = new ArrayList<>();
                for (String qid : qIds) {
                    AutoBridge.TrackEntry hit = byId.get(qid);
                    if (hit != null) qList.add(hit);
                }
                if (!qList.isEmpty()) return qList;
            }
            return all;
        }
        if (contextId.startsWith("pl:")) {
            String plName = contextId.substring(3);
            List<String> ids = AutoBridge.get().getPlaylistsCopy().get(plName);
            if (ids != null && !ids.isEmpty()) {
                Map<String, AutoBridge.TrackEntry> byId = buildTrackLookupMap(all, radios);
                List<AutoBridge.TrackEntry> list = new ArrayList<>();
                for (String id : ids) {
                    AutoBridge.TrackEntry hit = byId.get(id);
                    if (hit != null) list.add(hit);
                }
                if (!list.isEmpty()) return list;
            }
        } else if (contextId.startsWith("alb:")) {
            String alb = contextId.substring(4);
            List<AutoBridge.TrackEntry> list = new ArrayList<>();
            for (AutoBridge.TrackEntry t : all) {
                String a = safeNonEmpty(t.album != null ? t.album.trim() : "", "Không rõ album");
                if (alb.equals(a)) list.add(t);
            }
            if (!list.isEmpty()) return list;
        } else if (contextId.startsWith("art:")) {
            String art = contextId.substring(4);
            List<AutoBridge.TrackEntry> list = new ArrayList<>();
            for (AutoBridge.TrackEntry t : all) {
                String a = safeNonEmpty(t.artist != null ? t.artist.trim() : "", "Không rõ nghệ sĩ");
                if (art.equals(a)) list.add(t);
            }
            if (!list.isEmpty()) return list;
        } else if (contextId.startsWith("dir:")) {
            String dir = contextId.substring(4);
            List<AutoBridge.TrackEntry> list = new ArrayList<>();
            for (AutoBridge.TrackEntry t : all) {
                if (dir.equals(safe(t.folder))) list.add(t);
            }
            if (!list.isEmpty()) return list;
        }
        return all;
    }

    private static Map<String, AutoBridge.TrackEntry> buildTrackLookupMap(
            List<AutoBridge.TrackEntry> all,
            List<AutoBridge.TrackEntry> radios
    ) {
        Map<String, AutoBridge.TrackEntry> map = new HashMap<>();
        for (AutoBridge.TrackEntry t : all) map.put(t.id, t);
        for (AutoBridge.TrackEntry t : radios) map.put(t.id, t);
        return map;
    }

    private List<MediaBrowserCompat.MediaItem> buildPagedPlayableItems(
            List<AutoBridge.TrackEntry> list,
            String contextId,
            String pagePrefix
    ) {
        List<MediaBrowserCompat.MediaItem> out = new ArrayList<>();
        if (list.size() <= DIRECT_ITEM_LIMIT) {
            for (AutoBridge.TrackEntry t : list) {
                out.add(toPlayableItem(t, contextId));
            }
            return out;
        }
        int totalPages = (list.size() + PAGE_SIZE - 1) / PAGE_SIZE;
        for (int p = 0; p < totalPages && p < 60; p++) {
            int start = p * PAGE_SIZE;
            int end = Math.min(list.size(), start + PAGE_SIZE);
            out.add(toBrowsableItem(
                    pagePrefix + p,
                    "Mục " + (start + 1) + " – " + end,
                    (end - start) + " bài hát"
            ));
        }
        return out;
    }

    private List<MediaBrowserCompat.MediaItem> buildChildren(String parentId) {
        List<MediaBrowserCompat.MediaItem> out = new ArrayList<>();
        List<AutoBridge.TrackEntry> all = getEffectiveTracks();
        List<AutoBridge.TrackEntry> radios = AutoBridge.get().getRadioTracksCopy();
        List<String> favs = AutoBridge.get().getFavoriteIdsCopy();
        Set<String> favSet = new LinkedHashSet<>(favs);
        Map<String, List<String>> pls = AutoBridge.get().getPlaylistsCopy();
        List<String> qIds = AutoBridge.get().getQueueIdsCopy();

        if (ROOT_ID.equals(parentId)) {
            int favCount = 0;
            for (AutoBridge.TrackEntry t : all) {
                if (favSet.contains(t.id)) favCount++;
            }
            for (AutoBridge.TrackEntry t : radios) {
                if (favSet.contains(t.id)) favCount++;
            }
            Set<String> albumSet = new LinkedHashSet<>();
            Set<String> artistSet = new LinkedHashSet<>();
            Set<String> folderSet = new LinkedHashSet<>();
            for (AutoBridge.TrackEntry t : all) {
                albumSet.add(safeNonEmpty(t.album != null ? t.album.trim() : "", "Không rõ album"));
                artistSet.add(safeNonEmpty(t.artist != null ? t.artist.trim() : "", "Không rõ nghệ sĩ"));
                if (t.folder != null && !t.folder.isEmpty()) {
                    folderSet.add(t.folder);
                }
            }

            out.add(toBrowsableItem(NODE_ALL, "Bài hát", all.size() + " bài hát"));
            out.add(toBrowsableItem(NODE_FAV, "Yêu thích", favCount + " bài hát"));
            out.add(toBrowsableItem(NODE_ONLINE, "Nhạc Online", "YouTube Music · Zing MP3 · NhacCuaTui"));
            out.add(toBrowsableItem(NODE_PLAYLISTS, "Playlist", pls.size() + " danh sách"));
            out.add(toBrowsableItem(NODE_ALBUMS, "Album", albumSet.size() + " album"));
            out.add(toBrowsableItem(NODE_ARTISTS, "Nghệ sĩ", artistSet.size() + " nghệ sĩ"));
            out.add(toBrowsableItem(NODE_FOLDERS, "Thư mục", folderSet.size() + " thư mục"));
            if (!radios.isEmpty()) {
                out.add(toBrowsableItem(NODE_RADIO, "Radio", radios.size() + " kênh"));
            }
            out.add(toBrowsableItem(NODE_QUEUE, "Hàng đợi", (qIds.isEmpty() ? all.size() : qIds.size()) + " bài hát"));
            return out;
        }

        if (NODE_ONLINE.equals(parentId)) {
            out.add(toBrowsableItem("online:charts:all", "Bảng xếp hạng", "Top bài hát nổi bật hôm nay"));
            out.add(toBrowsableItem("online:playlists:all", "Danh sách phát gợi ý", "Tuyển tập nghe nhiều trên các nguồn"));
            out.add(toBrowsableItem("online:history", "Tìm kiếm gần đây & Gợi ý", "Tìm nhanh từ khoá đã nghe"));
            out.add(toBrowsableItem("online:src:ytmusic", "YouTube Music", "Bảng xếp hạng & Playlist YT Music"));
            out.add(toBrowsableItem("online:src:zingmp3", "Zing MP3", "Bảng xếp hạng & Playlist Zing MP3"));
            out.add(toBrowsableItem("online:src:nhaccuatui", "NhacCuaTui", "Bảng xếp hạng & Playlist NhacCuaTui"));
            return out;
        }

        if (parentId.startsWith("online:src:")) {
            String src = parentId.substring("online:src:".length());
            String label = onlineSourceLabel(src);
            out.add(toBrowsableItem("online:charts:" + src, "Bảng xếp hạng " + label, "Top bài hát " + label));
            out.add(toBrowsableItem("online:playlists:" + src, "Danh sách phát " + label, "Playlist gợi ý " + label));
            return out;
        }

        if (parentId.startsWith("online:charts:")) {
            String src = parentId.substring("online:charts:".length());
            OnlineMusicPlugin.OnlineExploreBundle bundle = OnlineMusicPlugin.exploreForService(src);
            AutoBridge.get().setOnlineContextTracks(parentId, bundle.charts);
            for (AutoBridge.TrackEntry t : bundle.charts) {
                out.add(toPlayableOnlineItem(t, parentId));
                if (out.size() >= 45) break;
            }
            return out;
        }

        if (parentId.startsWith("online:playlists:")) {
            String src = parentId.substring("online:playlists:".length());
            OnlineMusicPlugin.OnlineExploreBundle bundle = OnlineMusicPlugin.exploreForService(src);
            for (OnlineMusicPlugin.OnlinePlaylistEntry pl : bundle.playlists) {
                String sub = safeNonEmpty(pl.subtitle, onlineSourceLabel(pl.source));
                out.add(toBrowsableWithIcon(
                        "online:pl:" + pl.source + ":" + pl.externalId,
                        pl.title,
                        onlineSourceLabel(pl.source) + " · " + sub,
                        pl.artworkUrl
                ));
                if (out.size() >= 28) break;
            }
            return out;
        }

        if (parentId.startsWith("online:pl:")) {
            String rest = parentId.substring("online:pl:".length());
            int sep = rest.indexOf(':');
            if (sep > 0) {
                String src = rest.substring(0, sep);
                String plId = rest.substring(sep + 1);
                List<AutoBridge.TrackEntry> tracks = OnlineMusicPlugin.playlistTracksForService(src, plId);
                AutoBridge.get().setOnlineContextTracks(parentId, tracks);
                for (AutoBridge.TrackEntry t : tracks) {
                    out.add(toPlayableOnlineItem(t, parentId));
                    if (out.size() >= 60) break;
                }
            }
            return out;
        }

        if ("online:history".equals(parentId)) {
            List<String> terms = new ArrayList<>(AutoBridge.get().getOnlineHistoryCopy());
            String[] defaults = new String[]{
                    "Nhạc trẻ Việt Nam hay nhất",
                    "Bolero trữ tình",
                    "Nhạc Hoa lời Việt",
                    "Remix sôi động",
                    "Lofi chill nhẹ nhàng"
            };
            for (String d : defaults) {
                boolean exists = false;
                for (String t : terms) {
                    if (t.equalsIgnoreCase(d)) {
                        exists = true;
                        break;
                    }
                }
                if (!exists) terms.add(d);
            }
            for (String term : terms) {
                out.add(toBrowsableItem(
                        "online:q:" + urlEncodeUtf8(term),
                        term,
                        "Tìm trên YouTube Music · Zing MP3 · NCT"
                ));
                if (out.size() >= 16) break;
            }
            return out;
        }

        if (parentId.startsWith("online:q:")) {
            String term = urlDecodeUtf8(parentId.substring("online:q:".length()));
            if (!term.isEmpty()) {
                List<AutoBridge.TrackEntry> hits = OnlineMusicPlugin.searchTracksForService("all", term);
                AutoBridge.get().setOnlineContextTracks(parentId, hits);
                for (AutoBridge.TrackEntry t : hits) {
                    out.add(toPlayableOnlineItem(t, parentId));
                    if (out.size() >= 40) break;
                }
            }
            return out;
        }

        if (NODE_ALL.equals(parentId)) {
            return buildPagedPlayableItems(all, NODE_ALL, "page:");
        }

        if (parentId.startsWith("page:")) {
            int page = 0;
            try {
                page = Math.max(0, Integer.parseInt(parentId.substring(5)));
            } catch (NumberFormatException ignored) {
            }
            int start = page * PAGE_SIZE;
            int end = Math.min(all.size(), start + PAGE_SIZE);
            for (int i = start; i < end; i++) {
                out.add(toPlayableItem(all.get(i), NODE_ALL));
            }
            return out;
        }

        if (NODE_FAV.equals(parentId)) {
            List<AutoBridge.TrackEntry> favTracks = new ArrayList<>();
            for (AutoBridge.TrackEntry t : all) {
                if (favSet.contains(t.id)) favTracks.add(t);
            }
            for (AutoBridge.TrackEntry t : radios) {
                if (favSet.contains(t.id)) favTracks.add(t);
            }
            return buildPagedPlayableItems(favTracks, NODE_FAV, "favpage:");
        }

        if (parentId.startsWith("favpage:")) {
            int page = 0;
            try {
                page = Math.max(0, Integer.parseInt(parentId.substring(8)));
            } catch (NumberFormatException ignored) {
            }
            List<AutoBridge.TrackEntry> favTracks = new ArrayList<>();
            for (AutoBridge.TrackEntry t : all) {
                if (favSet.contains(t.id)) favTracks.add(t);
            }
            for (AutoBridge.TrackEntry t : radios) {
                if (favSet.contains(t.id)) favTracks.add(t);
            }
            int start = page * PAGE_SIZE;
            int end = Math.min(favTracks.size(), start + PAGE_SIZE);
            for (int i = start; i < end; i++) {
                out.add(toPlayableItem(favTracks.get(i), NODE_FAV));
            }
            return out;
        }

        if (NODE_PLAYLISTS.equals(parentId)) {
            for (Map.Entry<String, List<String>> e : pls.entrySet()) {
                out.add(toBrowsableItem("pl:" + e.getKey(), e.getKey(), e.getValue().size() + " bài hát"));
                if (out.size() >= 100) break;
            }
            return out;
        }

        if (NODE_ALBUMS.equals(parentId)) {
            Map<String, Integer> counts = new LinkedHashMap<>();
            for (AutoBridge.TrackEntry t : all) {
                String alb = safeNonEmpty(t.album != null ? t.album.trim() : "", "Không rõ album");
                Integer prev = counts.get(alb);
                counts.put(alb, prev == null ? 1 : prev + 1);
            }
            List<String> keys = new ArrayList<>(counts.keySet());
            Collections.sort(keys, String::compareToIgnoreCase);
            for (String k : keys) {
                out.add(toBrowsableItem("alb:" + k, k, counts.get(k) + " bài"));
                if (out.size() >= 100) break;
            }
            return out;
        }

        if (NODE_ARTISTS.equals(parentId)) {
            Map<String, Integer> counts = new LinkedHashMap<>();
            for (AutoBridge.TrackEntry t : all) {
                String art = safeNonEmpty(t.artist != null ? t.artist.trim() : "", "Không rõ nghệ sĩ");
                Integer prev = counts.get(art);
                counts.put(art, prev == null ? 1 : prev + 1);
            }
            List<String> keys = new ArrayList<>(counts.keySet());
            Collections.sort(keys, String::compareToIgnoreCase);
            for (String k : keys) {
                out.add(toBrowsableItem("art:" + k, k, counts.get(k) + " bài"));
                if (out.size() >= 100) break;
            }
            return out;
        }

        if (NODE_FOLDERS.equals(parentId)) {
            Map<String, Integer> counts = new LinkedHashMap<>();
            for (AutoBridge.TrackEntry t : all) {
                if (t.folder == null || t.folder.isEmpty()) continue;
                Integer prev = counts.get(t.folder);
                counts.put(t.folder, prev == null ? 1 : prev + 1);
            }
            List<String> dirs = new ArrayList<>(counts.keySet());
            Collections.sort(dirs, String::compareToIgnoreCase);
            for (String dir : dirs) {
                String[] segs = dir.split("/");
                String name = dir;
                for (int i = segs.length - 1; i >= 0; i--) {
                    if (!segs[i].trim().isEmpty()) {
                        name = segs[i];
                        break;
                    }
                }
                out.add(toBrowsableItem("dir:" + dir, name, counts.get(dir) + " bài · " + dir));
                if (out.size() >= 100) break;
            }
            return out;
        }

        if (NODE_RADIO.equals(parentId)) {
            for (AutoBridge.TrackEntry t : radios) {
                out.add(toPlayableItem(t, NODE_RADIO));
                if (out.size() >= 80) break;
            }
            return out;
        }

        if (NODE_QUEUE.equals(parentId)) {
            List<AutoBridge.TrackEntry> qList = getTracksForContext(NODE_QUEUE);
            return buildPagedPlayableItems(qList, NODE_QUEUE, "qpage:");
        }

        if (parentId.startsWith("qpage:")) {
            int page = 0;
            try {
                page = Math.max(0, Integer.parseInt(parentId.substring(6)));
            } catch (NumberFormatException ignored) {
            }
            List<AutoBridge.TrackEntry> qList = getTracksForContext(NODE_QUEUE);
            int start = page * PAGE_SIZE;
            int end = Math.min(qList.size(), start + PAGE_SIZE);
            for (int i = start; i < end; i++) {
                out.add(toPlayableItem(qList.get(i), NODE_QUEUE));
            }
            return out;
        }

        if (parentId.startsWith("pl:")) {
            List<AutoBridge.TrackEntry> list = getTracksForContext(parentId);
            int limit = Math.min(list.size(), 90);
            for (int i = 0; i < limit; i++) {
                out.add(toPlayableItem(list.get(i), parentId));
            }
            return out;
        }

        if (parentId.startsWith("alb:")) {
            String alb = parentId.substring(4);
            for (AutoBridge.TrackEntry t : all) {
                String a = safeNonEmpty(t.album != null ? t.album.trim() : "", "Không rõ album");
                if (alb.equals(a)) {
                    out.add(toPlayableItem(t, parentId));
                    if (out.size() >= 90) break;
                }
            }
            return out;
        }

        if (parentId.startsWith("art:")) {
            String artist = parentId.substring(4);
            for (AutoBridge.TrackEntry t : all) {
                String a = safeNonEmpty(t.artist != null ? t.artist.trim() : "", "Không rõ nghệ sĩ");
                if (artist.equals(a)) {
                    out.add(toPlayableItem(t, parentId));
                    if (out.size() >= 90) break;
                }
            }
            return out;
        }

        if (parentId.startsWith("dir:")) {
            String dir = parentId.substring(4);
            for (AutoBridge.TrackEntry t : all) {
                if (dir.equals(safe(t.folder))) {
                    out.add(toPlayableItem(t, parentId));
                    if (out.size() >= 90) break;
                }
            }
            return out;
        }

        return out;
    }

    private MediaBrowserCompat.MediaItem toBrowsableItem(String id, String title, String subtitle) {
        return toBrowsableWithIcon(id, title, subtitle, null);
    }

    private MediaBrowserCompat.MediaItem toBrowsableWithIcon(String id, String title, String subtitle, String iconUrl) {
        MediaDescriptionCompat.Builder b = new MediaDescriptionCompat.Builder()
                .setMediaId(safeNonEmpty(id, "node:item"))
                .setTitle(safeNonEmpty(title, "Thư mục"))
                .setSubtitle(safe(subtitle));
        if (iconUrl != null && (iconUrl.startsWith("https://") || iconUrl.startsWith("http://"))) {
            try {
                b.setIconUri(Uri.parse(iconUrl));
            } catch (Exception ignored) {
            }
        }
        return new MediaBrowserCompat.MediaItem(b.build(), MediaBrowserCompat.MediaItem.FLAG_BROWSABLE);
    }

    private MediaBrowserCompat.MediaItem toPlayableOnlineItem(AutoBridge.TrackEntry t, String contextId) {
        if (t != null && t.id != null && !t.id.isEmpty() && contextId != null && !contextId.isEmpty()) {
            if (browsedContextBySongId.size() > 2500) {
                browsedContextBySongId.clear();
            }
            browsedContextBySongId.put(t.id, contextId);
        }
        String title = safe(t.title).trim();
        String artist = safe(t.artist).trim();
        String srcLbl = onlineSourceLabel(t.source);
        String sub = artist.isEmpty() ? srcLbl : (artist + " · " + srcLbl);
        MediaDescriptionCompat.Builder b = new MediaDescriptionCompat.Builder()
                .setMediaId("song:" + safe(t.id))
                .setTitle(title.isEmpty() ? "Không rõ tên" : title)
                .setSubtitle(sub);
        if (t.artworkUrl != null && (t.artworkUrl.startsWith("https://") || t.artworkUrl.startsWith("http://"))) {
            try {
                b.setIconUri(Uri.parse(t.artworkUrl));
            } catch (Exception ignored) {
            }
        }
        return new MediaBrowserCompat.MediaItem(b.build(), MediaBrowserCompat.MediaItem.FLAG_PLAYABLE);
    }

    private static String onlineSourceLabel(String src) {
        if ("ytmusic".equalsIgnoreCase(src)) return "YT Music";
        if ("zingmp3".equalsIgnoreCase(src)) return "Zing MP3";
        if ("nhaccuatui".equalsIgnoreCase(src)) return "NhacCuaTui";
        return "Online";
    }

    private static String urlEncodeUtf8(String s) {
        try {
            return URLEncoder.encode(s == null ? "" : s, StandardCharsets.UTF_8.name());
        } catch (Exception e) {
            return "";
        }
    }

    private static String urlDecodeUtf8(String s) {
        try {
            return URLDecoder.decode(s == null ? "" : s, StandardCharsets.UTF_8.name());
        } catch (Exception e) {
            return s == null ? "" : s;
        }
    }

    private MediaBrowserCompat.MediaItem toPlayableItem(AutoBridge.TrackEntry t, String contextId) {
        if (t != null && t.id != null && !t.id.isEmpty() && contextId != null && !contextId.isEmpty()) {
            if (browsedContextBySongId.size() > 2500) {
                browsedContextBySongId.clear();
            }
            browsedContextBySongId.put(t.id, contextId);
        }
        String title = safe(t.title).trim();
        String artist = safe(t.artist).trim();
        MediaDescriptionCompat.Builder b = new MediaDescriptionCompat.Builder()
                .setMediaId("song:" + safe(t.id))
                .setTitle(title.isEmpty() ? "Không rõ tên" : title)
                .setSubtitle(artist.isEmpty() ? "Không rõ nghệ sĩ" : artist);
        if (t.artworkUrl != null && (t.artworkUrl.startsWith("https://") || t.artworkUrl.startsWith("http://"))) {
            try {
                b.setIconUri(Uri.parse(t.artworkUrl));
            } catch (Exception ignored) {
            }
        }
        return new MediaBrowserCompat.MediaItem(b.build(), MediaBrowserCompat.MediaItem.FLAG_PLAYABLE);
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }

    private static String safeNonEmpty(String s, String def) {
        return (s == null || s.trim().isEmpty()) ? def : s;
    }

    private void cancelPendingVerify() {
        if (mainHandler != null && pendingVerifyTask != null) {
            mainHandler.removeCallbacks(pendingVerifyTask);
        }
        pendingVerifyTask = null;
    }

    private void dispatchTransport(String action, String mediaId, long seekPosMs) {
        dispatchTransportWithContext(action, mediaId, seekPosMs, "");
    }

    private void dispatchTransportWithContext(String action, String mediaId, long seekPosMs, String explicitContextId) {
        cancelPendingVerify();

        // Always update Favorite / Shuffle / Repeat immediately in native AutoBridge so Android Auto UI
        // reflects the change instantly even if WebView is backgrounded/sleeping or native fallback is playing.
        if ("fav".equals(action)) {
            AutoBridge.get().toggleFavoriteFromAuto();
            if (AutoBridge.get().isJsReady()) {
                AutoBridge.get().dispatchActionFromAuto("fav", mediaId, -1, "");
            }
            return;
        }
        if ("shuffle".equals(action)) {
            AutoBridge.get().setShuffleFromAuto(null);
            if (AutoBridge.get().isJsReady()) {
                AutoBridge.get().dispatchActionFromAuto("shuffle", mediaId, -1, "");
            }
            return;
        }
        if ("shuffleOn".equals(action) || "shuffleOff".equals(action)) {
            boolean on = "shuffleOn".equals(action);
            AutoBridge.get().setShuffleFromAuto(on);
            if (AutoBridge.get().isJsReady()) {
                AutoBridge.get().dispatchActionFromAuto("shuffle", mediaId, -1, "");
            }
            return;
        }
        if ("repeat".equals(action)) {
            AutoBridge.get().setRepeatFromAuto(null);
            if (AutoBridge.get().isJsReady()) {
                AutoBridge.get().dispatchActionFromAuto("repeat", mediaId, -1, "");
            }
            return;
        }
        if ("repeat:off".equals(action) || "repeat:all".equals(action) || "repeat:one".equals(action)) {
            String mode = action.substring(7);
            AutoBridge.get().setRepeatFromAuto(mode);
            if (AutoBridge.get().isJsReady()) {
                AutoBridge.get().dispatchActionFromAuto("repeat", mediaId, -1, "");
            }
            return;
        }
        if ("speedFullCover".equals(action)) {
            AutoBridge.StateSnapshot curSnap = AutoBridge.get().getPlaybackCopy();
            HudTelemetryHub.get(getApplicationContext()).toggleFullCoverFromAuto(curSnap.aaFullLimitCover);
            refreshSessionAndNotification();
            return;
        }

        String contextId = explicitContextId != null ? explicitContextId : "";
        if ("playMediaId".equals(action) && mediaId != null && !mediaId.isEmpty()) {
            String cleanId = mediaId.startsWith("song:") ? mediaId.substring(5) : mediaId;
            if (contextId.isEmpty()) {
                String remembered = browsedContextBySongId.get(cleanId);
                if (remembered != null) contextId = remembered;
            }
            if (!contextId.isEmpty()) {
                activeFallbackContextId = contextId;
            }
        }

        boolean jsReady = AutoBridge.get().isJsReady();
        boolean jsFg = AutoBridge.get().isAppInForeground();

        if (!jsReady) {
            handleFallbackAction(action, mediaId, seekPosMs, contextId);
            return;
        }

        if (fallbackActive && !("playMediaId".equals(action) && jsFg)) {
            handleFallbackAction(action, mediaId, seekPosMs, contextId);
            return;
        }

        final long seqBefore = AutoBridge.get().getJsSyncSeq();
        AutoBridge.get().dispatchActionFromAuto(action, mediaId, seekPosMs, contextId);

        boolean needsPlaybackVerify = "playMediaId".equals(action) || "play".equals(action)
                || "togglePlay".equals(action) || "next".equals(action) || "prev".equals(action);
        if (needsPlaybackVerify && mainHandler != null) {
            boolean isOnlineCtx = contextId != null && contextId.startsWith("online:");
            AutoBridge.StateSnapshot beforeSnap = AutoBridge.get().getPlaybackCopy();
            String checkId = "playMediaId".equals(action)
                    ? (mediaId.startsWith("song:") ? mediaId.substring(5) : mediaId)
                    : safe(beforeSnap.songId);
            if (!isOnlineCtx && !checkId.isEmpty()) {
                AutoBridge.TrackEntry found = AutoBridge.get().findTrackById(checkId);
                if (found != null) {
                    isOnlineCtx = (found.externalId != null && !found.externalId.isEmpty())
                            || (found.uri != null && found.uri.startsWith("http"));
                }
            }
            final boolean wasPlayingBefore = beforeSnap.isPlaying;
            final String ctxFinal = contextId;

            long waitMs = jsFg ? (isOnlineCtx ? 3500L : 2000L) : (isOnlineCtx ? 3600L : 2200L);
            Runnable verify = () -> {
                pendingVerifyTask = null;
                AutoBridge.StateSnapshot cur = AutoBridge.get().getPlaybackCopy();
                boolean jsUpdated = AutoBridge.get().getJsSyncSeq() > seqBefore;
                if ("togglePlay".equals(action)) {
                    if (!jsUpdated && cur.isPlaying == wasPlayingBefore) {
                        handleFallbackAction(action, mediaId, seekPosMs, ctxFinal);
                    }
                } else if (!cur.isPlaying && !fallbackActive) {
                    handleFallbackAction(action, mediaId, seekPosMs, ctxFinal);
                }
            };
            pendingVerifyTask = verify;
            mainHandler.postDelayed(verify, waitMs);
        }
    }

    private void handleFallbackAction(String action, String mediaId, long seekPosMs, String contextId) {
        ioPool.execute(() -> {
            AutoBridge.get().init(getApplicationContext());
            String effCtx = (contextId != null && !contextId.isEmpty()) ? contextId : activeFallbackContextId;
            List<AutoBridge.TrackEntry> tracks = getTracksForContext(effCtx);
            List<AutoBridge.TrackEntry> allTracks = getEffectiveTracks();
            List<AutoBridge.TrackEntry> radios = AutoBridge.get().getRadioTracksCopy();

            if ("playMediaId".equals(action) && mediaId != null) {
                String cleanId = mediaId.startsWith("song:") ? mediaId.substring(5) : mediaId;
                for (AutoBridge.TrackEntry t : tracks) {
                    if (cleanId.equals(t.id)) {
                        playFallbackTrack(t);
                        return;
                    }
                }
                AutoBridge.TrackEntry cachedHit = AutoBridge.get().findTrackById(cleanId);
                if (cachedHit != null) {
                    playFallbackTrack(cachedHit);
                    return;
                }
                for (AutoBridge.TrackEntry t : allTracks) {
                    if (cleanId.equals(t.id)) {
                        playFallbackTrack(t);
                        return;
                    }
                }
                for (AutoBridge.TrackEntry t : radios) {
                    if (cleanId.equals(t.id)) {
                        playFallbackTrack(t);
                        return;
                    }
                }
                if (!tracks.isEmpty()) {
                    playFallbackTrack(tracks.get(0));
                }
            } else if ("play".equals(action) || "togglePlay".equals(action)) {
                if (fallbackPlayer != null && fallbackActive) {
                    try {
                        if (fallbackPlayer.isPlaying()) {
                            fallbackPlayer.pause();
                            updateFallbackSnapshot(false);
                        } else {
                            requestAudioFocus();
                            acquireWakeLock();
                            fallbackPlayer.start();
                            updateFallbackSnapshot(true);
                            mainHandler.post(fallbackTicker);
                        }
                        return;
                    } catch (Exception ignored) {
                    }
                }
                AutoBridge.StateSnapshot cur = AutoBridge.get().getPlaybackCopy();
                AutoBridge.TrackEntry target = null;
                if (cur.songId != null && !cur.songId.isEmpty()) {
                    target = AutoBridge.get().findTrackById(cur.songId);
                }
                if (target == null && !tracks.isEmpty()) {
                    target = tracks.get(0);
                }
                if (target != null) {
                    playFallbackTrack(target);
                }
            } else if ("pause".equals(action)) {
                if (fallbackPlayer != null && fallbackActive) {
                    try {
                        if (fallbackPlayer.isPlaying()) {
                            fallbackPlayer.pause();
                        }
                    } catch (Exception ignored) {
                    }
                    updateFallbackSnapshot(false);
                }
            } else if ("next".equals(action) || "prev".equals(action) || "complete".equals(action)) {
                if (tracks.isEmpty()) tracks = allTracks;
                if (tracks.isEmpty()) return;

                AutoBridge.StateSnapshot cur = AutoBridge.get().getPlaybackCopy();
                if ("complete".equals(action) && "one".equals(cur.repeatMode) && fallbackPlayer != null && fallbackActive) {
                    try {
                        fallbackPlayer.seekTo(0);
                        fallbackPlayer.start();
                        updateFallbackSnapshot(true);
                        mainHandler.post(fallbackTicker);
                        return;
                    } catch (Exception ignored) {
                    }
                }

                String refId = !fallbackSongId.isEmpty() ? fallbackSongId : safe(cur.songId);
                int idx = 0;
                for (int i = 0; i < tracks.size(); i++) {
                    if (tracks.get(i).id.equals(refId)) {
                        idx = i;
                        break;
                    }
                }

                if ("complete".equals(action) && !cur.shuffle && !"all".equals(cur.repeatMode) && idx + 1 >= tracks.size()) {
                    updateFallbackSnapshot(false);
                    return;
                }

                int nextIdx;
                if (cur.shuffle && tracks.size() > 1) {
                    int candidate = random.nextInt(tracks.size());
                    if (candidate == idx) {
                        candidate = (idx + 1) % tracks.size();
                    }
                    nextIdx = candidate;
                } else {
                    nextIdx = ("next".equals(action) || "complete".equals(action))
                            ? (idx + 1) % tracks.size()
                            : (idx - 1 + tracks.size()) % tracks.size();
                }
                playFallbackTrack(tracks.get(nextIdx));
            } else if ("seek".equals(action) && fallbackPlayer != null && fallbackActive && seekPosMs >= 0) {
                try {
                    fallbackPlayer.seekTo((int) seekPosMs);
                    updateFallbackSnapshot(fallbackPlayer.isPlaying());
                } catch (Exception ignored) {
                }
            }
        });
    }

    private synchronized void playFallbackTrack(AutoBridge.TrackEntry t) {
        if (t == null) return;
        String playUri = safe(t.uri);
        String streamUa = "";
        String resolvedLyrics = "";
        if ((playUri.isEmpty() || playUri.contains("/online-proxy")) && t.externalId != null && !t.externalId.isEmpty()) {
            String[] resolved = OnlineMusicPlugin.resolveStreamForService(t.source, t.externalId, t.title, t.artist);
            if (!resolved[0].isEmpty()) {
                playUri = resolved[0];
                streamUa = resolved[1];
                if (resolved.length > 2 && resolved[2] != null && !resolved[2].isEmpty()) {
                    resolvedLyrics = resolved[2];
                }
            }
        }
        if (playUri.isEmpty()) {
            lastErrorMessage = "Bài hát chưa có nguồn phát khả dụng";
            refreshSessionAndNotification();
            return;
        }
        lastErrorMessage = "";
        releaseFallbackPlayer();
        requestAudioFocus();
        acquireWakeLock();

        try {
            MediaPlayer mp = new MediaPlayer();
            mp.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build());
            if (playUri.startsWith("http://") || playUri.startsWith("https://")) {
                Map<String, String> hdrs = new HashMap<>();
                if (!streamUa.isEmpty()) hdrs.put("User-Agent", streamUa);
                String lower = playUri.toLowerCase(Locale.ROOT);
                if (lower.contains("googlevideo") || lower.contains("youtube")) {
                    hdrs.put("Referer", "https://www.youtube.com/");
                    hdrs.put("Origin", "https://www.youtube.com");
                } else if (lower.contains("zmdcdn") || lower.contains("zingmp3")) {
                    hdrs.put("Referer", "https://zingmp3.vn/");
                } else if (lower.contains("nct.vn") || lower.contains("nhaccuatui")) {
                    hdrs.put("Referer", "https://www.nhaccuatui.com/");
                }
                mp.setDataSource(getApplicationContext(), Uri.parse(playUri), hdrs);
            } else if (playUri.startsWith("content://")) {
                boolean pfdSet = false;
                try (ParcelFileDescriptor pfd = getContentResolver().openFileDescriptor(Uri.parse(playUri), "r")) {
                    if (pfd != null) {
                        mp.setDataSource(pfd.getFileDescriptor());
                        pfdSet = true;
                    }
                } catch (Exception ignored) {
                }
                if (!pfdSet) {
                    mp.setDataSource(getApplicationContext(), Uri.parse(playUri));
                }
            } else {
                mp.setDataSource(getApplicationContext(), Uri.parse(playUri));
            }

            fallbackPlayer = mp;
            fallbackActive = true;
            fallbackPreparing = true;
            fallbackSongId = t.id;

            AutoBridge.StateSnapshot prev = AutoBridge.get().getPlaybackCopy();
            String lrcForTrack = !resolvedLyrics.isEmpty()
                    ? resolvedLyrics
                    : ((t.lrc != null && !t.lrc.isEmpty()) ? t.lrc : AutoBridge.get().getTrackLyrics(t.id));
            AutoBridge.StateSnapshot loadingSnap = new AutoBridge.StateSnapshot();
            loadingSnap.songId = t.id;
            loadingSnap.title = safeNonEmpty(t.title, "Amusic");
            loadingSnap.artist = safe(t.artist);
            loadingSnap.album = safe(t.album);
            loadingSnap.coverUri = playUri.startsWith("content://") ? playUri : "";
            loadingSnap.artworkUrl = safe(t.artworkUrl);
            loadingSnap.durationMs = t.durationMs;
            loadingSnap.positionMs = 0L;
            loadingSnap.updatedAtMs = System.currentTimeMillis();
            loadingSnap.isPlaying = true;
            loadingSnap.isFav = AutoBridge.get().getFavoriteIdsCopy().contains(t.id);
            loadingSnap.shuffle = prev.shuffle;
            loadingSnap.repeatMode = prev.repeatMode;
            loadingSnap.lockLyrics = prev.lockLyrics;
            loadingSnap.notifPinyin = prev.notifPinyin;
            loadingSnap.lrcText = safe(lrcForTrack);
            loadingSnap.lyricOffsetMs = 0;
            loadingSnap.lyricLine = computeActiveLyricLine(loadingSnap.lrcText, 0L, loadingSnap.notifPinyin);
            loadingSnap.notifExtra = prev.notifExtra;
            loadingSnap.capEnabled = prev.capEnabled;
            loadingSnap.capAlways = prev.capAlways;
            loadingSnap.capPrivate = prev.capPrivate;
            loadingSnap.capPkg = prev.capPkg;
            loadingSnap.capBand = prev.capBand;
            loadingSnap.capX = prev.capX;
            loadingSnap.capY = prev.capY;
            loadingSnap.capS = prev.capS;
            loadingSnap.capRx = prev.capRx;
            loadingSnap.capRy = prev.capRy;
            loadingSnap.capRw = prev.capRw;
            loadingSnap.capBandPos = prev.capBandPos;
            loadingSnap.fromFallback = true;
            AutoBridge.get().updatePlayback(loadingSnap);

            mp.setOnPreparedListener(player -> {
                fallbackPreparing = false;
                try {
                    player.start();
                    AutoBridge.StateSnapshot readySnap = AutoBridge.get().getPlaybackCopy();
                    readySnap.durationMs = Math.max(player.getDuration(), t.durationMs);
                    readySnap.positionMs = 0L;
                    readySnap.updatedAtMs = System.currentTimeMillis();
                    readySnap.isPlaying = true;
                    readySnap.fromFallback = true;
                    if (readySnap.lrcText == null || readySnap.lrcText.isEmpty()) {
                        readySnap.lrcText = safe(AutoBridge.get().getTrackLyrics(t.id));
                    }
                    readySnap.lyricLine = computeActiveLyricLine(readySnap.lrcText, 0L, readySnap.notifPinyin);
                    AutoBridge.get().updatePlayback(readySnap);
                    mainHandler.removeCallbacks(fallbackTicker);
                    mainHandler.postDelayed(fallbackTicker, 500L);
                } catch (Exception e) {
                    lastErrorMessage = "Không thể phát bài hát này";
                    releaseFallbackPlayer();
                    refreshSessionAndNotification();
                }
            });
            mp.setOnCompletionListener(player -> handleFallbackAction("complete", "", -1, activeFallbackContextId));
            mp.setOnErrorListener((player, what, extra) -> {
                fallbackPreparing = false;
                lastErrorMessage = "Không thể mở file nhạc";
                releaseFallbackPlayer();
                AutoBridge.StateSnapshot errSnap = AutoBridge.get().getPlaybackCopy();
                errSnap.isPlaying = false;
                errSnap.fromFallback = true;
                AutoBridge.get().updatePlayback(errSnap);
                return true;
            });
            mp.prepareAsync();
        } catch (Exception e) {
            fallbackPreparing = false;
            lastErrorMessage = "Không thể mở file nhạc";
            releaseFallbackPlayer();
            refreshSessionAndNotification();
        }
    }

    private synchronized void updateFallbackSnapshot(boolean playing) {
        if (!fallbackActive || fallbackPlayer == null) return;
        AutoBridge.StateSnapshot snap = AutoBridge.get().getPlaybackCopy();
        snap.isPlaying = playing;
        snap.fromFallback = true;
        snap.updatedAtMs = System.currentTimeMillis();
        if (!fallbackPreparing) {
            try {
                snap.positionMs = fallbackPlayer.getCurrentPosition();
                int d = fallbackPlayer.getDuration();
                if (d > 0) snap.durationMs = d;
            } catch (Exception ignored) {
            }
        }
        if ((snap.lrcText == null || snap.lrcText.isEmpty()) && snap.songId != null && !snap.songId.isEmpty()) {
            snap.lrcText = safe(AutoBridge.get().getTrackLyrics(snap.songId));
        }
        if (snap.lrcText != null && !snap.lrcText.isEmpty()) {
            snap.lyricLine = computeActiveLyricLine(snap.lrcText, snap.positionMs + snap.lyricOffsetMs, snap.notifPinyin);
        }
        AutoBridge.get().updatePlayback(snap);
    }

    private synchronized void releaseFallbackPlayer() {
        fallbackActive = false;
        fallbackPreparing = false;
        if (mainHandler != null) {
            mainHandler.removeCallbacks(fallbackTicker);
        }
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

    private void requestAudioFocus() {
        if (audioManager == null) return;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (focusRequest == null) {
                    focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                            .setAudioAttributes(new AudioAttributes.Builder()
                                    .setUsage(AudioAttributes.USAGE_MEDIA)
                                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                                    .build())
                            .setOnAudioFocusChangeListener(focusChangeListener)
                            .build();
                }
                audioManager.requestAudioFocus(focusRequest);
            } else {
                audioManager.requestAudioFocus(focusChangeListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
            }
            holdingAudioFocus = true;
        } catch (Exception ignored) {
        }
    }

    private void abandonAudioFocus() {
        if (!holdingAudioFocus || audioManager == null) return;
        holdingAudioFocus = false;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && focusRequest != null) {
                audioManager.abandonAudioFocusRequest(focusRequest);
            } else {
                audioManager.abandonAudioFocus(focusChangeListener);
            }
        } catch (Exception ignored) {
        }
    }

    private void acquireWakeLock() {
        try {
            long now = System.currentTimeMillis();
            if (wakeLock != null && (!wakeLock.isHeld() || now - lastWakeLockAcquireMs > 15 * 60 * 1000L)) {
                wakeLock.acquire(30 * 60 * 1000L);
                lastWakeLockAcquireMs = now;
            }
        } catch (Exception ignored) {
        }
    }

    private void releaseWakeLock() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.release();
            }
            lastWakeLockAcquireMs = 0L;
        } catch (Exception ignored) {
        }
    }

    private void pulseCarHeartbeat(String tag) {
        if (AutoBridge.get().isCarConnOrUiModeActive() && isLiveCarConnected()) {
            AutoBridge.get().markCarBrowserHeartbeat(tag);
            if (mainHandler != null && pendingDisconnectTask != null) {
                mainHandler.removeCallbacks(pendingDisconnectTask);
                pendingDisconnectTask = null;
            }
        }
    }

    private class SessionCallback extends MediaSessionCompat.Callback {
        @Override
        public boolean onMediaButtonEvent(Intent mediaButtonIntent) {
            if (mediaButtonIntent != null) {
                try {
                    KeyEvent ke = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                            ? mediaButtonIntent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent.class)
                            : mediaButtonIntent.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
                    if (ke != null && ke.getAction() == KeyEvent.ACTION_DOWN && ke.getRepeatCount() == 0) {
                        int kc = ke.getKeyCode();
                        if (kc == KeyEvent.KEYCODE_VOLUME_MUTE || kc == KeyEvent.KEYCODE_MUTE) {
                            pulseCarHeartbeat("session:mute");
                            AutoBridge.StateSnapshot cur = AutoBridge.get().getPlaybackCopy();
                            boolean playingNow = cur.isPlaying || isFallbackActuallyPlaying();
                            if (playingNow) {
                                pausedByMute = true;
                                lastSystemMusicMuted = true;
                                dispatchTransport("pause", "", -1);
                            } else {
                                pausedByMute = false;
                                lastSystemMusicMuted = false;
                                dispatchTransport("play", "", -1);
                            }
                            return true;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            return super.onMediaButtonEvent(mediaButtonIntent);
        }

        @Override
        public void onPlay() {
            pausedByMute = false;
            pulseCarHeartbeat("session:play");
            dispatchTransport("play", "", -1);
        }

        @Override
        public void onPause() {
            pausedByMute = false;
            dispatchTransport("pause", "", -1);
        }

        @Override
        public void onSkipToNext() {
            pausedByMute = false;
            pulseCarHeartbeat("session:next");
            dispatchTransport("next", "", -1);
        }

        @Override
        public void onSkipToPrevious() {
            pausedByMute = false;
            pulseCarHeartbeat("session:prev");
            dispatchTransport("prev", "", -1);
        }

        @Override
        public void onSeekTo(long pos) {
            pulseCarHeartbeat("session:seek");
            dispatchTransport("seek", "", pos);
        }

        @Override
        public void onStop() {
            pausedByMute = false;
            dispatchTransport("pause", "", -1);
        }

        @Override
        public void onPlayFromMediaId(String mediaId, Bundle extras) {
            pausedByMute = false;
            pulseCarHeartbeat("session:mediaId");
            dispatchTransportWithContext("playMediaId", mediaId == null ? "" : mediaId, -1, "");
        }

        @Override
        public void onPlayFromSearch(String query, Bundle extras) {
            pulseCarHeartbeat("session:search");
            ioPool.execute(() -> {
                String rawQ = query == null ? "" : query.trim();
                String q = rawQ.toLowerCase(Locale.ROOT);
                for (AutoBridge.TrackEntry t : getEffectiveTracks()) {
                    String hay = (safe(t.title) + " " + safe(t.artist)).toLowerCase(Locale.ROOT);
                    if (q.isEmpty() || hay.contains(q)) {
                        dispatchTransportWithContext("playMediaId", "song:" + t.id, -1, NODE_ALL);
                        return;
                    }
                }
                if (!rawQ.isEmpty()) {
                    AutoBridge.get().addOnlineSearchHistory(rawQ);
                    List<AutoBridge.TrackEntry> onlineHits = OnlineMusicPlugin.searchTracksForService("all", rawQ);
                    if (!onlineHits.isEmpty()) {
                        String searchCtx = "online:q:" + urlEncodeUtf8(rawQ);
                        AutoBridge.get().setOnlineContextTracks(searchCtx, onlineHits);
                        dispatchTransportWithContext("playMediaId", "song:" + onlineHits.get(0).id, -1, searchCtx);
                    }
                }
            });
        }

        @Override
        public void onSetShuffleMode(int shuffleMode) {
            boolean on = shuffleMode == PlaybackStateCompat.SHUFFLE_MODE_ALL
                    || shuffleMode == PlaybackStateCompat.SHUFFLE_MODE_GROUP;
            dispatchTransport(on ? "shuffleOn" : "shuffleOff", "", -1);
        }

        @Override
        public void onSetRepeatMode(int repeatMode) {
            String mode = repeatMode == PlaybackStateCompat.REPEAT_MODE_ONE
                    ? "one"
                    : (repeatMode == PlaybackStateCompat.REPEAT_MODE_ALL
                    || repeatMode == PlaybackStateCompat.REPEAT_MODE_GROUP ? "all" : "off");
            dispatchTransport("repeat:" + mode, "", -1);
        }

        @Override
        public void onCustomAction(String action, Bundle extras) {
            if (ACTION_FAV.equals(action)) {
                dispatchTransport("fav", "", -1);
            } else if (ACTION_SHUFFLE.equals(action)) {
                dispatchTransport("shuffle", "", -1);
            } else if (ACTION_REPEAT.equals(action)) {
                dispatchTransport("repeat", "", -1);
            } else if (ACTION_EXTRA.equals(action)) {
                AutoBridge.StateSnapshot st = AutoBridge.get().getPlaybackCopy();
                dispatchTransport("repeat".equals(st.notifExtra) ? "repeat" : "shuffle", "", -1);
            } else if (ACTION_SPEED_FULL.equals(action)) {
                dispatchTransport("speedFullCover", "", -1);
            }
        }
    }

    private void triggerAutoHudOnConnect() {
        AutoBridge.StateSnapshot st = AutoBridge.get().getPlaybackCopy();
        if ((!AutoBridge.get().isAaConnected() || !isLiveCarConnected()) && !st.capAlways) {
            return;
        }
        String hudMode = st.aaHudMode != null ? st.aaHudMode : "off";
        boolean wantCapture = "screen_capture".equals(hudMode)
                || ("off".equals(hudMode) && st.capEnabled && st.capPkg != null && !st.capPkg.trim().isEmpty());
        if (wantCapture && (st.capEnabled || st.capAlways) && st.capPkg != null && !st.capPkg.trim().isEmpty()) {
            HudCaptureManager.get(getApplicationContext()).startFromServiceAuto();
        } else if ("share_overlay".equals(hudMode)) {
            HudTelemetryHub hub = HudTelemetryHub.get(getApplicationContext());
            hub.ensureInitialized();
            hub.setStandaloneArtEnabled(true);
            String tMode = (st.trafficMode != null && !st.trafficMode.isEmpty()) ? st.trafficMode : "auto";
            if (!"off".equals(tMode)) {
                TrafficShareManager tsm = TrafficShareManager.get(getApplicationContext());
                tsm.setSourceMode(tMode);
                tsm.ensureAppsLaunchedForAuto(tMode);
            }
            if (st.adasEnabled) {
                AdasA500sManager.get(getApplicationContext()).resumeSavedIfEnabled();
            }
        }
    }

    private void stopAutoHudAndTrafficApps(AutoBridge.StateSnapshot snap, Runnable onComplete) {
        HudTelemetryHub.get(getApplicationContext()).resetSessionOverride();
        TrafficShareManager.get(getApplicationContext()).stopAndKillLaunchedApps(snap != null ? snap.trafficMode : "off");
        AdasA500sManager.get(getApplicationContext()).stopForDisconnect();
        HudCaptureManager.get(getApplicationContext()).stopAndKillTargetApp(onComplete);
    }

    @Override
    public void onConnectionChanged(boolean connected, String reason) {
        if (mainHandler != null) {
            if (pendingDisconnectTask != null) {
                mainHandler.removeCallbacks(pendingDisconnectTask);
                pendingDisconnectTask = null;
            }
            if (pendingConnectHudTask != null) {
                mainHandler.removeCallbacks(pendingConnectHudTask);
                pendingConnectHudTask = null;
            }
        }
        if (connected) {
            wasAaConnected = true;
            DimActivity.clearManualDismiss();
            acquireWakeLock();
            triggerAutoHudOnConnect();
            if (mainHandler != null) {
                mainHandler.removeCallbacks(carWatchdogRunnable);
                mainHandler.postDelayed(carWatchdogRunnable, 2000L);
                Runnable retryHud = () -> {
                    pendingConnectHudTask = null;
                    if (AutoBridge.get().isAaConnected() && isLiveCarConnected()) {
                        triggerAutoHudOnConnect();
                    }
                };
                pendingConnectHudTask = retryHud;
                mainHandler.postDelayed(retryHud, 1500L);
            }
            refreshSessionAndNotification();
            return;
        }

        // Immediately release Dim overlay and stop HUD capture/traffic apps so nothing stays open after unplugging
        DimActivity.finishIfRunning();
        if (mainHandler != null) {
            mainHandler.removeCallbacks(carWatchdogRunnable);
        }
        AutoBridge.StateSnapshot curSnap = AutoBridge.get().getPlaybackCopy();
        if (!curSnap.capAlways && (wasAaConnected
                || HudCaptureManager.get(getApplicationContext()).isCapturing()
                || TrafficShareManager.get(getApplicationContext()).hasLaunchedOrActiveProvider())) {
            stopAutoHudAndTrafficApps(curSnap, null);
        }
        refreshSessionAndNotification();
        // Only run the full stop-music-and-exit sequence if we were genuinely connected to Android Auto
        if (!wasAaConnected) {
            return;
        }

        Runnable task = () -> {
            pendingDisconnectTask = null;
            if (AutoBridge.get().isAaConnected()) return;
            if (isLiveCarConnected()) {
                AutoBridge.get().updateAllConnectionSignals(
                        isCarConnectionLive() ? Boolean.TRUE : null,
                        isSystemCarModeActive() ? Boolean.TRUE : null,
                        null,
                        null,
                        "recheck-still-connected"
                );
                return;
            }
            wasAaConnected = false;
            pausedByMute = false;
            lastSystemMusicMuted = false;
            DimActivity.finishIfRunning();
            dispatchTransport("pause", "", -1);
            LocalMusicPlugin.stopAllNativePlayback();
            if (fallbackActive && fallbackPlayer != null) {
                try {
                    if (fallbackPlayer.isPlaying()) {
                        fallbackPlayer.pause();
                    }
                    updateFallbackSnapshot(false);
                } catch (Exception ignored) {
                }
            }
            if (mainHandler != null) {
                mainHandler.removeCallbacks(fallbackTicker);
                mainHandler.removeCallbacks(lyricTicker);
                mainHandler.removeCallbacks(carWatchdogRunnable);
            }
            cancelPendingVerify();
            releaseFallbackPlayer();
            abandonAudioFocus();
            releaseWakeLock();
            if (mediaSession != null) {
                try {
                    mediaSession.setPlaybackState(new PlaybackStateCompat.Builder()
                            .setState(PlaybackStateCompat.STATE_STOPPED, 0L, 0f)
                            .build());
                    mediaSession.setActive(false);
                } catch (Exception ignored) {
                }
            }
            AutoBridge.get().requestAppExit();
            MainActivity.finishIfRunning();
            stopForegroundSafe(true);

            stopAutoHudAndTrafficApps(AutoBridge.get().getPlaybackCopy(), () -> {
                if (AutoBridge.get().isAaConnected() || isLiveCarConnected()) {
                    return;
                }
                DimActivity.finishIfRunning();
                MainActivity.finishIfRunning();
                stopForegroundSafe(true);
                stopSelf();
            });
        };
        pendingDisconnectTask = task;
        if (mainHandler != null) {
            mainHandler.postDelayed(task, 1500L);
        } else {
            task.run();
        }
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
    }

    @Override
    public void onPlaybackSnapshotUpdated() {
        AutoBridge.StateSnapshot st = AutoBridge.get().getPlaybackCopy();
        if (!st.fromFallback && st.isPlaying && fallbackActive) {
            cancelPendingVerify();
            releaseFallbackPlayer();
        }
        if (!st.fromFallback) {
            abandonAudioFocus();
        }
        if (st.isPlaying) {
            if (st.fromFallback) {
                requestAudioFocus();
            }
            acquireWakeLock();
            lastErrorMessage = "";
        } else if (fallbackActive || AutoBridge.get().isAaConnected()) {
            acquireWakeLock();
        } else {
            releaseWakeLock();
        }
        refreshSessionAndNotification();
    }

    @Override
    public void onLibraryUpdated() {
        if (mainHandler == null) return;
        mainHandler.post(() -> {
            try {
                notifyChildrenChanged(ROOT_ID);
                notifyChildrenChanged(NODE_ALL);
                notifyChildrenChanged(NODE_FAV);
                notifyChildrenChanged(NODE_PLAYLISTS);
                notifyChildrenChanged(NODE_ALBUMS);
                notifyChildrenChanged(NODE_ARTISTS);
                notifyChildrenChanged(NODE_FOLDERS);
                notifyChildrenChanged(NODE_RADIO);
                notifyChildrenChanged(NODE_ONLINE);
                notifyChildrenChanged("online:history");
                notifyChildrenChanged(NODE_QUEUE);
            } catch (Exception ignored) {
            }
        });
    }

    @Override
    public void onWynArtUpdated() {
        refreshSessionAndNotification();
    }

    @Override
    public void onExitRequested() {
    }

    private void refreshSessionAndNotification() {
        final int seq = refreshSeq.incrementAndGet();
        if (sessionPool == null || sessionPool.isShutdown()) return;
        sessionPool.execute(() -> {
            if (seq != refreshSeq.get()) return;

            AutoBridge.StateSnapshot st = AutoBridge.get().getPlaybackCopy();
            boolean hasWyn = AutoBridge.get().hasWynArt();
            boolean useWyn = hasWyn && (st.capAlways || AutoBridge.get().isAaConnected() || AutoBridge.get().isCaptureActive());
            long wynSeq = useWyn ? AutoBridge.get().getWynArtSeq() : 0L;

            String title = st.title != null && !st.title.isEmpty() ? st.title : "Amusic";
            String rawLrc = resolveEffectiveLrc(st);
            String effectiveLyric = safe(st.lyricLine);
            long effPos = st.positionMs;
            boolean extrapolated = false;
            if (st.isPlaying && !st.fromFallback && st.updatedAtMs > 0L) {
                long delta = Math.max(0L, System.currentTimeMillis() - st.updatedAtMs);
                if (delta > 250L && delta < 3600000L) {
                    effPos += delta;
                    if (st.durationMs > 0L && effPos > st.durationMs) {
                        effPos = st.durationMs;
                    }
                    extrapolated = true;
                }
            }
            if (st.lockLyrics && !rawLrc.isEmpty()) {
                if (effectiveLyric.isEmpty() || st.fromFallback || extrapolated) {
                    String computed = computeActiveLyricLine(rawLrc, effPos + st.lyricOffsetMs, st.notifPinyin);
                    if (!computed.isEmpty()) {
                        effectiveLyric = computed;
                    }
                }
            }
            lastDispatchedLyric = effectiveLyric;
            String artistText = (st.lockLyrics && !effectiveLyric.isEmpty())
                    ? effectiveLyric
                    : (st.artist != null && !st.artist.isEmpty() ? st.artist : "Sẵn sàng phát nhạc");

            if (mainHandler != null) {
                mainHandler.removeCallbacks(lyricTicker);
                if (st.isPlaying && st.lockLyrics && !rawLrc.isEmpty() && !st.fromFallback) {
                    mainHandler.postDelayed(lyricTicker, 500L);
                }
            }

            String coverKey = (st.coverUri != null && !st.coverUri.isEmpty()) ? st.coverUri : safe(st.artworkUrl);
            String metaSig = safe(st.songId) + "|" + title + "|" + artistText + "|" + safe(st.album)
                    + "|" + st.durationMs + "|" + coverKey + "|" + wynSeq;
            String notifSig = metaSig + "|" + st.isPlaying + "|" + st.isFav + "|" + st.shuffle
                    + "|" + safe(st.repeatMode) + "|" + safe(st.notifExtra) + "|" + safe(lastErrorMessage);

            boolean metaChanged = !metaSig.equals(lastMetaSig) || cachedSessionMeta == null;
            boolean notifChanged = !notifSig.equals(lastNotifSig) || cachedNotif == null;

            Bitmap sqArt = null;
            Bitmap bandArt = null;
            boolean needNotifNow = notifChanged || (st.isPlaying && !foregroundActive);
            if (!coverKey.equals(AutoBridge.get().getOriginalCoverKey())
                    && ((st.coverUri != null && !st.coverUri.isEmpty()) || (st.artworkUrl != null && !st.artworkUrl.isEmpty()))) {
                resolveTrackCoverBitmap(st);
                HudTelemetryHub.get(getApplicationContext()).requestRefresh();
            }
            if (useWyn && wynSeq > 0L) {
                if (needNotifNow) {
                    bandArt = AutoBridge.get().decodeWynBand();
                    if (bandArt == null) {
                        bandArt = AutoBridge.get().decodeWynSquare();
                    }
                    if (bandArt == null) {
                        bandArt = resolveTrackCoverBitmap(st);
                    }
                }
            } else if (metaChanged || needNotifNow) {
                sqArt = resolveTrackCoverBitmap(st);
                bandArt = sqArt;
            }

            final MediaMetadataCompat nextMeta;
            if (metaChanged) {
                MediaMetadataCompat.Builder mb = new MediaMetadataCompat.Builder()
                        .putString(MediaMetadataCompat.METADATA_KEY_MEDIA_ID, st.songId == null ? "" : st.songId)
                        .putString(MediaMetadataCompat.METADATA_KEY_TITLE, title)
                        .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, artistText)
                        .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_TITLE, title)
                        .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_SUBTITLE, artistText)
                        .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, st.album == null ? "" : st.album)
                        .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, Math.max(0L, st.durationMs));
                if (useWyn && wynSeq > 0L) {
                    String auth = getPackageName() + ".wynart";
                    String wynKey = AutoBridge.get().getWynArtKey();
                    String sqUri = "content://" + auth + "/sq/" + wynKey + ".jpg";
                    String bandUri = "content://" + auth + "/band/" + (st.capBand ? "b" : "s") + wynKey + ".jpg";
                    mb.putString(MediaMetadataCompat.METADATA_KEY_ALBUM_ART_URI, sqUri);
                    mb.putString(MediaMetadataCompat.METADATA_KEY_ART_URI, sqUri);
                    mb.putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_ICON_URI, bandUri);
                } else {
                    mb.putBitmap(MediaMetadataCompat.METADATA_KEY_ART, sqArt);
                    mb.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, sqArt);
                    mb.putBitmap(MediaMetadataCompat.METADATA_KEY_DISPLAY_ICON, bandArt);
                }
                nextMeta = mb.build();
                cachedSessionMeta = nextMeta;
                lastMetaSig = metaSig;
            } else {
                nextMeta = null;
            }

            final Notification nextNotification;
            if (needNotifNow) {
                if (bandArt == null && cachedSessionMeta != null) {
                    bandArt = cachedSessionMeta.getBitmap(MediaMetadataCompat.METADATA_KEY_DISPLAY_ICON);
                }
                nextNotification = buildNotification(title, artistText, st, bandArt);
                cachedNotif = nextNotification;
                lastNotifSig = notifSig;
            } else {
                nextNotification = null;
            }

            long actions = PlaybackStateCompat.ACTION_PLAY
                    | PlaybackStateCompat.ACTION_PAUSE
                    | PlaybackStateCompat.ACTION_PLAY_PAUSE
                    | PlaybackStateCompat.ACTION_SKIP_TO_NEXT
                    | PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS
                    | PlaybackStateCompat.ACTION_SEEK_TO
                    | PlaybackStateCompat.ACTION_PLAY_FROM_MEDIA_ID
                    | PlaybackStateCompat.ACTION_PLAY_FROM_SEARCH
                    | PlaybackStateCompat.ACTION_SET_SHUFFLE_MODE
                    | PlaybackStateCompat.ACTION_SET_REPEAT_MODE
                    | PlaybackStateCompat.ACTION_STOP;

            int pbState;
            if (!lastErrorMessage.isEmpty()) {
                pbState = PlaybackStateCompat.STATE_ERROR;
            } else if (fallbackPreparing && st.isPlaying) {
                pbState = PlaybackStateCompat.STATE_BUFFERING;
            } else if (st.isPlaying) {
                pbState = PlaybackStateCompat.STATE_PLAYING;
            } else if (st.songId != null && !st.songId.isEmpty()) {
                pbState = PlaybackStateCompat.STATE_PAUSED;
            } else {
                pbState = PlaybackStateCompat.STATE_NONE;
            }

            PlaybackStateCompat.Builder pb = new PlaybackStateCompat.Builder()
                    .setActions(actions)
                    .setState(pbState, Math.max(0L, effPos), st.isPlaying && !fallbackPreparing ? 1.0f : 0.0f);

            if (!lastErrorMessage.isEmpty()) {
                pb.setErrorMessage(PlaybackStateCompat.ERROR_CODE_APP_ERROR, lastErrorMessage);
            }

            pb.addCustomAction(new PlaybackStateCompat.CustomAction.Builder(
                    ACTION_FAV,
                    st.isFav ? "Bỏ yêu thích" : "Yêu thích",
                    st.isFav ? R.drawable.ic_n_heart_on : R.drawable.ic_n_heart_off
            ).build());

            PlaybackStateCompat.CustomAction shuffleAction = new PlaybackStateCompat.CustomAction.Builder(
                    ACTION_SHUFFLE,
                    st.shuffle ? "Ngẫu nhiên: Bật" : "Ngẫu nhiên: Tắt",
                    st.shuffle ? R.drawable.ic_n_shuffle_on : R.drawable.ic_n_shuffle_off
            ).build();

            int repIcon = "one".equals(st.repeatMode)
                    ? R.drawable.ic_n_repeat_one
                    : ("all".equals(st.repeatMode) ? R.drawable.ic_n_repeat_all : R.drawable.ic_n_repeat_off);
            String repLabel = "one".equals(st.repeatMode)
                    ? "Lặp: 1 bài"
                    : ("all".equals(st.repeatMode) ? "Lặp: Tất cả" : "Lặp: Tắt");
            PlaybackStateCompat.CustomAction repeatAction = new PlaybackStateCompat.CustomAction.Builder(
                    ACTION_REPEAT,
                    repLabel,
                    repIcon
            ).build();

            if ("repeat".equals(st.notifExtra)) {
                pb.addCustomAction(repeatAction);
                pb.addCustomAction(shuffleAction);
            } else {
                pb.addCustomAction(shuffleAction);
                pb.addCustomAction(repeatAction);
            }
            if ("share_overlay".equals(st.aaHudMode)) {
                boolean fullActive = HudTelemetryHub.get(getApplicationContext())
                        .computeEffectiveFullLimit(st.aaFullLimitCover);
                pb.addCustomAction(new PlaybackStateCompat.CustomAction.Builder(
                        ACTION_SPEED_FULL,
                        fullActive ? "Thu nhỏ biển tốc độ" : "Phóng to tốc độ tối đa",
                        fullActive ? R.drawable.ic_n_speed_on : R.drawable.ic_n_speed_off
                ).build());
            }

            final PlaybackStateCompat builtState = pb.build();
            final int sessionShuffle = st.shuffle
                    ? PlaybackStateCompat.SHUFFLE_MODE_ALL
                    : PlaybackStateCompat.SHUFFLE_MODE_NONE;
            final int sessionRepeat = "one".equals(st.repeatMode)
                    ? PlaybackStateCompat.REPEAT_MODE_ONE
                    : ("all".equals(st.repeatMode)
                    ? PlaybackStateCompat.REPEAT_MODE_ALL
                    : PlaybackStateCompat.REPEAT_MODE_NONE);

            if (seq != refreshSeq.get()) return;
            mainHandler.post(() -> {
                if (mediaSession == null) return;
                if (nextMeta != null) {
                    try {
                        mediaSession.setMetadata(nextMeta);
                    } catch (Throwable t) {
                        // Retry without embedded bitmaps if Binder transaction size is exceeded
                        try {
                            mediaSession.setMetadata(new MediaMetadataCompat.Builder()
                                    .putString(MediaMetadataCompat.METADATA_KEY_MEDIA_ID, st.songId == null ? "" : st.songId)
                                    .putString(MediaMetadataCompat.METADATA_KEY_TITLE, title)
                                    .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, artistText)
                                    .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_TITLE, title)
                                    .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_SUBTITLE, artistText)
                                    .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, st.album == null ? "" : st.album)
                                    .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, Math.max(0L, st.durationMs))
                                    .build());
                        } catch (Throwable ignored) {
                        }
                    }
                }
                try {
                    mediaSession.setShuffleMode(sessionShuffle);
                    mediaSession.setRepeatMode(sessionRepeat);
                    mediaSession.setPlaybackState(builtState);
                    mediaSession.setActive(st.isPlaying || (st.songId != null && !st.songId.isEmpty()) || useWyn);
                } catch (Throwable ignored) {
                }

                boolean hasLoadedTrack = (st.songId != null && !st.songId.isEmpty())
                        || (title != null && !title.isEmpty() && !"Amusic".equals(title));
                boolean keepAlive = st.isPlaying || hasLoadedTrack || useWyn || fallbackActive;
                if (keepAlive) {
                    Notification notifToPost = nextNotification != null ? nextNotification : cachedNotif;
                    if (notifToPost != null) {
                        if (!foregroundActive && (st.isPlaying || AutoBridge.get().isAaConnected())) {
                            try {
                                startForegroundMedia(notifToPost);
                                foregroundActive = true;
                            } catch (Throwable ignored) {
                                try {
                                    NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
                                    if (nm != null) nm.notify(NOTIF_ID, notifToPost);
                                } catch (Throwable ignored2) {
                                }
                            }
                        } else if (nextNotification != null || !foregroundActive) {
                            try {
                                NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
                                if (nm != null) {
                                    nm.notify(NOTIF_ID, notifToPost);
                                } else if (foregroundActive) {
                                    startForegroundMedia(notifToPost);
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    }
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

        NotificationCompat.Builder b = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_music)
                .setContentTitle(title)
                .setContentText(subtitle)
                .setContentIntent(contentPi)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
                .setOnlyAlertOnce(true)
                .setOngoing(st.isPlaying)
                .addAction(st.isFav ? R.drawable.ic_n_heart_on : R.drawable.ic_n_heart_off, "Yêu thích", favPi)
                .addAction(R.drawable.ic_n_prev, "Bài trước", prevPi)
                .addAction(st.isPlaying ? R.drawable.ic_n_pause : R.drawable.ic_n_play,
                        st.isPlaying ? "Tạm dừng" : "Phát", playPausePi)
                .addAction(R.drawable.ic_n_next, "Bài tiếp", nextPi)
                .addAction(extraIcon, extraTitle, extraPi);

        if (largeIcon != null && !largeIcon.isRecycled()) {
            b.setLargeIcon(largeIcon);
        }
        if (mediaSession != null) {
            b.setStyle(new androidx.media.app.NotificationCompat.MediaStyle()
                    .setMediaSession(mediaSession.getSessionToken())
                    .setShowActionsInCompactView(1, 2, 3));
        }
        return b.build();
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
                    loaded = AutoBridge.decodeSampledBitmap(pic, 512);
                }
            } catch (Throwable ignored) {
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
                        ByteArrayOutputStream bos = new ByteArrayOutputStream();
                        byte[] buf = new byte[16384];
                        int r;
                        int total = 0;
                        while ((r = is.read(buf)) != -1) {
                            total += r;
                            if (total > 4 * 1024 * 1024) break;
                            bos.write(buf, 0, r);
                        }
                        byte[] imgBytes = bos.toByteArray();
                        if (imgBytes.length > 0) {
                            loaded = AutoBridge.decodeSampledBitmap(imgBytes, 512);
                        }
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        if (loaded == null) loaded = getDefaultArtBitmap();
        synchronized (coverCacheLock) {
            cachedCoverKey = key;
            cachedCoverBitmap = loaded;
        }
        AutoBridge.get().setOriginalCoverBitmap(key, loaded);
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

    private void startForegroundMedia(Notification notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        } else {
            startForeground(NOTIF_ID, notification);
        }
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null && nm.getNotificationChannel(CHANNEL_ID) == null) {
                NotificationChannel ch = new NotificationChannel(
                        CHANNEL_ID,
                        "Phát nhạc Amusic",
                        NotificationManager.IMPORTANCE_DEFAULT
                );
                ch.setSound(null, null);
                ch.enableVibration(false);
                ch.setShowBadge(false);
                ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
                nm.createNotificationChannel(ch);
            }
        }
    }

    private void stopForegroundSafe(boolean removeNotification) {
        foregroundActive = false;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(removeNotification ? STOP_FOREGROUND_REMOVE : STOP_FOREGROUND_DETACH);
            } else {
                stopForeground(removeNotification);
            }
        } catch (Throwable ignored) {
        }
    }

    private synchronized List<LrcItem> getParsedLrc(String raw) {
        if (raw == null || raw.isEmpty()) return Collections.emptyList();
        if (raw.equals(cachedLrcSource)) return cachedLrcItems;
        List<LrcItem> parsed = new ArrayList<>();
        String[] lines = raw.split("\\r?\\n");
        for (String line : lines) {
            if (line == null || line.trim().isEmpty()) continue;
            Matcher m = LRC_LINE_PATTERN.matcher(line);
            List<Long> times = new ArrayList<>();
            int lastEnd = 0;
            while (m.find()) {
                try {
                    long min = Long.parseLong(m.group(1));
                    long sec = Long.parseLong(m.group(2));
                    String fracStr = m.group(3);
                    long ms = 0L;
                    if (fracStr != null && !fracStr.isEmpty()) {
                        if (fracStr.length() == 1) ms = Long.parseLong(fracStr) * 100L;
                        else if (fracStr.length() == 2) ms = Long.parseLong(fracStr) * 10L;
                        else ms = Long.parseLong(fracStr.substring(0, 3));
                    }
                    times.add(min * 60000L + sec * 1000L + ms);
                    lastEnd = m.end();
                } catch (Exception ignored) {
                }
            }
            if (!times.isEmpty()) {
                String text = line.substring(lastEnd).trim();
                for (Long tm : times) {
                    parsed.add(new LrcItem(tm, text));
                }
            }
        }
        Collections.sort(parsed, (a, b) -> Long.compare(a.timeMs, b.timeMs));
        cachedLrcSource = raw;
        cachedLrcItems = parsed;
        return parsed;
    }

    private String computeActiveLyricLine(String raw, long posMs, boolean preferPinyin) {
        List<LrcItem> list = getParsedLrc(raw);
        if (list.isEmpty()) return "";
        List<String> activeGroup = null;
        int i = 0;
        while (i < list.size()) {
            long baseTime = list.get(i).timeMs;
            if (baseTime > posMs + 150L) {
                break;
            }
            List<String> bucket = new ArrayList<>();
            while (i < list.size() && Math.abs(list.get(i).timeMs - baseTime) < 100L) {
                String t = list.get(i).text;
                if (t != null && !t.trim().isEmpty()) {
                    bucket.add(t.trim());
                }
                i++;
            }
            if (!bucket.isEmpty()) {
                activeGroup = bucket;
            }
        }
        if (activeGroup == null || activeGroup.isEmpty()) return "";
        String hanLine = null;
        String pinyinLine = null;
        for (String line : activeGroup) {
            if (hanLine == null && containsHan(line)) {
                hanLine = line;
            } else if (pinyinLine == null && isPinyinLine(line)) {
                pinyinLine = line;
            }
        }
        if (hanLine != null) {
            if (preferPinyin && pinyinLine != null) {
                return pinyinLine;
            }
            return hanLine;
        }
        return activeGroup.get(0);
    }

    private static boolean containsHan(String s) {
        if (s == null || s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c >= '\u4e00' && c <= '\u9fff') || (c >= '\u3400' && c <= '\u4dbf')) return true;
        }
        return false;
    }

    private static final String VI_UNIQUE_CHARS =
            "ăâđêôơưĂÂĐÊÔƠƯạảãấầẩẫậắằẳẵặẹẻẽếềểễệỉĩịọỏốồổỗộớờởỡợụủứừửữựỳỵỷỹ"
                    + "ẠẢÃẤẦẨẪẬẮẰẲẴẶẸẺẼẾỀỂỄỆỈĨỊỌỎỐỒỔỖỘỚỜỞỠỢỤỦỨỪỬỮỰỲỴỶỸ";

    private static final String PINYIN_TONE_CHARS =
            "āǎēěīǐōǒūǔǖǘǚǜĀǍĒĚĪǏŌǑŪǓǕǗǙǛ";

    private static final String ANY_PINYIN_VOWEL_CHARS =
            "āáǎàēéěèīíǐìōóǒòūúǔùǖǘǚǜĀÁǍÀĒÉĚÈĪÍǏÌŌÓǑÒŪÚǓÙǕǗǙǛ";

    private static final Pattern PINYIN_SYLLABLE_PATTERN = Pattern.compile(
            "^(?:[bpmfdtnlgkhjqxrzcsyw]|zh|ch|sh)?(?:a|o|e|ai|ei|ao|ou|an|en|ang|eng|er|i|ia|ie|iao|iu|ian|in|iang|ing|iong|u|ua|uo|uai|ui|uan|un|uang|ueng|v|ve|van|vn|n|ng)r?$",
            Pattern.CASE_INSENSITIVE
    );

    private static boolean isVietnameseText(String s) {
        if (s == null || s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            if (VI_UNIQUE_CHARS.indexOf(s.charAt(i)) >= 0) return true;
        }
        return false;
    }

    private static boolean isPinyinLine(String raw) {
        if (raw == null) return false;
        String s = raw.trim();
        if (s.isEmpty() || containsHan(s) || isVietnameseText(s)) return false;
        boolean hasUniqueTone = false;
        boolean hasAnyToneVowel = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (PINYIN_TONE_CHARS.indexOf(c) >= 0) {
                hasUniqueTone = true;
                break;
            }
            if (ANY_PINYIN_VOWEL_CHARS.indexOf(c) >= 0) {
                hasAnyToneVowel = true;
            }
        }
        if (hasUniqueTone) return true;

        String cleaned = s.replaceAll("\\[[^\\]]*\\]", " ")
                .replaceAll("[^\\p{L}\\p{N}\\s']", " ")
                .trim();
        if (cleaned.isEmpty()) return false;
        String[] tokens = cleaned.split("\\s+");
        if (tokens.length == 0) return false;
        int pyHits = 0;
        for (String tok : tokens) {
            if (tok.isEmpty()) continue;
            String folded = java.text.Normalizer.normalize(
                    tok.replace('ü', 'v').replace('Ü', 'v')
                            .replace('ǖ', 'v').replace('ǘ', 'v').replace('ǚ', 'v').replace('ǜ', 'v'),
                    java.text.Normalizer.Form.NFD
            ).replaceAll("[\\u0300-\\u036f]", "").toLowerCase(Locale.ROOT);
            if (PINYIN_SYLLABLE_PATTERN.matcher(folded).matches()) {
                pyHits++;
            }
        }
        if (hasAnyToneVowel) {
            return pyHits * 100 >= tokens.length * 65;
        }
        return tokens.length >= 3 && pyHits * 100 >= tokens.length * 85;
    }
}
