package com.hud.amusic;

import android.os.Bundle;
import android.webkit.WebSettings;
import android.webkit.WebView;
import androidx.activity.OnBackPressedCallback;
import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {
    @Override
    public void onCreate(Bundle savedInstanceState) {
        registerPlugin(LocalMusicPlugin.class);
        registerPlugin(ScreenCapturePlugin.class);
        registerPlugin(AndroidAutoPlugin.class);
        registerPlugin(OnlineMusicPlugin.class);
        super.onCreate(savedInstanceState);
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
}
