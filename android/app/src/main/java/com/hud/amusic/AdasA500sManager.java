package com.hud.amusic;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.location.Location;
import android.location.LocationManager;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.RouteInfo;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.view.Surface;

import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.rtsp.RtspMediaSource;

import com.google.mediapipe.framework.image.BitmapImageBuilder;
import com.google.mediapipe.framework.image.MPImage;
import com.google.mediapipe.tasks.components.containers.Category;
import com.google.mediapipe.tasks.components.containers.Detection;
import com.google.mediapipe.tasks.core.BaseOptions;
import com.google.mediapipe.tasks.vision.core.RunningMode;
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetector;
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetectorResult;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import javax.net.SocketFactory;

/**
 * Offline forward-vehicle ADAS powered by 70mai A500S Wi-Fi RTSP video stream +
 * MediaPipe EfficientDet-Lite0 vehicle detection + Vietnamese legal minimum safe distance
 * (Thông tư 38/2024/TT-BGTVT: 60->35m, 80->55m, 100->70m, >100->100m).
 */
public final class AdasA500sManager {

    private static final String PREFS = "amusic_adas_prefs";
    private static final String KEY_TOKEN = "banya_token";
    private static final String BANYA_SECRET = "73VpsAfdety8FDd0";
    private static final String MODEL_ASSET = "vehicle_detector.tflite";
    private static final String[] DEFAULT_RTSP_CANDIDATES = new String[]{
            "rtsp://192.168.0.1:554/livestream/12",
            "rtsp://192.168.0.1:554/live/ch0",
            "rtsp://192.168.0.1:554/liveRTSP/av4"
    };

    // Level constants compatible with xADAS HUD Link v1
    public static final int LEVEL_NONE = 0;
    public static final int LEVEL_SAFE = 1;
    public static final int LEVEL_NEAR = 2;
    public static final int LEVEL_TOO_CLOSE = 3;
    public static final int LEVEL_NO_GPS = 4;

    public static final class AdasSnapshot {
        public boolean enabled = false;
        public boolean streaming = false;
        public boolean detectorReady = false;
        public int speedKmh = -1;
        public int speedLimitKmh = 0;
        public int refSpeedKmh = -1;
        public int distanceM = -1;
        public int minimumM = -1;
        public int level = LEVEL_NONE;
        public String vehicleType = "";
        public String status = "Đang tắt";
        public String activeRtspUrl = "";
        public long lastFrameAtMs = 0L;
        public long updatedAtMs = 0L;
    }

    public interface AdasListener {
        void onAdasUpdated(AdasSnapshot snapshot);
    }

    private static volatile AdasA500sManager instance;

    public static AdasA500sManager get(Context ctx) {
        if (instance == null) {
            synchronized (AdasA500sManager.class) {
                if (instance == null) {
                    instance = new AdasA500sManager(ctx.getApplicationContext());
                }
            }
        }
        return instance;
    }

    private final Context appContext;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ScheduledExecutorService aiExecutor = Executors.newSingleThreadScheduledExecutor();
    private final CopyOnWriteArrayList<AdasListener> listeners = new CopyOnWriteArrayList<>();
    private final Object stateLock = new Object();
    private final AdasSnapshot state = new AdasSnapshot();

    private volatile boolean enabled = false;
    private volatile String customRtspUrl = DEFAULT_RTSP_CANDIDATES[0];
    private volatile String ruleMode = "law_max"; // law_max | law_speed | ttc_2s
    private volatile float distanceScale = 1.0f;
    private volatile float laneCenterX = 0.50f;
    private volatile float laneWidthScale = 1.0f;
    private volatile boolean voiceAlert = true;
    private volatile int activeSpeedMinKmh = 35;

    private volatile String savedToken = "";
    private volatile int candidateIdx = 0;
    private volatile long lastReconnectAtMs = 0L;
    private volatile long lastAlertBeepAtMs = 0L;
    private volatile float smoothedDistM = -1f;
    private volatile String previewDataUrl = "";
    private volatile long lastPreviewMs = 0L;
    private volatile boolean emitPreview = false;

    private ObjectDetector objectDetector;
    private GlFrameGrabber glGrabber;
    private ExoPlayer exoPlayer;
    private ScheduledFuture<?> inferTask;
    private ToneGenerator toneGen;

