package com.hud.amusic;

import android.accessibilityservice.AccessibilityService;
import android.content.ComponentName;
import android.content.Context;
import android.graphics.Bitmap;
import android.hardware.HardwareBuffer;
import android.os.Build;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Display;
import android.view.accessibility.AccessibilityEvent;

import androidx.annotation.NonNull;
import androidx.annotation.RequiresApi;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

public class AmusicCaptureAccessibilityService extends AccessibilityService {
    private static volatile AmusicCaptureAccessibilityService sInstance;
    private static volatile String lastWindowPackage = "";

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        sInstance = this;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;
        if (event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            CharSequence pkg = event.getPackageName();
            if (pkg != null) {
                String p = pkg.toString().trim();
                if (!p.isEmpty() && !"com.android.systemui".equals(p)) {
                    lastWindowPackage = p;
                }
            }
        }
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public boolean onUnbind(android.content.Intent intent) {
        sInstance = null;
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        sInstance = null;
        super.onDestroy();
    }

    public static String getLastWindowPackage() {
        String p = lastWindowPackage;
        if ((p == null || p.isEmpty()) && sInstance != null) {
            try {
                android.view.accessibility.AccessibilityNodeInfo root = sInstance.getRootInActiveWindow();
                if (root != null && root.getPackageName() != null) {
                    p = root.getPackageName().toString().trim();
                    if (!"com.android.systemui".equals(p)) {
                        lastWindowPackage = p;
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return p == null ? "" : p;
    }

    public static boolean isReady() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && sInstance != null;
    }

    public static boolean launchPackage(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        Context ctx = sInstance;
        if (ctx == null) return false;
        try {
            android.content.pm.PackageManager pm = ctx.getPackageManager();
            android.content.Intent launch = pm.getLaunchIntentForPackage(pkg);
            if (launch == null) {
                android.content.Intent probe = new android.content.Intent(android.content.Intent.ACTION_MAIN, null);
                probe.addCategory(android.content.Intent.CATEGORY_LAUNCHER);
                probe.setPackage(pkg);
                java.util.List<android.content.pm.ResolveInfo> infos = pm.queryIntentActivities(probe, 0);
                if (infos != null && !infos.isEmpty() && infos.get(0).activityInfo != null) {
                    launch = new android.content.Intent(android.content.Intent.ACTION_MAIN);
                    launch.addCategory(android.content.Intent.CATEGORY_LAUNCHER);
                    launch.setComponent(new ComponentName(
                            infos.get(0).activityInfo.packageName,
                            infos.get(0).activityInfo.name
                    ));
                }
            }
            if (launch != null) {
                launch.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                        | android.content.Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
                        | android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
                ctx.startActivity(launch);
                return true;
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    public static boolean isServiceEnabled(Context ctx) {
        if (sInstance != null) return true;
        if (ctx == null) return false;
        try {
            int enabled = Settings.Secure.getInt(
                    ctx.getContentResolver(),
                    Settings.Secure.ACCESSIBILITY_ENABLED,
                    0
            );
            if (enabled != 1) return false;
            String raw = Settings.Secure.getString(
                    ctx.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            );
            if (raw == null || raw.isEmpty()) return false;
            ComponentName cn = new ComponentName(ctx, AmusicCaptureAccessibilityService.class);
            String full = cn.flattenToString();
            String shortName = cn.flattenToShortString();
            TextUtils.SimpleStringSplitter splitter = new TextUtils.SimpleStringSplitter(':');
            splitter.setString(raw);
            while (splitter.hasNext()) {
                String item = splitter.next();
                if (full.equalsIgnoreCase(item) || shortName.equalsIgnoreCase(item)) {
                    return true;
                }
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    public static Bitmap captureScreenshotBlocking(long timeoutMs) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null;
        AmusicCaptureAccessibilityService inst = sInstance;
        if (inst == null) return null;
        return captureR(inst, timeoutMs);
    }

    @RequiresApi(api = Build.VERSION_CODES.R)
    private static Bitmap captureR(AmusicCaptureAccessibilityService inst, long timeoutMs) {
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicReference<Bitmap> ref = new AtomicReference<>(null);
        try {
            inst.takeScreenshot(
                    Display.DEFAULT_DISPLAY,
                    inst.getMainExecutor(),
                    new TakeScreenshotCallback() {
                        @Override
                        public void onSuccess(@NonNull ScreenshotResult screenshot) {
                            HardwareBuffer hw = screenshot.getHardwareBuffer();
                            Bitmap wrapped = null;
                            try {
                                if (hw != null) {
                                    wrapped = Bitmap.wrapHardwareBuffer(hw, screenshot.getColorSpace());
                                    if (wrapped != null) {
                                        Bitmap sw = wrapped.copy(Bitmap.Config.ARGB_8888, false);
                                        if (sw != null) {
                                            int w = sw.getWidth();
                                            int h = sw.getHeight();
                                            int shortSide = Math.min(w, h);
                                            if (shortSide > 540) {
                                                float scale = 540f / shortSide;
                                                int tw = Math.max(1, Math.round(w * scale));
                                                int th = Math.max(1, Math.round(h * scale));
                                                Bitmap scaled = Bitmap.createScaledBitmap(sw, tw, th, true);
                                                if (scaled != sw) {
                                                    sw.recycle();
                                                }
                                                ref.set(scaled);
                                            } else {
                                                ref.set(sw);
                                            }
                                        }
                                    }
                                }
                            } catch (Exception ignored) {
                            } finally {
                                if (wrapped != null) {
                                    try {
                                        wrapped.recycle();
                                    } catch (Exception ignored) {
                                    }
                                }
                                if (hw != null) {
                                    try {
                                        hw.close();
                                    } catch (Exception ignored) {
                                    }
                                }
                                latch.countDown();
                            }
                        }

                        @Override
                        public void onFailure(int errorCode) {
                            latch.countDown();
                        }
                    }
            );
            latch.await(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (Exception ignored) {
        }
        return ref.get();
    }
}
