package com.hud.amusic;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcelable;
import android.util.Base64;

import com.wazemod.api.IWazeModData;
import com.wazemod.api.IWazeModListener;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Connects to Morphee-patched Waze Mod (com.waze) and Wyn Mod (com.wynauto.wyn)
 * via their shared {@link IWazeModData} Binder protocol to read live speed,
 * speed limit, overspeed state, upcoming alerts, and sign icons.
 */
public final class TrafficShareManager {

    public static final String PKG_WAZE = "com.waze";
    public static final String ACT_WAZE_BIND = "com.wazemod.api.action.BIND";
    public static final String ACT_WAZE_REQUEST = "com.wazemod.api.action.REQUEST_ACCESS";

    public static final String PKG_WYN = "com.wynauto.wyn";
    public static final String ACT_WYN_BIND = "com.wynauto.wyn.sharealerts.BIND";
    public static final String ACT_WYN_REQUEST = "com.wynauto.wyn.sharealerts.REQUEST_ACCESS";

    public static final class TrafficSnapshot {
        public String source = ""; // waze | wyn
        public String sourceLabel = "";
        public int speedKmh = -1;
        public int speedLimitKmh = 0;
        public int speedMinKmh = 0;
        public boolean overspeed = false;
        public String currentStreet = "";
        public int alertType = 0;
        public String alertLabel = "";
        public int alertDistanceM = -1;
        public int alertValue = 0;
        public String alertIconBase64 = "";
        public long updatedAtMs = 0L;
        public boolean connected = false;
        public boolean accessNeeded = false;
        public String status = "Tắt";
    }

    public interface TelemetryListener {
        void onTrafficUpdated(TrafficSnapshot snapshot);
    }

    private static volatile TrafficShareManager instance;

    public static TrafficShareManager get(Context ctx) {
        if (instance == null) {
            synchronized (TrafficShareManager.class) {
                if (instance == null) {
                    instance = new TrafficShareManager(ctx.getApplicationContext());
                }
            }
        }
        return instance;
    }

    private final Context appContext;
    private final CopyOnWriteArrayList<TelemetryListener> listeners = new CopyOnWriteArrayList<>();
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor();
    private ScheduledFuture<?> pollFuture;

    private volatile String preferredSource = "off"; // off | auto | waze | wyn
    private final Object lock = new Object();
    private final TrafficSnapshot current = new TrafficSnapshot();
    private Bitmap cachedAlertBitmap = null;
    private String cachedAlertB64 = "";
    private final Set<String> autoLaunchedPkgs = Collections.synchronizedSet(new HashSet<>());
    private volatile String lastAutoSourceKey = "";

    private final SourceEndpoint wazeEp = new SourceEndpoint("waze", "Waze Mod", PKG_WAZE, ACT_WAZE_BIND);
    private final SourceEndpoint wynEp = new SourceEndpoint("wyn", "Wyn Mod", PKG_WYN, ACT_WYN_BIND);

    private TrafficShareManager(Context appContext) {
        this.appContext = appContext;
    }

    public void addListener(TelemetryListener l) {
        if (l != null) listeners.addIfAbsent(l);
    }

    public void removeListener(TelemetryListener l) {
        if (l != null) listeners.remove(l);
    }

    public String getPreferredSource() {
        return preferredSource;
    }

    public synchronized void setSourceMode(String mode) {
        String norm = mode == null ? "off" : mode.trim().toLowerCase(java.util.Locale.ROOT);
        if (!norm.equals("auto") && !norm.equals("waze") && !norm.equals("wyn")) {
            norm = "off";
        }
        if (norm.equals(this.preferredSource)) {
            if (!"off".equals(norm)) ensurePolling();
            return;
        }
        this.preferredSource = norm;
        if ("off".equals(norm)) {
            unbindAll();
            synchronized (lock) {
                current.connected = false;
                current.accessNeeded = false;
                current.source = "";
                current.sourceLabel = "";
                current.speedKmh = -1;
                current.speedLimitKmh = 0;
                current.alertType = 0;
                current.alertDistanceM = -1;
                current.alertLabel = "";
                current.alertIconBase64 = "";
                current.updatedAtMs = 0L;
                current.status = "Đang tắt";
            }
            notifyListeners();
        } else {
            ensureBindingsForMode(norm);
            ensurePolling();
        }
    }