    private AdasA500sManager(Context appContext) {
        this.appContext = appContext;
        try {
            SharedPreferences sp = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            savedToken = sp.getString(KEY_TOKEN, "");
        } catch (Throwable ignored) {
        }
    }

    public void addListener(AdasListener l) {
        if (l != null) listeners.addIfAbsent(l);
    }

    public void removeListener(AdasListener l) {
        if (l != null) listeners.remove(l);
    }

    public void setEmitPreview(boolean emit) {
        this.emitPreview = emit;
    }

    public void configure(
            boolean nextEnabled,
            String rtspUrl,
            String nextRuleMode,
            double nextScale,
            double nextLaneCenter,
            double nextLaneWidth,
            boolean nextVoiceAlert
    ) {
        String cleanUrl = rtspUrl != null ? rtspUrl.trim() : "";
        if (cleanUrl.isEmpty()) cleanUrl = DEFAULT_RTSP_CANDIDATES[0];
        String normRule = nextRuleMode != null ? nextRuleMode.trim() : "law_max";
        if (!normRule.equals("law_speed") && !normRule.equals("ttc_2s")) normRule = "law_max";

        boolean urlChanged = !cleanUrl.equals(this.customRtspUrl);
        this.customRtspUrl = cleanUrl;
        this.ruleMode = normRule;
        this.distanceScale = (float) Math.max(0.55, Math.min(1.65, nextScale > 0 ? nextScale : 1.0));
        this.laneCenterX = (float) Math.max(0.30, Math.min(0.70, nextLaneCenter > 0 ? nextLaneCenter : 0.50));
        this.laneWidthScale = (float) Math.max(0.60, Math.min(1.50, nextLaneWidth > 0 ? nextLaneWidth : 1.0));
        this.voiceAlert = nextVoiceAlert;
        persistConfig(nextEnabled);

        if (nextEnabled != this.enabled || (nextEnabled && urlChanged)) {
            this.enabled = nextEnabled;
            if (nextEnabled) {
                startInternal();
            } else {
                stopInternal();
            }
        }
    }

    public void stopForDisconnect() {
        if (this.enabled) {
            this.enabled = false;
            stopInternal();
        }
    }

    public void resumeSavedIfEnabled() {
        try {
            SharedPreferences sp = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            if (!sp.getBoolean("cfg_enabled", false)) return;
            String url = sp.getString("cfg_rtsp", DEFAULT_RTSP_CANDIDATES[0]);
            String rule = sp.getString("cfg_rule", "law_max");
            float scale = sp.getFloat("cfg_scale", 1.0f);
            float center = sp.getFloat("cfg_center", 0.50f);
            float width = sp.getFloat("cfg_width", 1.0f);
            boolean voice = sp.getBoolean("cfg_voice", true);
            configure(true, url, rule, scale, center, width, voice);
        } catch (Throwable ignored) {
        }
    }

    private void persistConfig(boolean nextEnabled) {
        try {
            SharedPreferences sp = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            sp.edit()
                    .putBoolean("cfg_enabled", nextEnabled)
                    .putString("cfg_rtsp", customRtspUrl)
                    .putString("cfg_rule", ruleMode)
                    .putFloat("cfg_scale", distanceScale)
                    .putFloat("cfg_center", laneCenterX)
                    .putFloat("cfg_width", laneWidthScale)
                    .putBoolean("cfg_voice", voiceAlert)
                    .apply();
        } catch (Throwable ignored) {
        }
    }

    public AdasSnapshot getSnapshotCopy() {
        synchronized (stateLock) {
            AdasSnapshot copy = new AdasSnapshot();
            copy.enabled = state.enabled;
            copy.streaming = state.streaming;
            copy.detectorReady = state.detectorReady;
            copy.speedKmh = state.speedKmh;
            copy.speedLimitKmh = state.speedLimitKmh;
            copy.refSpeedKmh = state.refSpeedKmh;
            copy.distanceM = state.distanceM;
            copy.minimumM = state.minimumM;
            copy.level = state.level;
            copy.vehicleType = state.vehicleType;
            copy.status = state.status;
            copy.activeRtspUrl = state.activeRtspUrl;
            copy.lastFrameAtMs = state.lastFrameAtMs;
            copy.updatedAtMs = state.updatedAtMs;
            return copy;
        }
    }

    public String getLatestPreviewDataUrl() {
        return previewDataUrl;
    }

