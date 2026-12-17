package com.hud.amusic;

import android.content.Context;

import com.getcapacitor.JSObject;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Coordinates standalone telemetry artwork rendering (Waze Mod / Wyn Mod + 70mai A500S ADAS)
 * whenever screen capture of an external speedometer app is not running, automatically watches
 * Android Auto Coolwalk fullscreen-map state (DashWinController_IsFullScreenMaps) on rooted
 * devices to enlarge the speed-limit sign when minimized to the bottom dock, and forwards live
 * status updates back to the Capacitor UI.
 */
public final class HudTelemetryHub {

    private static final String GEARHEAD_DASH_PREF =
            "/data/data/com.google.android.projection.gearhead/shared_prefs/DashWinController_Pref_File.xml";

    public interface TelemetryEventListener {
        void onTelemetryStatus(JSObject payload);
    }

    private static volatile HudTelemetryHub instance;

    public static HudTelemetryHub get(Context ctx) {
        if (instance == null) {
            synchronized (HudTelemetryHub.class) {
                if (instance == null) {
                    instance = new HudTelemetryHub(ctx.getApplicationContext());
                }
            }
        }
        return instance;
    }

    private final Context appContext;
    private final ScheduledExecutorService pool = Executors.newSingleThreadScheduledExecutor();
    private volatile ScheduledFuture<?> dockWatcherFuture;
    private volatile boolean standaloneArtEnabled = true;
    private volatile boolean initialized = false;
    private volatile long lastRenderMs = 0L;
    private volatile long lastEmitMs = 0L;
    private volatile long lastDockProbeMs = 0L;
    private volatile long nextRootRetryMs = 0L;
    private volatile Boolean lastMapsFullState = null;
    private volatile boolean autoMapsFull = false;
    private volatile Boolean sessionOverrideFull = null;
    private volatile boolean lastRenderedFullMode = false;
    private volatile TelemetryEventListener uiListener;

    private HudTelemetryHub(Context appContext) {
        this.appContext = appContext;
    }

    public synchronized void ensureInitialized() {
        if (initialized) return;
        initialized = true;
        TrafficShareManager.get(appContext).addListener(snap -> onTelemetryUpdate());
        AdasA500sManager.get(appContext).addListener(snap -> onTelemetryUpdate());
        dockWatcherFuture = pool.scheduleWithFixedDelay(this::tickDockWatcher, 1100L, 1100L, TimeUnit.MILLISECONDS);
    }

    public void setUiListener(TelemetryEventListener listener) {
        this.uiListener = listener;
    }

    public void setStandaloneArtEnabled(boolean enabled) {
        boolean prev = this.standaloneArtEnabled;
        this.standaloneArtEnabled = enabled;
        if (!enabled && prev && !HudCaptureManager.get(appContext).isCapturing()) {
            AutoBridge.get().clearWynArt();
        } else if (enabled) {
            requestRefresh();
        }
    }

    public void resetSessionOverride() {
        sessionOverrideFull = null;
        lastMapsFullState = null;
        autoMapsFull = false;
    }

    public void toggleFullCoverFromAuto(boolean settingForceFull) {
        boolean curEff = computeEffectiveFullLimit(settingForceFull);
        sessionOverrideFull = !curEff;
        requestRefresh();
    }

    public boolean computeEffectiveFullLimit(boolean settingForceFull) {
        Boolean ov = sessionOverrideFull;
        if (ov != null) return ov;
        return settingForceFull || autoMapsFull;
    }

    public void requestRefresh() {
        lastRenderMs = 0L;
        onTelemetryUpdate();
    }

    public boolean isStandaloneArtEnabled() {
        return standaloneArtEnabled;
    }

    public JSObject buildStatusObject(boolean includePreview) {
        TrafficShareManager.TrafficSnapshot tr = TrafficShareManager.get(appContext).getSnapshotCopy();
        AdasA500sManager.AdasSnapshot ad = AdasA500sManager.get(appContext).getSnapshotCopy();

        JSObject out = new JSObject();
        out.put("trafficMode", TrafficShareManager.get(appContext).getPreferredSource());
        out.put("trafficConnected", tr.connected);
        out.put("trafficAccessNeeded", tr.accessNeeded);
        out.put("trafficSource", tr.source);
        out.put("trafficStatus", tr.status);
        out.put("speedKmh", tr.speedKmh >= 0 ? tr.speedKmh : ad.speedKmh);
        out.put("speedLimitKmh", tr.speedLimitKmh);
        out.put("overspeed", tr.overspeed);
        out.put("alertLabel", tr.alertLabel);
        out.put("alertDistanceM", tr.alertDistanceM);

        out.put("adasEnabled", ad.enabled);
        out.put("adasStreaming", ad.streaming);
        out.put("adasDetectorReady", ad.detectorReady);
        out.put("adasDistanceM", ad.distanceM);
        out.put("adasMinimumM", ad.minimumM);
        out.put("adasLevel", ad.level);
        out.put("adasStatus", ad.status);
        out.put("adasRtspUrl", ad.activeRtspUrl);
        out.put("standaloneArt", standaloneArtEnabled);
        if (includePreview) {
            String prev = AdasA500sManager.get(appContext).getLatestPreviewDataUrl();
            if (prev != null && !prev.isEmpty()) {
                out.put("adasPreviewDataUrl", prev);
            }
        }
        return out;
    }