    public boolean isProviderInstalled(String sourceKey) {
        String pkg = "wyn".equals(sourceKey) ? PKG_WYN : PKG_WAZE;
        String act = "wyn".equals(sourceKey) ? ACT_WYN_BIND : ACT_WAZE_BIND;
        try {
            PackageManager pm = appContext.getPackageManager();
            Intent i = new Intent(act).setPackage(pkg);
            List<ResolveInfo> ris = pm.queryIntentServices(i, 0);
            return ris != null && !ris.isEmpty();
        } catch (Throwable ignored) {
            return false;
        }
    }

    public Intent buildRequestAccessIntent(String sourceKey) {
        boolean isWyn = "wyn".equals(sourceKey);
        String pkg = isWyn ? PKG_WYN : PKG_WAZE;
        String act = isWyn ? ACT_WYN_REQUEST : ACT_WAZE_REQUEST;
        return new Intent(act).setPackage(pkg);
    }

    public void refreshAfterGrant() {
        executor.execute(() -> {
            String mode = preferredSource;
            if ("off".equals(mode)) return;
            wazeEp.resetAfterGrant();
            wynEp.resetAfterGrant();
            ensureBindingsForMode(mode);
            pollActiveSnapshots(mode);
        });
    }

    public TrafficSnapshot getSnapshotCopy() {
        synchronized (lock) {
            TrafficSnapshot copy = new TrafficSnapshot();
            copy.source = current.source;
            copy.sourceLabel = current.sourceLabel;
            copy.speedKmh = current.speedKmh;
            copy.speedLimitKmh = current.speedLimitKmh;
            copy.speedMinKmh = current.speedMinKmh;
            copy.overspeed = current.overspeed;
            copy.currentStreet = current.currentStreet;
            copy.alertType = current.alertType;
            copy.alertLabel = current.alertLabel;
            copy.alertDistanceM = current.alertDistanceM;
            copy.alertValue = current.alertValue;
            copy.alertIconBase64 = current.alertIconBase64;
            copy.updatedAtMs = current.updatedAtMs;
            copy.connected = current.connected;
            copy.accessNeeded = current.accessNeeded;
            copy.status = current.status;
            return copy;
        }
    }

    public Bitmap getAlertIconBitmapCopy() {
        synchronized (lock) {
            if (current.alertIconBase64 == null || current.alertIconBase64.isEmpty()) {
                return null;
            }
            if (!current.alertIconBase64.equals(cachedAlertB64)) {
                cachedAlertB64 = current.alertIconBase64;
                if (cachedAlertBitmap != null && !cachedAlertBitmap.isRecycled()) {
                    cachedAlertBitmap.recycle();
                }
                cachedAlertBitmap = null;
                try {
                    byte[] raw = Base64.decode(cachedAlertB64, Base64.DEFAULT);
                    cachedAlertBitmap = BitmapFactory.decodeByteArray(raw, 0, raw.length);
                } catch (Throwable ignored) {
                }
            }
            return cachedAlertBitmap != null && !cachedAlertBitmap.isRecycled() ? cachedAlertBitmap : null;
        }
    }

    public boolean hasLaunchedOrActiveProvider() {
        return !autoLaunchedPkgs.isEmpty()
                || wazeEp.bound
                || wynEp.bound
                || (!"off".equals(preferredSource) && !preferredSource.isEmpty());
    }

    public void ensureAppsLaunchedForAuto(String mode) {
        final String norm = mode == null ? "off" : mode.trim().toLowerCase(java.util.Locale.ROOT);
        if ("off".equals(norm)) return;
        executor.execute(() -> {
            List<String> targets = resolveAutoLaunchPackages(norm);
            boolean launchedAny = false;
            for (String pkg : targets) {
                SourceEndpoint ep = PKG_WYN.equals(pkg) ? wynEp : wazeEp;
                boolean alreadyLive = ep.service != null && !ep.accessDenied && isTrafficProcessRunning(pkg);
                autoLaunchedPkgs.add(pkg);
                if (!alreadyLive) {
                    if (launchTrafficAppQuiet(pkg)) {
                        launchedAny = true;
                    }
                }
            }
            ensureBindingsForMode(norm);
            pollActiveSnapshots(norm);
            if (launchedAny) {
                executor.schedule(() -> {
                    if (!"off".equals(preferredSource)) {
                        ensureBindingsForMode(preferredSource);
                        pollActiveSnapshots(preferredSource);
                    }
                }, 900L, TimeUnit.MILLISECONDS);
                executor.schedule(() -> {
                    if (!"off".equals(preferredSource)) {
                        ensureBindingsForMode(preferredSource);
                        pollActiveSnapshots(preferredSource);
                    }
                }, 2300L, TimeUnit.MILLISECONDS);
            }
        });
    }