    /**
     * Initiates 70mai A500S CGI pairing (BindByBanya + UserconfirmByBanya) over the bound Wi-Fi network.
     * Note: some firmware builds prompt the user to tap the power button on the dashcam once.
     */
    public interface PairCallback {
        void onComplete(boolean ok, String message);
    }

    public void pairA500sAsync(PairCallback cb) {
        aiExecutor.execute(() -> {
            Network wifiNet = findDashcamWifiNetwork();
            if (wifiNet == null) {
                if (cb != null) cb.onComplete(false, "Chưa kết nối Wi-Fi camera 70mai A500S (192.168.0.x)");
                return;
            }
            try {
                String uid = "amusic" + Long.toString(Math.abs(android.os.Build.MODEL.hashCode()), 36);
                String key1 = md5Hex(uid + BANYA_SECRET);
                String bindResp = httpGetOnNetwork(
                        wifiNet,
                        "http://192.168.0.1/cgi-bin/BindByBanya.cgi?&-usr=" + uid + "&-signkey=" + key1
                );
                if (bindResp == null || bindResp.isEmpty()) {
                    if (cb != null) cb.onComplete(false, "Camera 192.168.0.1 không phản hồi CGI (đang thử RTSP trực tiếp vẫn hoạt động)");
                    return;
                }
                JSONObject obj = new JSONObject(bindResp);
                String token = obj.optString("Token", obj.optString("token", ""));
                String ts = obj.optString("timestamp", String.valueOf(System.currentTimeMillis() / 1000L));
                if (!token.isEmpty()) {
                    saveToken(token);
                }
                // Poll UserconfirmByBanya up to ~12 seconds so user can press confirm button on A500S if prompted
                for (int i = 0; i < 10; i++) {
                    String key2 = md5Hex(ts + BANYA_SECRET);
                    String confResp = httpGetOnNetwork(
                            wifiNet,
                            "http://192.168.0.1/cgi-bin/UserconfirmByBanya.cgi?&-timestamp=" + ts + "&-signkey=" + key2
                    );
                    if (confResp != null && confResp.contains("\"ResultCode\":0")) {
                        if (cb != null) cb.onComplete(true, "Đã ghép nối thành công với 70mai A500S!");
                        return;
                    }
                    Thread.sleep(1200L);
                }
                if (!savedToken.isEmpty()) {
                    if (cb != null) cb.onComplete(true, "Đã lưu token từ A500S. Hãy mở RTSP hoặc bấm xác nhận trên camera nếu có hỏi.");
                } else {
                    if (cb != null) cb.onComplete(false, "Hết thời gian chờ bấm xác nhận trên camera 70mai A500S.");
                }
            } catch (Throwable t) {
                if (cb != null) cb.onComplete(false, "Lỗi CGI A500S: " + t.getMessage());
            }
        });
    }

    /**
     * Computes Vietnamese road law minimum safe distance (Thông tư 38/2024/TT-BGTVT Điều 11).
     */
    public static int computeLegalMinimumMeters(int speedKmh, int speedLimitKmh, String mode, int minActiveSpeed) {
        int spd = Math.max(0, speedKmh);
        int lim = Math.max(0, speedLimitKmh);
        if ("law_speed".equals(mode)) {
            if (spd < minActiveSpeed) return -1;
            return legalTableMeters(spd);
        }
        if ("ttc_2s".equals(mode)) {
            int ref = Math.max(spd, lim);
            if (spd >= 0 && spd < minActiveSpeed && lim <= 0) return -1;
            if (ref < minActiveSpeed) return -1;
            return Math.max(10, Math.round((ref / 3.6f) * 2.0f));
        }
        // "law_max": uses max(currentSpeed, speedLimit) when moving (or limit directly if > 0 while GPS idle)
        int ref = Math.max(spd, lim);
        if (spd >= 0 && spd < minActiveSpeed && lim <= 0) return -1;
        if (ref < minActiveSpeed) return -1;
        return legalTableMeters(ref);
    }

    private static int legalTableMeters(int speedOrLimit) {
        if (speedOrLimit <= 60) return 35;
        if (speedOrLimit <= 80) return 55;
        if (speedOrLimit <= 100) return 70;
        return 100;
    }

    private synchronized void startInternal() {
        smoothedDistM = -1f;
        candidateIdx = 0;
        updateStatus(true, false, "Đang khởi tạo AI & tìm Wi-Fi 70mai A500S...");

        aiExecutor.execute(() -> {
            ensureDetectorLoaded();
            if (!enabled) return;
            ensureGlReady();
            connectRtspStream();
        });

        if (inferTask == null || inferTask.isCancelled()) {
            inferTask = aiExecutor.scheduleWithFixedDelay(this::processTick, 300, 220, TimeUnit.MILLISECONDS);
        }
    }

