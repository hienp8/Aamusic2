package com.hud.amusic;

import android.content.Context;

import com.getcapacitor.JSObject;

import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Coordinates standalone telemetry artwork rendering (Waze Mod / Wyn Mod + 70mai A500S ADAS)
 * whenever screen capture of an external speedometer app is not running, automatically detects
 * in real time when Android Auto is showing full-screen Maps/Navigation (minimizing Amusic to the
 * bottom dock) so the cover switches to an enlarged speed-limit sign, and forwards live status
 * updates back to the Capacitor UI.
 */
public final class HudTelemetryHub {

    private static final String GEARHEAD_DASH_PREF =
            "/data/data/com.google.android.projection.gearhead/shared_prefs/DashWinController_Pref_File.xml";
    private static final String PROBE_CMD =
            "D=$(dumpsys activity service GearheadService 2>/dev/null); "
            + "if [ -z \"$D\" ]; then D=$(dumpsys activity service com.google.android.projection.gearhead 2>/dev/null); fi; "
            + "printf '%s\\n' \"$D\" | grep -E 'Current state:|CarProjectionWindowImpl|--- Dashboard ---|--- CarWindows ---|--- Rail ---|Visible:|hosting:' | head -n 60; "
            + "echo '===WIN==='; "
            + "dumpsys window displays 2>/dev/null | grep -E 'Display: mDisplayId=|mCurrentFocus|mFocusedApp|Window #' | head -n 45; "
            + "echo '===PREF==='; "
            + "cat " + GEARHEAD_DASH_PREF + " 2>/dev/null; "
            + "echo '===LOG==='; "
            + "logcat -d -t 250 -s GH.DashWinController:* GH.DashShadeWinCtrl:* GH.GhShellUiController:* 2>/dev/null | tail -n 20";

