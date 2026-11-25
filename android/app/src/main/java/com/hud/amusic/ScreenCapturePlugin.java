package com.hud.amusic;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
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
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.PowerManager;
import android.provider.Settings;
import android.util.Base64;
import android.view.Display;

import androidx.activity.result.ActivityResult;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.ActivityCallback;
import com.getcapacitor.annotation.CapacitorPlugin;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

@CapacitorPlugin(name = "ScreenCapture")
public class ScreenCapturePlugin extends Plugin {

    private final ExecutorService workerPool = Executors.newCachedThreadPool();
    private final ExecutorService captureExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService configExecutor = Executors.newSingleThreadExecutor();
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
    private final AtomicInteger configSeq = new AtomicInteger(0);
    private ScheduledFuture<?> loopTask;

    private HandlerThread readerThread;
    private Handler readerHandler;
    private ImageReader imageReader;
    private VirtualDisplay virtualDisplay;
    private MediaProjection mediaProjection;
    private PowerManager.WakeLock wakeLock;

    private volatile boolean capturing = false;
    private volatile String activeMode = "stopped"; // root-vd | root-screencap | accessibility | projection
    private volatile String activePkg = "";
    private volatile String launchedPkg = "";
    private volatile int vdDisplayId = -1;
    private volatile int vdWidth = 540;
    private volatile int vdHeight = 960;
    private volatile long vdStartMs = 0L;
    private volatile long lastVdFrameMs = 0L;
    private volatile boolean vdGotValidFrame = false;
    private volatile long lastRawPayloadMs = 0L;

    // Crop configuration (percentage 0-100)
    private volatile boolean capBand = true;
    private volatile boolean capPrivate = false;
    private volatile double capX = 26;
    private volatile double capY = 14;
    private volatile double capS = 72;
    private volatile double capRx = 26;
    private volatile double capRy = 23;
    private volatile double capRw = 70;
    private volatile boolean includeRaw = true;
    private volatile int intervalMs = 950;
    private volatile boolean autoLaunch = false;
    private volatile boolean launchedTargetThisSession = false;
    private volatile long lastAccCaptureMs = 0L;

    private final Object frameLock = new Object();
    private Bitmap latestRawBitmap;

    @Override
    public void load() {
        super.load();
        AutoBridge.get().init(getContext());
    }

    @Override
    protected void handleOnDestroy() {
        stopInternal(true);
        workerPool.shutdownNow();
        captureExecutor.shutdownNow();
        configExecutor.shutdownNow();
        scheduler.shutdownNow();
        super.handleOnDestroy();
    }

    private void readConfigFromCall(PluginCall call) {
        Boolean band = call.getBoolean("capBand");
        if (band != null) capBand = band;
        Boolean priv = call.getBoolean("capPrivate");
        if (priv != null) capPrivate = priv;
        Double x = call.getDouble("capX");
        if (x != null) capX = Math.max(0.0, Math.min(100.0, x));
        Double y = call.getDouble("capY");
        if (y != null) capY = Math.max(0.0, Math.min(100.0, y));
        Double s = call.getDouble("capS");
        if (s != null) capS = Math.max(10.0, Math.min(100.0, s));
        Double rx = call.getDouble("capRx");
        if (rx != null) capRx = Math.max(0.0, Math.min(100.0, rx));
        Double ry = call.getDouble("capRy");
        if (ry != null) capRy = Math.max(0.0, Math.min(100.0, ry));
        Double rw = call.getDouble("capRw");
        if (rw != null) capRw = Math.max(10.0, Math.min(100.0, rw));
        Boolean raw = call.getBoolean("includeRaw");
        if (raw != null) includeRaw = raw;
        Integer iv = call.getInt("intervalMs");
        if (iv != null) intervalMs = Math.max(600, Math.min(5000, iv));
        String pkg = call.getString("pkg");
        if (pkg != null) activePkg = pkg.trim();
        Boolean al = call.getBoolean("autoLaunch");
        if (al != null) autoLaunch = al;
    }

