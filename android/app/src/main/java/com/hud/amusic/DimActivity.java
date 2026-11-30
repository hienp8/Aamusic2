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
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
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
 * capture is running. Closes automatically when the device is unlocked, when leaving the screen,
 * or when Android Auto disconnects.
 */
public class DimActivity extends AppCompatActivity {

    public static final String ACTION_FINISH_DIM = "com.hud.amusic.ACTION_FINISH_DIM";

    private static volatile boolean sVisible = false;
    private static volatile boolean sAutoMode = false;
    private static volatile boolean sCloseRequested = false;
    private static volatile long sManualDismissAtMs = 0L;
    private static volatile WeakReference<DimActivity> sInstanceRef = null;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean autoMode = false;
    private boolean sawKeyguardLocked = false;
    private boolean receiverRegistered = false;

    private final BroadcastReceiver dimReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            String act = intent.getAction();
            if (Intent.ACTION_USER_PRESENT.equals(act) || ACTION_FINISH_DIM.equals(act)) {
                if (Intent.ACTION_USER_PRESENT.equals(act)) {
                    sManualDismissAtMs = 0L;
                }
                finishAndRemoveTaskSafely();
            }
        }
    };

    private final Runnable autoWatchdog = new Runnable() {
        @Override
        public void run() {
            if (isFinishing() || isDestroyed()) return;
            if (sCloseRequested) {
                finishAndRemoveTaskSafely();
                return;
            }
            if (autoMode && !HudCaptureManager.get(getApplicationContext()).isCapturing()) {
                finishAndRemoveTaskSafely();
                return;
            }
            if (checkUnlockedTransition()) {
                sManualDismissAtMs = 0L;
                finishAndRemoveTaskSafely();
                return;
            }
            handler.postDelayed(this, 300L);
        }
    };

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

    public static void prepareShow() {
        sCloseRequested = false;
    }

    public static void requestCloseAndFinish(Context ctx) {
        sCloseRequested = true;
        finishIfRunning();
        if (ctx != null) {
            try {
                Intent i = new Intent(ACTION_FINISH_DIM);
                i.setPackage(ctx.getPackageName());
                ctx.sendBroadcast(i);
            } catch (Throwable ignored) {
            }
        }
    }

    public static void finishIfRunning() {
        sCloseRequested = true;
        WeakReference<DimActivity> ref = sInstanceRef;
        DimActivity act = ref != null ? ref.get() : null;
        if (act != null && !act.isFinishing() && !act.isDestroyed()) {
            act.runOnUiThread(() -> {
                if (!act.isFinishing() && !act.isDestroyed()) {
                    act.finishAndRemoveTaskSafely();
                }
            });
        }
    }

    public static void finishIfAuto() {
        if (!sAutoMode) return;
        finishIfRunning();
    }

    private boolean isKeyguardCurrentlyLocked() {
        try {
            KeyguardManager km = (KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
            return km != null && km.isKeyguardLocked();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private boolean checkUnlockedTransition() {
        boolean lockedNow = isKeyguardCurrentlyLocked();
        if (lockedNow) {
            sawKeyguardLocked = true;
            return false;
        }
        return sawKeyguardLocked;
    }

    private void finishAndRemoveTaskSafely() {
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
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            try {
                finishAndRemoveTask();
                return;
            } catch (Throwable ignored) {
            }
        }
        finish();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        sInstanceRef = new WeakReference<>(this);
        autoMode = getIntent() != null && getIntent().getBooleanExtra("auto", false);
        sAutoMode = autoMode;

        if (sCloseRequested) {
            finishAndRemoveTaskSafely();
            return;
        }
        if (isKeyguardCurrentlyLocked()) {
            sawKeyguardLocked = true;
        }

        try {
            IntentFilter filter = new IntentFilter();
            filter.addAction(Intent.ACTION_USER_PRESENT);
            filter.addAction(ACTION_FINISH_DIM);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(dimReceiver, filter, Context.RECEIVER_EXPORTED);
            } else {
                registerReceiver(dimReceiver, filter);
            }
            receiverRegistered = true;
        } catch (Throwable ignored) {
        }

        applyKeepAwakeWindowFlags();

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        root.setClickable(true);
        root.setLongClickable(true);

        TextView hint = new TextView(this);
        hint.setText("Amusic HUD\nChạm 2 lần hoặc giữ để thoát");
        hint.setTextColor(0xFF262626);
        hint.setTextSize(13f);
        hint.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
        );
        root.addView(hint, lp);

        GestureDetector gd = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDoubleTap(MotionEvent e) {
                sManualDismissAtMs = System.currentTimeMillis();
                finishAndRemoveTaskSafely();
                return true;
            }

            @Override
            public void onLongPress(MotionEvent e) {
                sManualDismissAtMs = System.currentTimeMillis();
                finishAndRemoveTaskSafely();
            }
        });
        root.setOnTouchListener((v, event) -> {
            gd.onTouchEvent(event);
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
        if (sCloseRequested) {
            finishAndRemoveTaskSafely();
            return;
        }
        if (isKeyguardCurrentlyLocked()) {
            sawKeyguardLocked = true;
        }
        applyKeepAwakeWindowFlags();
        hideSystemBars();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (sCloseRequested || checkUnlockedTransition()) {
            if (checkUnlockedTransition()) {
                sManualDismissAtMs = 0L;
            }
            finishAndRemoveTaskSafely();
            return;
        }
        sVisible = true;
        sAutoMode = autoMode;
        sInstanceRef = new WeakReference<>(this);
        applyKeepAwakeWindowFlags();
        hideSystemBars();
        handler.removeCallbacks(autoWatchdog);
        handler.postDelayed(autoWatchdog, 300L);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            if (sCloseRequested || checkUnlockedTransition()) {
                if (checkUnlockedTransition()) {
                    sManualDismissAtMs = 0L;
                }
                finishAndRemoveTaskSafely();
            }
        }
    }

    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (!isFinishing() && !isDestroyed()) {
            sManualDismissAtMs = System.currentTimeMillis();
            finishAndRemoveTaskSafely();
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
        sVisible = false;
        if (receiverRegistered) {
            try {
                unregisterReceiver(dimReceiver);
            } catch (Throwable ignored) {
            }
            receiverRegistered = false;
        }
        WeakReference<DimActivity> ref = sInstanceRef;
        if (ref != null && ref.get() == this) {
            sInstanceRef = null;
        }
        super.onDestroy();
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
