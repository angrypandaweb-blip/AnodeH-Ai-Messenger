package com.anodeh.messenger;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.webkit.WebView;

import androidx.activity.OnBackPressedCallback;

import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {
    @Override
    public void onCreate(Bundle savedInstanceState) {
        registerPlugin(AnodehNativePlugin.class);
        super.onCreate(savedInstanceState);

        // Phone back button: go one step back inside AnodeH; on the main chat list, hide the app (like WhatsApp).
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                WebView wv = getBridge() != null ? getBridge().getWebView() : null;
                if (wv == null) { moveTaskToBack(true); return; }
                wv.evaluateJavascript("(function(){try{return window.__anodehBack?window.__anodehBack():false}catch(e){return false}})()",
                        v -> { if (!"true".equals(v)) moveTaskToBack(true); });
            }
        });

        handleAuthLink(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleAuthLink(intent);
    }

    /** anodeh://auth?idt=... comes back from Google sign-in in Chrome. */
    private void handleAuthLink(Intent intent) {
        if (intent == null) return;
        Uri u = intent.getData();
        if (u == null || !"anodeh".equals(u.getScheme()) || !"auth".equals(u.getHost())) return;
        String t = u.getQueryParameter("idt");
        if (t == null || !t.matches("[A-Za-z0-9._\\-]+")) return;
        final String js = "(function(t){if(window.__anodehGoogleToken)window.__anodehGoogleToken(t);else window.__anodehPendingToken=t;})('" + t + "')";
        WebView wv = getBridge() != null ? getBridge().getWebView() : null;
        if (wv != null) wv.postDelayed(() -> wv.evaluateJavascript(js, null), 400);
    }
}
