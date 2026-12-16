package com.hud.amusic;

import android.content.Context;
import android.util.Base64;

import com.getcapacitor.JSObject;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Coordinates standalone telemetry artwork rendering (Waze Mod / Wyn Mod + 70mai A500S ADAS)
 * whenever screen capture of an external speedometer app is not running, and forwards live
 * status updates back to the Capacitor UI.
 */
public final class HudTelemetryHub {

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
    private volatile boolean standaloneArtEnabled = true;
    private volatile boolean initialized = false;
    private volatile long lastRenderMs = 0L;
    private volatile long lastEmitMs = 0L;
    private volatile TelemetryEventListener uiListener;

    private HudTelemetryHub(Context appContext) {
        this.appContext = appContext;
    }

    public synchronized void ensureInitialized() {
        if (initialized) return;
        initialized = true;
        TrafficShareManager.get(appContext).addListener(snap -> onTelemetryUpdate());
        AdasA500sManager.get(appContext).addListener(snap -> onTelemetryUpdate());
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

    private void onTelemetryUpdate() {
        long now = System.currentTimeMillis();
        pool.execute(() -> {
            try {
                boolean capturingScreen = HudCaptureManager.get(appContext).isCapturing();
                AutoBridge.StateSnapshot st = AutoBridge.get().getPlaybackCopy();
                boolean shouldRenderArt = standaloneArtEnabled
                        && !capturingScreen
                        && (AutoBridge.get().isAaConnected() || st.capAlways || AutoBridge.get().isAppInForeground())
                        && HudOverlayRenderer.hasLiveTelemetry(appContext);

                if (shouldRenderArt && now - lastRenderMs >= 380L) {
                    lastRenderMs = now;
                    byte[][] pair = HudOverlayRenderer.renderStandaloneCardJpegs(appContext, 640, st.aaFullLimitCover);
                    AutoBridge.get().setWynArtJpeg(pair[0], pair[1]);
                    if (AutoBridge.get().isAppInForeground()) {
                        HudCaptureManager.get(appContext).dispatchExternalPreviewFrame(
                                "standalone-hud",
                                "Đang ghép Waze/Wyn/A500S lên ảnh bìa bài hát",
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
