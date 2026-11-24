package com.hud.amusic;

import android.app.Activity;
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
import android.util.DisplayMetrics;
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

@CapacitorPlugin(name = "ScreenCapture")
public class ScreenCapturePlugin extends Plugin {

    private final ExecutorService workerPool = Executors.newCachedThreadPool();
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
    private ScheduledFuture<?> loopTask;

    private HandlerThread readerThread;
    private Handler readerHandler;
    private ImageReader imageReader;
    private VirtualDisplay virtualDisplay;
    private MediaProjection mediaProjection;
    private PowerManager.WakeLock wakeLock;

    private volatile boolean capturing = false;
    private volatile String activeMode = "stopped"; // root-vd | root-screencap | projection
    private volatile String activePkg = "";
    private volatile int vdDisplayId = -1;
    private volatile int vdWidth = 600;
    private volatile int vdHeight = 600;
    private volatile long vdStartMs = 0L;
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
        scheduler.shutdownNow();
        super.handleOnDestroy();
    }

    private void readConfigFromCall(PluginCall call) {
        Boolean band = call.getBoolean("capBand");
        if (band != null) capBand = band;
        Boolean priv = call.getBoolean("capPrivate");
        if (priv != null) capPrivate = priv;
        Double x = call.getDouble("capX");
        if (x != null) capX = x;
        Double y = call.getDouble("capY");
        if (y != null) capY = y;
        Double s = call.getDouble("capS");
        if (s != null) capS = s;
        Double rx = call.getDouble("capRx");
        if (rx != null) capRx = rx;
        Double ry = call.getDouble("capRy");
        if (ry != null) capRy = ry;
        Double rw = call.getDouble("capRw");
        if (rw != null) capRw = rw;
        Boolean raw = call.getBoolean("includeRaw");
        if (raw != null) includeRaw = raw;
        Integer iv = call.getInt("intervalMs");
        if (iv != null) intervalMs = Math.max(450, Math.min(5000, iv));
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
        workerPool.execute(() -> {
            Bitmap copy = null;
            synchronized (frameLock) {
                if (latestRawBitmap != null && !latestRawBitmap.isRecycled()) {
                    copy = latestRawBitmap.copy(Bitmap.Config.ARGB_8888, false);
                }
            }
            if (copy != null) {
                JSObject payload = buildFramePayload(copy, activeMode, "Đã cập nhật vùng cắt");
                copy.recycle();
                notifyListeners("captureFrame", payload);
                call.resolve(payload);
            } else {
                JSObject ret = new JSObject();
                ret.put("updated", true);
                call.resolve(ret);
            }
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

    @PluginMethod
    public void startCapture(PluginCall call) {
        readConfigFromCall(call);
        workerPool.execute(() -> {
            if (mediaProjection != null && virtualDisplay != null && capturing) {
                activeMode = "projection";
                if (autoLaunch && !activePkg.isEmpty() && !launchedTargetThisSession) {
                    launchAppOnMainDisplay(activePkg);
                    launchedTargetThisSession = true;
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
                capturing = true;
                vdGotValidFrame = false;
                launchedTargetThisSession = false;
                vdStartMs = System.currentTimeMillis();

                boolean vdCreated = setupVirtualDisplayForRoot(activePkg);
                if (vdCreated) {
                    activeMode = "root-vd";
                } else {
                    activeMode = "root-screencap";
                    if (autoLaunch && !activePkg.isEmpty()) {
                        launchAppOnMainDisplay(activePkg);
                        launchedTargetThisSession = true;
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
                capturing = true;
                activeMode = "accessibility";
                vdGotValidFrame = false;
                launchedTargetThisSession = false;
                lastAccCaptureMs = 0L;
                if (autoLaunch && !activePkg.isEmpty()) {
                    launchAppOnMainDisplay(activePkg);
                    launchedTargetThisSession = true;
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

        workerPool.execute(() -> {
            try {
                Intent svcIntent = new Intent(getContext(), ScreenCaptureService.class);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    getContext().startForegroundService(svcIntent);
                } else {
                    getContext().startService(svcIntent);
                }

                // Give foreground service a brief moment to enter foreground on slower devices
                Thread.sleep(250);

                stopInternal(false);
                MediaProjectionManager mpm = (MediaProjectionManager) getContext().getSystemService(Context.MEDIA_PROJECTION_SERVICE);
                mediaProjection = mpm.getMediaProjection(resultCode, data);
                if (mediaProjection == null) {
                    call.reject("PROJECTION_NULL");
                    return;
                }

                DisplayMetrics dm = getContext().getResources().getDisplayMetrics();
                int w = Math.max(540, Math.min(1080, dm.widthPixels));
                int h = Math.max(960, Math.min(2400, dm.heightPixels));
                if (w > h) {
                    int t = w;
                    w = h;
                    h = t;
                }
                vdWidth = w;
                vdHeight = h;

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
                        dm.densityDpi,
                        DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                        imageReader.getSurface(),
                        null,
                        readerHandler
                );

                capturing = true;
                activeMode = "projection";
                vdGotValidFrame = true;
                launchedTargetThisSession = false;
                startLoop();

                if (autoLaunch && !activePkg.isEmpty()) {
                    launchAppOnMainDisplay(activePkg);
                    launchedTargetThisSession = true;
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
        workerPool.execute(() -> {
            Bitmap bmp = grabFromImageReader();
            String modeUsed = activeMode;
            if ((bmp == null || isMostlyBlack(bmp)) && vdDisplayId > 0) {
                if (bmp != null) bmp.recycle();
                bmp = grabViaRootScreencap(vdDisplayId);
                if (bmp != null && !isMostlyBlack(bmp)) modeUsed = "root-vd";
            }
            if ((bmp == null || isMostlyBlack(bmp)) && (activePkg.isEmpty() || isAppVisibleOnMainDisplay(activePkg))) {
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
                        : "Màn hình ảo chưa có khung hình của " + activePkg + ". Mở " + activePkg + " hoặc bấm \"Chụp màn hình (Không Root)\".");
                call.resolve(ret);
                return;
            }
            storeLatestBitmap(bmp);
            JSObject payload = buildFramePayload(bmp, modeUsed, "Đã chụp ảnh màn hình (" + bmp.getWidth() + "×" + bmp.getHeight() + ")");
            bmp.recycle();
            payload.put("ok", true);
            notifyListeners("captureFrame", payload);
            call.resolve(payload);
        });
    }

    @PluginMethod
    public void stopCapture(PluginCall call) {
        workerPool.execute(() -> {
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

            // Compact 600x600 size: only captures the app, consumes 80% less memory than full phone screen
            vdWidth = 600;
            vdHeight = 600;
            ensureReaderThread();
            imageReader = ImageReader.newInstance(vdWidth, vdHeight, PixelFormat.RGBA_8888, 2);
            imageReader.setOnImageAvailableListener(reader -> {
                Image img = null;
                try {
                    img = reader.acquireLatestImage();
                    if (img == null) return;
                    Bitmap bmp = extractBitmapFromImage(img);
                    if (bmp != null && !isMostlyBlack(bmp)) {
                        vdGotValidFrame = true;
                        storeLatestBitmap(bmp);
                        buildAndDispatchFrame(bmp, "root-vd", "Đang chụp " + activePkg + " (Màn hình ảo HUD)");
                        bmp.recycle();
                    }
                } catch (Exception ignored) {
                } finally {
                    if (img != null) {
                        try {
                            img.close();
                        } catch (Exception ignored) {
                        }
                    }
                }
            }, readerHandler);

            // Try PUBLIC | PRESENTATION first so third-party apps can render on virtual display when supported;
            // fall back to PRESENTATION if ROM denies PUBLIC without system permission.
            try {
                virtualDisplay = dm.createVirtualDisplay(
                        "AmusicHUD",
                        vdWidth,
                        vdHeight,
                        280,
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
                        280,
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

            if (pkg != null && !pkg.isEmpty()) {
                String launchComp = resolveMainComponent(pkg);
                String cmd;
                if (launchComp != null && !launchComp.isEmpty()) {
                    cmd = "am start --user 0 --display " + displayId + " -f 0x18000000 -n " + launchComp;
                } else {
                    cmd = "am start --user 0 --display " + displayId + " -a android.intent.action.MAIN -c android.intent.category.LAUNCHER " + pkg;
                }
                RootRes r = runRootCmd(cmd, 5000);
                if (!r.ok && launchComp != null) {
                    runRootCmd("am start --display " + displayId + " -n " + launchComp, 4000);
                }
            }
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    private void launchAppOnMainDisplay(String pkg) {
        if (pkg == null || pkg.isEmpty()) return;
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
            runRootCmd("am start --user 0 --display 0 -f 0x18000000 -n " + comp, 4000);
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

                if ("root-vd".equals(activeMode)) {
                    // In root-vd mode, imageReader listener handles incoming frames asynchronously.
                    // If after 15 seconds no frames ever arrived, fallback to root-screencap.
                    if (!vdGotValidFrame && System.currentTimeMillis() - vdStartMs > 15000L) {
                        releaseVirtualDisplayOnly();
                        activeMode = "root-screencap";
                        if (!launchedTargetThisSession && activePkg != null && !activePkg.isEmpty()) {
                            launchAppOnMainDisplay(activePkg);
                            launchedTargetThisSession = true;
                        }
                    }
                    return;
                }

                if ("root-screencap".equals(activeMode)) {
                    bmp = grabViaRootScreencap(-1);
                    if (bmp != null && !isMostlyBlack(bmp)) {
                        statusMsg = "Đang chụp " + (activePkg.isEmpty() ? "ứng dụng" : activePkg) + " (Root)";
                    } else {
                        if (bmp != null) {
                            bmp.recycle();
                            bmp = null;
                        }
                        // If phone screen is locked or sleeping, wake up or dismiss keyguard with root if capPrivate
                        if (capPrivate) {
                            runRootCmd("input keyevent 224 && wm dismiss-keyguard", 1200);
                        }
                        // Reuse latest valid frame so Android Auto NEVER goes blank when phone locks!
                        synchronized (frameLock) {
                            if (latestRawBitmap != null && !latestRawBitmap.isRecycled()) {
                                bmp = latestRawBitmap.copy(Bitmap.Config.ARGB_8888, false);
                                statusMsg = "Giữ hiển thị " + (activePkg.isEmpty() ? "ứng dụng" : activePkg) + " (Đã khóa màn hình)";
                            }
                        }
                    }
                } else if ("projection".equals(activeMode)) {
                    bmp = grabFromImageReader();
                    if (bmp != null && !isMostlyBlack(bmp)) {
                        statusMsg = "Đang chụp màn hình (MediaProjection)";
                    } else {
                        if (bmp != null) {
                            bmp.recycle();
                            bmp = null;
                        }
                        synchronized (frameLock) {
                            if (latestRawBitmap != null && !latestRawBitmap.isRecycled()) {
                                bmp = latestRawBitmap.copy(Bitmap.Config.ARGB_8888, false);
                                statusMsg = "Giữ hiển thị HUD (Đã khóa màn hình)";
                            }
                        }
                    }
                } else if ("accessibility".equals(activeMode)) {
                    long now = System.currentTimeMillis();
                    if (now - lastAccCaptureMs >= 1150L) {
                        lastAccCaptureMs = now;
                        bmp = AmusicCaptureAccessibilityService.captureScreenshotBlocking(2000);
                        if (bmp != null && !isMostlyBlack(bmp)) {
                            statusMsg = "Đang chụp tự động (Trợ năng)";
                        } else {
                            if (bmp != null) {
                                bmp.recycle();
                                bmp = null;
                            }
                            synchronized (frameLock) {
                                if (latestRawBitmap != null && !latestRawBitmap.isRecycled()) {
                                    bmp = latestRawBitmap.copy(Bitmap.Config.ARGB_8888, false);
                                    statusMsg = "Giữ hiển thị HUD (Đã khóa màn hình)";
                                }
                            }
                        }
                    }
                }

                if (bmp != null) {
                    storeLatestBitmap(bmp);
                    JSObject payload = buildFramePayload(bmp, activeMode, statusMsg);
                    bmp.recycle();
                    notifyListeners("captureFrame", payload);
                }
            } catch (Exception ignored) {
            }
        }, 500, intervalMs, TimeUnit.MILLISECONDS);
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
        if (bmp == null) return true;
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        if (w <= 0 || h <= 0) return true;
        int nonBlack = 0;
        for (int yi = 1; yi <= 5; yi++) {
            for (int xi = 1; xi <= 5; xi++) {
                int px = bmp.getPixel((w * xi) / 6, (h * yi) / 6);
                if (Color.red(px) > 16 || Color.green(px) > 16 || Color.blue(px) > 16) {
                    nonBlack++;
                }
            }
        }
        return nonBlack < 2;
    }

    private void storeLatestBitmap(Bitmap src) {
        if (src == null || src.isRecycled()) return;
        Bitmap copy = src.copy(Bitmap.Config.ARGB_8888, false);
        synchronized (frameLock) {
            if (latestRawBitmap != null && !latestRawBitmap.isRecycled()) {
                latestRawBitmap.recycle();
            }
            latestRawBitmap = copy;
        }
    }

    private void buildAndDispatchFrame(Bitmap fullBmp, String mode, String statusMsg) {
        if (fullBmp == null || fullBmp.isRecycled()) return;
        JSObject payload = buildFramePayload(fullBmp, mode, statusMsg);
        notifyListeners("captureFrame", payload);
    }

    private JSObject buildFramePayload(Bitmap fullBmp, String mode, String statusMsg) {
        int W = Math.max(1, fullBmp.getWidth());
        int H = Math.max(1, fullBmp.getHeight());

        double sxFrac, syFrac, swFrac, shFrac;
        double bxFrac, byFrac, bwFrac, bhFrac;

        if (capBand) {
            bwFrac = Math.max(0.2, Math.min(1.0, capRw / 100.0));
            double bandPxW = bwFrac * W;
            double bandPxH = bandPxW / 2.0; // exact 2:1 horizontal band
            bhFrac = Math.min(0.5, bandPxH / H);
            bxFrac = Math.max(0.0, Math.min(1.0 - bwFrac, capRx / 100.0));
            byFrac = Math.max(0.0, Math.min(1.0 - bhFrac, capRy / 100.0));

            double sqSize = bandPxW;
            double sqLeft = bxFrac * W;
            double sqTop = byFrac * H + bandPxH / 2.0 - sqSize / 2.0;
            sqTop = Math.max(0.0, Math.min(H - sqSize, sqTop));

            sxFrac = sqLeft / W;
            syFrac = sqTop / H;
            swFrac = sqSize / W;
            shFrac = sqSize / H;
        } else {
            double sideFracW = Math.max(0.2, Math.min(1.0, capS / 100.0));
            double sqSize = Math.min(sideFracW * W, (double) H);
            double sqLeft = Math.max(0.0, Math.min(W - sqSize, (capX / 100.0) * W));
            double sqTop = Math.max(0.0, Math.min(H - sqSize, (capY / 100.0) * H));

            sxFrac = sqLeft / W;
            syFrac = sqTop / H;
            swFrac = sqSize / W;
            shFrac = sqSize / H;

            // 2:1 middle horizontal strip (half-height notification crop)
            bwFrac = swFrac;
            bhFrac = (sqSize / 2.0) / H;
            bxFrac = sxFrac;
            byFrac = (sqTop + sqSize / 4.0) / H;
        }

        int sx = clampInt((int) Math.round(sxFrac * W), 0, Math.max(0, W - 2));
        int sy = clampInt((int) Math.round(syFrac * H), 0, Math.max(0, H - 2));
        int sw = clampInt((int) Math.round(swFrac * W), 2, W - sx);
        int sh = clampInt((int) Math.round(shFrac * H), 2, H - sy);
        int squareSide = Math.min(sw, sh);

        Bitmap squareCrop = Bitmap.createBitmap(fullBmp, sx, sy, squareSide, squareSide);
        Bitmap squareScaled = Bitmap.createScaledBitmap(squareCrop, 512, 512, true);
        if (squareCrop != squareScaled) squareCrop.recycle();

        int bx = clampInt((int) Math.round(bxFrac * W), 0, Math.max(0, W - 2));
        int by = clampInt((int) Math.round(byFrac * H), 0, Math.max(0, H - 2));
        int bw = clampInt((int) Math.round(bwFrac * W), 2, W - bx);
        int bh = clampInt((int) Math.round(bhFrac * H), 2, H - by);

        Bitmap bandCrop = Bitmap.createBitmap(fullBmp, bx, by, bw, bh);
        Bitmap bandScaled = Bitmap.createScaledBitmap(bandCrop, 512, 256, true);
        if (bandCrop != bandScaled) bandCrop.recycle();

        byte[] sqBytes = bitmapToJpegBytes(squareScaled, 84);
        byte[] bandBytes = bitmapToJpegBytes(bandScaled, 84);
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

        squareScaled.recycle();
        bandScaled.recycle();

        if (includeRaw) {
            long now = System.currentTimeMillis();
            if (now - lastRawPayloadMs > 2500L) {
                lastRawPayloadMs = now;
                int rawW = 320;
                int rawH = Math.max(160, (int) Math.round((double) H / W * rawW));
                Bitmap previewScaled = Bitmap.createScaledBitmap(fullBmp, rawW, rawH, true);
                out.put("rawDataUrl", bitmapToJpegDataUrl(previewScaled, 50));
                previewScaled.recycle();
            }
        }
        return out;
    }

    private static int clampInt(int v, int min, int max) {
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
        capturing = false;
        activeMode = "stopped";
        vdDisplayId = -1;
        releaseWakeLock();
        if (stopService) {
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