    public synchronized void stopInternal() {
        enabled = false;
        smoothedDistM = -1f;
        previewDataUrl = "";
        if (inferTask != null) {
            inferTask.cancel(false);
            inferTask = null;
        }
        mainHandler.post(() -> {
            if (exoPlayer != null) {
                try {
                    exoPlayer.stop();
                    exoPlayer.release();
                } catch (Throwable ignored) {
                }
                exoPlayer = null;
            }
        });
        if (glGrabber != null) {
            glGrabber.release();
            glGrabber = null;
        }
        synchronized (stateLock) {
            state.enabled = false;
            state.streaming = false;
            state.distanceM = -1;
            state.minimumM = -1;
            state.level = LEVEL_NONE;
            state.vehicleType = "";
            state.status = "Đang tắt";
        }
        notifyListeners();
    }

    private void ensureDetectorLoaded() {
        if (objectDetector != null) return;
        try {
            BaseOptions baseOpts = BaseOptions.builder()
                    .setModelAssetPath(MODEL_ASSET)
                    .build();
            ObjectDetector.ObjectDetectorOptions opts = ObjectDetector.ObjectDetectorOptions.builder()
                    .setBaseOptions(baseOpts)
                    .setRunningMode(RunningMode.IMAGE)
                    .setScoreThreshold(0.36f)
                    .setMaxResults(10)
                    .build();
            objectDetector = ObjectDetector.createFromOptions(appContext, opts);
            synchronized (stateLock) {
                state.detectorReady = true;
            }
        } catch (Throwable t) {
            synchronized (stateLock) {
                state.detectorReady = false;
                state.status = "Lỗi nạp model AI: " + t.getMessage();
            }
        }
    }

    private void ensureGlReady() {
        if (glGrabber != null) return;
        GlFrameGrabber g = new GlFrameGrabber(640, 360);
        g.initBlocking();
        glGrabber = g;
    }

    private String pickNextRtspUrl() {
        if (candidateIdx == 0 && customRtspUrl != null && !customRtspUrl.isEmpty()) {
            return customRtspUrl;
        }
        int idx = (candidateIdx) % DEFAULT_RTSP_CANDIDATES.length;
        return DEFAULT_RTSP_CANDIDATES[idx];
    }

    private void connectRtspStream() {
        if (!enabled) return;
        lastReconnectAtMs = System.currentTimeMillis();
        Network wifiNet = findDashcamWifiNetwork();
        if (wifiNet == null) {
            updateStatus(true, false, "Chưa thấy Wi-Fi camera 70mai A500S (192.168.0.x)");
            return;
        }
        final String rtspUrl = pickNextRtspUrl();
        final SocketFactory wifiSf = wifiNet.getSocketFactory();
        final GlFrameGrabber grabber = this.glGrabber;
        if (grabber == null || grabber.getSurface() == null) return;

        updateStatus(true, false, "Đang kết nối luồng video " + rtspUrl + "...");
        mainHandler.post(() -> {
            if (!enabled) return;
            try {
                if (exoPlayer != null) {
                    exoPlayer.stop();
                    exoPlayer.release();
                    exoPlayer = null;
                }
                ExoPlayer player = new ExoPlayer.Builder(appContext).build();
                player.setVideoSurface(grabber.getSurface());
                player.addListener(new Player.Listener() {
                    @Override
                    public void onPlaybackStateChanged(int playbackState) {
                        if (playbackState == Player.STATE_READY) {
                            synchronized (stateLock) {
                                state.streaming = true;
                                state.activeRtspUrl = rtspUrl;
                                state.status = "A500S đã kết nối · đang quét AI";
                            }
                            notifyListeners();
                        } else if (playbackState == Player.STATE_ENDED || playbackState == Player.STATE_IDLE) {
                            synchronized (stateLock) {
                                state.streaming = false;
                            }
                        }
                    }

                    @Override
                    public void onPlayerError(PlaybackException error) {
                        candidateIdx = (candidateIdx + 1) % DEFAULT_RTSP_CANDIDATES.length;
                        synchronized (stateLock) {
                            state.streaming = false;
                            state.status = "Mất luồng " + rtspUrl + " (" + error.getErrorCodeName() + "), thử lại...";
                        }
                        notifyListeners();
                    }
                });
                RtspMediaSource source = new RtspMediaSource.Factory()
                        .setSocketFactory(wifiSf)
                        .setForceUseRtpTcp(true)
                        .setTimeoutMs(6000L)
                        .createMediaSource(MediaItem.fromUri(Uri.parse(rtspUrl)));
                player.setMediaSource(source);
                player.prepare();
                player.setPlayWhenReady(true);
                exoPlayer = player;
            } catch (Throwable t) {
                updateStatus(true, false, "Lỗi phát RTSP: " + t.getMessage());
            }
        });
    }

