package com.anodeh.messenger;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.RingtoneManager;
import android.os.Build;

import androidx.core.app.NotificationCompat;

import com.google.firebase.messaging.FirebaseMessagingService;
import com.google.firebase.messaging.RemoteMessage;

import java.util.Map;

/** Rings loudly for incoming AnodeH calls even when the app is closed or the phone is asleep. */
public class AnodehMessagingService extends FirebaseMessagingService {

    public static final String CHANNEL = "anodeh_calls_v1";
    public static final int NOTIF_ID = 7001;

    @Override
    public void onNewToken(String token) {
        getSharedPreferences("anodeh", MODE_PRIVATE).edit().putString("fcm", token).apply();
    }

    @Override
    public void onMessageReceived(RemoteMessage msg) {
        Map<String, String> d = msg.getData();
        String type = d.get("type");
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if ("cancel".equals(type)) { nm.cancel(NOTIF_ID); return; }
        if (!"call".equals(type)) return;
        if (MainActivity.inForeground) return; // the open app rings by itself
        String callId = d.get("callId");
        String name = d.get("name") == null ? "Someone" : d.get("name");
        boolean video = "1".equals(d.get("video"));
        showCall(nm, callId, name, video);
    }

    static void ensureChannel(android.content.Context ctx) {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager) ctx.getSystemService(NOTIFICATION_SERVICE);
        if (nm.getNotificationChannel(CHANNEL) != null) return;
        NotificationChannel ch = new NotificationChannel(CHANNEL, "Calls", NotificationManager.IMPORTANCE_HIGH);
        ch.setDescription("Incoming voice and video calls");
        ch.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
                new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build());
        ch.enableVibration(true);
        ch.setVibrationPattern(new long[]{0, 900, 700, 900, 700, 900});
        ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        nm.createNotificationChannel(ch);
    }

    private void showCall(NotificationManager nm, String callId, String name, boolean video) {
        ensureChannel(this);
        Intent open = new Intent(this, MainActivity.class)
                .setAction("anodeh.CALL")
                .putExtra("callId", callId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        PendingIntent pi = PendingIntent.getActivity(this, 1, open, flags);

        NotificationCompat.Builder b = new NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.sym_call_incoming)
                .setContentTitle(name)
                .setContentText(video ? "📹 Incoming video call · tap to answer" : "📞 Incoming voice call · tap to answer")
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE))
                .setVibrate(new long[]{0, 900, 700, 900, 700, 900})
                .setFullScreenIntent(pi, true)
                .setContentIntent(pi)
                .addAction(android.R.drawable.sym_call_incoming, video ? "📹 Answer" : "📞 Answer", pi)
                .setAutoCancel(true)
                .setOngoing(true)
                .setTimeoutAfter(45000)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC);
        Notification n = b.build();
        n.flags |= Notification.FLAG_INSISTENT; // keep ringing until answered, declined or 45 s
        nm.notify(NOTIF_ID, n);
    }
}
