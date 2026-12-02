package com.anodeh.messenger;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;

import androidx.core.app.NotificationCompat;

import com.google.firebase.messaging.FirebaseMessagingService;
import com.google.firebase.messaging.RemoteMessage;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Rings for calls, pops up messages and sounds the SOS alarm even when AnodeH is closed or the phone is locked. */
public class AnodehMessagingService extends FirebaseMessagingService {

    public static final String CHANNEL = "anodeh_calls_v1";
    public static final int NOTIF_ID = 7001;
    public static final String MSG_CHANNEL = "anodeh_messages_v1";
    public static final String SOS_CHANNEL = "anodeh_sos_siren_v2";
    public static final int SOS_ID = 7002;
    static final Map<String, List<String[]>> history = new HashMap<>(); // chatId → recent lines for the notification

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
        if ("sos".equals(type)) { if (!MainActivity.inForeground) showSos(nm, d); return; } // the open app sounds the alarm itself
        if ("msg".equals(type)) { if (!MainActivity.inForeground) showMsg(nm, d); return; }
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

    static void ensureMsgChannels(android.content.Context ctx) {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager) ctx.getSystemService(NOTIFICATION_SERVICE);
        if (nm.getNotificationChannel(MSG_CHANNEL) == null) {
            NotificationChannel ch = new NotificationChannel(MSG_CHANNEL, "Messages", NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription("New chat messages");
            ch.enableVibration(true);
            ch.setVibrationPattern(new long[]{0, 120, 80, 120});
            ch.setShowBadge(true);
            nm.createNotificationChannel(ch);
        }
        if (nm.getNotificationChannel("anodeh_sos_alarm_v1") != null) nm.deleteNotificationChannel("anodeh_sos_alarm_v1");
        if (nm.getNotificationChannel(SOS_CHANNEL) == null) {
            NotificationChannel ch = new NotificationChannel(SOS_CHANNEL, "SOS emergency alarm", NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription("Loud alarm when someone sends you an SOS");
            ch.setSound(sirenUri(ctx), new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build());
            ch.enableVibration(true);
            ch.setVibrationPattern(new long[]{0, 900, 200, 900, 200, 900, 200, 900});
            ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            ch.setBypassDnd(true);
            nm.createNotificationChannel(ch);
        }
    }

    /** The built-in AnodeH emergency siren (res/raw/sos_siren.ogg), or the phone's alarm sound if it is missing. */
    static Uri sirenUri(android.content.Context ctx) {
        int id = ctx.getResources().getIdentifier("sos_siren", "raw", ctx.getPackageName());
        if (id != 0) return Uri.parse("android.resource://" + ctx.getPackageName() + "/" + id);
        return alarmUri();
    }

    static Uri alarmUri() {
        Uri u = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM);
        if (u == null) u = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE);
        return u;
    }

    /** Turn the alarm volume all the way up (remembering the old level so the app can put it back). */
    static void maxAlarmVolume(android.content.Context ctx) {
        try {
            AudioManager am = (AudioManager) ctx.getSystemService(AUDIO_SERVICE);
            android.content.SharedPreferences sp = ctx.getSharedPreferences("anodeh", MODE_PRIVATE);
            if (sp.getInt("sosPrevVol", -1) < 0) sp.edit().putInt("sosPrevVol", am.getStreamVolume(AudioManager.STREAM_ALARM)).apply();
            am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0);
        } catch (Exception ignored) { }
    }

    private PendingIntent openIntent(String action, String key, String value, int req) {
        Intent open = new Intent(this, MainActivity.class)
                .setAction(action)
                .putExtra(key, value)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        return PendingIntent.getActivity(this, req, open, flags);
    }

    private void showSos(NotificationManager nm, Map<String, String> d) {
        ensureMsgChannels(this);
        maxAlarmVolume(this);
        String title = d.get("title") == null ? "🆘 SOS" : d.get("title");
        String body = d.get("body") == null ? "Someone needs help now" : d.get("body");
        PendingIntent pi = openIntent("anodeh.SOS", "chatId", d.get("chatId"), 3);
        NotificationCompat.Builder b = new NotificationCompat.Builder(this, SOS_CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_warning)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(body))
                .setColor(0xFFC62828).setColorized(true)
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setSound(sirenUri(this), AudioManager.STREAM_ALARM)
                .setVibrate(new long[]{0, 900, 200, 900, 200, 900, 200, 900})
                .setFullScreenIntent(pi, true)
                .setContentIntent(pi)
                .addAction(android.R.drawable.stat_sys_warning, "🆘 Open SOS", pi)
                .setOngoing(true)
                .setAutoCancel(true)
                .setTimeoutAfter(10 * 60 * 1000)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC);
        Notification n = b.build();
        n.flags |= Notification.FLAG_INSISTENT; // keeps sounding until it is opened
        nm.notify(SOS_ID, n);
    }

    private void showMsg(NotificationManager nm, Map<String, String> d) {
        ensureMsgChannels(this);
        String chatId = d.get("chatId") == null ? "" : d.get("chatId");
        String title = d.get("title") == null ? "AnodeH" : d.get("title");
        String body = d.get("body") == null ? "New message" : d.get("body");
        List<String[]> lines;
        synchronized (history) {
            lines = history.get(chatId);
            if (lines == null) { lines = new ArrayList<>(); history.put(chatId, lines); }
            lines.add(new String[]{title, body});
            while (lines.size() > 7) lines.remove(0);
            lines = new ArrayList<>(lines);
        }
        NotificationCompat.InboxStyle st = new NotificationCompat.InboxStyle().setBigContentTitle(title);
        for (String[] l : lines) st.addLine(l[1]);
        if (lines.size() > 1) st.setSummaryText(lines.size() + " new messages");
        NotificationCompat.Builder b = new NotificationCompat.Builder(this, MSG_CHANNEL)
                .setSmallIcon(android.R.drawable.stat_notify_chat)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(st)
                .setNumber(lines.size())
                .setColor(0xFF2FD5C2)
                .setPriority("1".equals(d.get("urgent")) ? NotificationCompat.PRIORITY_MAX : NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setDefaults(NotificationCompat.DEFAULT_ALL)
                .setContentIntent(openIntent("anodeh.OPEN", "chatId", chatId, 100 + (chatId.hashCode() & 0xffff)))
                .setAutoCancel(true)
                .setGroup("anodeh_msgs")
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(new NotificationCompat.Builder(this, MSG_CHANNEL)
                        .setSmallIcon(android.R.drawable.stat_notify_chat)
                        .setContentTitle("AnodeH")
                        .setContentText(lines.size() > 1 ? lines.size() + " new messages" : "New message").build());
        nm.notify("chat:" + chatId, 7100, b.build());
    }

    /** Opening the app clears the message pop-ups (like WhatsApp). */
    static void clearMessages(android.content.Context ctx) {
        synchronized (history) { history.clear(); }
        NotificationManager nm = (NotificationManager) ctx.getSystemService(NOTIFICATION_SERVICE);
        try {
            if (Build.VERSION.SDK_INT >= 23) for (android.service.notification.StatusBarNotification s : nm.getActiveNotifications())
                if (s.getTag() != null && s.getTag().startsWith("chat:")) nm.cancel(s.getTag(), s.getId());
        } catch (Exception ignored) { }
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