    @PluginMethod
    public void getInstalledApps(PluginCall call) {
        workerPool.execute(() -> {
            try {
                PackageManager pm = getContext().getPackageManager();
                Intent mainIntent = new Intent(Intent.ACTION_MAIN, null);
                mainIntent.addCategory(Intent.CATEGORY_LAUNCHER);
                List<ResolveInfo> resolved = pm.queryIntentActivities(mainIntent, 0);

                Set<String> seen = new HashSet<>();
                List<AppItem> list = new ArrayList<>();
                String selfPkg = getContext().getPackageName();

                for (ResolveInfo ri : resolved) {
                    if (ri.activityInfo == null || ri.activityInfo.packageName == null) continue;
                    String pkg = ri.activityInfo.packageName;
                    if (pkg.equals(selfPkg) || seen.contains(pkg)) continue;
                    seen.add(pkg);
                    CharSequence labelCs = ri.loadLabel(pm);
                    String label = labelCs != null ? labelCs.toString().trim() : pkg;
                    list.add(new AppItem(label, pkg));
                }

                Collections.sort(list, (a, b) -> {
                    int pa = priorityRank(a.label, a.pkg);
                    int pb = priorityRank(b.label, b.pkg);
                    if (pa != pb) return Integer.compare(pa, pb);
                    return a.label.compareToIgnoreCase(b.label);
                });

                JSArray apps = new JSArray();
                for (AppItem item : list) {
                    JSObject obj = new JSObject();
                    obj.put("label", item.label);
                    obj.put("pkg", item.pkg);
                    apps.put(obj);
                }

                JSObject ret = new JSObject();
                ret.put("apps", apps);
                call.resolve(ret);
            } catch (Exception e) {
                call.reject("APPS_ERR: " + e.getMessage());
            }
        });
    }

    private static int priorityRank(String label, String pkg) {
        String s = (label + " " + pkg).toLowerCase(Locale.ROOT);
        if (s.contains("speed") || s.contains("tốc độ") || s.contains("hud")) return 0;
        if (s.contains("vietmap") || s.contains("gofa")) return 1;
        if (s.contains("maps")) return 2;
        if (s.contains("navitel") || s.contains("waze") || s.contains("gps")) return 3;
        return 4;
    }

    @PluginMethod
    public void checkRoot(PluginCall call) {
        workerPool.execute(() -> {
            RootRes res = runRootCmd("id", 4000);
            JSObject ret = new JSObject();
            ret.put("granted", res.ok && res.out.contains("uid=0"));
            ret.put("detail", res.out.isEmpty() ? res.err : res.out);
            call.resolve(ret);
        });
    }

    @PluginMethod
    public void updateConfig(PluginCall call) {
        readConfigFromCall(call);
        final int seq = configSeq.incrementAndGet();
        configExecutor.execute(() -> {
            if (seq != configSeq.get()) {
                JSObject skipped = new JSObject();
                skipped.put("updated", true);
                call.resolve(skipped);
                return;
            }
            Bitmap copy = null;
            synchronized (frameLock) {
                if (latestRawBitmap != null && !latestRawBitmap.isRecycled()) {
                    copy = latestRawBitmap.copy(Bitmap.Config.ARGB_8888, false);
                }
            }
            if (copy != null) {
                try {
                    JSObject payload = buildFramePayload(copy, activeMode, "Đã cập nhật vùng cắt", false);
                    notifyListeners("captureFrame", payload);
                } catch (Exception ignored) {
                } finally {
                    if (!copy.isRecycled()) copy.recycle();
                }
            }
            JSObject ret = new JSObject();
            ret.put("updated", true);
            call.resolve(ret);
        });
    }

    @PluginMethod
    public void getCaptureStatus(PluginCall call) {
        workerPool.execute(() -> {
            RootRes res = runRootCmd("id", 2500);
            boolean rootGranted = res.ok && res.out.contains("uid=0");
            boolean accEnabled = AmusicCaptureAccessibilityService.isReady()
                    || AmusicCaptureAccessibilityService.isServiceEnabled(getContext());
            JSObject ret = new JSObject();
            ret.put("rootGranted", rootGranted);
            ret.put("accessibilityEnabled", accEnabled);
            ret.put("accessibilitySupported", Build.VERSION.SDK_INT >= Build.VERSION_CODES.R);
            ret.put("capturing", capturing);
            ret.put("mode", activeMode);
            call.resolve(ret);
        });
    }

    @PluginMethod
    public void openAccessibilitySettings(PluginCall call) {
        try {
            Intent intent = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(intent);
            JSObject ret = new JSObject();
            ret.put("opened", true);
            call.resolve(ret);
        } catch (Exception e) {
            JSObject ret = new JSObject();
            ret.put("opened", false);
            call.resolve(ret);
        }
    }