    private void tickDockWatcher() {
        try {
            if (!standaloneArtEnabled || HudCaptureManager.get(appContext).isCapturing() || !AutoBridge.get().isAaConnected()) {
                if (lastMapsFullState != null || autoMapsFull || sessionOverrideFull != null) {
                    resetSessionOverride();
                }
                return;
            }
            if (probeGearheadFullScreenMaps(System.currentTimeMillis())) {
                requestRefresh();
            }
        } catch (Throwable ignored) {
        }
    }

    private boolean probeGearheadFullScreenMaps(long now) {
        if (!AutoBridge.get().isAaConnected()) return false;
        if (now < nextRootRetryMs || now - lastDockProbeMs < 950L) return false;
        lastDockProbeMs = now;
        HudCaptureManager.RootRes r = HudCaptureManager.runRootCmd(
                "cat " + GEARHEAD_DASH_PREF + " 2>/dev/null",
                900L
        );
        if (!r.ok) {
            nextRootRetryMs = now + 15000L;
            return false;
        }
        if (r.out == null || !r.out.contains("DashWinController_IsFullScreenMaps")) {
            return false;
        }
        boolean mapsFull = r.out.contains("value=\"true\"");
        Boolean prev = lastMapsFullState;
        if (prev == null || prev.booleanValue() != mapsFull) {
            lastMapsFullState = mapsFull;
            autoMapsFull = mapsFull;
            sessionOverrideFull = null;
            return true;
        }
        return false;
    }

    private void onTelemetryUpdate() {
        long now = System.currentTimeMillis();
        pool.execute(() -> {
            try {
                boolean capturingScreen = HudCaptureManager.get(appContext).isCapturing();
                AutoBridge.StateSnapshot st = AutoBridge.get().getPlaybackCopy();
                if (standaloneArtEnabled && !capturingScreen && AutoBridge.get().isAaConnected()) {
                    probeGearheadFullScreenMaps(now);
                }
                boolean effectiveFull = computeEffectiveFullLimit(st.aaFullLimitCover);
                boolean modeFlipped = effectiveFull != lastRenderedFullMode;
                boolean shouldRenderArt = standaloneArtEnabled
                        && !capturingScreen
                        && (AutoBridge.get().isAaConnected() || st.capAlways || AutoBridge.get().isAppInForeground())
                        && HudOverlayRenderer.hasLiveTelemetry(appContext);

                if (shouldRenderArt && (modeFlipped || now - lastRenderMs >= 380L)) {
                    lastRenderMs = now;
                    lastRenderedFullMode = effectiveFull;
                    byte[][] pair = HudOverlayRenderer.renderStandaloneCardJpegs(appContext, 640, effectiveFull);
                    AutoBridge.get().setWynArtJpeg(pair[0], pair[1]);
                    if (AutoBridge.get().isAppInForeground()) {
                        HudCaptureManager.get(appContext).dispatchExternalPreviewFrame(
                                "standalone-hud",
                                effectiveFull
                                        ? "Đang phóng to biển tốc độ tối đa toàn ảnh bìa"
                                        : "Đang ghép cụm tốc độ Google Maps lên ảnh bìa",
                                pair[0],
                                pair[1]
                        );
                    }
                } else if (standaloneArtEnabled && !capturingScreen
                        && !HudOverlayRenderer.hasLiveTelemetry(appContext)
                        && AutoBridge.get().hasWynArt()) {
                    AutoBridge.get().clearWynArt();
                }

                TelemetryEventListener l = this.uiListener;
                if (l != null && AutoBridge.get().isAppInForeground() && now - lastEmitMs >= 350L) {
                    lastEmitMs = now;
                    l.onTelemetryStatus(buildStatusObject(true));
                }
            } catch (Throwable ignored) {
            }
        });
    }
}
