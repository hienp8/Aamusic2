package com.hud.amusic;

import android.app.KeyguardManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.PowerManager;
import android.util.Base64;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.WindowManager;

import com.getcapacitor.JSObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public final class HudCaptureManager {

    public interface FrameListener {
        void onCaptureFrame(JSObject payload);
    }

    public static class StartResult {
        public boolean started;
        public boolean needProjection;
        public boolean needAccessibility;
        public boolean accessibilityEnabled;
        public String mode = "stopped";
        public String message = "";
    }

    public static class RootRes {
        public final boolean ok;
        public final String out;
        public final String err;

        public RootRes(boolean ok, String out, String err) {
            this.ok = ok;
            this.out = out;
            this.err = err;
        }
    }

    private static volatile HudCaptureManager sInstance;

    public static HudCaptureManager get(Context ctx) {
        if (sInstance == null) {
            synchronized (HudCaptureManager.class) {
                if (sInstance == null) {
                    sInstance = new HudCaptureManager(ctx.getApplicationContext());
                }
            }
        }
        return sInstance;
    }

    private final Context appContext;
    private final ExecutorService captureExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService configExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService ioPool = Executors.newCachedThreadPool();
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
    private final AtomicInteger configSeq = new AtomicInteger(0);
    private ScheduledFuture<?> loopTask;

    private HandlerThread readerThread;
    private Handler readerHandler;
    private ImageReader imageReader;
    private VirtualDisplay virtualDisplay;
    private MediaProjection mediaProjection;
    private PowerManager.WakeLock wakeLock;
    private volatile FrameListener frameListener;

    private volatile boolean capturing = false;
    private volatile String activeMode = "stopped"; // root-vd | root-screencap | accessibility | projection
    private volatile String activePkg = "";
    private volatile String launchedPkg = "";
    private volatile String runningSessionPkg = "";
    private volatile int vdDisplayId = -1;
    private volatile int vdWidth = 720;
    private volatile int vdHeight = 1280;
    private volatile int vdDpi = 320;
    private volatile boolean vdInProcess = false;
    private volatile boolean lastLaunchNotMoved = false;
    private volatile long vdStartMs = 0L;
    private volatile long lastVdFrameMs = 0L;
    private volatile boolean vdGotValidFrame = false;
    private volatile long lastRawPayloadMs = 0L;

    // Crop configuration (percentage 0-100)
    private volatile boolean capBand = true;
    private volatile boolean capPrivate = true;
    private volatile double capX = 26;
    private volatile double capY = 14;
    private volatile double capS = 72;
    private volatile double capRx = 26;
    private volatile double capRy = 14;
    private volatile double capRw = 70;
    private volatile double capBandPos = 50;
    private volatile boolean includeRaw = true;
    private volatile int intervalMs = 550;
    private volatile boolean launchedTargetThisSession = false;
    private volatile boolean pendingAutoLaunch = false;
    private volatile int autoLaunchAttempts = 0;
    private volatile long lastLaunchAttemptMs = 0L;
    private volatile boolean rootAvailable = false;
    private volatile String lastLaunchDiag = "";
    private volatile long lastAccCaptureMs = 0L;
    private volatile boolean lastLoopScreenLocked = false;
    private volatile long lockedSinceMs = 0L;
    private volatile boolean clearedStaleOnLock = false;
    private volatile boolean vdRetriedLaunch = false;
    private volatile Process vdHelperProc = null;
    private volatile int vdHelperPort = -1;
    private volatile int lastVdSeq = -1;
    private volatile long lastVdNewFrameMs = 0L;
    private volatile int vdConsecutiveMisses = 0;
    private volatile int vdRespawnAttempts = 0;
    private volatile long lastVdWakeMs = 0L;
    private volatile boolean autoVdFromLock = false;
    private volatile boolean lockVdAttempted = false;
    private volatile String lastWhitelistPkg = "";
    private volatile String cachedFgPkg = "";
    private volatile boolean cachedFgVal = false;
    private volatile long cachedFgAtMs = 0L;
    private volatile long screenOffAtMs = 0L;
    private volatile long screenOnAtMs = 0L;
    private volatile int lastBrightLuma = -1;
    private volatile int vdDisplayFlags = 0;
    private volatile int vdDisplayState = 0;
    private volatile int vdUid = -1;
    private volatile String lastVdDiag = "";
    private volatile long lastDimWakeMs = 0L;
    private volatile long lastVdScreencapFallbackMs = 0L;
    private volatile boolean lastKeyguardLockedLoop = false;
    private volatile boolean vdPrivUpgradeAttempted = false;
    private final AtomicInteger captureEpoch = new AtomicInteger(0);
    private final AtomicInteger pkgChangeEpoch = new AtomicInteger(0);
    private final Set<String> pendingStopPkgs = Collections.synchronizedSet(new HashSet<>());

    private static class VdFrameResult {
        final int seq;
        final long ageMs;
        final Bitmap bitmap;
        VdFrameResult(int seq, long ageMs, Bitmap bitmap) {
            this.seq = seq;
            this.ageMs = ageMs;
            this.bitmap = bitmap;
        }
    }

    private final Object frameLock = new Object();
    private Bitmap latestRawBitmap;

    private final BroadcastReceiver screenStateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            String act = intent.getAction();
            long now = System.currentTimeMillis();
            if (Intent.ACTION_SCREEN_OFF.equals(act)) {
                screenOffAtMs = now;
                if (capturing && rootAvailable && (capPrivate || autoVdFromLock)
                        && (("root-vd".equals(activeMode) && !hasAlwaysUnlockedVd())
                                || "root-screencap".equals(activeMode))) {
                    wakeAndShowDimActivityAsync("screen_off");
                }
            } else if (Intent.ACTION_SCREEN_ON.equals(act)) {
                screenOnAtMs = now;
                lastBrightLuma = -1;
                if (now - lastDimWakeMs > 1500L) {
                    try {
                        KeyguardManager km = (KeyguardManager) appContext.getSystemService(Context.KEYGUARD_SERVICE);
                        if (km != null && !km.isKeyguardLocked()) {
                            DimActivity.clearManualDismiss();
                            DimActivity.finishIfAuto();
                        }
                    } catch (Throwable ignored) {
                    }
                }
                if (capturing && rootAvailable && "root-vd".equals(activeMode)
                        && vdDisplayId > 0 && isValidPkgName(activePkg)) {
                    nudgeTargetOnVdAsync();
                }
            } else if (Intent.ACTION_USER_PRESENT.equals(act)) {
                screenOnAtMs = now;
                lastBrightLuma = -1;
                DimActivity.clearManualDismiss();
                DimActivity.finishIfAuto();
                if (capturing && rootAvailable && "root-vd".equals(activeMode)
                        && vdDisplayId > 0 && isValidPkgName(activePkg)) {
                    nudgeTargetOnVdAsync();
                }
            }
        }
    };

    private HudCaptureManager(Context appContext) {
        this.appContext = appContext;
        AutoBridge.get().init(appContext);
        syncFromAutoBridge();
        try {
            IntentFilter filter = new IntentFilter();
            filter.addAction(Intent.ACTION_SCREEN_OFF);
            filter.addAction(Intent.ACTION_SCREEN_ON);
            filter.addAction(Intent.ACTION_USER_PRESENT);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.registerReceiver(screenStateReceiver, filter, Context.RECEIVER_EXPORTED);
            } else {
                appContext.registerReceiver(screenStateReceiver, filter);
            }
        } catch (Throwable ignored) {
        }
    }

    public void setFrameListener(FrameListener listener) {
        this.frameListener = listener;
    }

    public boolean isCapturing() {
        return capturing;
    }

    public String getActiveMode() {
        return activeMode;
    }

    public String getActivePkg() {
        return activePkg != null ? activePkg : "";
    }

    public boolean isCapPrivate() {
        return capPrivate;
    }

    public int getVdDisplayId() {
        return vdDisplayId;
    }

    public int getVdDisplayFlags() {
        return vdDisplayFlags;
    }

    public int getVdDisplayState() {
        return vdDisplayState;
    }

    public String getLastDiag() {
        if (lastVdDiag != null && !lastVdDiag.isEmpty()) return lastVdDiag;
        return lastLaunchDiag != null ? lastLaunchDiag : "";
    }

    /** Latest speed-app package chosen by the user (single source of truth = AutoBridge). */
    private String latestConfiguredPkg() {
        String p = AutoBridge.get().getPlaybackCopy().capPkg;
        return p != null ? p.trim() : "";
    }

    /**
     * Re-read capPkg from AutoBridge. If it differs from what this manager is holding,
     * remember the old app so it gets force-stopped, then switch to the newest package.
     * Returns true when the active package was changed.
     */
    private boolean refreshActivePkgFromBridge() {
        String latest = latestConfiguredPkg();
        String cur = activePkg != null ? activePkg.trim() : "";
        if (latest.isEmpty() || latest.equals(cur)) return false;
        recordOldPkgForStop(cur, latest);
        recordOldPkgForStop(launchedPkg, latest);
        recordOldPkgForStop(runningSessionPkg, latest);
        pkgChangeEpoch.incrementAndGet();
        clearStoredBitmap();
        AutoBridge.get().clearWynArt();
        activePkg = latest;
        launchedPkg = "";
        launchedTargetThisSession = false;
        return true;
    }

    /**
     * True when {@code pkg} is NOT the app the user currently selected. Stale/queued launches
     * (retries, nudges, auto-launch ticks) call this so they can never open an old app
     * such as a previously selected navigation app.
     */
    private boolean isStaleLaunchTarget(String pkg) {
        String latest = latestConfiguredPkg();
        String p = pkg != null ? pkg.trim() : "";
        if (latest.isEmpty() || latest.equals(p)) return false;
        recordOldPkgForStop(p, latest);
        lastLaunchDiag = "SKIP_STALE:" + p + "!=" + latest;
        return true;
    }

    public void syncFromAutoBridge() {
        AutoBridge.StateSnapshot st = AutoBridge.get().getPlaybackCopy();
        if (st.capPkg != null) {
            String nextPkg = st.capPkg.trim();
            String curPkg = this.activePkg != null ? this.activePkg.trim() : "";
            if (!nextPkg.equals(curPkg)) {
                recordOldPkgForStop(curPkg, nextPkg);
                recordOldPkgForStop(launchedPkg, nextPkg);
                recordOldPkgForStop(runningSessionPkg, nextPkg);
            }
            this.activePkg = nextPkg;
        }
        this.capPrivate = st.capPrivate;
        this.capBand = st.capBand;
        this.capX = clampDouble(st.capX, 0.0, 100.0);
        this.capY = clampDouble(st.capY, 0.0, 100.0);
        this.capS = clampDouble(st.capS, 10.0, 100.0);
        this.capRx = clampDouble(st.capRx, 0.0, 100.0);
        this.capRy = clampDouble(st.capRy, 0.0, 100.0);
        this.capRw = clampDouble(st.capRw, 10.0, 100.0);
        this.capBandPos = clampDouble(st.capBandPos, 0.0, 100.0);
    }

    private void recordOldPkgForStop(String oldPkg, String newPkg) {
        String o = oldPkg != null ? oldPkg.trim() : "";
        String n = newPkg != null ? newPkg.trim() : "";
        if (isValidPkgName(o) && !o.equals(n)) {
            pendingStopPkgs.add(o);
        }
    }

    private boolean hasPendingStopPkgFor(String newPkg) {
        String n = newPkg != null ? newPkg.trim() : "";
        synchronized (pendingStopPkgs) {
            for (String p : pendingStopPkgs) {
                if (isValidPkgName(p) && !p.equals(n)) {
                    return true;
                }
            }
        }
        return false;
    }

    private Set<String> drainPendingStopPkgsFor(String extra1, String extra2, String extra3, String newPkg) {
        String n = newPkg != null ? newPkg.trim() : "";
        Set<String> out = new HashSet<>();
        synchronized (pendingStopPkgs) {
            for (String p : pendingStopPkgs) {
                if (isValidPkgName(p) && !p.equals(n)) {
                    out.add(p);
                }
            }
            pendingStopPkgs.clear();
        }
        String[] extras = new String[]{extra1, extra2, extra3};
        for (String ex : extras) {
            String t = ex != null ? ex.trim() : "";
            if (isValidPkgName(t) && !t.equals(n)) {
                out.add(t);
            }
        }
        return out;
    }

    private void forceStopPkgsBlocking(Set<String> pkgsToStop) {
        if (pkgsToStop == null || pkgsToStop.isEmpty()) return;
        StringBuilder sb = new StringBuilder();
        sb.append("pkill -f com.hud.amusic.RootVdHelper 2>/dev/null; ");
        for (String pkg : pkgsToStop) {
            if (!isValidPkgName(pkg)) continue;
            sb.append("am force-stop ").append(pkg)
                    .append("; cmd deviceidle whitelist -").append(pkg).append(" 2>/dev/null; ");
        }
        runRootCmd(sb.toString(), 3000);
    }

    private void forceStopOldPkgsAsync(String newPkg) {
        Set<String> toStop = drainPendingStopPkgsFor(null, null, null, newPkg);
        if (toStop.isEmpty()) return;
        ioPool.execute(() -> {
            try {
                forceStopPkgsBlocking(toStop);
            } catch (Throwable ignored) {
            }
        });
    }

    public void syncConfiguredPkgFromBridge(String prevBridgePkg, String nextBridgePkg) {
        String nextPkg = nextBridgePkg != null ? nextBridgePkg.trim() : "";
        String prevBridge = prevBridgePkg != null ? prevBridgePkg.trim() : "";
        String prevActive = activePkg != null ? activePkg.trim() : "";
        boolean staleLaunched = !nextPkg.isEmpty()
                && ((!launchedPkg.isEmpty() && !launchedPkg.equals(nextPkg))
                || (!runningSessionPkg.isEmpty() && !runningSessionPkg.equals(nextPkg)));
        if (nextPkg.equals(prevActive) && nextPkg.equals(prevBridge) && !staleLaunched) {
            return;
        }
        pkgChangeEpoch.incrementAndGet();
        clearStoredBitmap();
        AutoBridge.get().clearWynArt();
        recordOldPkgForStop(prevActive, nextPkg);
        recordOldPkgForStop(prevBridge, nextPkg);
        recordOldPkgForStop(launchedPkg, nextPkg);
        recordOldPkgForStop(runningSessionPkg, nextPkg);
        String prevForSwitch = !prevActive.isEmpty()
                ? prevActive
                : (!launchedPkg.isEmpty() ? launchedPkg : prevBridge);
        activePkg = nextPkg;
        if (capturing) {
            if (!nextPkg.isEmpty()) {
                startCaptureWithExplicitPkgAsync(prevForSwitch, capPrivate, true, null);
            } else {
                stopAndKillTargetApp();
            }
        } else {
            forceStopOldPkgsAsync(nextPkg);
        }
    }

    public void applyConfig(
            String pkg,
            Boolean band,
            Boolean priv,
            Double x,
            Double y,
            Double s,
            Double rx,
            Double ry,
            Double rw,
            Double bandPos,
            Boolean raw,
            Integer iv
    ) {
        if (band != null) capBand = band;
        if (priv != null) capPrivate = priv;
        if (x != null) capX = clampDouble(x, 0.0, 100.0);
        if (y != null) capY = clampDouble(y, 0.0, 100.0);
        if (s != null) capS = clampDouble(s, 10.0, 100.0);
        if (rx != null) capRx = clampDouble(rx, 0.0, 100.0);
        if (ry != null) capRy = clampDouble(ry, 0.0, 100.0);
        if (rw != null) capRw = clampDouble(rw, 10.0, 100.0);
        if (bandPos != null) capBandPos = clampDouble(bandPos, 0.0, 100.0);
        if (raw != null) includeRaw = raw;
        if (iv != null) intervalMs = Math.max(400, Math.min(5000, iv));
        if (pkg != null) {
            String nextPkg = pkg.trim();
            String prevActive = activePkg != null ? activePkg.trim() : "";
            if (!nextPkg.equals(prevActive)) {
                pkgChangeEpoch.incrementAndGet();
                clearStoredBitmap();
                AutoBridge.get().clearWynArt();
                recordOldPkgForStop(prevActive, nextPkg);
                recordOldPkgForStop(launchedPkg, nextPkg);
                recordOldPkgForStop(runningSessionPkg, nextPkg);
                activePkg = nextPkg;
                if (!capturing) {
                    forceStopOldPkgsAsync(nextPkg);
                }
            } else {
                activePkg = nextPkg;
            }
        }

        AutoBridge.get().saveHudConfig(
                activePkg, capPrivate, capBand, capX, capY, capS, capRx, capRy, capRw, capBandPos
        );
    }

    public void updateCropAsync(Runnable onDone) {
        final int seq = configSeq.incrementAndGet();
        final int pEp = pkgChangeEpoch.get();
        configExecutor.execute(() -> {
            if (seq != configSeq.get() || pEp != pkgChangeEpoch.get()) {
                if (onDone != null) onDone.run();
                return;
            }
            Bitmap copy = null;
            synchronized (frameLock) {
                if (latestRawBitmap != null && !latestRawBitmap.isRecycled()) {
                    copy = latestRawBitmap.copy(Bitmap.Config.ARGB_8888, false);
                }
            }
            if (copy != null && pEp == pkgChangeEpoch.get()) {
                try {
                    JSObject payload = buildFramePayload(copy, activeMode, "Đã cập nhật vùng cắt", false, true);
                    if (pEp == pkgChangeEpoch.get()) {
                        dispatchFrame(payload);
                    }
                } catch (Exception ignored) {
                } finally {
                    if (!copy.isRecycled()) copy.recycle();
                }
            } else if (copy != null && !copy.isRecycled()) {
                copy.recycle();
            }
            if (onDone != null) onDone.run();
        });
    }

    public void startFromServiceAuto() {
        String prevPkg = activePkg;
        boolean prevPriv = capPrivate;
        syncFromAutoBridge();
        if (!AutoBridge.get().isAaConnected() && !AutoBridge.get().getPlaybackCopy().capAlways) return;
        if (activePkg == null || activePkg.isEmpty()) return;
        startCaptureWithExplicitPkgAsync(prevPkg, prevPriv, true, null);
    }

    public interface StartCallback {
        void onComplete(StartResult result);
    }

    public void startCaptureAsync(boolean autoLaunch, StartCallback callback) {
        String prevPkg = activePkg;
        boolean prevPriv = capPrivate;
        final int reqEp = captureEpoch.get();
        captureExecutor.execute(() -> {
            StartResult res = startCaptureInternal(prevPkg, prevPriv, autoLaunch, reqEp);
            if (callback != null) callback.onComplete(res);
        });
    }

    public void startCaptureWithExplicitPkgAsync(
            String prevPkg,
            boolean autoLaunch,
            StartCallback callback
    ) {
        startCaptureWithExplicitPkgAsync(prevPkg, capPrivate, autoLaunch, callback);
    }

    public void startCaptureWithExplicitPkgAsync(
            String prevPkg,
            boolean prevPriv,
            boolean autoLaunch,
            StartCallback callback
    ) {
        final int reqEp = captureEpoch.get();
        captureExecutor.execute(() -> {
            StartResult res = startCaptureInternal(prevPkg, prevPriv, autoLaunch, reqEp);
            if (callback != null) callback.onComplete(res);
        });
    }

    private StartResult startCaptureInternal(String prevPkg, boolean prevPriv, boolean autoLaunch, int reqEp) {
        StartResult ret = new StartResult();
        refreshActivePkgFromBridge();
        if (captureEpoch.get() != reqEp) {
            ret.started = false;
            ret.mode = "stopped";
            ret.message = "Đã hủy khởi động chụp màn hình";
            return ret;
        }
        boolean hasPending = hasPendingStopPkgFor(activePkg);
        boolean pkgChanged = (prevPkg != null && !activePkg.equals(prevPkg))
                || (!runningSessionPkg.isEmpty() && !activePkg.equals(runningSessionPkg))
                || (!launchedPkg.isEmpty() && !activePkg.equals(launchedPkg))
                || hasPending;
        boolean privChanged = prevPriv != capPrivate;

        if (pkgChanged) {
            pkgChangeEpoch.incrementAndGet();
            clearStoredBitmap();
            AutoBridge.get().clearWynArt();
            Set<String> oldPkgs = drainPendingStopPkgsFor(launchedPkg, runningSessionPkg, prevPkg, activePkg);
            stopInternal(false, false);
            forceStopPkgsBlocking(oldPkgs);
        }

        if (capturing && !pkgChanged && !privChanged && !"stopped".equals(activeMode)) {
            AutoBridge.get().setCaptureActive(true);
            ensureCaptureForegroundService("projection".equals(activeMode));
            if (autoLaunch && !activePkg.isEmpty()) {
                long now = System.currentTimeMillis();
                boolean fgOk = !"root-vd".equals(activeMode) && isPackageInForegroundAny(activePkg);
                boolean needLaunch = !launchedTargetThisSession
                        || !activePkg.equals(launchedPkg)
                        || (!"root-vd".equals(activeMode) && (!fgOk || AutoBridge.get().isAppInForeground()));
                if (needLaunch) {
                    autoLaunchAttempts = 0;
                    pendingAutoLaunch = true;
                    if ("root-vd".equals(activeMode) && vdDisplayId > 0) {
                        if (launchAppOnDisplay(activePkg, vdDisplayId, true)) {
                            launchedPkg = activePkg;
                            launchedTargetThisSession = true;
                        }
                        pendingAutoLaunch = false;
                    } else if (!isScreenLockedOrOff()) {
                        if (launchAppOnMainDisplay(activePkg, rootAvailable || "root-screencap".equals(activeMode))) {
                            pendingAutoLaunch = false;
                        }
                    }
                }
            }
            ret.started = true;
            ret.mode = activeMode;
            ret.accessibilityEnabled = AmusicCaptureAccessibilityService.isReady();
            ret.message = "Đang chụp hiển thị " + (activePkg.isEmpty() ? "ứng dụng tốc độ" : activePkg);
            return ret;
        }

        if (mediaProjection != null && virtualDisplay != null && capturing) {
            activeMode = "projection";
            AutoBridge.get().setCaptureActive(true);
            if (autoLaunch && !activePkg.isEmpty() && (!activePkg.equals(launchedPkg) || !launchedTargetThisSession)) {
                autoLaunchAttempts = 0;
                pendingAutoLaunch = true;
                if (!isScreenLockedOrOff() && launchAppOnMainDisplay(activePkg, rootAvailable)) {
                    pendingAutoLaunch = false;
                }
            }
            ret.started = true;
            ret.mode = "projection";
            ret.accessibilityEnabled = AmusicCaptureAccessibilityService.isReady();
            ret.message = "Đang tiếp tục chụp màn hình (MediaProjection)";
            return ret;
        }

        RootRes root = runRootCmd("id", 3500);
        if (captureEpoch.get() != reqEp) {
            ret.started = false;
            ret.mode = "stopped";
            ret.message = "Đã dừng chụp màn hình";
            return ret;
        }
        boolean hasRoot = root.ok && root.out.contains("uid=0");
        rootAvailable = hasRoot;
        if (hasRoot) {
            stopInternal(false, false);
            if (captureEpoch.get() != reqEp) {
                ret.started = false;
                ret.mode = "stopped";
                ret.message = "Đã dừng chụp màn hình";
                return ret;
            }
            ensureCaptureForegroundService(false);
            capturing = true;
            final int startEp = captureEpoch.get();
            vdGotValidFrame = false;
            lastVdFrameMs = 0L;
            launchedTargetThisSession = false;
            launchedPkg = "";
            runningSessionPkg = activePkg;
            autoLaunchAttempts = 0;
            lastLaunchAttemptMs = 0L;
            lastLoopScreenLocked = isScreenLockedOrOff();
            lockedSinceMs = lastLoopScreenLocked ? System.currentTimeMillis() : 0L;
            clearedStaleOnLock = false;
            vdRetriedLaunch = false;
            lastVdSeq = -1;
            lastVdNewFrameMs = 0L;
            vdConsecutiveMisses = 0;
            vdRespawnAttempts = 0;
            lastVdWakeMs = 0L;
            autoVdFromLock = false;
            lockVdAttempted = false;
            vdPrivUpgradeAttempted = false;
            lastBrightLuma = -1;
            lastVdDiag = "";
            pendingAutoLaunch = autoLaunch && !activePkg.isEmpty();
            vdStartMs = System.currentTimeMillis();
            AutoBridge.get().setCaptureActive(true);
            whitelistAppBackgroundAsync(activePkg);

            boolean vdCreated = capPrivate && setupVirtualDisplayForRoot(activePkg, startEp, isScreenLockedOrOff());
            if (!capturing || captureEpoch.get() != startEp) {
                releaseVirtualDisplayOnly();
                ret.started = false;
                ret.mode = "stopped";
                ret.message = "Đã dừng chụp màn hình";
                return ret;
            }
            String vdErr = !vdCreated && capPrivate ? getLastDiag() : "";
            if (vdCreated) {
                activeMode = "root-vd";
                pendingAutoLaunch = false;
                if (!hasAlwaysUnlockedVd() && isDisplayPhysicallyOff()) {
                    wakeAndShowDimActivityAsync("vd_start_off");
                }
            } else {
                activeMode = "root-screencap";
                if (autoLaunch && !activePkg.isEmpty() && !isScreenLockedOrOff()) {
                    if (launchAppOnMainDisplay(activePkg, true, startEp)) {
                        pendingAutoLaunch = false;
                    }
                }
            }

            if (!capturing || captureEpoch.get() != startEp) {
                releaseVirtualDisplayOnly();
                ret.started = false;
                ret.mode = "stopped";
                ret.message = "Đã dừng chụp màn hình";
                return ret;
            }
            startLoop();

            ret.started = true;
            ret.mode = activeMode;
            ret.accessibilityEnabled = AmusicCaptureAccessibilityService.isReady();
            ret.message = vdCreated
                    ? "Đang chạy ẩn " + activePkg + " trên màn hình ảo (hoạt động cả khi khóa máy)"
                    : "Đang mở & chụp " + (activePkg.isEmpty() ? "ứng dụng tốc độ" : activePkg) + " (Root Display 0"
                      + (vdErr != null && !vdErr.isEmpty() ? " · " + vdErr : "") + ")";
            return ret;
        }

        boolean accSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R;
        boolean accEnabled = AmusicCaptureAccessibilityService.isServiceEnabled(appContext);
        if (accSupported && accEnabled && !AmusicCaptureAccessibilityService.isReady()) {
            for (int w = 0; w < 6 && !AmusicCaptureAccessibilityService.isReady(); w++) {
                try {
                    Thread.sleep(100);
                } catch (InterruptedException ignored) {
                    break;
                }
            }
        }

        if (AmusicCaptureAccessibilityService.isReady()) {
            if (captureEpoch.get() != reqEp) {
                ret.started = false;
                ret.mode = "stopped";
                ret.message = "Đã dừng chụp màn hình";
                return ret;
            }
            stopInternal(false, false);
            ensureCaptureForegroundService(false);
            capturing = true;
            activeMode = "accessibility";
            vdGotValidFrame = false;
            lastVdFrameMs = 0L;
            launchedTargetThisSession = false;
            launchedPkg = "";
            runningSessionPkg = activePkg;
            autoLaunchAttempts = 0;
            lastLaunchAttemptMs = 0L;
            lastLoopScreenLocked = isScreenLockedOrOff();
            lockedSinceMs = lastLoopScreenLocked ? System.currentTimeMillis() : 0L;
            clearedStaleOnLock = false;
            pendingAutoLaunch = autoLaunch && !activePkg.isEmpty();
            lastAccCaptureMs = 0L;
            AutoBridge.get().setCaptureActive(true);
            if (autoLaunch && !activePkg.isEmpty() && !isScreenLockedOrOff()) {
                if (launchAppOnMainDisplay(activePkg, false)) {
                    pendingAutoLaunch = false;
                }
            }
            startLoop();

            ret.started = true;
            ret.mode = "accessibility";
            ret.accessibilityEnabled = true;
            ret.message = "Đang tự động mở & chụp " + (activePkg.isEmpty() ? "ứng dụng tốc độ" : activePkg) + " (Trợ năng)";
            return ret;
        }

        AutoBridge.get().setCaptureActive(false);
        ret.started = false;
        ret.needAccessibility = accSupported && !accEnabled;
        ret.accessibilityEnabled = accEnabled;
        ret.needProjection = !accSupported;
        if (accSupported && accEnabled) {
            ret.message = "Trợ năng đã bật nhưng hệ thống vừa ngắt kết nối. Vào Cài đặt > Trợ năng tắt rồi bật lại \"Amusic Chụp HUD\".";
        } else if (accSupported) {
            ret.message = "Chưa bật Trợ năng \"Amusic Chụp HUD\". Bật Trợ năng 1 lần để tự chụp mà không hỏi lại.";
        } else {
            ret.message = "Thiết bị chưa cấp quyền Root (và Android < 11 không hỗ trợ Trợ năng chụp màn hình).";
        }
        return ret;
    }

    public void attachMediaProjectionResultAsync(int resultCode, Intent data, boolean autoLaunch, StartCallback callback) {
        captureExecutor.execute(() -> {
            StartResult ret = new StartResult();
            try {
                ensureCaptureForegroundService(true);
                Thread.sleep(260);
                android.media.projection.MediaProjectionManager mpm =
                        (android.media.projection.MediaProjectionManager) appContext.getSystemService(Context.MEDIA_PROJECTION_SERVICE);
                MediaProjection projection = mpm != null ? mpm.getMediaProjection(resultCode, data) : null;
                if (projection == null) {
                    ret.started = false;
                    ret.message = "PROJECTION_NULL";
                    if (callback != null) callback.onComplete(ret);
                    return;
                }
                attachMediaProjectionInternal(projection, autoLaunch, callback);
            } catch (Exception e) {
                stopInternal(true);
                ret.started = false;
                ret.message = "PROJECTION_ERR: " + e.getMessage();
                if (callback != null) callback.onComplete(ret);
            }
        });
    }

    public void attachMediaProjectionAsync(MediaProjection projection, boolean autoLaunch, StartCallback callback) {
        captureExecutor.execute(() -> attachMediaProjectionInternal(projection, autoLaunch, callback));
    }

    private void attachMediaProjectionInternal(MediaProjection projection, boolean autoLaunch, StartCallback callback) {
        StartResult ret = new StartResult();
        try {
            ensureCaptureForegroundService(true);
            Thread.sleep(250);

            stopInternal(false);
            mediaProjection = projection;
            if (mediaProjection == null) {
                ret.started = false;
                ret.message = "PROJECTION_NULL";
                if (callback != null) callback.onComplete(ret);
                return;
            }

            vdWidth = 540;
            vdHeight = 960;
                ensureReaderThread();
                mediaProjection.registerCallback(new MediaProjection.Callback() {
                    @Override
                    public void onStop() {
                        if ("projection".equals(activeMode)) {
                            capturing = false;
                        }
                    }
                }, readerHandler);
                imageReader = ImageReader.newInstance(vdWidth, vdHeight, PixelFormat.RGBA_8888, 2);
                virtualDisplay = mediaProjection.createVirtualDisplay(
                        "AmusicProjection",
                        vdWidth,
                        vdHeight,
                        240,
                        DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                        imageReader.getSurface(),
                        null,
                        readerHandler
                );

                capturing = true;
                activeMode = "projection";
                vdGotValidFrame = true;
                launchedTargetThisSession = false;
                launchedPkg = "";
                AutoBridge.get().setCaptureActive(true);
                startLoop();

                if (autoLaunch && !activePkg.isEmpty()) {
                    pendingAutoLaunch = true;
                    autoLaunchAttempts = 0;
                    if (!isScreenLockedOrOff() && launchAppOnMainDisplay(activePkg, rootAvailable)) {
                        pendingAutoLaunch = false;
                    }
                }

            ret.started = true;
            ret.mode = "projection";
            ret.message = "Đang chụp màn hình Android trực tiếp (MediaProjection)";
            if (callback != null) callback.onComplete(ret);
        } catch (Exception e) {
            stopInternal(true);
            ret.started = false;
            ret.message = "PROJECTION_ERR: " + e.getMessage();
            if (callback != null) callback.onComplete(ret);
        }
    }

    public interface CaptureOnceCallback {
        void onResult(JSObject payload);
    }

    private void bringAmusicToFront(boolean useRoot) {
        String selfPkg = appContext.getPackageName();
        if (useRoot) {
            String comp = resolveMainComponent(selfPkg);
            if (isValidCompName(comp)) {
                RootRes r = runRootCmd("am start --user 0 -f 0x10200000 -n " + comp, 2000);
                if (r.ok && !hasAmError(r)) return;
            }
        }
        tryStartActivityDirect(selfPkg);
    }

    public void captureOnceAsync(CaptureOnceCallback callback) {
        captureExecutor.execute(() -> {
            Bitmap bmp = null;
            String modeUsed = activeMode;
            boolean switchedApp = false;
            boolean useRoot = rootAvailable || "root-screencap".equals(activeMode);

            if ("root-vd".equals(activeMode) && vdDisplayId > 0) {
                bmp = vdInProcess ? grabFromImageReader() : grabFromVdHelperSocket();
                if (bmp == null || isMostlyBlack(bmp)) {
                    if (bmp != null) bmp.recycle();
                    bmp = grabViaRootScreencap(vdDisplayId);
                }
            } else {
                if (!isScreenLockedOrOff()
                        && isValidPkgName(activePkg)
                        && AutoBridge.get().isAppInForeground()
                        && !isPackageInForegroundAny(activePkg)) {
                    boolean launched = launchAppOnMainDisplay(activePkg, useRoot);
                    if (launched) {
                        switchedApp = true;
                        try {
                            Thread.sleep(1500);
                        } catch (InterruptedException ignored) {
                        }
                    }
                }

                if ("projection".equals(activeMode)) {
                    bmp = grabFromImageReader();
                }
                if ((bmp == null || isMostlyBlack(bmp)) && useRoot) {
                    if (bmp != null) bmp.recycle();
                    bmp = grabViaRootScreencap(-1);
                    if (bmp != null && !isMostlyBlack(bmp)) modeUsed = "root-screencap";
                }
                if ((bmp == null || isMostlyBlack(bmp)) && AmusicCaptureAccessibilityService.isReady()) {
                    if (bmp != null) bmp.recycle();
                    bmp = AmusicCaptureAccessibilityService.captureScreenshotBlocking(2000);
                    if (bmp != null && !isMostlyBlack(bmp)) modeUsed = "accessibility";
                }
                if (switchedApp) {
                    bringAmusicToFront(useRoot);
                }
            }

            if (bmp == null || isMostlyBlack(bmp)) {
                if (bmp != null) bmp.recycle();
                bmp = null;
                synchronized (frameLock) {
                    if (latestRawBitmap != null && !latestRawBitmap.isRecycled()) {
                        bmp = latestRawBitmap.copy(Bitmap.Config.ARGB_8888, false);
                    }
                }
            }
            if (bmp == null) {
                JSObject ret = new JSObject();
                ret.put("ok", false);
                ret.put("message", activePkg.isEmpty()
                        ? "Chưa có khung hình hợp lệ. Hãy chọn app tốc độ rồi bấm \"Bắt đầu chụp\"."
                        : ("root-vd".equals(activeMode)
                            ? "Màn hình ảo chưa có khung hình của " + activePkg + ". Chờ vài giây hoặc bấm \"Bắt đầu chụp\"."
                            : "Chưa chụp được " + activePkg + ". Bấm \"Bắt đầu chụp\" hoặc cấp Root/Trợ năng."));
                if (callback != null) callback.onResult(ret);
                return;
            }
            storeLatestBitmap(bmp);
            JSObject payload = buildFramePayload(bmp, modeUsed, "Đã chụp " + (activePkg.isEmpty() ? "màn hình" : activePkg) + " (" + bmp.getWidth() + "×" + bmp.getHeight() + ")", true, true);
            bmp.recycle();
            payload.put("ok", true);
            dispatchFrame(payload);
            if (callback != null) callback.onResult(payload);
        });
    }

    public void stopCaptureAsync(Runnable onDone) {
        captureEpoch.incrementAndGet();
        capturing = false;
        ScheduledFuture<?> lt = loopTask;
        if (lt != null) {
            lt.cancel(false);
        }
        DimActivity.finishIfRunning();
        captureExecutor.execute(() -> {
            stopInternal(true, false);
            if (onDone != null) onDone.run();
        });
    }

    public void stopAndKillTargetApp() {
        stopAndKillTargetApp(null);
    }

    public void stopAndKillTargetApp(Runnable onComplete) {
        final int stopEp = captureEpoch.incrementAndGet();
        capturing = false;
        autoVdFromLock = false;
        pendingAutoLaunch = false;
        ScheduledFuture<?> lt = loopTask;
        if (lt != null) {
            lt.cancel(false);
        }
        DimActivity.finishIfRunning();
        final String pkgFromBridge = AutoBridge.get().getPlaybackCopy().capPkg;
        captureExecutor.execute(() -> {
            String targetPkg = !launchedPkg.isEmpty()
                    ? launchedPkg
                    : (!activePkg.isEmpty() ? activePkg : (pkgFromBridge != null ? pkgFromBridge.trim() : ""));
            Set<String> extraOld = drainPendingStopPkgsFor(launchedPkg, runningSessionPkg, activePkg, "");
            if (isValidPkgName(targetPkg)) {
                extraOld.add(targetPkg);
            }
            stopInternal(true, false);
            try {
                StringBuilder killCmd = new StringBuilder();
                killCmd.append("pkill -f com.hud.amusic.RootVdHelper 2>/dev/null; ");
                for (String p : extraOld) {
                    if (isValidPkgName(p)) {
                        killCmd.append("am force-stop ").append(p)
                                .append("; cmd deviceidle whitelist -").append(p).append(" 2>/dev/null; ");
                    }
                }
                if (isValidPkgName(targetPkg)) {
                    lastWhitelistPkg = "";
                }
                runRootCmd(killCmd.toString(), 3000);
                if (isValidPkgName(targetPkg)) {
                    Thread.sleep(650);
                    if (!capturing
                            && captureEpoch.get() == stopEp
                            && !AutoBridge.get().isAaConnected()) {
                        DimActivity.finishIfRunning();
                        if (isPackageProcessRunning(targetPkg)) {
                            runRootCmd("pkill -f com.hud.amusic.RootVdHelper 2>/dev/null; am force-stop " + targetPkg, 2500);
                        }
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                DimActivity.finishIfRunning();
                if (onComplete != null) {
                    try {
                        onComplete.run();
                    } catch (Throwable ignored) {
                    }
                }
            }
        });
    }

    private void ensureCaptureForegroundService(boolean projection) {
        if (!projection
                && !AutoBridge.get().isAppInForeground()
                && !MusicService.isForegroundActive()
                && !AutoBridge.get().isAaConnected()) {
            return;
        }
        try {
            Intent svcIntent = new Intent(appContext, ScreenCaptureService.class);
            svcIntent.putExtra("projection", projection);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                appContext.startForegroundService(svcIntent);
            } else {
                appContext.startService(svcIntent);
            }
        } catch (Exception ignored) {
        }
    }

    private void ensureReaderThread() {
        if (readerThread == null) {
            readerThread = new HandlerThread("AmusicCaptureReader");
            readerThread.start();
            readerHandler = new Handler(readerThread.getLooper());
        }
    }

    private synchronized void acquireWakeLock() {
        if (wakeLock != null && wakeLock.isHeld()) return;
        try {
            PowerManager pm = (PowerManager) appContext.getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "amusic:screen_capture_hud");
                wakeLock.setReferenceCounted(false);
                wakeLock.acquire(12 * 60 * 60 * 1000L);
            }
        } catch (Exception ignored) {
        }
    }

    private synchronized void releaseWakeLock() {
        if (wakeLock != null && wakeLock.isHeld()) {
            try {
                wakeLock.release();
            } catch (Exception ignored) {
            }
            wakeLock = null;
        }
    }

    private void resolveDesiredVdDimensions() {
        vdWidth = 720;
        vdHeight = 1280;
        vdDpi = 320;
        try {
            WindowManager wm = (WindowManager) appContext.getSystemService(Context.WINDOW_SERVICE);
            if (wm != null) {
                DisplayMetrics dm = new DisplayMetrics();
                Display d = wm.getDefaultDisplay();
                if (d != null) {
                    d.getRealMetrics(dm);
                    int shortSide = Math.min(dm.widthPixels, dm.heightPixels);
                    int longSide = Math.max(dm.widthPixels, dm.heightPixels);
                    if (shortSide > 100 && longSide > 100) {
                        int h = Math.round((720f * longSide) / shortSide);
                        h = (h / 2) * 2;
                        vdHeight = Math.max(1080, Math.min(1720, h));
                        if (dm.densityDpi > 0) {
                            vdDpi = Math.max(160, Math.min(480, Math.round((720f * dm.densityDpi) / shortSide)));
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    private boolean spawnRootVdHelper(int targetUid, boolean requireUnlocked) {
        String apkPath = appContext.getPackageCodePath();
        if (apkPath == null || apkPath.isEmpty()) return false;
        String safeApk = apkPath.replace("'", "");
        String uidArg = targetUid >= 0 ? (" --uid=" + targetUid) : "";
        String reqArg = requireUnlocked ? " --require-unlocked" : "";
        String cmd = "CLASSPATH='" + safeApk + "' app_process /system/bin com.hud.amusic.RootVdHelper "
                + vdWidth + " " + vdHeight + " 320" + uidArg + reqArg;
        Process proc = null;
        try {
            ProcessBuilder pb = new ProcessBuilder("su", "-c", cmd);
            pb.redirectErrorStream(true);
            proc = pb.start();
            BufferedReader reader = new BufferedReader(new InputStreamReader(proc.getInputStream()));
            long deadline = System.currentTimeMillis() + 5500L;
            String readyLine = null;
            String errLine = null;
            while (System.currentTimeMillis() < deadline) {
                if (reader.ready()) {
                    String line = reader.readLine();
                    if (line == null) break;
                    String t = line.trim();
                    if (t.startsWith("VD_READY:")) {
                        readyLine = t;
                        break;
                    }
                    if (t.startsWith("VD_ERR:")) {
                        errLine = t;
                        lastVdDiag = t;
                        lastLaunchDiag = t;
                        break;
                    }
                    if (!t.isEmpty()) {
                        errLine = t;
                    }
                } else {
                    try {
                        proc.exitValue();
                        break;
                    } catch (IllegalThreadStateException stillRunning) {
                        Thread.sleep(30);
                    }
                }
            }
            if (readyLine == null) {
                if (errLine != null && (lastVdDiag == null || lastVdDiag.isEmpty())) {
                    lastVdDiag = errLine;
                    lastLaunchDiag = errLine;
                }
                try {
                    proc.destroyForcibly();
                } catch (Exception ignored) {
                }
                return false;
            }
            String[] parts = readyLine.split(":");
            if (parts.length < 3) {
                try {
                    proc.destroyForcibly();
                } catch (Exception ignored) {
                }
                return false;
            }
            int displayId = Integer.parseInt(parts[1].trim());
            int port = Integer.parseInt(parts[2].trim());
            if (displayId <= 0 || port <= 0) {
                try {
                    proc.destroyForcibly();
                } catch (Exception ignored) {
                }
                return false;
            }
            vdUid = parts.length > 3 ? safeParseInt(parts[3], targetUid) : targetUid;
            vdDisplayFlags = parts.length > 4 ? safeParseInt(parts[4], 0) : 0;
            vdDisplayState = parts.length > 5 ? safeParseInt(parts[5], 0) : 0;
            vdHelperProc = proc;
            vdDisplayId = displayId;
            vdHelperPort = port;
            // Keep draining stdout so the child never blocks on pipe writes
            final Process keepProc = proc;
            ioPool.execute(() -> {
                try {
                    while (keepProc == vdHelperProc && reader.readLine() != null) {
                        // discard
                    }
                } catch (Exception ignored) {
                }
            });
            return true;
        } catch (Exception e) {
            lastVdDiag = "SPAWN_ERR:" + (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
            lastLaunchDiag = lastVdDiag;
            if (proc != null) {
                try {
                    proc.destroyForcibly();
                } catch (Exception ignored2) {
                }
            }
            return false;
        }
    }

    private static int safeParseInt(String s, int defVal) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Throwable ignored) {
            return defVal;
        }
    }

    private boolean isPackageProcessRunning(String pkg) {
        if (!isValidPkgName(pkg)) return false;
        RootRes r = runRootCmd("pidof " + pkg + " 2>/dev/null", 1200);
        return r.ok && r.out != null && !r.out.trim().isEmpty();
    }

    private boolean createInProcessVirtualDisplay(int flags) {
        try {
            DisplayManager dm = (DisplayManager) appContext.getSystemService(Context.DISPLAY_SERVICE);
            if (dm == null) {
                lastVdDiag = "DM_NULL";
                return false;
            }
            ensureReaderThread();
            if (imageReader != null) {
                try {
                    imageReader.close();
                } catch (Exception ignored) {
                }
                imageReader = null;
            }
            if (virtualDisplay != null) {
                try {
                    virtualDisplay.release();
                } catch (Exception ignored) {
                }
                virtualDisplay = null;
            }
            imageReader = ImageReader.newInstance(vdWidth, vdHeight, PixelFormat.RGBA_8888, 3);
            virtualDisplay = dm.createVirtualDisplay(
                    "AmusicHUD",
                    vdWidth,
                    vdHeight,
                    vdDpi,
                    imageReader.getSurface(),
                    flags,
                    null,
                    readerHandler
            );
            if (virtualDisplay == null || virtualDisplay.getDisplay() == null) {
                lastVdDiag = "INPROC_VD_NULL(f=" + flags + ")";
                return false;
            }
            int dispId = virtualDisplay.getDisplay().getDisplayId();
            if (dispId <= 0) {
                lastVdDiag = "INPROC_VD_BAD_ID:" + dispId;
                return false;
            }
            vdDisplayId = dispId;
            vdDisplayFlags = virtualDisplay.getDisplay().getFlags();
            vdDisplayState = virtualDisplay.getDisplay().getState();
            vdUid = android.os.Process.myUid();
            vdInProcess = true;
            return true;
        } catch (Throwable t) {
            lastVdDiag = "INPROC_VD_ERR:" + (t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName());
            return false;
        }
    }

    private boolean hasAlwaysUnlockedVd() {
        return !vdInProcess && (vdDisplayFlags & (1 << 12)) != 0;
    }

    private boolean launchTargetOnVdWithMove(String pkg, int displayId, int expectedEpoch) {
        if (!isValidPkgName(pkg)) return true;
        boolean ok = launchAppOnDisplay(pkg, displayId, true, expectedEpoch);
        if (!ok && lastLaunchNotMoved && !isEpochCancelled(expectedEpoch)) {
            runRootCmd("am force-stop " + pkg, 2500);
            try {
                Thread.sleep(220);
            } catch (InterruptedException ignored) {
            }
            ok = launchAppOnDisplay(pkg, displayId, true, expectedEpoch);
        }
        if (ok) {
            launchedPkg = pkg;
            runningSessionPkg = pkg;
            launchedTargetThisSession = true;
        }
        return ok;
    }

    private boolean tryInProcessVirtualDisplay(String pkg, int expectedEpoch) {
        int[] inProcFlags = new int[]{
                DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC | DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC
        };
        for (int flags : inProcFlags) {
            if (isEpochCancelled(expectedEpoch)) {
                releaseVirtualDisplayOnly();
                return false;
            }
            if (!createInProcessVirtualDisplay(flags)) {
                releaseVirtualDisplayOnly();
                continue;
            }
            if (launchTargetOnVdWithMove(pkg, vdDisplayId, expectedEpoch)) {
                return true;
            }
            releaseVirtualDisplayOnly();
        }
        return false;
    }

    private boolean tryPrivilegedVirtualDisplay(String pkg, int expectedEpoch) {
        vdInProcess = false;
        int[][] attempts = new int[][]{
                {1000, 1}, {0, 1}, {1000, 0}, {0, 0}, {2000, 0}
        };
        boolean spawned = false;
        for (int[] a : attempts) {
            if (isEpochCancelled(expectedEpoch)) {
                releaseVirtualDisplayOnly();
                return false;
            }
            spawned = spawnRootVdHelper(a[0], a[1] != 0);
            if (spawned) break;
        }
        if (isEpochCancelled(expectedEpoch) || !spawned || vdDisplayId <= 0) {
            releaseVirtualDisplayOnly();
            return false;
        }
        if (!launchTargetOnVdWithMove(pkg, vdDisplayId, expectedEpoch)) {
            releaseVirtualDisplayOnly();
            return false;
        }
        return true;
    }

    private boolean setupVirtualDisplayForRoot(String pkg) {
        return setupVirtualDisplayForRoot(pkg, -1, isScreenLockedOrOff());
    }

    private boolean setupVirtualDisplayForRoot(String pkg, int expectedEpoch) {
        return setupVirtualDisplayForRoot(pkg, expectedEpoch, isScreenLockedOrOff());
    }

    private boolean setupVirtualDisplayForRoot(String pkg, int expectedEpoch, boolean preferPrivileged) {
        if (expectedEpoch >= 0 && (!capturing || captureEpoch.get() != expectedEpoch)) {
            return false;
        }
        try {
            resolveDesiredVdDimensions();
            lastVdDiag = "";
            vdInProcess = false;

            if (preferPrivileged) {
                if (tryPrivilegedVirtualDisplay(pkg, expectedEpoch)) {
                    return true;
                }
                return tryInProcessVirtualDisplay(pkg, expectedEpoch);
            }

            // Unlocked Display 0 path: in-process VD keeps Play Services login & GPS instant;
            // automatically upgrades to privileged RootVdHelper (OWN_DISPLAY_GROUP | ALWAYS_UNLOCKED) on lock.
            if (tryInProcessVirtualDisplay(pkg, expectedEpoch)) {
                return true;
            }
            return tryPrivilegedVirtualDisplay(pkg, expectedEpoch);
        } catch (Exception e) {
            lastVdDiag = "VD_SETUP_ERR:" + (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
            lastLaunchDiag = lastVdDiag;
            releaseVirtualDisplayOnly();
            return false;
        }
    }

    private static boolean isValidPkgName(String s) {
        if (s == null || s.isEmpty() || s.length() > 160) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '.' || c == '_';
            if (!ok) return false;
        }
        return true;
    }

    private static boolean isValidCompName(String s) {
        if (s == null || s.isEmpty() || s.length() > 260) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '.' || c == '_' || c == '/' || c == '$';
            if (!ok) return false;
        }
        return s.contains("/");
    }

    private void whitelistAppBackgroundAsync(String targetPkg) {
        final String selfPkg = appContext.getPackageName();
        final String pkg = isValidPkgName(targetPkg) ? targetPkg : "";
        final String sig = selfPkg + "|" + pkg;
        if (sig.equals(lastWhitelistPkg)) return;
        lastWhitelistPkg = sig;
        ioPool.execute(() -> {
            try {
                StringBuilder sb = new StringBuilder();
                sb.append("cmd deviceidle whitelist +").append(selfPkg).append("; ");
                sb.append("cmd appops set ").append(selfPkg).append(" RUN_IN_BACKGROUND allow 2>/dev/null; ");
                sb.append("cmd appops set ").append(selfPkg).append(" RUN_ANY_IN_BACKGROUND allow 2>/dev/null; ");
                if (!pkg.isEmpty()) {
                    sb.append("cmd deviceidle whitelist +").append(pkg).append("; ");
                    sb.append("cmd appops set ").append(pkg).append(" RUN_IN_BACKGROUND allow 2>/dev/null; ");
                    sb.append("cmd appops set ").append(pkg).append(" RUN_ANY_IN_BACKGROUND allow 2>/dev/null; ");
                    sb.append("cmd appops set ").append(pkg).append(" WAKE_LOCK allow 2>/dev/null; ");
                    sb.append("cmd appops set ").append(pkg).append(" ACCESS_BACKGROUND_LOCATION allow 2>/dev/null; ");
                    sb.append("cmd appops set ").append(pkg).append(" FINE_LOCATION allow 2>/dev/null; ");
                    sb.append("cmd appops set ").append(pkg).append(" COARSE_LOCATION allow 2>/dev/null; ");
                    sb.append("am set-inactive ").append(pkg).append(" false 2>/dev/null");
                }
                runRootCmd(sb.toString(), 4000);
            } catch (Throwable ignored) {
            }
        });
    }

    private boolean isPackageInForegroundAny(String pkg) {
        if (!isValidPkgName(pkg)) return false;
        if (pkg.equals(AmusicCaptureAccessibilityService.getLastWindowPackage())) {
            cachedFgPkg = pkg;
            cachedFgVal = true;
            cachedFgAtMs = System.currentTimeMillis();
            return true;
        }
        long now = System.currentTimeMillis();
        if (pkg.equals(cachedFgPkg) && now - cachedFgAtMs < 750L) {
            return cachedFgVal;
        }
        if (rootAvailable || "root-screencap".equals(activeMode)) {
            RootRes rAct = runRootCmd(
                    "dumpsys window displays 2>/dev/null | awk '/Display: mDisplayId=/{if(seen) exit; seen=1} /mCurrentFocus|mFocusedApp|mTopFullscreenOpaqueWindowState/{print}'",
                    1400
            );
            if (rAct.ok && rAct.out != null) {
                String out = rAct.out;
                boolean hasShadeOrKeyguard = out.contains("NotificationShade")
                        || out.contains("Keyguard")
                        || out.contains("Bouncer")
                        || out.contains("StatusBar");
                if (hasShadeOrKeyguard) {
                    cachedFgPkg = pkg;
                    cachedFgVal = false;
                    cachedFgAtMs = System.currentTimeMillis();
                    return false;
                }
                if (out.contains(pkg + "/") || out.contains(" " + pkg + "}") || out.contains(" " + pkg + "\n")) {
                    cachedFgPkg = pkg;
                    cachedFgVal = true;
                    cachedFgAtMs = System.currentTimeMillis();
                    return true;
                }
            }
            RootRes rTop = runRootCmd("dumpsys activity activities 2>/dev/null | grep -E 'topResumedActivity|mResumedActivity|ResumedActivity' | head -n 1", 1200);
            if (rTop.ok && rTop.out != null && rTop.out.contains(pkg + "/")) {
                cachedFgPkg = pkg;
                cachedFgVal = true;
                cachedFgAtMs = System.currentTimeMillis();
                return true;
            }
        }
        cachedFgPkg = pkg;
        cachedFgVal = false;
        cachedFgAtMs = System.currentTimeMillis();
        return false;
    }

    private static boolean hasAmError(RootRes r) {
        if (r == null) return true;
        String o = r.out != null ? r.out : "";
        String e = r.err != null ? r.err : "";
        return o.contains("Error:") || o.contains("Exception") || o.contains("does not exist")
                || o.contains("Unknown option")
                || e.contains("Error:") || e.contains("SecurityException")
                || e.contains("Permission Denial") || e.contains("does not exist")
                || e.contains("Unknown option");
    }

    private static boolean hasAmNotMovedWarning(RootRes r) {
        if (r == null) return true;
        String o = r.out != null ? r.out : "";
        String e = r.err != null ? r.err : "";
        String combined = o + "\n" + e;
        return combined.contains("Activity not started")
                || combined.contains("delivered to currently running")
                || combined.contains("brought to the front");
    }

    private boolean tryStartActivityDirect(String pkg) {
        if (!isValidPkgName(pkg)) return false;
        if (!pkg.equals(appContext.getPackageName()) && isStaleLaunchTarget(pkg)) return false;
        try {
            PackageManager pm = appContext.getPackageManager();
            Intent launch = pm.getLaunchIntentForPackage(pkg);
            if (launch == null) {
                Intent probe = new Intent(Intent.ACTION_MAIN, null);
                probe.addCategory(Intent.CATEGORY_LAUNCHER);
                probe.setPackage(pkg);
                List<ResolveInfo> infos = pm.queryIntentActivities(probe, 0);
                if (infos != null && !infos.isEmpty() && infos.get(0).activityInfo != null) {
                    launch = new Intent(Intent.ACTION_MAIN);
                    launch.addCategory(Intent.CATEGORY_LAUNCHER);
                    launch.setComponent(new ComponentName(
                            infos.get(0).activityInfo.packageName,
                            infos.get(0).activityInfo.name
                    ));
                }
            }
            if (launch == null) return false;
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
                    | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            try {
                appContext.startActivity(launch);
                return true;
            } catch (Exception e) {
                PendingIntent pi = PendingIntent.getActivity(
                        appContext,
                        pkg.hashCode(),
                        launch,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                );
                pi.send();
                return true;
            }
        } catch (Exception ignored) {
            return false;
        }
    }

    private boolean isAutoLaunchPermitted() {
        return capturing && (AutoBridge.get().isAaConnected() || AutoBridge.get().getPlaybackCopy().capAlways);
    }

    private boolean isEpochCancelled(int expectedEpoch) {
        return expectedEpoch >= 0 && (!capturing || captureEpoch.get() != expectedEpoch);
    }

    private boolean launchAppOnDisplay(String pkg, int displayId, boolean hasRoot) {
        return launchAppOnDisplay(pkg, displayId, hasRoot, -1);
    }

    private boolean launchAppOnDisplay(String pkg, int displayId, boolean hasRoot, int expectedEpoch) {
        if (!isValidPkgName(pkg)) return false;
        if (!hasRoot) return false;
        if (isStaleLaunchTarget(pkg)) return false;
        if (isEpochCancelled(expectedEpoch)) return false;
        if (expectedEpoch >= 0 && !isAutoLaunchPermitted()) return false;
        lastLaunchNotMoved = false;
        String launchComp = resolveMainComponentRoot(pkg);
        if (isEpochCancelled(expectedEpoch)) return false;
        if (expectedEpoch >= 0 && !isAutoLaunchPermitted()) return false;
        if (isValidCompName(launchComp)) {
            String[] cmds = displayId == 0
                    ? new String[]{
                    "am start --user 0 -W -f 0x10200000 -n " + launchComp,
                    "am start -W -f 0x10200000 -n " + launchComp,
                    "cmd activity start-activity --user 0 -f 0x10200000 -n " + launchComp,
                    "am start --user 0 --display 0 -f 0x10200000 -n " + launchComp
            }
                    : new String[]{
                    "am start --user 0 --display " + displayId + " -f 0x10008000 -n " + launchComp,
                    "am start --display " + displayId + " -f 0x10008000 -n " + launchComp,
                    "am start --user 0 --display " + displayId + " --windowingMode 1 -f 0x10008000 -n " + launchComp,
                    "cmd activity start-activity --user 0 --display " + displayId + " -f 0x10008000 -n " + launchComp,
                    "am start --user 0 --display " + displayId + " -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -f 0x10008000 " + pkg
            };
            String lastErr = "";
            for (String cmd : cmds) {
                if (isEpochCancelled(expectedEpoch)) return false;
                RootRes r = runRootCmd(cmd, 4500);
                boolean notMoved = displayId != 0 && hasAmNotMovedWarning(r);
                if (notMoved) {
                    lastLaunchNotMoved = true;
                }
                if (r.ok && !hasAmError(r) && !notMoved) {
                    lastLaunchDiag = "OK:" + launchComp;
                    return true;
                }
                lastErr = !r.err.isEmpty() ? r.err : r.out;
            }
            if (displayId == 0) {
                if (isEpochCancelled(expectedEpoch)) return false;
                RootRes mk = runRootCmd("monkey -p " + pkg + " -c android.intent.category.LAUNCHER 1", 4000);
                if (mk.ok) {
                    lastLaunchDiag = "OK:monkey";
                    return true;
                }
                lastLaunchDiag = "ERR:" + (lastErr.isEmpty() ? mk.err : lastErr);
            } else {
                lastLaunchDiag = "ERR:" + lastErr;
            }
            return false;
        }

        if (displayId == 0) {
            if (isEpochCancelled(expectedEpoch)) return false;
            RootRes mk1 = runRootCmd("monkey -p " + pkg + " -c android.intent.category.LAUNCHER 1", 4000);
            if (mk1.ok) {
                lastLaunchDiag = "OK:monkey";
                return true;
            }
            if (isEpochCancelled(expectedEpoch)) return false;
            RootRes mk2 = runRootCmd("monkey -p " + pkg + " 1", 4000);
            if (mk2.ok) {
                lastLaunchDiag = "OK:monkey2";
                return true;
            }
            lastLaunchDiag = "ERR:NO_COMP(" + (!mk1.err.isEmpty() ? mk1.err : mk2.err) + ")";
        }
        return false;
    }

    private boolean launchAppOnMainDisplay(String pkg, boolean hasRoot) {
        return launchAppOnMainDisplay(pkg, hasRoot, -1);
    }

    private boolean launchAppOnMainDisplay(String pkg, boolean hasRoot, int expectedEpoch) {
        if (!isValidPkgName(pkg)) return false;
        if (isStaleLaunchTarget(pkg)) return false;
        if (isEpochCancelled(expectedEpoch)) return false;
        if (expectedEpoch >= 0 && !isAutoLaunchPermitted()) return false;
        if (isPackageInForegroundAny(pkg)) {
            launchedPkg = pkg;
            launchedTargetThisSession = true;
            lastLaunchDiag = "";
            return true;
        }
        lastLaunchAttemptMs = System.currentTimeMillis();
        autoLaunchAttempts++;

        if (hasRoot || rootAvailable) {
            boolean cmdOk = launchAppOnDisplay(pkg, 0, true, expectedEpoch);
            if (isEpochCancelled(expectedEpoch)) return false;
            if (!cmdOk) {
                if (!AmusicCaptureAccessibilityService.launchPackage(pkg)) {
                    if (isEpochCancelled(expectedEpoch)) return false;
                    tryStartActivityDirect(pkg);
                }
            }
            try {
                Thread.sleep(650);
            } catch (InterruptedException ignored) {
            }
            if (isEpochCancelled(expectedEpoch)) return false;
            if (isPackageInForegroundAny(pkg)) {
                launchedPkg = pkg;
                launchedTargetThisSession = true;
                lastLaunchDiag = "";
                return true;
            }
            if (cmdOk) {
                AmusicCaptureAccessibilityService.launchPackage(pkg);
            }
            return false;
        }

        if (isEpochCancelled(expectedEpoch)) return false;
        boolean triggered = AmusicCaptureAccessibilityService.launchPackage(pkg);
        if (!triggered) {
            if (isEpochCancelled(expectedEpoch)) return false;
            triggered = tryStartActivityDirect(pkg);
        }
        if (triggered) {
            try {
                Thread.sleep(550);
            } catch (InterruptedException ignored) {
            }
            if (isEpochCancelled(expectedEpoch)) return false;
            if (isPackageInForegroundAny(pkg)) {
                launchedPkg = pkg;
                launchedTargetThisSession = true;
                lastLaunchDiag = "";
                return true;
            }
            lastLaunchDiag = "ERR:WAIT_FG";
        } else {
            lastLaunchDiag = AmusicCaptureAccessibilityService.isReady()
                    ? "ERR:NO_INTENT"
                    : "ERR:NO_BAL_OR_ACCESSIBILITY";
        }
        return false;
    }

    private void releaseVirtualDisplayOnly() {
        vdInProcess = false;
        int port = vdHelperPort;
        vdHelperPort = -1;
        vdDisplayId = -1;
        vdDisplayFlags = 0;
        vdDisplayState = 0;
        vdUid = -1;
        if (port > 0) {
            try (Socket s = new Socket()) {
                s.connect(new InetSocketAddress("127.0.0.1", port), 350);
                s.setSoTimeout(350);
                OutputStream os = s.getOutputStream();
                os.write("QUIT\n".getBytes(StandardCharsets.UTF_8));
                os.flush();
            } catch (Exception ignored) {
            }
        }
        Process hp = vdHelperProc;
        vdHelperProc = null;
        if (hp != null) {
            try {
                hp.getOutputStream().close();
            } catch (Exception ignored) {
            }
            try {
                hp.destroy();
            } catch (Exception ignored) {
            }
        }
        if (port > 0 || hp != null) {
            runRootCmd("pkill -f com.hud.amusic.RootVdHelper 2>/dev/null", 1200);
        }
        if (virtualDisplay != null) {
            try {
                virtualDisplay.release();
            } catch (Exception ignored) {
            }
            virtualDisplay = null;
        }
        if (imageReader != null) {
            try {
                imageReader.close();
            } catch (Exception ignored) {
            }
            imageReader = null;
        }
    }

    private String resolveMainComponent(String pkg) {
        try {
            PackageManager pm = appContext.getPackageManager();
            Intent i = pm.getLaunchIntentForPackage(pkg);
            if (i != null && i.getComponent() != null) {
                return i.getComponent().flattenToShortString();
            }
            Intent q = new Intent(Intent.ACTION_MAIN);
            q.addCategory(Intent.CATEGORY_LAUNCHER);
            q.setPackage(pkg);
            List<ResolveInfo> infos = pm.queryIntentActivities(q, 0);
            if (infos != null) {
                for (ResolveInfo ri : infos) {
                    if (ri.activityInfo != null && ri.activityInfo.packageName != null && ri.activityInfo.name != null) {
                        return new ComponentName(
                                ri.activityInfo.packageName, ri.activityInfo.name
                        ).flattenToShortString();
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static String extractComponentFromOutput(String out, String pkg) {
        if (out == null || out.isEmpty()) return null;
        String prefix = pkg + "/";
        String[] lines = out.split("\\r?\\n");
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) continue;
            String[] tokens = trimmed.split("\\s+");
            for (String tok : tokens) {
                if (tok.startsWith(prefix) && isValidCompName(tok)) {
                    return tok;
                }
            }
        }
        return null;
    }

    private String resolveMainComponentRoot(String pkg) {
        String local = resolveMainComponent(pkg);
        if (isValidCompName(local)) return local;
        if (!isValidPkgName(pkg)) return null;

        RootRes q1 = runRootCmd(
                "cmd package resolve-activity --brief --user 0 -a android.intent.action.MAIN -c android.intent.category.LAUNCHER " + pkg,
                2500
        );
        String c1 = q1.ok ? extractComponentFromOutput(q1.out, pkg) : null;
        if (isValidCompName(c1)) return c1;

        RootRes q2 = runRootCmd(
                "cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER " + pkg,
                2500
        );
        String c2 = q2.ok ? extractComponentFromOutput(q2.out, pkg) : null;
        if (isValidCompName(c2)) return c2;

        RootRes q3 = runRootCmd(
                "pm resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER " + pkg,
                2500
        );
        String c3 = q3.ok ? extractComponentFromOutput(q3.out, pkg) : null;
        if (isValidCompName(c3)) return c3;

        RootRes q4 = runRootCmd(
                "cmd package query-activities --brief --user 0 -a android.intent.action.MAIN -c android.intent.category.LAUNCHER | grep -F '" + pkg + "/' | head -n 4",
                2500
        );
        String c4 = q4.ok ? extractComponentFromOutput(q4.out, pkg) : null;
        if (isValidCompName(c4)) return c4;

        RootRes q5 = runRootCmd(
                "dumpsys package " + pkg + " | grep -B 1 -A 4 'android.intent.action.MAIN' | grep -F '" + pkg + "/' | head -n 4",
                2500
        );
        String c5 = q5.ok ? extractComponentFromOutput(q5.out, pkg) : null;
        if (isValidCompName(c5)) return c5;

        return null;
    }

    private boolean isDisplayPhysicallyOff() {
        try {
            PowerManager pm = (PowerManager) appContext.getSystemService(Context.POWER_SERVICE);
            if (pm != null && !pm.isInteractive()) return true;
            WindowManager wm = (WindowManager) appContext.getSystemService(Context.WINDOW_SERVICE);
            if (wm != null) {
                Display d = wm.getDefaultDisplay();
                if (d != null && d.getState() != Display.STATE_ON) {
                    return true;
                }
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    private void wakeAndShowDimActivityAsync(String reason) {
        if (!capturing || !rootAvailable || (!capPrivate && !autoVdFromLock)) return;
        AutoBridge.StateSnapshot st = AutoBridge.get().getPlaybackCopy();
        if (!AutoBridge.get().isAaConnected() && !st.capAlways) return;
        if (DimActivity.isRecentlyDismissed(60000L)) return;
        long now = System.currentTimeMillis();
        if (now - lastDimWakeMs < 1800L) return;
        lastDimWakeMs = now;
        final int ep = captureEpoch.get();
        ioPool.execute(() -> {
            try {
                AutoBridge.StateSnapshot cur = AutoBridge.get().getPlaybackCopy();
                if (!capturing || captureEpoch.get() != ep || (!capPrivate && !autoVdFromLock)) return;
                if (!AutoBridge.get().isAaConnected() && !cur.capAlways) return;
                if (DimActivity.isRecentlyDismissed(60000L)) return;
                String selfPkg = appContext.getPackageName();
                runRootCmd(
                        "input keyevent 224; sleep 0.35; am start --user 0 --display 0 -f 0x10000000 -n "
                                + selfPkg + "/.DimActivity --ez auto true",
                        4500
                );
                if (!capturing || captureEpoch.get() != ep || (!AutoBridge.get().isAaConnected() && !AutoBridge.get().getPlaybackCopy().capAlways)) {
                    DimActivity.finishIfRunning();
                    return;
                }
                Thread.sleep(350);
                if (capturing && captureEpoch.get() == ep && "root-vd".equals(activeMode) && vdDisplayId > 0 && isValidPkgName(activePkg)) {
                    nudgeTargetOnVdBlocking(activePkg, vdDisplayId, ep);
                } else if (!capturing || captureEpoch.get() != ep) {
                    DimActivity.finishIfRunning();
                }
            } catch (Throwable ignored) {
            }
        });
    }

    private void nudgeTargetOnVdAsync() {
        final String pkg = activePkg;
        final int dispId = vdDisplayId;
        final int ep = captureEpoch.get();
        if (!capturing || !isValidPkgName(pkg) || dispId <= 0) return;
        ioPool.execute(() -> {
            try {
                Thread.sleep(450);
                if (capturing && captureEpoch.get() == ep && "root-vd".equals(activeMode) && vdDisplayId == dispId && pkg.equals(activePkg)) {
                    nudgeTargetOnVdBlocking(pkg, dispId, ep);
                }
            } catch (Throwable ignored) {
            }
        });
    }

    private void nudgeTargetOnVdBlocking(String pkg, int displayId) {
        nudgeTargetOnVdBlocking(pkg, displayId, captureEpoch.get());
    }

    private void nudgeTargetOnVdBlocking(String pkg, int displayId, int expectedEpoch) {
        if (!capturing || captureEpoch.get() != expectedEpoch || !isValidPkgName(pkg) || displayId <= 0) return;
        String comp = resolveMainComponentRoot(pkg);
        if (!capturing || captureEpoch.get() != expectedEpoch) return;
        if (isValidCompName(comp)) {
            runRootCmd("am start --user 0 --display " + displayId + " -f 0x10000000 -n " + comp, 3500);
        }
    }

    private volatile long lastLockCmpMs = 0L;
    private volatile boolean lastLockCmpResult = false;

    private boolean isKeyguardShowing() {
        try {
            KeyguardManager km = (KeyguardManager) appContext.getSystemService(Context.KEYGUARD_SERVICE);
            return km != null && km.isKeyguardLocked();
        } catch (Exception ignored) {
            return false;
        }
    }

    private static int[] lumaSignature(Bitmap b) {
        final int n = 16;
        int[] sig = new int[n * n];
        int w = b.getWidth();
        int h = b.getHeight();
        for (int yi = 0; yi < n; yi++) {
            for (int xi = 0; xi < n; xi++) {
                int px = b.getPixel(Math.min(w - 1, (w * (2 * xi + 1)) / (2 * n)),
                        Math.min(h - 1, (h * (2 * yi + 1)) / (2 * n)));
                sig[yi * n + xi] = (Color.red(px) * 77 + Color.green(px) * 150 + Color.blue(px) * 29) >> 8;
            }
        }
        return sig;
    }

    /**
     * While the phone is locked, a virtual display that mirrors Display 0 shows the lock screen
     * (big clock). Compare the frame with the real Display 0 and treat a match as "lock screen".
     * Result is cached for 2s so we do not run root screencap on every tick.
     */
    private boolean looksLikeLockScreen(Bitmap bmp) {
        if (bmp == null || bmp.isRecycled() || !rootAvailable) return false;
        long now = System.currentTimeMillis();
        if (now - lastLockCmpMs < 2000L) return lastLockCmpResult;
        lastLockCmpMs = now;
        boolean same = false;
        Bitmap main = null;
        try {
            main = grabViaRootScreencap(-1);
            if (main != null && !main.isRecycled() && !isMostlyBlack(main)) {
                int[] a = lumaSignature(bmp);
                int[] b = lumaSignature(main);
                long diff = 0L;
                for (int i = 0; i < a.length; i++) diff += Math.abs(a[i] - b[i]);
                same = (diff / a.length) < 18L;
            }
        } catch (Throwable ignored) {
        } finally {
            if (main != null && !main.isRecycled()) main.recycle();
        }
        lastLockCmpResult = same;
        return same;
    }

    private volatile long lastVdFocusMs = 0L;
    private volatile int lastVdFocusState = 0;
    private volatile long lastKgRelaunchMs = 0L;

    /**
     * What owns focus on the virtual display right now (from the window dump of THAT display only):
     * 1 = the speed app, 2 = keyguard / system UI (lock screen is drawn on the VD), 0 = unknown.
     * looksLikeLockScreen() alone is not enough: while locked the phone's own display is black
     * (dim screen), so comparing the VD to it never matches the lock screen.
     */
    private int vdFocusState() {
        long now = System.currentTimeMillis();
        if (now - lastVdFocusMs < 1200L) return lastVdFocusState;
        int st = 0;
        try {
            if (rootAvailable && vdDisplayId > 0 && isValidPkgName(activePkg)) {
                String cmd = "dumpsys window displays 2>/dev/null | awk '/Display: mDisplayId=/{p=($0 ~ /mDisplayId="
                        + vdDisplayId + "([^0-9]|$)/)} p && /mCurrentFocus|mFocusedApp|mFocusedWindow/{print}'";
                RootRes r = runRootCmd(cmd, 1500);
                if (r.ok && r.out != null && !r.out.trim().isEmpty()) {
                    String o = r.out;
                    String lo = o.toLowerCase(java.util.Locale.ROOT);
                    if (lo.contains("keyguard") || lo.contains("notificationshade")
                            || lo.contains("bouncer") || lo.contains("lockscreen")
                            || lo.contains("presentation")) {
                        st = 2;
                    } else if (o.contains(activePkg + "/") || o.contains(" " + activePkg + "}")) {
                        st = 1;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        lastVdFocusState = st;
        lastVdFocusMs = now;
        return st;
    }

    private boolean isScreenLockedOrOff() {
        try {
            PowerManager pm = (PowerManager) appContext.getSystemService(Context.POWER_SERVICE);
            if (pm != null && !pm.isInteractive()) return true;
            KeyguardManager km = (KeyguardManager) appContext.getSystemService(Context.KEYGUARD_SERVICE);
            if (km != null && km.isKeyguardLocked()) return true;
            WindowManager wm = (WindowManager) appContext.getSystemService(Context.WINDOW_SERVICE);
            if (wm != null) {
                Display d = wm.getDefaultDisplay();
                if (d != null && d.getState() != Display.STATE_ON) {
                    return true;
                }
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    private boolean upgradeInProcessVdForLock(int expectedEpoch) {
        if (!vdInProcess || vdPrivUpgradeAttempted || !isValidPkgName(activePkg) || isEpochCancelled(expectedEpoch)) {
            return false;
        }
        vdPrivUpgradeAttempted = true;
        releaseVirtualDisplayOnly();
        if (setupVirtualDisplayForRoot(activePkg, expectedEpoch, true)) {
            vdStartMs = System.currentTimeMillis();
            vdGotValidFrame = false;
            lastVdFrameMs = 0L;
            lastVdNewFrameMs = 0L;
            lastVdSeq = -1;
            vdConsecutiveMisses = 0;
            vdRespawnAttempts = 0;
            vdRetriedLaunch = false;
            if (!hasAlwaysUnlockedVd() && isDisplayPhysicallyOff()) {
                wakeAndShowDimActivityAsync("vd_upgrade_lock");
            }
            return true;
        }
        return false;
    }

    private void startLoop() {
        acquireWakeLock();
        if (loopTask != null) {
            loopTask.cancel(false);
        }
        loopTask = scheduler.scheduleWithFixedDelay(() -> {
            if (!capturing) return;
            final int tickEpoch = captureEpoch.get();
            try {
                Bitmap bmp = null;
                String statusMsg = "";
                long now = System.currentTimeMillis();

                try {
                    KeyguardManager km = (KeyguardManager) appContext.getSystemService(Context.KEYGUARD_SERVICE);
                    boolean kgLocked = km != null && km.isKeyguardLocked();
                    if (lastKeyguardLockedLoop && !kgLocked) {
                        DimActivity.clearManualDismiss();
                        DimActivity.finishIfAuto();
                    }
                    lastKeyguardLockedLoop = kgLocked;
                } catch (Throwable ignored) {
                }

                if (isEpochCancelled(tickEpoch)) return;
                AutoBridge.StateSnapshot bridgeSnap = AutoBridge.get().getPlaybackCopy();
                if (!AutoBridge.get().isAaConnected()
                        && !bridgeSnap.capAlways
                        && !AutoBridge.get().isAppInForeground()) {
                    stopAndKillTargetApp();
                    return;
                }
                String configuredPkg = bridgeSnap.capPkg != null ? bridgeSnap.capPkg.trim() : "";
                if (!configuredPkg.isEmpty() && !configuredPkg.equals(activePkg)) {
                    String prevForSwitch = !launchedPkg.isEmpty()
                            ? launchedPkg
                            : (!runningSessionPkg.isEmpty() ? runningSessionPkg : activePkg);
                    pkgChangeEpoch.incrementAndGet();
                    clearStoredBitmap();
                    AutoBridge.get().clearWynArt();
                    recordOldPkgForStop(prevForSwitch, configuredPkg);
                    recordOldPkgForStop(activePkg, configuredPkg);
                    recordOldPkgForStop(launchedPkg, configuredPkg);
                    recordOldPkgForStop(runningSessionPkg, configuredPkg);
                    activePkg = configuredPkg;
                    startCaptureWithExplicitPkgAsync(prevForSwitch, capPrivate, true, null);
                    return;
                }
                if (!activePkg.isEmpty() && !runningSessionPkg.isEmpty() && !activePkg.equals(runningSessionPkg)) {
                    return;
                }

                if ("root-vd".equals(activeMode)) {
                    boolean screenLockedOrOff = isScreenLockedOrOff();
                    if (!screenLockedOrOff) {
                        vdPrivUpgradeAttempted = false;
                    }
                    if (screenLockedOrOff && upgradeInProcessVdForLock(tickEpoch)) {
                        return;
                    }
                    boolean vdOffStalled = hasAlwaysUnlockedVd()
                            && ((!vdGotValidFrame && now - vdStartMs > 2600L)
                                    || (lastVdNewFrameMs > 0L && now - lastVdNewFrameMs > 4500L));
                    if ((capPrivate || autoVdFromLock) && rootAvailable && !DimActivity.isVisible()
                            && isDisplayPhysicallyOff() && (!hasAlwaysUnlockedVd() || vdOffStalled)) {
                        wakeAndShowDimActivityAsync("vd_loop_off");
                    }
                    if (autoVdFromLock && !capPrivate && !isScreenLockedOrOff()) {
                        autoVdFromLock = false;
                        releaseVirtualDisplayOnly();
                        activeMode = "root-screencap";
                        lastVdSeq = -1;
                        lastVdNewFrameMs = 0L;
                        vdConsecutiveMisses = 0;
                        launchedTargetThisSession = false;
                        launchedPkg = "";
                        autoLaunchAttempts = 0;
                        lastBrightLuma = -1;
                        pendingAutoLaunch = activePkg != null && !activePkg.isEmpty() && !AutoBridge.get().isAppInForeground();
                        if (pendingAutoLaunch) {
                            try {
                                Thread.sleep(160);
                            } catch (InterruptedException ignored) {
                            }
                            if (!isEpochCancelled(tickEpoch) && launchAppOnMainDisplay(activePkg, true, tickEpoch)) {
                                pendingAutoLaunch = false;
                            }
                        }
                        return;
                    }
                    if (vdDisplayId > 0) {
                        if (!vdGotValidFrame) {
                            if (!vdRetriedLaunch && now - vdStartMs > 3200L && isValidPkgName(activePkg)) {
                                vdRetriedLaunch = true;
                                pollVdInfoQuiet();
                                if (isEpochCancelled(tickEpoch)) return;
                                if (!AutoBridge.get().isAaConnected()
                                        && !AutoBridge.get().getPlaybackCopy().capAlways
                                        && !AutoBridge.get().isAppInForeground()) {
                                    stopAndKillTargetApp();
                                    return;
                                }
                                launchAppOnDisplay(activePkg, vdDisplayId, true, tickEpoch);
                                if (lastLaunchNotMoved && !isEpochCancelled(tickEpoch)) {
                                    runRootCmd("am force-stop " + activePkg, 2500);
                                    try {
                                        Thread.sleep(200);
                                    } catch (InterruptedException ignored) {
                                    }
                                    launchAppOnDisplay(activePkg, vdDisplayId, true, tickEpoch);
                                }
                            }
                            if (now - vdStartMs > 600L && !isEpochCancelled(tickEpoch)) {
                                VdFrameResult vdRes = null;
                                if (vdInProcess) {
                                    bmp = grabFromImageReader();
                                } else {
                                    vdRes = grabFromVdHelperSocketWithMeta();
                                    bmp = vdRes != null ? vdRes.bitmap : null;
                                }
                                if (bmp == null || isMostlyBlack(bmp)) {
                                    if (bmp != null) bmp.recycle();
                                    bmp = grabViaRootScreencap(vdDisplayId);
                                    vdRes = null;
                                }
                                if (bmp != null && !isMostlyBlack(bmp)) {
                                    lastVdFrameMs = now;
                                    lastVdNewFrameMs = now;
                                    lastVdSeq = vdRes != null ? vdRes.seq : -1;
                                    vdGotValidFrame = true;
                                    vdConsecutiveMisses = 0;
                                    vdRespawnAttempts = 0;
                                    statusMsg = isScreenLockedOrOff()
                                            ? "Đang chụp " + activePkg + " (Chạy ẩn khi khóa máy)"
                                            : "Đang chụp " + activePkg + " (Chạy ẩn HUD)";
                                } else {
                                    if (bmp != null) {
                                        bmp.recycle();
                                        bmp = null;
                                    }
                                    long maxWaitMs = 14000L;
                                    if (now - vdStartMs > maxWaitMs && !isEpochCancelled(tickEpoch)) {
                                        pollVdInfoQuiet();
                                        if (lastVdDiag.isEmpty()) {
                                            lastVdDiag = "VD_NO_FRAMES(state=" + vdDisplayState + ",flags=" + vdDisplayFlags + ")";
                                        }
                                        boolean lockedNow = isScreenLockedOrOff();
                                        autoVdFromLock = false;
                                        releaseVirtualDisplayOnly();
                                        activeMode = "root-screencap";
                                        launchedTargetThisSession = false;
                                        launchedPkg = "";
                                        autoLaunchAttempts = 0;
                                        if (lockedNow) {
                                            DimActivity.finishIfAuto();
                                            clearedStaleOnLock = true;
                                            AutoBridge.get().clearWynArt();
                                        }
                                        pendingAutoLaunch = activePkg != null && !activePkg.isEmpty();
                                        if (pendingAutoLaunch && !lockedNow && !isEpochCancelled(tickEpoch)) {
                                            if (launchAppOnMainDisplay(activePkg, true, tickEpoch)) {
                                                pendingAutoLaunch = false;
                                            }
                                        }
                                        return;
                                    }
                                }
                            }
                        } else if (vdInProcess) {
                            if (now - lastVdFrameMs >= Math.max(400L, intervalMs - 100L)) {
                                bmp = grabFromImageReader();
                                if (bmp == null || isMostlyBlack(bmp)) {
                                    if (bmp != null) {
                                        bmp.recycle();
                                        bmp = null;
                                    }
                                    if (now - lastVdScreencapFallbackMs >= 4500L && vdDisplayId > 0) {
                                        lastVdScreencapFallbackMs = now;
                                        Bitmap scBmp = grabViaRootScreencap(vdDisplayId);
                                        if (scBmp != null && !isMostlyBlack(scBmp)) {
                                            bmp = scBmp;
                                        } else if (scBmp != null) {
                                            scBmp.recycle();
                                        }
                                    }
                                }
                                if (bmp != null && !isMostlyBlack(bmp)) {
                                    lastVdFrameMs = now;
                                    lastVdNewFrameMs = now;
                                    vdConsecutiveMisses = 0;
                                    vdRespawnAttempts = 0;
                                    statusMsg = isScreenLockedOrOff()
                                            ? "Đang chụp " + activePkg + " (Chạy ẩn khi khóa máy)"
                                            : "Đang chụp " + activePkg + " (Chạy ẩn HUD)";
                                } else {
                                    if (now - lastVdNewFrameMs > 10000L && now - lastVdWakeMs > 12000L && isValidPkgName(activePkg) && !isEpochCancelled(tickEpoch)) {
                                        lastVdWakeMs = now;
                                        if (isScreenLockedOrOff() && upgradeInProcessVdForLock(tickEpoch)) {
                                            return;
                                        } else if (!isPackageProcessRunning(activePkg)) {
                                            launchAppOnDisplay(activePkg, vdDisplayId, true, tickEpoch);
                                        }
                                    }
                                    return;
                                }
                            }
                        } else if (now - lastVdFrameMs >= Math.max(400L, intervalMs - 100L)) {
                            VdFrameResult vdRes = grabFromVdHelperSocketWithMeta();
                            bmp = vdRes != null ? vdRes.bitmap : null;
                            if (bmp == null || isMostlyBlack(bmp)) {
                                if (bmp != null) bmp.recycle();
                                bmp = grabViaRootScreencap(vdDisplayId);
                                vdRes = null;
                            }
                            if (bmp != null && !isMostlyBlack(bmp)) {
                                vdConsecutiveMisses = 0;
                                vdRespawnAttempts = 0;
                                boolean isFreshSeq = vdRes == null || vdRes.seq < 0 || vdRes.seq != lastVdSeq;
                                if (!isFreshSeq) {
                                    if (bmp != null) bmp.recycle();
                                    bmp = null;
                                    if (vdRes.ageMs > 2500L && now - lastVdScreencapFallbackMs >= 4500L) {
                                        lastVdScreencapFallbackMs = now;
                                        Bitmap scBmp = grabViaRootScreencap(vdDisplayId);
                                        if (scBmp != null && !isMostlyBlack(scBmp)) {
                                            bmp = scBmp;
                                            lastVdFrameMs = now;
                                            statusMsg = isScreenLockedOrOff()
                                                    ? "Đang chụp " + activePkg + " (Chạy ẩn khi khóa máy)"
                                                    : "Đang chụp " + activePkg + " (Chạy ẩn HUD)";
                                        } else if (scBmp != null) {
                                            scBmp.recycle();
                                        }
                                    }
                                    if (bmp == null) {
                                        boolean staleTooLong = (vdRes.ageMs > 14000L)
                                                || (lastVdNewFrameMs > 0L && now - lastVdNewFrameMs > 15000L);
                                        if (!isEpochCancelled(tickEpoch) && staleTooLong && isValidPkgName(activePkg) && now - lastVdWakeMs > 15000L) {
                                            lastVdWakeMs = now;
                                            if ((capPrivate || autoVdFromLock) && rootAvailable && isDisplayPhysicallyOff()) {
                                                wakeAndShowDimActivityAsync("vd_stale_off");
                                            }
                                            whitelistAppBackgroundAsync(activePkg);
                                            if (isPackageProcessRunning(activePkg)) {
                                                nudgeTargetOnVdBlocking(activePkg, vdDisplayId, tickEpoch);
                                            } else {
                                                launchAppOnDisplay(activePkg, vdDisplayId, true, tickEpoch);
                                            }
                                        }
                                        return;
                                    }
                                }
                                lastVdFrameMs = now;
                                lastVdNewFrameMs = now;
                                if (vdRes != null && vdRes.seq >= 0) {
                                    lastVdSeq = vdRes.seq;
                                }
                                statusMsg = isScreenLockedOrOff()
                                        ? "Đang chụp " + activePkg + " (Chạy ẩn khi khóa máy)"
                                        : "Đang chụp " + activePkg + " (Chạy ẩn HUD)";
                            } else {
                                if (bmp != null) bmp.recycle();
                                vdConsecutiveMisses++;
                                if (vdConsecutiveMisses >= 3 && !isEpochCancelled(tickEpoch)) {
                                    vdConsecutiveMisses = 0;
                                    releaseVirtualDisplayOnly();
                                    if (vdRespawnAttempts < 3 && setupVirtualDisplayForRoot(activePkg, tickEpoch)) {
                                        vdRespawnAttempts++;
                                        vdStartMs = System.currentTimeMillis();
                                        vdGotValidFrame = false;
                                        lastVdSeq = -1;
                                        vdRetriedLaunch = false;
                                    } else if (!isEpochCancelled(tickEpoch)) {
                                        boolean lockedNow = isScreenLockedOrOff();
                                        autoVdFromLock = false;
                                        activeMode = "root-screencap";
                                        launchedTargetThisSession = false;
                                        launchedPkg = "";
                                        autoLaunchAttempts = 0;
                                        if (lockedNow) {
                                            DimActivity.finishIfAuto();
                                            clearedStaleOnLock = true;
                                            AutoBridge.get().clearWynArt();
                                        }
                                        pendingAutoLaunch = isValidPkgName(activePkg) && !lockedNow;
                                        if (pendingAutoLaunch) {
                                            if (launchAppOnMainDisplay(activePkg, true, tickEpoch)) {
                                                pendingAutoLaunch = false;
                                            }
                                        }
                                    }
                                }
                                return;
                            }
                        }
                    } else {
                        autoVdFromLock = false;
                        activeMode = "root-screencap";
                        return;
                    }
                    if (bmp == null) return;
                } else if ("root-screencap".equals(activeMode) || "projection".equals(activeMode) || "accessibility".equals(activeMode)) {
                    boolean locked = isScreenLockedOrOff() || (screenOffAtMs > screenOnAtMs && now - screenOffAtMs < 2500L);
                    if (locked) {
                        lastLoopScreenLocked = true;
                        if (lockedSinceMs == 0L) {
                            lockedSinceMs = now;
                        }
                        if ("root-screencap".equals(activeMode)
                                && !lockVdAttempted
                                && rootAvailable
                                && isValidPkgName(activePkg)
                                && (AutoBridge.get().isAaConnected() || AutoBridge.get().isCaptureActive())
                                && now - lockedSinceMs >= 450L
                                && !isEpochCancelled(tickEpoch)) {
                            lockVdAttempted = true;
                            if (setupVirtualDisplayForRoot(activePkg, tickEpoch)) {
                                autoVdFromLock = true;
                                activeMode = "root-vd";
                                vdStartMs = System.currentTimeMillis();
                                vdGotValidFrame = false;
                                lastVdFrameMs = 0L;
                                lastVdNewFrameMs = 0L;
                                lastVdSeq = -1;
                                vdConsecutiveMisses = 0;
                                vdRespawnAttempts = 0;
                                vdRetriedLaunch = false;
                                clearedStaleOnLock = false;
                                if (!hasAlwaysUnlockedVd() && isDisplayPhysicallyOff()) {
                                    wakeAndShowDimActivityAsync("lock_switch_vd");
                                }
                                return;
                            }
                        }
                        if (!clearedStaleOnLock && now - lockedSinceMs >= 2500L) {
                            clearedStaleOnLock = true;
                            AutoBridge.get().clearWynArt();
                            if (AutoBridge.get().isAppInForeground()) {
                                JSObject lockPayload = new JSObject();
                                lockPayload.put("ok", false);
                                lockPayload.put("mode", activeMode);
                                String extra = !lastVdDiag.isEmpty() ? (" (" + lastVdDiag + ")") : "";
                                lockPayload.put("status", "Màn hình ĐT đang khóa — mở khóa (hoặc kiểm tra Root VD" + extra + ") để chụp app tốc độ");
                                dispatchFrame(lockPayload);
                            }
                        }
                        return;
                    }
                    lockedSinceMs = 0L;
                    clearedStaleOnLock = false;
                    lockVdAttempted = false;
                    if (lastLoopScreenLocked) {
                        lastLoopScreenLocked = false;
                        lastBrightLuma = -1;
                        if (activePkg != null && !activePkg.isEmpty() && !isPackageInForegroundAny(activePkg)) {
                            launchedTargetThisSession = false;
                            autoLaunchAttempts = 0;
                            pendingAutoLaunch = true;
                        }
                    }
                    if (pendingAutoLaunch && activePkg != null && !activePkg.isEmpty() && !isEpochCancelled(tickEpoch)) {
                        if (isPackageInForegroundAny(activePkg)) {
                            launchedPkg = activePkg;
                            launchedTargetThisSession = true;
                            pendingAutoLaunch = false;
                            lastLaunchDiag = "";
                        } else if (now - lastLaunchAttemptMs >= 1800L) {
                            boolean useRoot = "root-screencap".equals(activeMode) || ("projection".equals(activeMode) && rootAvailable);
                            boolean ok = launchAppOnMainDisplay(activePkg, useRoot, tickEpoch);
                            if (ok || autoLaunchAttempts >= 5) {
                                pendingAutoLaunch = false;
                            }
                        }
                    }
                    boolean canInspectFg = rootAvailable
                            || "root-screencap".equals(activeMode)
                            || AmusicCaptureAccessibilityService.isReady();
                    if (isValidPkgName(activePkg)) {
                        if (canInspectFg) {
                            if (!isPackageInForegroundAny(activePkg)) {
                                return;
                            }
                        } else if (AutoBridge.get().isAppInForeground()) {
                            return;
                        }
                    }
                    String diagSuffix = (lastLaunchDiag != null && lastLaunchDiag.startsWith("ERR:")) ? (" · " + lastLaunchDiag) : "";
                    if ("root-screencap".equals(activeMode)) {
                        bmp = grabViaRootScreencap(-1);
                        if (isScreenLockedOrOff() || (screenOffAtMs > screenOnAtMs && System.currentTimeMillis() - screenOffAtMs < 2500L)) {
                            if (bmp != null) bmp.recycle();
                            return;
                        }
                        if (bmp != null && !isMostlyBlack(bmp)) {
                            statusMsg = "Đang chụp " + (activePkg.isEmpty() ? "ứng dụng" : activePkg) + " (Root Display 0" + diagSuffix + ")";
                        } else {
                            if (bmp != null) bmp.recycle();
                            return;
                        }
                    } else if ("projection".equals(activeMode)) {
                        bmp = grabFromImageReader();
                        if (bmp != null && !isMostlyBlack(bmp)) {
                            statusMsg = "Đang chụp màn hình (MediaProjection" + diagSuffix + ")";
                        } else {
                            if (bmp != null) bmp.recycle();
                            return;
                        }
                    } else {
                        if (now - lastAccCaptureMs >= Math.max(1000L, intervalMs)) {
                            lastAccCaptureMs = now;
                            bmp = AmusicCaptureAccessibilityService.captureScreenshotBlocking(2000);
                            if (bmp != null && !isMostlyBlack(bmp)) {
                                statusMsg = "Đang chụp tự động (Trợ năng" + diagSuffix + ")";
                            } else {
                                if (bmp != null) bmp.recycle();
                                return;
                            }
                        } else {
                            return;
                        }
                    }

                    // Guard against Display 0 ColorFade/dim animation right before PowerManager flips interactive=false
                    int luma = computeSampledLuma(bmp);
                    if (lastBrightLuma >= 32 && luma < Math.round(lastBrightLuma * 0.74f)) {
                        try {
                            Thread.sleep(320);
                        } catch (InterruptedException ignored) {
                        }
                        if (isScreenLockedOrOff() || (screenOffAtMs > screenOnAtMs && System.currentTimeMillis() - screenOffAtMs < 2800L)) {
                            bmp.recycle();
                            return;
                        }
                    }
                    lastBrightLuma = lastBrightLuma < 0 ? luma : ((lastBrightLuma * 3 + luma) / 4);
                }

                if (bmp != null && "root-vd".equals(activeMode) && isKeyguardShowing()) {
                    int vdFocus = vdFocusState();
                    boolean lockFrame = vdFocus == 2
                            || (!hasAlwaysUnlockedVd() && vdFocus == 0 && looksLikeLockScreen(bmp));
                    if (lockFrame) {
                        bmp.recycle();
                        if (upgradeInProcessVdForLock(tickEpoch)) {
                            return;
                        }
                        // Virtual display is showing the lock screen: never publish it as album art.
                        AutoBridge.get().clearWynArt();
                        if (vdFocus == 2 && vdDisplayId > 0 && isValidPkgName(activePkg)
                                && now - lastKgRelaunchMs > 6000L && !isEpochCancelled(tickEpoch)) {
                            lastKgRelaunchMs = now;
                            lastVdFocusMs = 0L;
                            launchAppOnDisplay(activePkg, vdDisplayId, true, tickEpoch);
                        }
                        return;
                    }
                }
                if (bmp != null) {
                    if (isEpochCancelled(tickEpoch)) {
                        bmp.recycle();
                        return;
                    }
                    storeLatestBitmap(bmp);
                    boolean emitToUi = AutoBridge.get().isAppInForeground();
                    JSObject payload = buildFramePayload(bmp, activeMode, statusMsg, true, emitToUi);
                    bmp.recycle();
                    if (emitToUi && payload != null && !isEpochCancelled(tickEpoch)) {
                        dispatchFrame(payload);
                    }
                }
            } catch (Throwable ignored) {
            }
        }, 400, Math.max(450, intervalMs), TimeUnit.MILLISECONDS);
    }

    public void dispatchExternalPreviewFrame(String mode, String statusMsg, byte[] sqBytes, byte[] bandBytes) {
        if (sqBytes == null || bandBytes == null) return;
        JSObject out = new JSObject();
        out.put("ok", true);
        out.put("mode", mode);
        out.put("status", statusMsg);
        out.put("squareDataUrl", "data:image/jpeg;base64," + Base64.encodeToString(sqBytes, Base64.NO_WRAP));
        out.put("bandDataUrl", "data:image/jpeg;base64," + Base64.encodeToString(bandBytes, Base64.NO_WRAP));
        dispatchFrame(out);
    }

    private void dispatchFrame(JSObject payload) {
        FrameListener fl = this.frameListener;
        if (fl != null) {
            try {
                fl.onCaptureFrame(payload);
            } catch (Exception ignored) {
            }
        }
    }

    private Bitmap extractBitmapFromImage(Image img) {
        if (img == null) return null;
        try {
            Image.Plane[] planes = img.getPlanes();
            if (planes == null || planes.length == 0) return null;

            ByteBuffer buffer = planes[0].getBuffer();
            int pixelStride = planes[0].getPixelStride();
            int rowStride = planes[0].getRowStride();
            int width = img.getWidth();
            int height = img.getHeight();
            int rowPadding = rowStride - pixelStride * width;

            Bitmap temp = Bitmap.createBitmap(width + rowPadding / pixelStride, height, Bitmap.Config.ARGB_8888);
            temp.copyPixelsFromBuffer(buffer);
            if (rowPadding == 0) {
                return temp;
            }
            Bitmap cropped = Bitmap.createBitmap(temp, 0, 0, width, height);
            temp.recycle();
            return cropped;
        } catch (Exception ignored) {
            return null;
        }
    }

    private Bitmap grabFromImageReader() {
        ImageReader reader = imageReader;
        if (reader == null) return null;
        Image img = null;
        try {
            img = reader.acquireLatestImage();
            if (img == null) return null;
            return extractBitmapFromImage(img);
        } catch (Exception ignored) {
            return null;
        } finally {
            if (img != null) {
                try {
                    img.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private Bitmap grabFromVdHelperSocket() {
        VdFrameResult res = grabFromVdHelperSocketWithMeta();
        return res != null ? res.bitmap : null;
    }

    private VdFrameResult grabFromVdHelperSocketWithMeta() {
        int port = vdHelperPort;
        if (port <= 0) return null;
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", port), 650);
            s.setSoTimeout(1800);
            OutputStream os = s.getOutputStream();
            os.write("CAP2\n".getBytes(StandardCharsets.UTF_8));
            os.flush();
            DataInputStream dis = new DataInputStream(s.getInputStream());
            int seq = dis.readInt();
            long ageMs = dis.readLong();
            int len = dis.readInt();
            if (len <= 64 || len > 8 * 1024 * 1024) {
                return null;
            }
            byte[] jpeg = new byte[len];
            dis.readFully(jpeg);
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, opts);
            if (bmp == null) return null;
            return new VdFrameResult(seq, ageMs, bmp);
        } catch (Exception ignored) {
            return null;
        }
    }

    private Bitmap grabViaRootScreencap(int displayId) {
        Process proc = null;
        Future<byte[]> readFuture = null;
        try {
            String scCmd = displayId > 0 ? ("screencap -d " + displayId + " -p") : "screencap -p";
            String cmd = "if command -v timeout >/dev/null 2>&1; then timeout 4 " + scCmd + "; else " + scCmd + "; fi";
            proc = new ProcessBuilder("su", "-c", cmd).start();
            final Process pRef = proc;
            readFuture = ioPool.submit(() -> {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                try (InputStream is = pRef.getInputStream()) {
                    byte[] buf = new byte[32768];
                    int r;
                    while ((r = is.read(buf)) != -1) {
                        bos.write(buf, 0, r);
                    }
                }
                return bos.toByteArray();
            });
            boolean finished = proc.waitFor(4800, TimeUnit.MILLISECONDS);
            if (!finished) {
                proc.destroyForcibly();
                readFuture.cancel(true);
                return null;
            }
            byte[] png = readFuture.get(900, TimeUnit.MILLISECONDS);
            if (png == null || png.length < 128) return null;

            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(png, 0, png.length, opts);

            int sample = 1;
            int maxDim = Math.max(opts.outWidth, opts.outHeight);
            if (maxDim > 4200) {
                sample = 4;
            } else if (maxDim > 2600) {
                sample = 2;
            }
            opts.inJustDecodeBounds = false;
            opts.inSampleSize = sample;
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            return BitmapFactory.decodeByteArray(png, 0, png.length, opts);
        } catch (Exception ignored) {
            return null;
        } finally {
            if (readFuture != null && !readFuture.isDone()) {
                readFuture.cancel(true);
            }
            if (proc != null) {
                try {
                    proc.destroyForcibly();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private void pollVdInfoQuiet() {
        int port = vdHelperPort;
        if (port <= 0) return;
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", port), 450);
            s.setSoTimeout(800);
            OutputStream os = s.getOutputStream();
            os.write("INFO\n".getBytes(StandardCharsets.UTF_8));
            os.flush();
            BufferedReader br = new BufferedReader(new InputStreamReader(s.getInputStream()));
            String line = br.readLine();
            if (line != null && line.startsWith("INFO:")) {
                String[] p = line.split(":");
                if (p.length >= 6) {
                    vdDisplayState = safeParseInt(p[1], vdDisplayState);
                    vdDisplayFlags = safeParseInt(p[2], vdDisplayFlags);
                    vdUid = safeParseInt(p[5], vdUid);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static int computeSampledLuma(Bitmap bmp) {
        if (bmp == null || bmp.isRecycled()) return 0;
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        if (w <= 0 || h <= 0) return 0;
        long sum = 0L;
        int count = 0;
        for (int yi = 1; yi <= 9; yi++) {
            for (int xi = 1; xi <= 9; xi++) {
                int px = bmp.getPixel((w * xi) / 10, (h * yi) / 10);
                int lum = (Color.red(px) * 77 + Color.green(px) * 150 + Color.blue(px) * 29) >> 8;
                sum += lum;
                count++;
            }
        }
        return count > 0 ? (int) (sum / count) : 0;
    }

    private static boolean isMostlyBlack(Bitmap bmp) {
        if (bmp == null || bmp.isRecycled()) return true;
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        if (w <= 0 || h <= 0) return true;
        for (int yi = 1; yi <= 9; yi++) {
            for (int xi = 1; xi <= 9; xi++) {
                int px = bmp.getPixel((w * xi) / 10, (h * yi) / 10);
                if (Color.red(px) > 8 || Color.green(px) > 8 || Color.blue(px) > 8) {
                    return false;
                }
            }
        }
        return true;
    }

    private void clearStoredBitmap() {
        synchronized (frameLock) {
            if (latestRawBitmap != null && !latestRawBitmap.isRecycled()) {
                latestRawBitmap.recycle();
            }
            latestRawBitmap = null;
        }
    }

    private void storeLatestBitmap(Bitmap src) {
        if (src == null || src.isRecycled()) return;
        Bitmap copy = src.copy(Bitmap.Config.ARGB_8888, false);
        if (copy == null) return;
        synchronized (frameLock) {
            if (latestRawBitmap != null && !latestRawBitmap.isRecycled()) {
                latestRawBitmap.recycle();
            }
            latestRawBitmap = copy;
        }
    }

    private JSObject buildFramePayload(Bitmap fullBmp, String mode, String statusMsg, boolean emitRaw, boolean emitToUi) {
        int W = Math.max(2, fullBmp.getWidth());
        int H = Math.max(2, fullBmp.getHeight());

        double sxFrac, syFrac, swFrac, shFrac;
        double bxFrac, byFrac, bwFrac, bhFrac;

        if (capBand) {
            double sideFracW = Math.max(0.15, Math.min(1.0, capRw / 100.0));
            double sqSize = Math.min(sideFracW * W, (double) H);
            double sqLeft = Math.max(0.0, Math.min(W - sqSize, (capRx / 100.0) * W));
            double sqTop = Math.max(0.0, Math.min(H - sqSize, (capRy / 100.0) * H));

            sxFrac = sqLeft / W;
            syFrac = sqTop / H;
            swFrac = sqSize / W;
            shFrac = sqSize / H;

            double bandH = sqSize / 2.0;
            double posFrac = clampDouble(capBandPos / 100.0, 0.0, 1.0);
            bwFrac = sqSize / W;
            bhFrac = bandH / H;
            bxFrac = sxFrac;
            byFrac = (sqTop + (sqSize - bandH) * posFrac) / H;
        } else {
            double sideFracW = Math.max(0.15, Math.min(1.0, capS / 100.0));
            double sqSize = Math.min(sideFracW * W, (double) H);
            double sqLeft = Math.max(0.0, Math.min(W - sqSize, (capX / 100.0) * W));
            double sqTop = Math.max(0.0, Math.min(H - sqSize, (capY / 100.0) * H));

            sxFrac = sqLeft / W;
            syFrac = sqTop / H;
            swFrac = sqSize / W;
            shFrac = sqSize / H;

            bwFrac = sqSize / W;
            bhFrac = (sqSize / 2.0) / H;
            bxFrac = sxFrac;
            byFrac = (sqTop + sqSize / 4.0) / H;
        }

        int sx = Math.max(0, Math.min(W - 1, (int) Math.round(sxFrac * W)));
        int sy = Math.max(0, Math.min(H - 1, (int) Math.round(syFrac * H)));
        int maxSq = Math.max(1, Math.min(W - sx, H - sy));
        int desiredSq = Math.max(1, (int) Math.round(Math.min(swFrac * W, shFrac * H)));
        int squareSide = Math.min(desiredSq, maxSq);

        Bitmap squareCrop = Bitmap.createBitmap(fullBmp, sx, sy, squareSide, squareSide);
        // Keep the capture sharp: never upscale beyond the source crop, cap at 960px.
        final int outSq = Math.max(640, Math.min(960, squareSide));
        Bitmap squareScaled = Bitmap.createScaledBitmap(squareCrop, outSq, outSq, true);
        if (squareCrop != fullBmp && squareCrop != squareScaled && !squareCrop.isRecycled()) {
            squareCrop.recycle();
        }

        int bx = Math.max(0, Math.min(W - 1, (int) Math.round(bxFrac * W)));
        int by = Math.max(0, Math.min(H - 1, (int) Math.round(byFrac * H)));
        int bw = Math.max(1, Math.min(W - bx, (int) Math.round(bwFrac * W)));
        int bh = Math.max(1, Math.min(H - by, (int) Math.round(bhFrac * H)));

        Bitmap bandCrop = Bitmap.createBitmap(fullBmp, bx, by, bw, bh);
        Bitmap bandScaled = Bitmap.createScaledBitmap(bandCrop, outSq, outSq / 2, true);
        if (bandCrop != fullBmp && bandCrop != bandScaled && !bandCrop.isRecycled()) {
            bandCrop.recycle();
        }

        HudOverlayRenderer.drawOverlayOnBitmap(appContext, squareScaled);
        HudOverlayRenderer.drawOverlayOnBitmap(appContext, bandScaled);

        byte[] sqBytes = bitmapToJpegBytes(squareScaled, 95);
        byte[] bandBytes = bitmapToJpegBytes(bandScaled, 93);
        AutoBridge.get().setWynArtJpeg(sqBytes, bandBytes);

        if (squareScaled != fullBmp && !squareScaled.isRecycled()) squareScaled.recycle();
        if (bandScaled != fullBmp && !bandScaled.isRecycled()) bandScaled.recycle();

        if (!emitToUi) {
            return null;
        }

        JSObject out = new JSObject();
        out.put("ok", capturing);
        out.put("mode", mode);
        out.put("status", statusMsg);
        out.put("width", W);
        out.put("height", H);
        out.put("squareWidthPx", squareSide);
        out.put("bandWidthPx", bw);
        out.put("bandHeightPx", bh);
        out.put("squareDataUrl", "data:image/jpeg;base64," + Base64.encodeToString(sqBytes, Base64.NO_WRAP));
        out.put("bandDataUrl", "data:image/jpeg;base64," + Base64.encodeToString(bandBytes, Base64.NO_WRAP));

        if (emitRaw && includeRaw) {
            long now = System.currentTimeMillis();
            if (now - lastRawPayloadMs > 2500L) {
                lastRawPayloadMs = now;
                int rawW = 320;
                int rawH = Math.max(160, (int) Math.round((double) H / W * rawW));
                Bitmap previewScaled = Bitmap.createScaledBitmap(fullBmp, rawW, rawH, true);
                out.put("rawDataUrl", bitmapToJpegDataUrl(previewScaled, 55));
                if (previewScaled != fullBmp && !previewScaled.isRecycled()) previewScaled.recycle();
            }
        }
        return out;
    }

    private static double clampDouble(double v, double min, double max) {
        return Math.max(min, Math.min(max, v));
    }

    private static byte[] bitmapToJpegBytes(Bitmap bmp, int quality) {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        bmp.compress(Bitmap.CompressFormat.JPEG, quality, bos);
        return bos.toByteArray();
    }

    private static String bitmapToJpegDataUrl(Bitmap bmp, int quality) {
        String b64 = Base64.encodeToString(bitmapToJpegBytes(bmp, quality), Base64.NO_WRAP);
        return "data:image/jpeg;base64," + b64;
    }

    private void stopInternal(boolean stopService) {
        stopInternal(stopService, true);
    }

    private void stopInternal(boolean stopService, boolean incrementEpoch) {
        if (incrementEpoch) {
            captureEpoch.incrementAndGet();
        }
        capturing = false;
        activeMode = "stopped";
        vdDisplayId = -1;
        launchedPkg = "";
        launchedTargetThisSession = false;
        pendingAutoLaunch = false;
        autoLaunchAttempts = 0;
        lastLaunchAttemptMs = 0L;
        lastLaunchDiag = "";
        lastVdDiag = "";
        lastBrightLuma = -1;
        vdDisplayFlags = 0;
        vdDisplayState = 0;
        vdUid = -1;
        lockedSinceMs = 0L;
        clearedStaleOnLock = false;
        vdRetriedLaunch = false;
        lastDimWakeMs = 0L;
        lastVdScreencapFallbackMs = 0L;
        lastKeyguardLockedLoop = false;
        vdPrivUpgradeAttempted = false;
        releaseWakeLock();
        if (stopService) {
            runningSessionPkg = "";
            clearStoredBitmap();
            DimActivity.finishIfRunning();
            AutoBridge.get().setCaptureActive(false);
            AutoBridge.get().clearWynArt();
        }
        if (loopTask != null) {
            loopTask.cancel(false);
            loopTask = null;
        }
        releaseVirtualDisplayOnly();
        if (mediaProjection != null) {
            try {
                mediaProjection.stop();
            } catch (Exception ignored) {
            }
            mediaProjection = null;
        }
        if (stopService) {
            try {
                appContext.stopService(new Intent(appContext, ScreenCaptureService.class));
            } catch (Exception ignored) {
            }
            if (readerThread != null) {
                readerThread.quitSafely();
                readerThread = null;
                readerHandler = null;
            }
        }
    }

    public static RootRes runRootCmd(String cmd, long timeoutMs) {
        Process proc = null;
        try {
            proc = new ProcessBuilder("su", "-c", cmd).start();
            StringBuilder out = new StringBuilder();
            StringBuilder err = new StringBuilder();
            try (BufferedReader r1 = new BufferedReader(new InputStreamReader(proc.getInputStream()));
                 BufferedReader r2 = new BufferedReader(new InputStreamReader(proc.getErrorStream()))) {
                long deadline = System.currentTimeMillis() + timeoutMs;
                while (System.currentTimeMillis() < deadline) {
                    while (r1.ready()) out.append(r1.readLine()).append('\n');
                    while (r2.ready()) err.append(r2.readLine()).append('\n');
                    try {
                        int code = proc.exitValue();
                        while (r1.ready()) out.append(r1.readLine()).append('\n');
                        while (r2.ready()) err.append(r2.readLine()).append('\n');
                        return new RootRes(code == 0, out.toString().trim(), err.toString().trim());
                    } catch (IllegalThreadStateException notDone) {
                        Thread.sleep(40);
                    }
                }
            }
            proc.destroyForcibly();
            return new RootRes(false, out.toString().trim(), "Timeout");
        } catch (Exception e) {
            return new RootRes(false, "", e.getMessage() != null ? e.getMessage() : "No root");
        } finally {
            if (proc != null) {
                try {
                    proc.destroy();
                } catch (Exception ignored) {
                }
            }
        }
    }
}
