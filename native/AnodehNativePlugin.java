package com.anodeh.messenger;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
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

    @Override
    public void load() {
        audio = (AudioManager) getContext().getSystemService(Context.AUDIO_SERVICE);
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