    private void processTick() {
        if (!enabled) return;
        long now = System.currentTimeMillis();

        // Check RTSP connection liveness & reconnect if needed
        boolean hasStream;
        long lastFrame;
        synchronized (stateLock) {
            hasStream = state.streaming;
            lastFrame = state.lastFrameAtMs;
        }
        if ((!hasStream || (lastFrame > 0L && now - lastFrame > 7000L)) && now - lastReconnectAtMs > 6500L) {
            connectRtspStream();
        }

        GlFrameGrabber grabber = this.glGrabber;
        ObjectDetector detector = this.objectDetector;
        if (grabber == null || detector == null) return;

        Bitmap frame = grabber.grabFrameIfAvailable();
        if (frame == null || frame.isRecycled()) return;

        try {
            int w = frame.getWidth();
            int h = frame.getHeight();
            MPImage mpImage = new BitmapImageBuilder(frame).build();
            ObjectDetectorResult result;
            try {
                result = detector.detect(mpImage);
            } finally {
                mpImage.close();
            }

            TrafficShareManager.TrafficSnapshot traffic = TrafficShareManager.get(appContext).getSnapshotCopy();
            int speedKmh = (traffic.speedKmh >= 0 && now - traffic.updatedAtMs < 6000L)
                    ? traffic.speedKmh
                    : readGpsSpeedFallbackKmh();
            int speedLimit = (traffic.speedLimitKmh > 0 && now - traffic.updatedAtMs < 8000L)
                    ? traffic.speedLimitKmh
                    : 0;

            TrackedTarget bestTarget = findClosestInLaneVehicle(result, w, h);
            int distM = -1;
            String vehType = "";
            if (bestTarget != null) {
                smoothedDistM = smoothedDistM < 0f
                        ? bestTarget.distM
                        : (0.45f * bestTarget.distM + 0.55f * smoothedDistM);
                distM = Math.max(1, Math.round(smoothedDistM));
                vehType = bestTarget.label;
            } else {
                smoothedDistM = -1f;
            }

            int refSpeed = "law_speed".equals(ruleMode) ? speedKmh : Math.max(speedKmh, speedLimit);
            int minSafeM = computeLegalMinimumMeters(speedKmh, speedLimit, ruleMode, activeSpeedMinKmh);
            int level = LEVEL_NONE;
            if (distM > 0) {
                if (speedKmh < 0 && speedLimit <= 0) {
                    level = LEVEL_NO_GPS;
                } else if (minSafeM <= 0 || distM > minSafeM + 5) {
                    level = LEVEL_SAFE;
                } else if (distM >= minSafeM) {
                    level = LEVEL_NEAR;
                } else {
                    level = LEVEL_TOO_CLOSE;
                }
            }

            String statusText;
            if (distM > 0 && minSafeM > 0) {
                String warnTag = level == LEVEL_TOO_CLOSE ? "QUÁ GẦN!" : (level == LEVEL_NEAR ? "Gần" : "An toàn");
                statusText = String.format(Locale.US, "Xe trước %dm · Tối thiểu %dm (%s)", distM, minSafeM, warnTag);
            } else if (distM > 0) {
                statusText = String.format(Locale.US, "Xe trước %dm (Tốc độ %d km/h)", distM, Math.max(0, speedKmh));
            } else {
                statusText = "A500S đang quét · làn trước trống";
            }

            synchronized (stateLock) {
                state.enabled = true;
                state.streaming = true;
                state.speedKmh = speedKmh;
                state.speedLimitKmh = speedLimit;
                state.refSpeedKmh = refSpeed;
                state.distanceM = distM;
                state.minimumM = minSafeM;
                state.level = level;
                state.vehicleType = vehType;
                state.lastFrameAtMs = now;
                state.updatedAtMs = now;
                state.status = statusText;
            }

            if (level == LEVEL_TOO_CLOSE && voiceAlert && now - lastAlertBeepAtMs > 4200L) {
                lastAlertBeepAtMs = now;
                playShortAlertBeep();
            }

            if (emitPreview && now - lastPreviewMs >= 450L) {
                lastPreviewMs = now;
                renderAnnotatedPreview(frame, result, bestTarget, distM, minSafeM, level);
            }

            notifyListeners();
        } catch (Throwable ignored) {
        } finally {
            if (!frame.isRecycled()) {
                frame.recycle();
            }
        }
    }

