package com.hud.amusic;

import android.os.Bundle;
import android.webkit.WebSettings;
import android.webkit.WebView;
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
    }
}