    public void stopAndKillLaunchedApps(String configuredMode) {
        final String norm = configuredMode == null ? "off" : configuredMode.trim().toLowerCase(java.util.Locale.ROOT);
        executor.execute(() -> {
            Set<String> targets = new HashSet<>(autoLaunchedPkgs);
            autoLaunchedPkgs.clear();
            if ("waze".equals(norm)) {
                targets.add(PKG_WAZE);
            } else if ("wyn".equals(norm)) {
                targets.add(PKG_WYN);
            } else if ("auto".equals(norm)) {
                if ("waze".equals(current.source) || wazeEp.bound) targets.add(PKG_WAZE);
                if ("wyn".equals(current.source) || wynEp.bound) targets.add(PKG_WYN);
            }
            setSourceMode("off");
            if (targets.isEmpty()) return;

            StringBuilder killCmd = new StringBuilder();
            for (String p : targets) {
                if (p != null && !p.isEmpty()) {
                    killCmd.append("am force-stop ").append(p)
                            .append("; cmd deviceidle whitelist -").append(p).append(" 2>/dev/null; ");
                }
            }
            HudCaptureManager.runRootCmd(killCmd.toString(), 3000);
            try {
                Thread.sleep(650L);
            } catch (InterruptedException ignored) {
            }
            if (!AutoBridge.get().isAaConnected()) {
                for (String p : targets) {
                    if (p != null && !p.isEmpty() && isTrafficProcessRunning(p)) {
                        HudCaptureManager.runRootCmd("am force-stop " + p, 2500);
                    }
                }
            }
        });
    }

    private List<String> resolveAutoLaunchPackages(String mode) {
        List<String> out = new ArrayList<>();
        if ("waze".equals(mode)) {
            if (isLaunchablePkg(PKG_WAZE)) out.add(PKG_WAZE);
            return out;
        }
        if ("wyn".equals(mode)) {
            if (isLaunchablePkg(PKG_WYN)) out.add(PKG_WYN);
            return out;
        }
        // Auto mode: prefer currently connected / previously active / granted provider
        boolean wazeInst = isLaunchablePkg(PKG_WAZE);
        boolean wynInst = isLaunchablePkg(PKG_WYN);
        if (wynEp.service != null && !wynEp.accessDenied && wynInst) {
            out.add(PKG_WYN);
        } else if (wazeEp.service != null && !wazeEp.accessDenied && wazeInst) {
            out.add(PKG_WAZE);
        } else if ("wyn".equals(lastAutoSourceKey) && wynInst && !wynEp.accessDenied) {
            out.add(PKG_WYN);
        } else if ("waze".equals(lastAutoSourceKey) && wazeInst && !wazeEp.accessDenied) {
            out.add(PKG_WAZE);
        } else if (wazeInst && !wazeEp.accessDenied) {
            out.add(PKG_WAZE);
        } else if (wynInst && !wynEp.accessDenied) {
            out.add(PKG_WYN);
        } else if (wazeInst) {
            out.add(PKG_WAZE);
        } else if (wynInst) {
            out.add(PKG_WYN);
        }
        return out;
    }