    @PluginMethod
    public void openAppInfoSettings(PluginCall call) {
        try {
            Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            intent.setData(Uri.parse("package:" + getContext().getPackageName()));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(intent);
            JSObject ret = new JSObject();
            ret.put("opened", true);
            call.resolve(ret);
        } catch (Exception e) {
            JSObject ret = new JSObject();
            ret.put("opened", false);
            call.resolve(ret);
        }
    }

    private void ensureCaptureForegroundService(boolean projection) {
        try {
            Intent svcIntent = new Intent(getContext(), ScreenCaptureService.class);
            svcIntent.putExtra("projection", projection);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                getContext().startForegroundService(svcIntent);
            } else {
                getContext().startService(svcIntent);
            }
        } catch (Exception ignored) {
        }
    }

    @PluginMethod
    public void startCapture(PluginCall call) {
        captureExecutor.execute(() -> {
            String prevPkg = activePkg;
            readConfigFromCall(call);
            boolean pkgChanged = !activePkg.equals(prevPkg);

            // Idempotent guard: never tear down or relaunch duplicates if already running for same package
            if (capturing && !pkgChanged && !"stopped".equals(activeMode)) {
                AutoBridge.get().setCaptureActive(true);
                ensureCaptureForegroundService("projection".equals(activeMode));
                if ("projection".equals(activeMode) && autoLaunch && !activePkg.isEmpty() && !activePkg.equals(launchedPkg)) {
                    launchAppOnMainDisplay(activePkg);
                }
                JSObject ret = new JSObject();
                ret.put("started", true);
                ret.put("mode", activeMode);
                ret.put("accessibilityEnabled", AmusicCaptureAccessibilityService.isReady());
                ret.put("message", "Đang chụp hiển thị " + (activePkg.isEmpty() ? "ứng dụng tốc độ" : activePkg));
                call.resolve(ret);
                return;
            }

            if (mediaProjection != null && virtualDisplay != null && capturing) {
                activeMode = "projection";
                AutoBridge.get().setCaptureActive(true);
                if (autoLaunch && !activePkg.isEmpty() && !activePkg.equals(launchedPkg)) {
                    launchAppOnMainDisplay(activePkg);
                }
                JSObject ret = new JSObject();
                ret.put("started", true);
                ret.put("mode", "projection");
                ret.put("accessibilityEnabled", AmusicCaptureAccessibilityService.isReady());
                ret.put("message", "Đang tiếp tục chụp màn hình (MediaProjection)");
                call.resolve(ret);
                return;
            }

            RootRes root = runRootCmd("id", 3500);
            if (root.ok && root.out.contains("uid=0")) {
                stopInternal(false);
                ensureCaptureForegroundService(false);
                capturing = true;
                vdGotValidFrame = false;
                lastVdFrameMs = 0L;
                launchedTargetThisSession = false;
                launchedPkg = "";
                vdStartMs = System.currentTimeMillis();
                AutoBridge.get().setCaptureActive(true);

                boolean vdCreated = setupVirtualDisplayForRoot(activePkg);
                if (vdCreated) {
                    activeMode = "root-vd";
                } else {
                    activeMode = "root-screencap";
                    if (autoLaunch && !activePkg.isEmpty()) {
                        launchAppOnMainDisplay(activePkg);
                    }
                }

                startLoop();

                JSObject ret = new JSObject();
                ret.put("started", true);
                ret.put("mode", activeMode);
                ret.put("accessibilityEnabled", AmusicCaptureAccessibilityService.isReady());
                ret.put("message", vdCreated
                        ? "Đang khởi chạy " + activePkg + " trên màn hình ảo (Root)..."
                        : "Đang chụp màn hình bằng quyền Root...");
                call.resolve(ret);
                return;
            }

            boolean accSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R;
            boolean accEnabled = AmusicCaptureAccessibilityService.isServiceEnabled(getContext());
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
                stopInternal(false);
                ensureCaptureForegroundService(false);
                capturing = true;
                activeMode = "accessibility";
                vdGotValidFrame = false;
                lastVdFrameMs = 0L;
                launchedTargetThisSession = false;
                launchedPkg = "";
                lastAccCaptureMs = 0L;
                AutoBridge.get().setCaptureActive(true);
                if (autoLaunch && !activePkg.isEmpty()) {
                    launchAppOnMainDisplay(activePkg);
                }
                startLoop();

                JSObject ret = new JSObject();
                ret.put("started", true);
                ret.put("mode", "accessibility");
                ret.put("accessibilityEnabled", true);
                ret.put("message", "Đang tự động chụp " + (activePkg.isEmpty() ? "ứng dụng tốc độ" : activePkg) + " (Trợ năng - Không hỏi xác nhận)");
                call.resolve(ret);
                return;
            }

            AutoBridge.get().setCaptureActive(false);
            JSObject ret = new JSObject();
            ret.put("started", false);
            ret.put("needAccessibility", accSupported && !accEnabled);
            ret.put("accessibilityEnabled", accEnabled);
            ret.put("needProjection", !accSupported);
            String msg;
            if (accSupported && accEnabled) {
                msg = "Trợ năng đã bật nhưng hệ thống vừa ngắt kết nối. Vào Cài đặt > Trợ năng tắt rồi bật lại \"Amusic Chụp HUD\" để chụp không cần xác nhận.";
            } else if (accSupported) {
                msg = "Chưa bật Trợ năng \"Amusic Chụp HUD\". Bật Trợ năng 1 lần để tự chụp mà không bao giờ hiện hộp thoại xác nhận.";
            } else {
                msg = "Thiết bị chưa cấp quyền Root (và Android < 11 không hỗ trợ Trợ năng chụp màn hình). Dùng nút \"Chụp thủ công (Hộp thoại Android)\" nếu muốn chụp theo phiên.";
            }
            ret.put("message", msg);
            call.resolve(ret);
        });
    }

    @PluginMethod
    public void requestProjectionCapture(PluginCall call) {
        readConfigFromCall(call);
        MediaProjectionManager mpm = (MediaProjectionManager) getContext().getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        if (mpm == null) {
            call.reject("NO_MEDIA_PROJECTION_SERVICE");
            return;
        }
        Intent captureIntent = mpm.createScreenCaptureIntent();
        startActivityForResult(call, captureIntent, "onProjectionResult");
    }

    @ActivityCallback
    private void onProjectionResult(PluginCall call, ActivityResult result) {
        if (call == null) return;
        if (result.getResultCode() != Activity.RESULT_OK || result.getData() == null) {
            call.reject("CANCELLED");
            return;
        }

        final int resultCode = result.getResultCode();
        final Intent data = result.getData();

        captureExecutor.execute(() -> {
            try {
                ensureCaptureForegroundService(true);

                // Give foreground service a brief moment to enter foreground on slower devices
                Thread.sleep(250);

                stopInternal(false);
                MediaProjectionManager mpm = (MediaProjectionManager) getContext().getSystemService(Context.MEDIA_PROJECTION_SERVICE);
                mediaProjection = mpm.getMediaProjection(resultCode, data);
                if (mediaProjection == null) {
                    call.reject("PROJECTION_NULL");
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
                    launchAppOnMainDisplay(activePkg);
                }

                JSObject ret = new JSObject();
                ret.put("started", true);
                ret.put("mode", "projection");
                ret.put("message", "Đang chụp màn hình Android trực tiếp (MediaProjection)");
                call.resolve(ret);
            } catch (Exception e) {
                stopInternal(true);
                call.reject("PROJECTION_ERR: " + e.getMessage());
            }
        });
    }

    @PluginMethod
    public void captureOnce(PluginCall call) {
        readConfigFromCall(call);
        captureExecutor.execute(() -> {
            Bitmap bmp = grabFromImageReader();
            String modeUsed = activeMode;
            if ((bmp == null || isMostlyBlack(bmp)) && vdDisplayId > 0) {
                if (bmp != null) bmp.recycle();
                bmp = grabViaRootScreencap(vdDisplayId);
                if (bmp != null && !isMostlyBlack(bmp)) modeUsed = "root-vd";
            }
            if (bmp == null || isMostlyBlack(bmp)) {
                if (bmp != null) bmp.recycle();
                bmp = grabViaRootScreencap(-1);
                if (bmp != null && !isMostlyBlack(bmp)) modeUsed = "root-screencap";
            }
            if ((bmp == null || isMostlyBlack(bmp)) && AmusicCaptureAccessibilityService.isReady()) {
                if (bmp != null) bmp.recycle();
                bmp = AmusicCaptureAccessibilityService.captureScreenshotBlocking(2000);
                if (bmp != null && !isMostlyBlack(bmp)) modeUsed = "accessibility";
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
                        ? "Chưa có khung hình hợp lệ. Hãy bật Root / Chụp màn hình (Không Root)."
                        : "Màn hình ảo chưa có khung hình của " + activePkg + ". Mở " + activePkg + " hoặc bấm \"Bắt đầu chụp\".");
                call.resolve(ret);
                return;
            }
            storeLatestBitmap(bmp);
            JSObject payload = buildFramePayload(bmp, modeUsed, "Đã chụp ảnh màn hình (" + bmp.getWidth() + "×" + bmp.getHeight() + ")", true);
            bmp.recycle();
            payload.put("ok", true);
            notifyListeners("captureFrame", payload);
            call.resolve(payload);
        });
    }

    @PluginMethod
    public void stopCapture(PluginCall call) {
        captureExecutor.execute(() -> {
            stopInternal(true);
            JSObject ret = new JSObject();
            ret.put("stopped", true);
            call.resolve(ret);
        });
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
            PowerManager pm = (PowerManager) getContext().getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "amusic:screen_capture_hud");
                wakeLock.acquire(12 * 60 * 60 * 1000L); // up to 12 hours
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

    private boolean setupVirtualDisplayForRoot(String pkg) {
        try {
            DisplayManager dm = (DisplayManager) getContext().getSystemService(Context.DISPLAY_SERVICE);
            if (dm == null) return false;

            // Portrait 540x960 (exact 9:16 matching Settings crop editor & phone layout) while saving ~75% RAM
            vdWidth = 540;
            vdHeight = 960;
            ensureReaderThread();
            imageReader = ImageReader.newInstance(vdWidth, vdHeight, PixelFormat.RGBA_8888, 2);
            imageReader.setOnImageAvailableListener(reader -> {
                if (!capturing) return;
                Image img = null;
                Bitmap bmp = null;
                try {
                    img = reader.acquireLatestImage();
                    if (img == null) return;
                    long now = System.currentTimeMillis();
                    if (now - lastVdFrameMs < Math.max(650L, intervalMs)) {
                        return;
                    }
                    bmp = extractBitmapFromImage(img);
                    img.close();
                    img = null;
                    if (bmp != null && !isMostlyBlack(bmp)) {
                        lastVdFrameMs = now;
                        vdGotValidFrame = true;
                        storeLatestBitmap(bmp);
                        buildAndDispatchFrame(bmp, "root-vd", "Đang chụp " + activePkg + " (Màn hình ảo HUD)");
                    }
                } catch (Exception ignored) {
                } finally {
                    if (bmp != null && !bmp.isRecycled()) {
                        try {
                            bmp.recycle();
                        } catch (Exception ignored) {
                        }
                    }
                    if (img != null) {
                        try {
                            img.close();
                        } catch (Exception ignored) {
                        }
                    }
                }
            }, readerHandler);

            // Try PUBLIC | PRESENTATION first; fall back to PRESENTATION if ROM denies PUBLIC without system permission.
            try {
                virtualDisplay = dm.createVirtualDisplay(
                        "AmusicHUD",
                        vdWidth,
                        vdHeight,
                        240,
                        imageReader.getSurface(),
                        DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC | DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION,
                        null,
                        readerHandler
                );
            } catch (SecurityException se) {
                virtualDisplay = dm.createVirtualDisplay(
                        "AmusicHUD",
                        vdWidth,
                        vdHeight,
                        240,
                        imageReader.getSurface(),
                        DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION,
                        null,
                        readerHandler
                );
            }

            if (virtualDisplay == null) return false;
            Display display = virtualDisplay.getDisplay();
            int displayId = display != null ? display.getDisplayId() : -1;
            if (displayId <= 0) return false;
            vdDisplayId = displayId;

            if (pkg != null && !pkg.isEmpty() && !pkg.equals(launchedPkg)) {
                String launchComp = resolveMainComponent(pkg);
                // 0x10200000 = FLAG_ACTIVITY_NEW_TASK | FLAG_ACTIVITY_RESET_TASK_IF_NEEDED (never MULTIPLE_TASK)
                String cmd;
                if (launchComp != null && !launchComp.isEmpty()) {
                    cmd = "am start --user 0 --display " + displayId + " -f 0x10200000 -n " + launchComp;
                } else {
                    cmd = "am start --user 0 --display " + displayId + " -f 0x10200000 -a android.intent.action.MAIN -c android.intent.category.LAUNCHER " + pkg;
                }
                RootRes r = runRootCmd(cmd, 5000);
                if (!r.ok && launchComp != null) {
                    runRootCmd("am start --display " + displayId + " -f 0x10200000 -n " + launchComp, 4000);
                }
                launchedPkg = pkg;
                launchedTargetThisSession = true;
            }
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    private void launchAppOnMainDisplay(String pkg) {
        if (pkg == null || pkg.isEmpty() || pkg.equals(launchedPkg)) return;
        launchedPkg = pkg;
        launchedTargetThisSession = true;
        try {
            Intent launch = getContext().getPackageManager().getLaunchIntentForPackage(pkg);
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                getContext().startActivity(launch);
                return;
            }
        } catch (Exception ignored) {
        }
        String comp = resolveMainComponent(pkg);
        if (comp != null && !comp.isEmpty()) {
            runRootCmd("am start --user 0 --display 0 -f 0x10200000 -n " + comp, 4000);
        }
    }

    private void releaseVirtualDisplayOnly() {
        vdDisplayId = -1;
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
            PackageManager pm = getContext().getPackageManager();
            Intent i = pm.getLaunchIntentForPackage(pkg);
            if (i != null && i.getComponent() != null) {
                return i.getComponent().flattenToShortString();
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private boolean isScreenLockedOrOff() {
        try {
            PowerManager pm = (PowerManager) getContext().getSystemService(Context.POWER_SERVICE);
            if (pm != null && !pm.isInteractive()) return true;
            KeyguardManager km = (KeyguardManager) getContext().getSystemService(Context.KEYGUARD_SERVICE);
            if (km != null && km.isKeyguardLocked()) return true;
        } catch (Exception ignored) {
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
            try {
                Bitmap bmp = null;
                String statusMsg = "";
                long now = System.currentTimeMillis();

                if ("root-vd".equals(activeMode)) {
                    // ImageReader delivers new frames asynchronously; if screen is off or callback hasn't fired recently,
                    // poll the virtual display directly via root screencap so updates continue seamlessly while locked!
                    if (vdDisplayId > 0) {
                        if (!vdGotValidFrame && now - vdStartMs > 3500L) {
                            bmp = grabViaRootScreencap(vdDisplayId);
                            if (bmp != null && !isMostlyBlack(bmp)) {
                                lastVdFrameMs = now;
                                vdGotValidFrame = true;
                                statusMsg = "Đang chụp " + activePkg + " (Màn hình ảo HUD)";
                            } else {
                                if (bmp != null) {
                                    bmp.recycle();
                                    bmp = null;
                                }
                                if (now - vdStartMs > 12000L && !isScreenLockedOrOff()) {
                                    releaseVirtualDisplayOnly();
                                    activeMode = "root-screencap";
                                    if (!launchedTargetThisSession && activePkg != null && !activePkg.isEmpty()) {
                                        launchAppOnMainDisplay(activePkg);
                                    }
                                    return;
                                }
                            }
                        } else if (vdGotValidFrame && now - lastVdFrameMs >= Math.max(1800L, intervalMs * 2L)) {
                            bmp = grabViaRootScreencap(vdDisplayId);
                            if (bmp != null && !isMostlyBlack(bmp)) {
                                lastVdFrameMs = now;
                                statusMsg = isScreenLockedOrOff()
                                        ? "Đang chụp " + activePkg + " (Đã khóa màn hình)"
                                        : "Đang chụp " + activePkg + " (Màn hình ảo HUD)";
                            } else {
                                if (bmp != null) {
                                    bmp.recycle();
                                    bmp = null;
                                }
                                // Keep last cached AutoBridge frame intact cleanly while idle/locked
                                return;
                            }
                        }
                    }
                    if (bmp == null) return;
                } else if ("root-screencap".equals(activeMode)) {
                    if (isScreenLockedOrOff()) {
                        // Preserve existing AutoBridge HUD artwork without waking lockscreen or re-encoding same frame
                        return;
                    }
                    bmp = grabViaRootScreencap(-1);
                    if (bmp != null && !isMostlyBlack(bmp)) {
                        statusMsg = "Đang chụp " + (activePkg.isEmpty() ? "ứng dụng" : activePkg) + " (Root)";
                    } else {
                        if (bmp != null) bmp.recycle();
                        return;
                    }
                } else if ("projection".equals(activeMode)) {
                    if (isScreenLockedOrOff()) {
                        return;
                    }
                    bmp = grabFromImageReader();
                    if (bmp != null && !isMostlyBlack(bmp)) {
                        statusMsg = "Đang chụp màn hình (MediaProjection)";
                    } else {
                        if (bmp != null) bmp.recycle();
                        return;
                    }
                } else if ("accessibility".equals(activeMode)) {
                    if (isScreenLockedOrOff()) {
                        return;
                    }
                    if (now - lastAccCaptureMs >= Math.max(950L, intervalMs)) {
                        lastAccCaptureMs = now;
                        bmp = AmusicCaptureAccessibilityService.captureScreenshotBlocking(2000);
                        if (bmp != null && !isMostlyBlack(bmp)) {
                            statusMsg = "Đang chụp tự động (Trợ năng)";
                        } else {
                            if (bmp != null) bmp.recycle();
                            return;
                        }
                    } else {
                        return;
                    }
                }

                if (bmp != null) {
                    storeLatestBitmap(bmp);
                    JSObject payload = buildFramePayload(bmp, activeMode, statusMsg, true);
                    bmp.recycle();
                    notifyListeners("captureFrame", payload);
                }
            } catch (Exception ignored) {
            }
        }, 600, Math.max(700, intervalMs), TimeUnit.MILLISECONDS);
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

    private Bitmap grabViaRootScreencap(int displayId) {
        Process proc = null;
        try {
            String cmd = displayId > 0 ? ("screencap -d " + displayId + " -p") : "screencap -p";
            proc = new ProcessBuilder("su", "-c", cmd).start();
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            try (InputStream is = proc.getInputStream()) {
                byte[] buf = new byte[32768];
                int r;
                while ((r = is.read(buf)) != -1) {
                    bos.write(buf, 0, r);
                }
            }
            proc.waitFor();
            byte[] png = bos.toByteArray();
            if (png.length < 128) return null;

            // Downsample during decoding to drastically save RAM
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(png, 0, png.length, opts);

            int sample = 1;
            int maxDim = Math.max(opts.outWidth, opts.outHeight);
            if (maxDim > 1600) {
                sample = 4;
            } else if (maxDim > 800) {
                sample = 2;
            }
            opts.inJustDecodeBounds = false;
            opts.inSampleSize = sample;
            opts.inPreferredConfig = Bitmap.Config.RGB_565; // 2 bytes per pixel instead of 4
            return BitmapFactory.decodeByteArray(png, 0, png.length, opts);
        } catch (Exception ignored) {
            return null;
        } finally {
            if (proc != null) {
                try {
                    proc.destroy();
                } catch (Exception ignored) {
                }
            }
        }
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

    private void buildAndDispatchFrame(Bitmap fullBmp, String mode, String statusMsg) {
        if (fullBmp == null || fullBmp.isRecycled()) return;
        JSObject payload = buildFramePayload(fullBmp, mode, statusMsg, true);
        notifyListeners("captureFrame", payload);
    }

    private JSObject buildFramePayload(Bitmap fullBmp, String mode, String statusMsg, boolean emitRaw) {
        int W = Math.max(2, fullBmp.getWidth());
        int H = Math.max(2, fullBmp.getHeight());

        double sxFrac, syFrac, swFrac, shFrac;
        double bxFrac, byFrac, bwFrac, bhFrac;

        if (capBand) {
            bwFrac = Math.max(0.15, Math.min(1.0, capRw / 100.0));
            double bandPxW = bwFrac * W;
            double bandPxH = bandPxW / 2.0; // exact 2:1 horizontal band
            bhFrac = Math.min(0.9, bandPxH / H);
            bxFrac = Math.max(0.0, Math.min(1.0 - bwFrac, capRx / 100.0));
            byFrac = Math.max(0.0, Math.min(1.0 - bhFrac, capRy / 100.0));

            double sqSize = Math.min(bandPxW, Math.min(W, H));
            double sqLeft = Math.max(0.0, Math.min(W - sqSize, bxFrac * W));
            double sqTop = Math.max(0.0, Math.min(H - sqSize, byFrac * H + bandPxH / 2.0 - sqSize / 2.0));

            sxFrac = sqLeft / W;
            syFrac = sqTop / H;
            swFrac = sqSize / W;
            shFrac = sqSize / H;
        } else {
            double sideFracW = Math.max(0.15, Math.min(1.0, capS / 100.0));
            double sqSize = Math.min(sideFracW * W, (double) H);
            double sqLeft = Math.max(0.0, Math.min(W - sqSize, (capX / 100.0) * W));
            double sqTop = Math.max(0.0, Math.min(H - sqSize, (capY / 100.0) * H));

            sxFrac = sqLeft / W;
            syFrac = sqTop / H;
            swFrac = sqSize / W;
            shFrac = sqSize / H;

            // 2:1 middle horizontal strip (half-height notification crop)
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
        Bitmap squareScaled = Bitmap.createScaledBitmap(squareCrop, 640, 640, true);
        if (squareCrop != fullBmp && squareCrop != squareScaled && !squareCrop.isRecycled()) {
            squareCrop.recycle();
        }

        int bx = Math.max(0, Math.min(W - 1, (int) Math.round(bxFrac * W)));
        int by = Math.max(0, Math.min(H - 1, (int) Math.round(byFrac * H)));
        int bw = Math.max(1, Math.min(W - bx, (int) Math.round(bwFrac * W)));
        int bh = Math.max(1, Math.min(H - by, (int) Math.round(bhFrac * H)));

        Bitmap bandCrop = Bitmap.createBitmap(fullBmp, bx, by, bw, bh);
        Bitmap bandScaled = Bitmap.createScaledBitmap(bandCrop, 640, 320, true);
        if (bandCrop != fullBmp && bandCrop != bandScaled && !bandCrop.isRecycled()) {
            bandCrop.recycle();
        }

        byte[] sqBytes = bitmapToJpegBytes(squareScaled, 88);
        byte[] bandBytes = bitmapToJpegBytes(bandScaled, 88);
        AutoBridge.get().setWynArtJpeg(sqBytes, bandBytes);

        JSObject out = new JSObject();
        out.put("mode", mode);
        out.put("status", statusMsg);
        out.put("width", W);
        out.put("height", H);
        out.put("squareWidthPx", squareSide);
        out.put("bandWidthPx", bw);
        out.put("bandHeightPx", bh);
        out.put("squareDataUrl", "data:image/jpeg;base64," + Base64.encodeToString(sqBytes, Base64.NO_WRAP));
        out.put("bandDataUrl", "data:image/jpeg;base64," + Base64.encodeToString(bandBytes, Base64.NO_WRAP));

        if (squareScaled != fullBmp && !squareScaled.isRecycled()) squareScaled.recycle();
        if (bandScaled != fullBmp && !bandScaled.isRecycled()) bandScaled.recycle();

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
        capturing = false;
        activeMode = "stopped";
        vdDisplayId = -1;
        launchedPkg = "";
        launchedTargetThisSession = false;
        releaseWakeLock();
        if (stopService) {
            AutoBridge.get().setCaptureActive(false);
            AutoBridge.get().clearWynArt();
        }
        if (loopTask != null) {
            loopTask.cancel(false);
            loopTask = null;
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
        if (mediaProjection != null) {
            try {
                mediaProjection.stop();
            } catch (Exception ignored) {
            }
            mediaProjection = null;
        }
        if (stopService) {
            try {
                getContext().stopService(new Intent(getContext(), ScreenCaptureService.class));
            } catch (Exception ignored) {
            }
            if (readerThread != null) {
                readerThread.quitSafely();
                readerThread = null;
                readerHandler = null;
            }
        }
    }

    private static RootRes runRootCmd(String cmd, long timeoutMs) {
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

    private static class RootRes {
        final boolean ok;
        final String out;
        final String err;

        RootRes(boolean ok, String out, String err) {
            this.ok = ok;
            this.out = out;
            this.err = err;
        }
    }

    private static class AppItem {
        final String label;
        final String pkg;

        AppItem(String label, String pkg) {
            this.label = label;
            this.pkg = pkg;
        }
    }
}
