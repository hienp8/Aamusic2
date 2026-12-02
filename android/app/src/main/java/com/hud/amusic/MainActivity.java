package com.hud.amusic;

import android.Manifest;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.webkit.WebSettings;
import android.webkit.WebView;
import androidx.activity.OnBackPressedCallback;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import com.getcapacitor.BridgeActivity;
import java.lang.ref.WeakReference;

public class MainActivity extends BridgeActivity {
    private static final int REQ_POST_NOTIFICATIONS = 2101;
    private static volatile WeakReference<MainActivity> sActiveRef = null;

    public static void finishIfRunning() {
        WeakReference<MainActivity> ref = sActiveRef;
        MainActivity act = ref != null ? ref.get() : null;
        if (act != null && !act.isFinishing() && !act.isDestroyed()) {
            act.runOnUiThread(() -> {
                if (!act.isFinishing() && !act.isDestroyed()) {
                    try {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                            act.finishAndRemoveTask();
                        } else {
                            act.finish();
                        }
                    } catch (Throwable ignored) {
                        try {
                            act.finish();
                        } catch (Throwable ignored2) {
                        }
                    }
                }
            });
        }
    }

    @Override
    public void onCreate(Bundle savedInstanceState) {
        sActiveRef = new WeakReference<>(this);
        registerPlugin(LocalMusicPlugin.class);
        registerPlugin(ScreenCapturePlugin.class);
        registerPlugin(AndroidAutoPlugin.class);
        registerPlugin(OnlineMusicPlugin.class);
        super.onCreate(savedInstanceState);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            try {
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) {
                    ActivityCompat.requestPermissions(
                            this,
                            new String[]{Manifest.permission.POST_NOTIFICATIONS},
                            REQ_POST_NOTIFICATIONS
                    );
                }
            } catch (Throwable ignored) {
            }
        }
        try {
            if (this.bridge != null) {
                WebView wv = this.bridge.getWebView();
                if (wv != null) {
                    WebSettings ws = wv.getSettings();
                    ws.setMediaPlaybackRequiresUserGesture(false);
                }
            }
        } catch (Exception ignored) {
        }

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                WebView wv = bridge != null ? bridge.getWebView() : null;
                if (wv == null) {
                    moveTaskToBack(true);
                    return;
                }
                wv.evaluateJavascript(
                        "(function(){try{return !!(window.__amusicHandleBack && window.__amusicHandleBack());}catch(e){return false;}})()",
                        val -> {
                            if (!"true".equals(val)) {
                                moveTaskToBack(true);
                            }
                        }
                );
            }
        });
    }

    @Override
    public void onDestroy() {
        WeakReference<MainActivity> ref = sActiveRef;
        if (ref != null && ref.get() == this) {
            sActiveRef = null;
        }
        super.onDestroy();
    }
}