    private static final class TrackedTarget {
        final RectF box;
        final String label;
        final float distM;

        TrackedTarget(RectF box, String label, float distM) {
            this.box = box;
            this.label = label;
            this.distM = distM;
        }
    }

    private TrackedTarget findClosestInLaneVehicle(ObjectDetectorResult res, int imgW, int imgH) {
        if (res == null || res.detections() == null) return null;
        TrackedTarget best = null;
        for (Detection d : res.detections()) {
            if (d.categories() == null || d.categories().isEmpty()) continue;
            Category top = d.categories().get(0);
            String cat = top.categoryName() != null ? top.categoryName().toLowerCase(Locale.ROOT) : "";
            float realWidthM = vehicleWidthMeters(cat);
            if (realWidthM <= 0f) continue;

            RectF box = d.boundingBox();
            float bw = box.width();
            float bh = box.height();
            if (bw < 14f || bh < 14f || bh > imgH * 0.92f) continue;

            float cxNorm = box.centerX() / imgW;
            float bottomNorm = box.bottom / imgH;
            if (bottomNorm < 0.36f) continue; // above horizon

            // Same-lane trapezoid corridor expanding from horizon to hood
            float t = Math.max(0f, Math.min(1f, (bottomNorm - 0.38f) / 0.58f));
            float halfAllowed = (0.075f + t * 0.215f) * laneWidthScale;
            if (Math.abs(cxNorm - laneCenterX) > halfAllowed) continue;

            float focalPx = imgW * 0.58f * distanceScale;
            float distM = Math.max(1.5f, Math.min(180f, (realWidthM * focalPx) / Math.max(12f, bw)));
            if (best == null || distM < best.distM) {
                best = new TrackedTarget(box, cat, distM);
            }
        }
        return best;
    }

    private static float vehicleWidthMeters(String cat) {
        if ("car".equals(cat)) return 1.82f;
        if ("truck".equals(cat)) return 2.45f;
        if ("bus".equals(cat)) return 2.50f;
        if ("motorcycle".equals(cat) || "bicycle".equals(cat)) return 0.78f;
        return -1f;
    }