    private boolean isLaunchablePkg(String pkg) {
        try {
            return appContext.getPackageManager().getLaunchIntentForPackage(pkg) != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private String resolveLauncherComp(String pkg) {
        try {
            Intent i = appContext.getPackageManager().getLaunchIntentForPackage(pkg);
            if (i != null && i.getComponent() != null) {
                return i.getComponent().flattenToShortString();
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    private static boolean isTrafficProcessRunning(String pkg) {
        HudCaptureManager.RootRes res = HudCaptureManager.runRootCmd("pidof " + pkg, 1500);
        return res.ok && res.out != null && !res.out.trim().isEmpty();
    }

    private boolean launchTrafficAppQuiet(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        String whitelistCmd = "cmd deviceidle whitelist +" + pkg
                + "; appops set " + pkg + " RUN_IN_BACKGROUND allow 2>/dev/null"
                + "; appops set " + pkg + " RUN_ANY_IN_BACKGROUND allow 2>/dev/null";
        HudCaptureManager.runRootCmd(whitelistCmd, 2500);

        String comp = resolveLauncherComp(pkg);
        if (!comp.isEmpty()) {
            String[] cmds = new String[]{
                    "am start --user 0 -W -f 0x10200000 -n " + comp,
                    "am start -W -f 0x10200000 -n " + comp,
                    "cmd activity start-activity --user 0 -f 0x10200000 -n " + comp
            };
            for (String cmd : cmds) {
                HudCaptureManager.RootRes res = HudCaptureManager.runRootCmd(cmd, 4500);
                if (res.ok && !res.out.contains("Error") && !res.err.contains("Exception")) {
                    return true;
                }
            }
        }
        HudCaptureManager.RootRes mk = HudCaptureManager.runRootCmd(
                "monkey -p " + pkg + " -c android.intent.category.LAUNCHER 1", 4000);
        if (mk.ok) return true;

        try {
            Intent launch = appContext.getPackageManager().getLaunchIntentForPackage(pkg);
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                appContext.startActivity(launch);
                return true;
            }
        } catch (Throwable ignored) {
        }
        return AmusicCaptureAccessibilityService.launchPackage(pkg);
    }

    public void shutdown() {
        setSourceMode("off");
        if (pollFuture != null) {
            pollFuture.cancel(false);
            pollFuture = null;
        }
    }

    private void ensurePolling() {
        if (pollFuture != null && !pollFuture.isCancelled()) return;
        pollFuture = executor.scheduleWithFixedDelay(this::tick, 400, 1200, TimeUnit.MILLISECONDS);
    }

    private void tick() {
        try {
            String mode = preferredSource;
            if ("off".equals(mode)) return;
            ensureBindingsForMode(mode);
            pollActiveSnapshots(mode);
        } catch (Throwable ignored) {
        }
    }

    private void ensureBindingsForMode(String mode) {
        if ("waze".equals(mode)) {
            wynEp.unbind();
            wazeEp.ensureBound();
        } else if ("wyn".equals(mode)) {
            wazeEp.unbind();
            wynEp.ensureBound();
        } else {
            wazeEp.ensureBound();
            wynEp.ensureBound();
        }
    }

    private void unbindAll() {
        wazeEp.unbind();
        wynEp.unbind();
    }

    private void pollActiveSnapshots(String mode) {
        SourceEndpoint primary = "wyn".equals(mode) ? wynEp : wazeEp;
        SourceEndpoint secondary = "auto".equals(mode) ? wynEp : null;

        boolean updated = primary.pollSnapshot();
        if (!updated && secondary != null) {
            secondary.pollSnapshot();
        }

        // Update aggregated connection / permission diagnostics if no recent live frame arrived
        long now = System.currentTimeMillis();
        synchronized (lock) {
            boolean stale = current.updatedAtMs > 0L && now - current.updatedAtMs > 12000L;
            if (stale || current.updatedAtMs == 0L) {
                SourceEndpoint chosen = pickDiagnosticEndpoint(mode);
                if (chosen != null) {
                    current.source = chosen.key;
                    current.sourceLabel = chosen.label;
                    current.connected = chosen.service != null && !chosen.accessDenied;
                    current.accessNeeded = chosen.accessDenied;
                    if (!chosen.installed) {
                        current.status = "Chưa cài " + chosen.label + " (hoặc bản chưa mod)";
                    } else if (chosen.accessDenied) {
                        current.status = "Chưa cấp quyền đọc dữ liệu trong " + chosen.label;
                    } else if (chosen.service != null) {
                        current.status = "Đã kết nối " + chosen.label + " · chờ dữ liệu chạy xe";
                    } else {
                        current.status = "Đang chờ " + chosen.label + " chạy ngầm/mở";
                    }
                }
            }
        }
    }

    private SourceEndpoint pickDiagnosticEndpoint(String mode) {
        if ("waze".equals(mode)) return wazeEp;
        if ("wyn".equals(mode)) return wynEp;
        if (wazeEp.service != null && !wazeEp.accessDenied) return wazeEp;
        if (wynEp.service != null && !wynEp.accessDenied) return wynEp;
        if (wazeEp.installed) return wazeEp;
        if (wynEp.installed) return wynEp;
        return wazeEp;
    }

    private void onSnapshotBundle(SourceEndpoint ep, Bundle b) {
        if (b == null) return;
        String mode = preferredSource;
        if ("off".equals(mode)) return;
        if ("waze".equals(mode) && !"waze".equals(ep.key)) return;
        if ("wyn".equals(mode) && !"wyn".equals(ep.key)) return;

        b.setClassLoader(Bundle.class.getClassLoader());
        int speed = b.getInt("speed", -1);
        int limit = b.getInt("speed_limit", 0);
        int minSpeed = b.getInt("speed_min", 0);
        boolean overspeed = b.getBoolean("overspeed", false);
        String street = b.getString("current_street", "");
        if (!overspeed && limit > 0 && speed > limit) {
            overspeed = true;
        }

        int alertType = 0;
        int alertDist = -1;
        int alertVal = 0;
        String iconB64 = "";
        Parcelable[] alerts = b.getParcelableArray("alerts");
        if (alerts != null && alerts.length > 0) {
            // Pick closest upcoming alert
            Bundle best = null;
            int bestDist = Integer.MAX_VALUE;
            for (Parcelable p : alerts) {
                if (!(p instanceof Bundle)) continue;
                Bundle ab = (Bundle) p;
                ab.setClassLoader(Bundle.class.getClassLoader());
                int d = ab.getInt("distance_m", Integer.MAX_VALUE);
                if (best == null || d < bestDist) {
                    best = ab;
                    bestDist = d;
                }
            }
            if (best != null) {
                alertType = best.getInt("type", 0);
                alertDist = best.getInt("distance_m", -1);
                alertVal = best.getInt("value", 0);
                iconB64 = best.getString("icon_base64", "");
            }
        }

        long now = System.currentTimeMillis();
        synchronized (lock) {
            // In auto mode, avoid flipping back from an actively moving source to an idle one
            if ("auto".equals(mode) && current.updatedAtMs > 0L && (now - current.updatedAtMs) < 3500L
                    && !ep.key.equals(current.source)
                    && current.speedKmh > 0 && speed <= 0 && limit == 0) {
                return;
            }
            current.source = ep.key;
            lastAutoSourceKey = ep.key;
            current.sourceLabel = ep.label;
            current.speedKmh = speed;
            current.speedLimitKmh = limit;
            current.speedMinKmh = minSpeed;
            current.overspeed = overspeed;
            current.currentStreet = street != null ? street : "";
            current.alertType = alertType;
            current.alertDistanceM = alertDist;
            current.alertValue = alertVal;
            current.alertIconBase64 = iconB64 != null ? iconB64 : "";
            current.alertLabel = formatAlertLabel(ep.key, alertType, alertVal);
            current.updatedAtMs = now;
            current.connected = true;
            current.accessNeeded = false;
            String limStr = limit > 0 ? (" · Giới hạn " + limit) : "";
            String spdStr = speed >= 0 ? (speed + " km/h") : "Chờ tốc độ";
            current.status = ep.label + ": " + spdStr + limStr;
        }
        notifyListeners();
    }

    private void onEndpointAccessNeeded(SourceEndpoint ep) {
        ep.accessDenied = true;
        ep.listenerRegistered = false;
        synchronized (lock) {
            if (ep.key.equals(current.source) || current.source.isEmpty()) {
                current.accessNeeded = true;
                current.connected = false;
                current.status = "Chưa cấp quyền đọc dữ liệu trong " + ep.label;
            }
        }
        notifyListeners();
    }

    private void onEndpointRevoked(SourceEndpoint ep) {
        ep.accessDenied = true;
        ep.listenerRegistered = false;
        synchronized (lock) {
            if (ep.key.equals(current.source) || current.source.isEmpty()) {
                current.accessNeeded = true;
                current.connected = false;
                current.status = "Đã bị thu hồi quyền đọc từ " + ep.label;
            }
        }
        notifyListeners();
    }

    private void notifyListeners() {
        TrafficSnapshot snap = getSnapshotCopy();
        for (TelemetryListener l : listeners) {
            try {
                l.onTrafficUpdated(snap);
            } catch (Throwable ignored) {
            }
        }
    }

    private static String formatAlertLabel(String sourceKey, int type, int val) {
        if (type <= 0) return "";
        if ("wyn".equals(sourceKey)) {
            switch (type) {
                case 2:
                    return "Camera phạt nguội";
                case 40:
                    return "Camera giao thông";
                case 9:
                    return "Cấm vượt";
                case 10:
                    return "Hết cấm vượt";
                case 11:
                    return "Đường sắt";
                case 22:
                    return "Hết hạn chế";
                case 23:
                    return "Khu đông dân cư";
                case 24:
                    return "Hết khu dân cư";
                case 26:
                case 72:
                case 73:
                    return "Biển cấm ô tô";
                case 28:
                    return "Cấm rẽ trái";
                case 29:
                    return "Cấm rẽ phải";
                case 1001:
                    return "Cấm dừng đỗ";
                case 1002:
                    return "Cấm đỗ xe";
                default:
                    return val > 0 ? ("Cảnh báo " + val) : "Biển báo phía trước";
            }
        }
        // Waze Mod / generic alert fallback
        switch (type) {
            case 1:
                return "Cảnh sát";
            case 2:
                return "Camera tốc độ";
            case 3:
            case 75:
                return type == 3 ? "Camera đèn đỏ" : "Đèn giao thông";
            case 4:
                return "Nguy hiểm";
            case 5:
                return "Tai nạn";
            case 6:
                return "Ùn tắc";
            case 7:
                return "Đường đóng";
            case 8:
                return val > 0 ? ("Giới hạn " + val) : "Giới hạn tốc độ";
            case 9:
                return "Cấm vượt";
            case 10:
                return "Hết cấm vượt";
            case 11:
                return "Đường sắt";
            case 12:
                return "Trạm thu phí";
            case 13:
                return "Xe dừng khẩn cấp";
            case 14:
                return "Công trình";
            case 15:
                return "Ổ gà";
            case 16:
                return "Thời tiết xấu";
            case 17:
                return "Chắn làn";
            case 18:
                return "Ngã tư";
            case 19:
                return "Lối ra";
            case 20:
                return "Trạm dừng nghỉ";
            case 22:
                return val > 0 ? ("Hết hạn chế " + val) : "Hết hạn chế";
            case 23:
                return "Khu dân cư";
            case 24:
                return "Hết khu dân cư";
            case 25:
                return "Hết mọi lệnh cấm";
            case 26:
            case 72:
            case 73:
                return "Biển cấm ô tô";
            case 27:
            case 74:
                return "Cấm mô tô / xe máy";
            case 28:
                return "Cấm rẽ trái";
            case 29:
                return "Cấm rẽ phải";
            case 30:
            case 31:
                return "Cấm quay đầu";
            case 32:
            case 33:
                return "Cấm rẽ trái / quay đầu";
            case 34:
            case 35:
                return "Cấm rẽ phải / quay đầu";
            case 36:
                return "Biển dừng (STOP)";
            case 37:
            case 38:
                return "Cảnh báo giao thông";
            case 40:
                return "Camera điện thoại";
            case 41:
                return "Camera giả";
            case 42:
                return "Camera dây an toàn";
            case 43:
                return "Camera khoảng cách";
            case 44:
                return "Camera làn buýt";
            case 45:
                return "Camera tiếng ồn";
            case 46:
                return "Camera biển Stop";
            case 47:
                return "Động vật";
            case 48:
            case 49:
                return "Vật cản trên đường";
            case 50:
                return "Đường ngập";
            case 51:
                return "Sương mù";
            case 52:
            case 53:
            case 54:
                return "Thời tiết nguy hiểm";
            case 55:
                return "Đường trơn trượt";
            case 56:
                return "Gờ giảm tốc";
            case 57:
                return "Khu vực trường học";
            case 58:
                return "Nhập làn";
            case 59:
                return "Đường cong nguy hiểm";
            case 60:
                return "Ngã ba / Rẽ nhánh";
            case 61:
                return "Đèn tín hiệu hỏng";
            case 62:
                return "Người đi xe đạp";
            case 63:
                return "Xe ưu tiên";
            case 64:
                return "Cảnh báo an toàn";
            case 65:
            case 66:
            case 67:
            case 68:
            case 69:
            case 70:
            case 71:
                return "Biển báo cấm / chỉ dẫn";
            case 76:
            case 77:
            case 78:
                return "Thu hẹp làn";
            case 79:
                return "Cầu hẹp";
            case 80:
            case 81:
                return "Lối đi bộ qua đường";
            default:
                return val > 0 ? ("Giới hạn/Biển " + val) : ("Cảnh báo #" + type);
        }
    }

    private final class SourceEndpoint {
        final String key;
        final String label;
        final String pkg;
        final String bindAction;

        volatile boolean installed = false;
        volatile boolean bound = false;
        volatile boolean accessDenied = false;
        volatile boolean listenerRegistered = false;
        volatile IWazeModData service = null;
        long lastBindAttemptMs = 0L;

        final IWazeModListener callback = new IWazeModListener.Stub() {
            @Override
            public void onUpdate(Bundle snapshot) {
                accessDenied = false;
                executor.execute(() -> onSnapshotBundle(SourceEndpoint.this, snapshot));
            }

            @Override
            public void onRevoked() {
                executor.execute(() -> onEndpointRevoked(SourceEndpoint.this));
            }
        };

        final ServiceConnection conn = new ServiceConnection() {
            @Override
            public void onServiceConnected(ComponentName name, IBinder binder) {
                executor.execute(() -> {
                    IWazeModData api = IWazeModData.Stub.asInterface(binder);
                    service = api;
                    listenerRegistered = false;
                    if (api == null) return;
                    try {
                        api.registerListener(callback);
                        listenerRegistered = true;
                        accessDenied = false;
                        Bundle snap = api.getSnapshot();
                        if (snap != null) {
                            onSnapshotBundle(SourceEndpoint.this, snap);
                        }
                    } catch (SecurityException se) {
                        onEndpointAccessNeeded(SourceEndpoint.this);
                    } catch (Throwable ignored) {
                    }
                });
            }

            @Override
            public void onServiceDisconnected(ComponentName name) {
                executor.execute(() -> {
                    service = null;
                    bound = false;
                    listenerRegistered = false;
                });
            }
        };

        SourceEndpoint(String key, String label, String pkg, String bindAction) {
            this.key = key;
            this.label = label;
            this.pkg = pkg;
            this.bindAction = bindAction;
        }

        void resetAfterGrant() {
            accessDenied = false;
            lastBindAttemptMs = 0L;
        }

        void ensureBound() {
            installed = isProviderInstalled(key);
            if (!installed) {
                service = null;
                bound = false;
                listenerRegistered = false;
                return;
            }
            if (bound && service != null) return;
            long now = System.currentTimeMillis();
            if (now - lastBindAttemptMs < 3000L) return;
            lastBindAttemptMs = now;
            try {
                Intent intent = new Intent(bindAction).setPackage(pkg);
                bound = appContext.bindService(intent, conn, Context.BIND_AUTO_CREATE);
            } catch (Throwable ignored) {
                bound = false;
            }
        }

        boolean pollSnapshot() {
            IWazeModData api = service;
            if (api == null) return false;
            try {
                if (!listenerRegistered) {
                    api.registerListener(callback);
                    listenerRegistered = true;
                }
                Bundle snap = api.getSnapshot();
                accessDenied = false;
                if (snap != null) {
                    onSnapshotBundle(this, snap);
                    return true;
                }
            } catch (SecurityException se) {
                onEndpointAccessNeeded(this);
            } catch (Throwable ignored) {
            }
            return false;
        }

        void unbind() {
            IWazeModData api = service;
            if (api != null && listenerRegistered) {
                try {
                    api.unregisterListener(callback);
                } catch (Throwable ignored) {
                }
            }
            service = null;
            listenerRegistered = false;
            if (bound) {
                try {
                    appContext.unbindService(conn);
                } catch (Throwable ignored) {
                }
                bound = false;
            }
            accessDenied = false;
        }
    }
}