    private static final Pattern PAT_DASH_STATE = Pattern.compile(
            "isShowing:\\s*(true|false).*?isFullScreenMaps:\\s*(true|false)",
            Pattern.CASE_INSENSITIVE
    );
    // Note: CarProjectionWindowImpl{name='...', ..., params=CarWindowLayoutParams{...}, isHidden=true/false, ...}
    // contains nested '}' from CarWindowLayoutParams.toString(), so do NOT use [^}]* before isHidden=.
    private static final Pattern PAT_CAR_WINDOW = Pattern.compile(
            "CarProjectionWindowImpl\\{name='([^']*)'.*?isHidden=(true|false)",
            Pattern.CASE_INSENSITIVE
    );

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
        dockWatcherFuture = pool.scheduleWithFixedDelay(this::tickDockWatcher, 900L, 950L, TimeUnit.MILLISECONDS);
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
        nextRootRetryMs = 0L;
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
            if (probeGearheadDockState(System.currentTimeMillis())) {
                requestRefresh();
            }
        } catch (Throwable ignored) {
        }
    }

    private boolean probeGearheadDockState(long now) {
        if (!AutoBridge.get().isAaConnected()) return false;
        if (now < nextRootRetryMs || now - lastDockProbeMs < 850L) return false;
        lastDockProbeMs = now;

        HudCaptureManager.RootRes r = HudCaptureManager.runRootCmd(PROBE_CMD, 4200L);
        if (!r.ok && (r.out == null || r.out.isEmpty())) {
            nextRootRetryMs = now + 2000L;
            return false;
        }
        Boolean detected = parseGearheadDockMinimized(r.out);
        if (detected == null) return false;

        Boolean prev = lastMapsFullState;
        if (prev == null || prev.booleanValue() != detected.booleanValue()) {
            lastMapsFullState = detected;
            autoMapsFull = detected;
            sessionOverrideFull = null;
            return true;
        }
        return false;
    }

    private static Boolean parseGearheadDockMinimized(String raw) {
        if (raw == null || raw.isEmpty()) return null;

        int winIdx = raw.indexOf("===WIN===");
        int prefIdx = raw.indexOf("===PREF===");
        int logIdx = raw.indexOf("===LOG===");
        int dumpEnd = winIdx >= 0 ? winIdx : (prefIdx >= 0 ? prefIdx : (logIdx >= 0 ? logIdx : raw.length()));
        String dumpPart = raw.substring(0, dumpEnd);
        int winEnd = prefIdx >= 0 ? prefIdx : (logIdx >= 0 ? logIdx : raw.length());
        String winPart = (winIdx >= 0 && winEnd > winIdx + 9) ? raw.substring(winIdx + 9, winEnd) : "";
        String prefPart = (prefIdx >= 0)
                ? raw.substring(prefIdx + 10, logIdx > prefIdx ? logIdx : raw.length())
                : "";
        String logPart = (logIdx >= 0) ? raw.substring(logIdx + 9) : "";

        // 1) Authoritative live in-memory Gearhead CarService state
        boolean dashFound = false;
        boolean dashShowing = false;
        Matcher mDash = PAT_DASH_STATE.matcher(dumpPart);
        if (mDash.find()) {
            dashFound = true;
            dashShowing = "true".equalsIgnoreCase(mDash.group(1));
            boolean isFullMaps = "true".equalsIgnoreCase(mDash.group(2));
            if (dashShowing) {
                return isFullMaps;
            }
        }

        // 2) Dashboard is hidden (user launched an app fullscreen from Launcher or Bottom Bar):
        // check CarProjectionWindowImpl windows line-by-line to see if Media is visible or hidden behind Nav/Maps.
        boolean mediaVisible = false;
        boolean mediaHidden = false;
        boolean navVisible = false;
        Matcher mWin = PAT_CAR_WINDOW.matcher(dumpPart);
        while (mWin.find()) {
            String wName = (mWin.group(1) != null ? mWin.group(1) : "").toLowerCase(Locale.ROOT);
            boolean hidden = "true".equalsIgnoreCase(mWin.group(2));
            if (wName.contains("media") || wName.contains("amusic") || wName.contains("playback")
                    || wName.contains("spotify") || wName.contains("youtube_music")) {
                if (!hidden) mediaVisible = true;
                else mediaHidden = true;
            } else if (!hidden && (wName.contains("map") || wName.contains("gmm") || wName.contains("waze")
                    || wName.contains("nav") || wName.contains("primary") || wName.contains("datmap")
                    || wName.contains("vietmap") || wName.contains("app"))) {
                navVisible = true;
            }
        }
        if (mediaVisible) return false;
        if (navVisible || mediaHidden) return true;

        // 3) Check RailWidget state if Dashboard wasn't showing: when Media is minimized to bottom rail,
        // the Rail hosts Media/MiniMedia controls.
        if (dashFound && !dashShowing) {
            Boolean railState = parseRailMinimizedState(dumpPart);
            if (railState != null) return railState;
        }

        // 4) Projection display WindowManager focus / visible window fallback (instant, independent of service dump)
        Boolean dispWinState = parseProjectionDisplayWindows(winPart);
        if (dispWinState != null) {
            return dispWinState;
        }

        // 5) Live GH.DashWinController logcat events (Closing dashboard due to start of ... / Full-screen maps: ...)
        Boolean logState = parseDashLogState(logPart);
        if (logState != null) {
            return logState;
        }

        // 6) Fallback to persisted DashWinController_Pref_File.xml ONLY if dashboard wasn't explicitly hidden
        if ((!dashFound || dashShowing) && prefPart.contains("DashWinController_IsFullScreenMaps")) {
            return prefPart.contains("value=\"true\"");
        }
        return null;
    }

    private static Boolean parseRailMinimizedState(String dumpPart) {
        if (dumpPart == null || dumpPart.isEmpty()) return null;
        int railIdx = dumpPart.indexOf("--- Rail ---");
        if (railIdx < 0) return null;
        int nextSec = dumpPart.indexOf("--- ", railIdx + 12);
        String railSec = (nextSec > railIdx ? dumpPart.substring(railIdx, nextSec) : dumpPart.substring(railIdx))
                .toLowerCase(Locale.ROOT);
        if (railSec.contains("hosting:") && (railSec.contains("amusic") || railSec.contains("media"))) {
            return true;
        }
        return null;
    }

    private static Boolean parseProjectionDisplayWindows(String winPart) {
        if (winPart == null || winPart.trim().isEmpty()) return null;
        String[] lines = winPart.split("\\r?\\n");
        int curDisplayId = 0;
        Boolean result = null;
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.contains("mDisplayId=")) {
                int idx = trimmed.indexOf("mDisplayId=");
                int end = idx + 11;
                while (end < trimmed.length() && Character.isDigit(trimmed.charAt(end))) end++;
                if (end > idx + 11) {
                    try {
                        curDisplayId = Integer.parseInt(trimmed.substring(idx + 11, end));
                    } catch (NumberFormatException ignored) {
                    }
                }
                continue;
            }
            if (curDisplayId == 0) continue;
            String low = trimmed.toLowerCase(Locale.ROOT);
            if (low.contains("mcurrentfocus") || low.contains("mfocusedapp")) {
                if (low.contains("amusic") || low.contains("mediaactivity") || low.contains("gearhead.media")) {
                    return false;
                }
                if (low.contains("maps") || low.contains("gmm") || low.contains("waze")
                        || low.contains("datmap") || low.contains("vietmap") || low.contains("navigation")) {
                    result = true;
                }
            } else if (low.contains("window #")) {
                if (low.contains("amusic") && !low.contains("projection")) {
                    return false;
                }
                if (low.contains("gmm") || low.contains("apps.maps") || low.contains("waze")
                        || low.contains("datmap") || low.contains("vietmap")) {
                    result = true;
                }
            }
        }
        return result;
    }

    private static Boolean parseDashLogState(String logPart) {
        if (logPart == null || logPart.trim().isEmpty()) return null;
        String[] lines = logPart.split("\\r?\\n");
        for (int i = lines.length - 1; i >= 0; i--) {
            String l = lines[i];
            if (l.contains("Full-screen maps: true")) return true;
            if (l.contains("Full-screen maps: false")) return false;
            if (l.contains("Closing dashboard with animation due to start of ")) {
                String low = l.toLowerCase(Locale.ROOT);
                if (low.contains("media") || low.contains("amusic") || low.contains("music")) {
                    return false;
                }
                if (low.contains("map") || low.contains("waze") || low.contains("nav")
                        || low.contains("datmap") || low.contains("vietmap")) {
                    return true;
                }
            }
        }
        return null;
    }

    private void onTelemetryUpdate() {
        long now = System.currentTimeMillis();
        pool.execute(() -> {
            try {
                boolean capturingScreen = HudCaptureManager.get(appContext).isCapturing();
                AutoBridge.StateSnapshot st = AutoBridge.get().getPlaybackCopy();
                if (standaloneArtEnabled && !capturingScreen && AutoBridge.get().isAaConnected()) {
                    probeGearheadDockState(now);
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
