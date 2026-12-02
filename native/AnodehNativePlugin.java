package com.anodeh.messenger;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.content.ContentValues;
import android.provider.MediaStore;
import android.util.Base64;
import androidx.core.content.FileProvider;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import android.content.pm.PackageManager;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.PowerManager;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import java.util.concurrent.Executor;

/** Earpiece / speaker during calls, screen-off at the ear, and fingerprint unlock for AnodeH. */
@CapacitorPlugin(name = "AnodehNative")
public class AnodehNativePlugin extends Plugin {

    private AudioManager audio;
    private PowerManager.WakeLock proximity;
    private boolean inCall = false;
    private boolean wantSpeaker = false;
    private Object deviceListener;

    private static volatile AnodehNativePlugin self;

    @Override
    public void load() {
        audio = (AudioManager) getContext().getSystemService(Context.AUDIO_SERVICE);
        self = this;
    }

    /* ---------- SOS alarm: fixed alarm sound, full alarm volume, works on silent ---------- */
    private android.media.MediaPlayer sosPlayer;

    @PluginMethod
    public void sosAlarm(PluginCall call) {
        boolean on = Boolean.TRUE.equals(call.getBoolean("on", false));
        Context ctx = getContext();
        ((android.app.NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE)).cancel(AnodehMessagingService.SOS_ID);
        android.content.SharedPreferences sp = ctx.getSharedPreferences("anodeh", Context.MODE_PRIVATE);
        if (on) {
            if (sosPlayer == null) {
                AnodehMessagingService.maxAlarmVolume(ctx);
                try {
                    sosPlayer = new android.media.MediaPlayer();
                    sosPlayer.setAudioAttributes(new android.media.AudioAttributes.Builder()
                            .setUsage(android.media.AudioAttributes.USAGE_ALARM)
                            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION).build());
                    sosPlayer.setDataSource(ctx, AnodehMessagingService.sirenUri(ctx));
                    sosPlayer.setLooping(true);
                    sosPlayer.prepare();
                    sosPlayer.start();
                } catch (Exception e) { try { if (sosPlayer != null) sosPlayer.release(); } catch (Exception ignored) { } sosPlayer = null; }
            }
        } else {
            try { if (sosPlayer != null) { sosPlayer.stop(); sosPlayer.release(); } } catch (Exception ignored) { }
            sosPlayer = null;
            int prev = sp.getInt("sosPrevVol", -1);
            if (prev >= 0) {
                try { audio.setStreamVolume(AudioManager.STREAM_ALARM, prev, 0); } catch (Exception ignored) { }
                sp.edit().remove("sosPrevVol").apply();
            }
        }
        call.resolve();
    }

    /* ---------- WhatsApp inbox (from WhatsApp notifications) ---------- */
    static void emitWa(org.json.JSONObject o) {
        AnodehNativePlugin p = self;
        if (p == null) return;
        try { p.notifyListeners("waMessage", JSObject.fromJSONObject(o)); } catch (Throwable ignored) { }
    }

    @PluginMethod
    public void waStatus(PluginCall call) {
        JSObject r = new JSObject();
        boolean available = false;
        try {
            getContext().getPackageManager().getServiceInfo(new android.content.ComponentName(getContext(), AnodehWhatsAppListener.class), 0);
            available = true;
        } catch (Exception ignored) { }
        r.put("available", available);
        r.put("enabled", available && AnodehWhatsAppListener.enabled(getContext()));
        call.resolve(r);
    }

    @PluginMethod
    public void waSettings(PluginCall call) {
        try {
            Intent i = new Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS);
            if (Build.VERSION.SDK_INT >= 30) {
                Intent d = new Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS);
                d.putExtra(android.provider.Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                        new android.content.ComponentName(getContext(), AnodehWhatsAppListener.class).flattenToString());
                d.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try { getContext().startActivity(d); call.resolve(); return; } catch (Exception ignored) { }
            }
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(i);
            call.resolve();
        } catch (Exception e) { call.reject("Could not open settings"); }
    }

    @PluginMethod
    public void waList(PluginCall call) {
        try {
            JSObject r = new JSObject();
            r.put("msgs", new com.getcapacitor.JSArray(AnodehWhatsAppListener.list(getContext())));
            call.resolve(r);
        } catch (Exception e) { call.reject("read failed"); }
    }

    @PluginMethod
    public void waReply(PluginCall call) {
        String chat = call.getString("chat"), text = call.getString("text");
        if (chat == null || text == null || text.trim().isEmpty()) { call.reject("empty"); return; }
        JSObject r = new JSObject();
        r.put("result", AnodehWhatsAppListener.reply(getContext(), chat, text));
        call.resolve(r);
    }

    @PluginMethod
    public void waClear(PluginCall call) {
        AnodehWhatsAppListener.clear(getContext());
        call.resolve();
    }

    @PluginMethod
    public void startCall(PluginCall call) {
        boolean video = Boolean.TRUE.equals(call.getBoolean("video", false));
        getActivity().runOnUiThread(() -> {
            inCall = true;
            wantSpeaker = video;
            audio.setMode(AudioManager.MODE_IN_COMMUNICATION);
            route(video);
            watchDevice();
            // The browser engine sometimes switches to the speaker when the call audio starts: put our choice back.
            android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
            for (long d : new long[]{600, 1500, 3000, 6000}) h.postDelayed(() -> { if (inCall) route(wantSpeaker); }, d);
            call.resolve();
        });
    }

    @PluginMethod
    public void setSpeaker(PluginCall call) {
        boolean on = Boolean.TRUE.equals(call.getBoolean("on", false));
        getActivity().runOnUiThread(() -> { wantSpeaker = on; if (inCall && audio.getMode() != AudioManager.MODE_IN_COMMUNICATION) audio.setMode(AudioManager.MODE_IN_COMMUNICATION); route(on); call.resolve(); });
    }

    @PluginMethod
    public void endCall(PluginCall call) {
        getActivity().runOnUiThread(() -> { stopCall(); call.resolve(); });
    }

    @PluginMethod
    public void getPushToken(PluginCall call) {
        try {
            com.google.firebase.messaging.FirebaseMessaging.getInstance().getToken().addOnCompleteListener(task -> {
                if (task.isSuccessful() && task.getResult() != null) {
                    JSObject r = new JSObject();
                    r.put("token", task.getResult());
                    call.resolve(r);
                } else {
                    call.reject("No push token");
                }
            });
        } catch (Throwable e) {
            call.reject("Push not set up (google-services.json missing)");
        }
    }

    private static String safeName(String n) {
        String s = n == null ? "file" : n.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
        return s.isEmpty() ? "file" : (s.length() > 80 ? s.substring(s.length() - 80) : s);
    }

    /** Open a document from a chat in the phone's own app (PDF viewer, Word, Excel…). */
    @PluginMethod
    public void openFile(PluginCall call) {
        String name = safeName(call.getString("name", "file"));
        String mime = call.getString("mime", "application/octet-stream");
        String data = call.getString("data");
        if (data == null) { call.reject("no data"); return; }
        new Thread(() -> {
            try {
                File dir = new File(getContext().getCacheDir(), "anodeh-files");
                dir.mkdirs();
                File f = new File(dir, name);
                try (FileOutputStream fo = new FileOutputStream(f)) { fo.write(Base64.decode(data, Base64.DEFAULT)); }
                Uri u = FileProvider.getUriForFile(getContext(), getContext().getPackageName() + ".fileprovider", f);
                Intent view = new Intent(Intent.ACTION_VIEW).setDataAndType(u, mime)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                Intent chooser = Intent.createChooser(view, "Open " + name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                getContext().startActivity(chooser);
                call.resolve();
            } catch (Exception e) {
                call.reject("No app on this phone can open this file");
            }
        }).start();
    }

    /** Save a photo, video or document into the phone's Downloads folder. */
    @PluginMethod
    public void saveFile(PluginCall call) {
        String name = safeName(call.getString("name", "file"));
        String mime = call.getString("mime", "application/octet-stream");
        String data = call.getString("data");
        if (data == null) { call.reject("no data"); return; }
        new Thread(() -> {
            try {
                byte[] bytes = Base64.decode(data, Base64.DEFAULT);
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues v = new ContentValues();
                    v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                    v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
                    v.put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/AnodeH");
                    Uri u = getContext().getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                    if (u == null) throw new Exception("no space");
                    try (OutputStream os = getContext().getContentResolver().openOutputStream(u)) { os.write(bytes); }
                } else {
                    File dir = new File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS), "AnodeH");
                    dir.mkdirs();
                    try (FileOutputStream fo = new FileOutputStream(new File(dir, name))) { fo.write(bytes); }
                }
                call.resolve();
            } catch (Exception e) {
                call.reject("Could not save the file");
            }
        }).start();
    }

    /* ---------- SOS readiness: which phone settings still block alarms ---------- */
    @PluginMethod
    public void sosStatus(PluginCall call) {
        Context ctx = getContext();
        AnodehMessagingService.ensureMsgChannels(ctx);
        android.app.NotificationManager nm = (android.app.NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        JSObject r = new JSObject();
        boolean notif = androidx.core.app.NotificationManagerCompat.from(ctx).areNotificationsEnabled();
        boolean sos = true;
        if (Build.VERSION.SDK_INT >= 26) {
            android.app.NotificationChannel ch = nm.getNotificationChannel(AnodehMessagingService.SOS_CHANNEL);
            sos = ch != null && ch.getImportance() >= android.app.NotificationManager.IMPORTANCE_HIGH;
        }
        boolean full = Build.VERSION.SDK_INT < 34 || nm.canUseFullScreenIntent();
        boolean battery = true;
        if (Build.VERSION.SDK_INT >= 23) {
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            battery = pm.isIgnoringBatteryOptimizations(ctx.getPackageName());
        }
        r.put("notifications", notif);
        r.put("sos", notif && sos);
        r.put("fullScreen", full);
        r.put("battery", battery);
        call.resolve(r);
    }

    @PluginMethod
    public void openSetting(PluginCall call) {
        Context ctx = getContext();
        String which = call.getString("which", "");
        String pkg = ctx.getPackageName();
        Intent i;
        if ("notifications".equals(which) && Build.VERSION.SDK_INT >= 26) {
            i = new Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, pkg);
        } else if ("sos".equals(which) && Build.VERSION.SDK_INT >= 26) {
            AnodehMessagingService.ensureMsgChannels(ctx);
            i = new Intent(android.provider.Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, pkg)
                    .putExtra(android.provider.Settings.EXTRA_CHANNEL_ID, AnodehMessagingService.SOS_CHANNEL);
        } else if ("fullScreen".equals(which) && Build.VERSION.SDK_INT >= 34) {
            i = new Intent(android.provider.Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:" + pkg));
        } else {
            // Battery: the app's info page, where "Battery → Unrestricted" is
            i = new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + pkg));
        }
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try { ctx.startActivity(i); }
        catch (Exception e) {
            Intent d = new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + pkg)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try { ctx.startActivity(d); } catch (Exception ignored) { }
        }
        call.resolve();
    }

    @PluginMethod
    public void openUrl(PluginCall call) {
        String url = call.getString("url");
        if (url == null) { call.reject("no url"); return; }
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try { i.setPackage("com.android.chrome"); getContext().startActivity(i); }
            catch (Exception noChrome) { i.setPackage(null); getContext().startActivity(i); }
            call.resolve();
        } catch (Exception e) {
            call.reject("Could not open the browser");
        }
    }

    private void watchDevice() {
        if (Build.VERSION.SDK_INT < 31 || deviceListener != null) return;
        AudioManager.OnCommunicationDeviceChangedListener l = device -> {
            if (!inCall || device == null) return;
            boolean isSpk = device.getType() == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER;
            if (isSpk != wantSpeaker) route(wantSpeaker);
        };
        audio.addOnCommunicationDeviceChangedListener(getContext().getMainExecutor(), l);
        deviceListener = l;
    }

    private void unwatchDevice() {
        if (Build.VERSION.SDK_INT >= 31 && deviceListener != null) {
            audio.removeOnCommunicationDeviceChangedListener((AudioManager.OnCommunicationDeviceChangedListener) deviceListener);
        }
        deviceListener = null;
    }

    @PluginMethod
    public void hasBiometric(PluginCall call) {
        JSObject r = new JSObject();
        r.put("value", canBiometric());
        call.resolve(r);
    }

    @PluginMethod
    public void biometric(PluginCall call) {
        getActivity().runOnUiThread(() -> {
            Executor ex = getContext().getMainExecutor();
            BiometricPrompt prompt = new BiometricPrompt.Builder(getActivity())
                    .setTitle("Open AnodeH")
                    .setSubtitle("Use your fingerprint or face")
                    .setNegativeButton("Cancel", ex, (d, w) -> answer(call, false))
                    .build();
            prompt.authenticate(new CancellationSignal(), ex, new BiometricPrompt.AuthenticationCallback() {
                @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) { answer(call, true); }
                @Override public void onAuthenticationError(int code, CharSequence msg) { answer(call, false); }
            });
        });
    }

    @Override
    protected void handleOnDestroy() {
        stopCall();
    }

    private void answer(PluginCall call, boolean ok) {
        JSObject r = new JSObject();
        r.put("ok", ok);
        call.resolve(r);
    }

    private boolean canBiometric() {
        if (Build.VERSION.SDK_INT >= 30) {
            BiometricManager bm = getContext().getSystemService(BiometricManager.class);
            return bm != null && bm.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK) == BiometricManager.BIOMETRIC_SUCCESS;
        }
        if (Build.VERSION.SDK_INT >= 29) {
            BiometricManager bm = getContext().getSystemService(BiometricManager.class);
            return bm != null && canAuthOld(bm);
        }
        return getContext().getPackageManager().hasSystemFeature(PackageManager.FEATURE_FINGERPRINT);
    }

    @SuppressWarnings("deprecation")
    private boolean canAuthOld(BiometricManager bm) {
        return bm.canAuthenticate() == BiometricManager.BIOMETRIC_SUCCESS;
    }

    private void route(boolean speaker) {
        if (Build.VERSION.SDK_INT >= 31) {
            AudioDeviceInfo pick = null, ear = null, spk = null;
            for (AudioDeviceInfo d : audio.getAvailableCommunicationDevices()) {
                int t = d.getType();
                if (t == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE) ear = d;
                else if (t == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) spk = d;
                else if (t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || t == AudioDeviceInfo.TYPE_WIRED_HEADSET
                        || t == AudioDeviceInfo.TYPE_USB_HEADSET || t == AudioDeviceInfo.TYPE_BLE_HEADSET) pick = d;
            }
            if (speaker) pick = spk; else if (pick == null) pick = ear;
            if (pick != null) audio.setCommunicationDevice(pick);
        } else {
            speakerOld(speaker);
        }
        setProximity(!speaker);
    }

    @SuppressWarnings("deprecation")
    private void speakerOld(boolean on) {
        audio.setSpeakerphoneOn(on);
    }

    private void stopCall() {
        inCall = false;
        unwatchDevice();
        try {
            if (Build.VERSION.SDK_INT >= 31) audio.clearCommunicationDevice(); else speakerOld(false);
            audio.setMode(AudioManager.MODE_NORMAL);
        } catch (Exception ignored) { }
        setProximity(false);
    }

    private void setProximity(boolean on) {
        try {
            PowerManager pm = (PowerManager) getContext().getSystemService(Context.POWER_SERVICE);
            if (on) {
                if (proximity == null && pm.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) {
                    proximity = pm.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "anodeh:call");
                }
                if (proximity != null && !proximity.isHeld()) proximity.acquire(2 * 60 * 60 * 1000L);
            } else if (proximity != null && proximity.isHeld()) {
                proximity.release();
            }
        } catch (Exception ignored) { }
    }
}