    private void renderAnnotatedPreview(
            Bitmap src,
            ObjectDetectorResult res,
            TrackedTarget best,
            int distM,
            int minSafeM,
            int level
    ) {
        try {
            Bitmap annotated = src.copy(Bitmap.Config.ARGB_8888, true);
            Canvas c = new Canvas(annotated);
            int w = annotated.getWidth();
            int h = annotated.getHeight();

            // Draw ego-lane corridor trapezoid
            Paint lanePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            lanePaint.setStyle(Paint.Style.STROKE);
            lanePaint.setStrokeWidth(2.5f);
            lanePaint.setColor(Color.argb(180, 0, 210, 255));
            Path lane = new Path();
            float topY = h * 0.40f;
            float botY = h * 0.95f;
            float topHalf = w * 0.08f * laneWidthScale;
            float botHalf = w * 0.28f * laneWidthScale;
            float cx = w * laneCenterX;
            lane.moveTo(cx - botHalf, botY);
            lane.lineTo(cx - topHalf, topY);
            lane.lineTo(cx + topHalf, topY);
            lane.lineTo(cx + botHalf, botY);
            c.drawPath(lane, lanePaint);

            Paint boxPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            boxPaint.setStyle(Paint.Style.STROKE);
            boxPaint.setStrokeWidth(3f);
            if (res != null && res.detections() != null) {
                for (Detection d : res.detections()) {
                    if (d.categories() == null || d.categories().isEmpty()) continue;
                    String cat = d.categories().get(0).categoryName();
                    if (vehicleWidthMeters(cat != null ? cat.toLowerCase(Locale.ROOT) : "") <= 0f) continue;
                    boxPaint.setColor(Color.argb(150, 180, 190, 210));
                    c.drawRect(d.boundingBox(), boxPaint);
                }
            }
            if (best != null) {
                int col = level == LEVEL_TOO_CLOSE ? Color.rgb(255, 59, 48)
                        : (level == LEVEL_NEAR ? Color.rgb(255, 204, 0) : Color.rgb(52, 199, 89));
                boxPaint.setColor(col);
                boxPaint.setStrokeWidth(4.5f);
                c.drawRect(best.box, boxPaint);
                Paint txt = new Paint(Paint.ANTI_ALIAS_FLAG);
                txt.setColor(col);
                txt.setTextSize(22f);
                txt.setFakeBoldText(true);
                String tag = distM + "m" + (minSafeM > 0 ? (" / min " + minSafeM + "m") : "");
                c.drawText(tag, Math.max(8f, best.box.left), Math.max(24f, best.box.top - 6f), txt);
            }

            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            annotated.compress(Bitmap.CompressFormat.JPEG, 70, bos);
            annotated.recycle();
            previewDataUrl = "data:image/jpeg;base64," + Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP);
        } catch (Throwable ignored) {
        }
    }

    private Network findDashcamWifiNetwork() {
        try {
            ConnectivityManager cm = (ConnectivityManager) appContext.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return null;
            Network[] nets = cm.getAllNetworks();
            Network fallbackWifi = null;
            for (Network net : nets) {
                NetworkCapabilities caps = cm.getNetworkCapabilities(net);
                if (caps == null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) continue;
                LinkProperties lp = cm.getLinkProperties(net);
                if (lp != null) {
                    for (RouteInfo ri : lp.getRoutes()) {
                        if (ri.getGateway() instanceof Inet4Address) {
                            String gw = ri.getGateway().getHostAddress();
                            if (gw != null && gw.startsWith("192.168.0.")) {
                                return net;
                            }
                        }
                    }
                    for (android.net.LinkAddress la : lp.getLinkAddresses()) {
                        if (la.getAddress() instanceof Inet4Address) {
                            String ip = la.getAddress().getHostAddress();
                            if (ip != null && ip.startsWith("192.168.0.")) {
                                return net;
                            }
                        }
                    }
                }
                if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                    fallbackWifi = net;
                }
            }
            return fallbackWifi;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private int readGpsSpeedFallbackKmh() {
        try {
            LocationManager lm = (LocationManager) appContext.getSystemService(Context.LOCATION_SERVICE);
            if (lm == null) return -1;
            Location loc = null;
            try {
                loc = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER);
            } catch (SecurityException ignored) {
            }
            if (loc != null && System.currentTimeMillis() - loc.getTime() < 5000L && loc.hasSpeed()) {
                return Math.max(0, Math.round(loc.getSpeed() * 3.6f));
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    private void playShortAlertBeep() {
        try {
            if (toneGen == null) {
                toneGen = new ToneGenerator(AudioManager.STREAM_NOTIFICATION, 85);
            }
            toneGen.startTone(ToneGenerator.TONE_PROP_BEEP2, 320);
        } catch (Throwable ignored) {
        }
    }

    private static String httpGetOnNetwork(Network net, String urlStr) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) net.openConnection(new URL(urlStr));
        conn.setConnectTimeout(2500);
        conn.setReadTimeout(2500);
        try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
            return sb.toString();
        } finally {
            conn.disconnect();
        }
    }

    private static String md5Hex(String s) throws Exception {
        MessageDigest md = MessageDigest.getInstance("MD5");
        byte[] dig = md.digest(s.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        for (byte b : dig) sb.append(String.format(Locale.US, "%02x", b & 0xff));
        return sb.toString();
    }

    private void saveToken(String token) {
        this.savedToken = token;
        try {
            appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putString(KEY_TOKEN, token).apply();
        } catch (Throwable ignored) {
        }
    }

    private void updateStatus(boolean nextEnabled, boolean nextStreaming, String msg) {
        synchronized (stateLock) {
            state.enabled = nextEnabled;
            state.streaming = nextStreaming;
            state.status = msg;
        }
        notifyListeners();
    }

    private void notifyListeners() {
        AdasSnapshot snap = getSnapshotCopy();
        for (AdasListener l : listeners) {
            try {
                l.onAdasUpdated(snap);
            } catch (Throwable ignored) {
            }
        }
    }
}
