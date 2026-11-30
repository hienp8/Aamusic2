package com.hud.amusic;

import android.content.Intent;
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

    private final Runnable autoWatchdog = new Runnable() {
        @Override
        public void run() {
            if (isFinishing() || isDestroyed()) return;
            if (autoMode && !HudCaptureManager.get(getApplicationContext()).isCapturing()) {
                finish();
                return;
            }
            handler.postDelayed(this, 1500L);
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

    public static void finishIfRunning() {
        WeakReference<DimActivity> ref = sInstanceRef;
        DimActivity act = ref != null ? ref.get() : null;
        if (act != null && !act.isFinishing() && !act.isDestroyed()) {
            act.runOnUiThread(() -> {
                if (!act.isFinishing() && !act.isDestroyed()) {
                    act.finish();
                }
            });
        }
    }

    public static void finishIfAuto() {
        if (!sAutoMode) return;
        finishIfRunning();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        autoMode = getIntent() != null && getIntent().getBooleanExtra("auto", false);
        applyKeepAwakeWindowFlags();

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        root.setClickable(true);
        root.setLongClickable(true);

        TextView hint = new TextView(this);
        hint.setText("Amusic HUD\nGiữ lâu để thoát");
        hint.setTextColor(0xFF262626);
        hint.setTextSize(13f);
        hint.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
        );
        root.addView(hint, lp);

        root.setOnLongClickListener(v -> {
            sManualDismissAtMs = System.currentTimeMillis();
            finish();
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
        applyKeepAwakeWindowFlags();
        hideSystemBars();
    }

    @Override
    protected void onResume() {
        super.onResume();
        sVisible = true;
        sAutoMode = autoMode;
        sInstanceRef = new WeakReference<>(this);
        applyKeepAwakeWindowFlags();
        hideSystemBars();
        handler.removeCallbacks(autoWatchdog);
        handler.postDelayed(autoWatchdog, 1500L);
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
