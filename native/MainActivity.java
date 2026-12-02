package com.anodeh.messenger;

import android.app.NotificationManager;
import android.content.Intent;
import android.os.Build;
import android.database.Cursor;
import android.provider.OpenableColumns;
import android.util.Base64;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import android.net.Uri;
import android.os.Bundle;
import android.webkit.WebView;

import androidx.activity.OnBackPressedCallback;

import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {
    public static volatile boolean inForeground = false;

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
        handleCall(getIntent());
        handleOpen(getIntent());
        handleShare(getIntent());
        AnodehMessagingService.ensureChannel(this);
        AnodehMessagingService.ensureMsgChannels(this);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 41);
        }
        askFullScreen();
    }

    /** Android 14+: incoming calls only pop up over the lock screen if "full screen notifications" is allowed for AnodeH. */
    private void askFullScreen() {
        if (Build.VERSION.SDK_INT < 34) return;
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm.canUseFullScreenIntent()) return;
        android.content.SharedPreferences sp = getSharedPreferences("anodeh", MODE_PRIVATE);
        int asked = sp.getInt("fsAsked", 0);
        if (asked >= 3) return;
        sp.edit().putInt("fsAsked", asked + 1).apply();
        new android.app.AlertDialog.Builder(this)
                .setTitle("Show incoming calls")
                .setMessage("So AnodeH calls pop up on your screen (even when it's locked), allow \"full screen notifications\" on the next page.")
                .setPositiveButton("Allow", (d, w) -> {
                    try {
                        startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:" + getPackageName())));
                    } catch (Exception e) {
                        startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())));
                    }
                })
                .setNegativeButton("Later", null)
                .show();
    }

    @Override
    public void onResume() { super.onResume(); inForeground = true; AnodehMessagingService.clearMessages(this); }

    @Override
    public void onPause() { super.onPause(); inForeground = false; }

    /** Opened from the incoming-call notification: show AnodeH's answer screen, even on the lock screen. */
    private void handleCall(Intent intent) {
        if (intent == null || !"anodeh.CALL".equals(intent.getAction())) return;
        String id = intent.getStringExtra("callId");
        ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).cancel(AnodehMessagingService.NOTIF_ID);
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true); }
        if (id == null || !id.matches("[A-Za-z0-9_-]+")) return;
        final String js = "(function(i){if(window.__anodehIncoming)window.__anodehIncoming(i);else window.__anodehPendingCall=i;})('" + id + "')";
        WebView wv = getBridge() != null ? getBridge().getWebView() : null;
        if (wv != null) { wv.postDelayed(() -> wv.evaluateJavascript(js, null), 600); wv.postDelayed(() -> wv.evaluateJavascript(js, null), 2500); }
    }

    @Override
    public void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleAuthLink(intent);
        handleCall(intent);
        handleOpen(intent);
        handleShare(intent);
    }

    /** Tapped a message or SOS pop-up: open that chat. SOS also wakes the screen over the lock screen; the app keeps the alarm going until someone responds. */
    private void handleOpen(Intent intent) {
        if (intent == null) return;
        String act = intent.getAction();
        boolean sos = "anodeh.SOS".equals(act);
        if (!sos && !"anodeh.OPEN".equals(act)) return;
        if (sos) {
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).cancel(AnodehMessagingService.SOS_ID);
            if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true); }
        }
        String id = intent.getStringExtra("chatId");
        setIntent(new Intent(Intent.ACTION_MAIN));
        if (id == null || !id.matches("[A-Za-z0-9_-]+")) return;
        final String js = "(function(i){if(window.__anodehOpenChat)window.__anodehOpenChat(i);else window.__anodehPendingChat=i;})('" + id + "')";
        WebView wv = getBridge() != null ? getBridge().getWebView() : null;
        if (wv != null) { wv.postDelayed(() -> wv.evaluateJavascript(js, null), 700); wv.postDelayed(() -> wv.evaluateJavascript(js, null), 3000); }
    }

    /** "Share" from other apps or Chrome: text, links, photos, videos and files. */
    private void handleShare(Intent intent) {
        if (intent == null) return;
        String act = intent.getAction();
        if (!Intent.ACTION_SEND.equals(act) && !Intent.ACTION_SEND_MULTIPLE.equals(act)) return;
        final Intent in = intent;
        new Thread(() -> {
            try {
                JSONObject p = new JSONObject();
                String subject = in.getStringExtra(Intent.EXTRA_SUBJECT);
                CharSequence text = in.getCharSequenceExtra(Intent.EXTRA_TEXT);
                if (subject != null) p.put("title", subject);
                if (text != null) p.put("text", text.toString());
                ArrayList<Uri> uris = new ArrayList<>();
                if (Intent.ACTION_SEND.equals(in.getAction())) {
                    Uri u = in.getParcelableExtra(Intent.EXTRA_STREAM);
                    if (u != null) uris.add(u);
                } else {
                    ArrayList<Uri> list = in.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
                    if (list != null) uris.addAll(list);
                }
                JSONArray files = new JSONArray();
                for (int i = 0; i < uris.size() && i < 5; i++) {
                    Uri u = uris.get(i);
                    String type = getContentResolver().getType(u);
                    String name = "shared";
                    long size = 0;
                    try (Cursor c = getContentResolver().query(u, null, null, null, null)) {
                        if (c != null && c.moveToFirst()) {
                            int ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME), si = c.getColumnIndex(OpenableColumns.SIZE);
                            if (ni >= 0) name = c.getString(ni);
                            if (si >= 0) size = c.getLong(si);
                        }
                    } catch (Exception ignored) { }
                    if (size > 15L * 1024 * 1024) continue;
                    try (InputStream is = getContentResolver().openInputStream(u)) {
                        if (is == null) continue;
                        ByteArrayOutputStream bo = new ByteArrayOutputStream();
                        byte[] buf = new byte[65536]; int n;
                        while ((n = is.read(buf)) > 0) { bo.write(buf, 0, n); if (bo.size() > 15 * 1024 * 1024) break; }
                        JSONObject f = new JSONObject();
                        f.put("name", name);
                        f.put("type", type == null ? "application/octet-stream" : type);
                        f.put("data", Base64.encodeToString(bo.toByteArray(), Base64.NO_WRAP));
                        files.put(f);
                    }
                }
                p.put("files", files);
                p.put("id", System.currentTimeMillis());
                final String js = "(function(p){if(window.__anodehShare)window.__anodehShare(p);else window.__anodehPendingShare=p;})(" + p.toString() + ")";
                runOnUiThread(() -> {
                    WebView wv = getBridge() != null ? getBridge().getWebView() : null;
                    if (wv != null) for (long d : new long[]{900, 3000, 6500}) wv.postDelayed(() -> wv.evaluateJavascript(js, null), d);
                });
            } catch (Exception ignored) { }
        }).start();
        setIntent(new Intent(Intent.ACTION_MAIN));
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
        if (wv != null) for (long d : new long[]{400, 2500, 6000}) wv.postDelayed(() -> wv.evaluateJavascript(js, null), d);
    }
}
