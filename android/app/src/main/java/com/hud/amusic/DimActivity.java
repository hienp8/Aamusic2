package com.hud.amusic;

import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import java.lang.ref.WeakReference;

/**
 * Pure-black AMOLED keep-awake overlay shown over the lockscreen while HUD virtual-display
 * capture is running. On Samsung One UI / Android 14-16, virtual displays created without a
 * dedicated VirtualDevice power group share Display Group 0 with the built-in screen and enter
 * DOZE/OFF whenever Display 0 turns off. Keeping Display 0 ON with a pure-black lowest-brightness
 * overlay preserves virtual display rendering while keeping the device locked and saving AMOLED power.
 */
public class DimActivity extends AppCompatActivity {

    private static volatile boolean sVisible = false;
    private static volatile boolean sAutoMode = false;
    private static volatile long sManualDismissAtMs = 0L;
    private static volatile WeakReference<DimActivity> sInstanceRef = null;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean autoMode = false;
    private boolean sawKeyguardLocked = false;
    private boolean unlockReceiverRegistered = false;
    private long lastTapMs = 0L;

    private final BroadcastReceiver unlockReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            if (Intent.ACTION_USER_PRESENT.equals(intent.getAction()) && autoMode) {
                dismissCleanly();
            }
        }
    };

    private boolean shouldStayAlive() {
        if (!autoMode) return true;
        if (!HudCaptureManager.get(getApplicationContext()).isCapturing()) return false;
        AutoBridge.StateSnapshot st = AutoBridge.get().getPlaybackCopy();
        return AutoBridge.get().isAaConnected() || st.capAlways;
    }

    private final Runnable autoWatchdog = new Runnable() {
        @Override
        public void run() {
            if (isFinishing() || isDestroyed()) return;
            if (!shouldStayAlive()) {
                dismissCleanly();
                return;
            }
            if (autoMode) {
                try {
                    KeyguardManager km = (KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
                    if (km != null) {
                        if (km.isKeyguardLocked()) {
                            sawKeyguardLocked = true;
                        } else if (sawKeyguardLocked) {
                            dismissCleanly();
                            return;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            handler.postDelayed(this, 350L);
        }
    };

    private void dismissCleanly() {
        sVisible = false;
        handler.removeCallbacks(autoWatchdog);
        try {
            Window w = getWindow();
            if (w != null) {
                w.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                WindowManager.LayoutParams attrs = w.getAttributes();
                attrs.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;
                w.setAttributes(attrs);
            }
        } catch (Throwable ignored) {
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                finishAndRemoveTask();
            } else {
                finish();
            }
        } catch (Throwable ignored) {
            try {
                finish();
            } catch (Throwable ignored2) {
            }
        }
    }

    public static boolean isVisible() {
        return sVisible;
    }

    public static boolean isRecentlyDismissed(long windowMs) {
        long t = sManualDismissAtMs;
        return t > 0L && (System.currentTimeMillis() - t) < windowMs;
    }

    public static void clearManualDismiss() {
        sManualDismissAtMs = 0L;
    }

    public static void finishIfRunning() {
        sVisible = false;
        WeakReference<DimActivity> ref = sInstanceRef;
        DimActivity act = ref != null ? ref.get() : null;
        if (act != null && !act.isFinishing() && !act.isDestroyed()) {
            act.runOnUiThread(() -> {
                if (!act.isFinishing() && !act.isDestroyed()) {
                    act.dismissCleanly();
                }
            });
        }
    }

    public static void finishIfAuto() {
        WeakReference<DimActivity> ref = sInstanceRef;
        DimActivity act = ref != null ? ref.get() : null;
        if (act == null) return;
        if (!sAutoMode && !act.autoMode) return;
        finishIfRunning();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        autoMode = getIntent() != null && getIntent().getBooleanExtra("auto", false);
        sAutoMode = autoMode;
        if (!shouldStayAlive()) {
            dismissCleanly();
            return;
        }
        sInstanceRef = new WeakReference<>(this);
        registerUnlockReceiver();
        applyKeepAwakeWindowFlags();

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        root.setClickable(true);
        root.setLongClickable(true);

        TextView hint = new TextView(this);
        hint.setText("Amusic HUD\nChạm 2 lần hoặc giữ lâu để thoát");
        hint.setTextColor(0xFF4A4A4A);
        hint.setTextSize(13f);
        hint.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
        );
        root.addView(hint, lp);

        root.setOnClickListener(v -> {
            long now = System.currentTimeMillis();
            if (now - lastTapMs <= 450L) {
                lastTapMs = 0L;
                sManualDismissAtMs = now;
                dismissCleanly();
            } else {
                lastTapMs = now;
            }
        });

        root.setOnLongClickListener(v -> {
            sManualDismissAtMs = System.currentTimeMillis();
            dismissCleanly();
            return true;
        });

        setContentView(root);
        hideSystemBars();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null) {
            autoMode = intent.getBooleanExtra("auto", autoMode);
            sAutoMode = autoMode;
        }
        if (!shouldStayAlive()) {
            dismissCleanly();
            return;
        }
        applyKeepAwakeWindowFlags();
        hideSystemBars();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!shouldStayAlive()) {
            dismissCleanly();
            return;
        }
        sVisible = true;
        sAutoMode = autoMode;
        sInstanceRef = new WeakReference<>(this);
        try {
            KeyguardManager km = (KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
            if (km != null) {
                if (km.isKeyguardLocked()) {
                    sawKeyguardLocked = true;
                } else if (sawKeyguardLocked && autoMode) {
                    dismissCleanly();
                    return;
                }
            }
        } catch (Throwable ignored) {
        }
        applyKeepAwakeWindowFlags();
        hideSystemBars();
        handler.removeCallbacks(autoWatchdog);
        handler.postDelayed(autoWatchdog, 350L);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && autoMode) {
            if (!shouldStayAlive()) {
                dismissCleanly();
                return;
            }
            try {
                KeyguardManager km = (KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
                if (km != null && sawKeyguardLocked && !km.isKeyguardLocked()) {
                    dismissCleanly();
                }
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (autoMode && !isFinishing() && !isDestroyed()) {
            dismissCleanly();
        }
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(autoWatchdog);
        sVisible = false;
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(autoWatchdog);
        unregisterUnlockReceiver();
        sVisible = false;
        WeakReference<DimActivity> ref = sInstanceRef;
        if (ref != null && ref.get() == this) {
            sInstanceRef = null;
        }
        super.onDestroy();
    }

    private void registerUnlockReceiver() {
        if (unlockReceiverRegistered) return;
        try {
            IntentFilter filter = new IntentFilter(Intent.ACTION_USER_PRESENT);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(unlockReceiver, filter, Context.RECEIVER_EXPORTED);
            } else {
                registerReceiver(unlockReceiver, filter);
            }
            unlockReceiverRegistered = true;
        } catch (Throwable ignored) {
        }
    }

    private void unregisterUnlockReceiver() {
        if (!unlockReceiverRegistered) return;
        unlockReceiverRegistered = false;
        try {
            unregisterReceiver(unlockReceiver);
        } catch (Throwable ignored) {
        }
    }

    @SuppressWarnings("deprecation")
    private void applyKeepAwakeWindowFlags() {
        Window w = getWindow();
        if (w == null) return;
        w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        } else {
            w.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                    | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        }
        WindowManager.LayoutParams attrs = w.getAttributes();
        attrs.screenBrightness = 0.01f;
        w.setAttributes(attrs);
    }

    private void hideSystemBars() {
        Window w = getWindow();
        if (w == null) return;
        WindowCompat.setDecorFitsSystemWindows(w, false);
        WindowInsetsControllerCompat controller = new WindowInsetsControllerCompat(w, w.getDecorView());
        controller.hide(WindowInsetsCompat.Type.systemBars());
        controller.setSystemBarsBehavior(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
    }
}
