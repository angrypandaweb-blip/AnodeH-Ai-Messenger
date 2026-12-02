package com.anodeh.messenger;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Parcelable;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.Map;

/**
 * Reads WhatsApp message notifications (the same way smartwatches do) so AnodeH can show them,
 * and keeps each chat's "Reply" button so AnodeH can answer through WhatsApp itself.
 * Only works after the user allows "Notification access" for AnodeH.
 */
public class AnodehWhatsAppListener extends NotificationListenerService {

    private static final String PREFS = "anodeh_wa";
    private static final int MAX = 400;
    /** Latest WhatsApp "Reply" action for each chat name. */
    static final Map<String, Notification.Action> replies = new HashMap<>();
    static final Map<String, String> replyApp = new HashMap<>();

    private static boolean isWa(String pkg) { return "com.whatsapp".equals(pkg) || "com.whatsapp.w4b".equals(pkg); }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        try { handle(sbn); } catch (Throwable ignored) { }
    }

    private void handle(StatusBarNotification sbn) throws Exception {
        if (!isWa(sbn.getPackageName())) return;
        Notification n = sbn.getNotification();
        if (n == null || (n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) return;
        Bundle ex = n.extras;
        if (ex == null) return;
        String app = "com.whatsapp.w4b".equals(sbn.getPackageName()) ? "wab" : "wa";

        CharSequence convT = ex.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE);
        CharSequence titleT = ex.getCharSequence(Notification.EXTRA_TITLE);
        boolean group = ex.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false) || convT != null;
        String chat = clean(convT != null ? convT : titleT);
        if (chat.isEmpty() || chat.equals("WhatsApp") || chat.equals("WhatsApp Business")) return;

        // Remember the Reply button for this chat
        if (n.actions != null) for (Notification.Action a : n.actions) {
            RemoteInput[] ri = a.getRemoteInputs();
            if (ri != null && ri.length > 0 && a.actionIntent != null) { replies.put(chat, a); replyApp.put(chat, app); break; }
        }

        JSONArray fresh = new JSONArray();
        Parcelable[] msgs = ex.getParcelableArray(Notification.EXTRA_MESSAGES);
        if (msgs != null && msgs.length > 0) {
            for (Parcelable p : msgs) {
                if (!(p instanceof Bundle)) continue;
                Bundle b = (Bundle) p;
                CharSequence text = b.getCharSequence("text");
                long at = b.getLong("time", sbn.getPostTime());
                CharSequence sender = b.getCharSequence("sender");
                Object person = b.get("sender_person");
                if (sender == null && android.os.Build.VERSION.SDK_INT >= 28 && person instanceof android.app.Person) sender = ((android.app.Person) person).getName();
                if (text == null) continue;
                String from = sender == null ? chat : sender.toString();
                fresh.put(msg(app, chat, from, text.toString(), at, false, group));
            }
        } else {
            CharSequence text = ex.getCharSequence(Notification.EXTRA_TEXT);
            if (text == null) return;
            String t = text.toString();
            if (t.matches("^\\d+ (new )?messages?( from \\d+ chats)?$") || t.startsWith("Checking for new messages")) return;
            String from = chat;
            // Group messages without MessagingStyle look like "Name: text"
            if (group) { int i = t.indexOf(": "); if (i > 0 && i < 40) { from = t.substring(0, i); t = t.substring(i + 2); } }
            fresh.put(msg(app, chat, from, t, sbn.getPostTime(), false, group));
        }
        JSONArray added = store(this, fresh);
        for (int i = 0; i < added.length(); i++) AnodehNativePlugin.emitWa(added.getJSONObject(i));
    }

    private static String clean(CharSequence c) {
        if (c == null) return "";
        return c.toString().replaceAll("\\s*\\(\\d+ (new )?messages?\\)$", "").replaceAll("\\s*\\u200e?\\d+ new messages?$", "").trim();
    }

    static JSONObject msg(String app, String chat, String from, String text, long at, boolean me, boolean group) throws Exception {
        JSONObject o = new JSONObject();
        o.put("id", app + ":" + Integer.toHexString((chat + "|" + from + "|" + text + "|" + at).hashCode()) + ":" + at);
        o.put("app", app); o.put("chat", chat); o.put("from", from); o.put("text", text);
        o.put("at", at); o.put("me", me); o.put("group", group);
        return o;
    }

    /** Adds new messages (skipping ones already stored) and returns the ones that were new. */
    static synchronized JSONArray store(Context ctx, JSONArray in) throws Exception {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, MODE_PRIVATE);
        JSONArray all = new JSONArray(sp.getString("msgs", "[]"));
        java.util.HashSet<String> have = new java.util.HashSet<>();
        for (int i = 0; i < all.length(); i++) have.add(all.getJSONObject(i).optString("id"));
        JSONArray added = new JSONArray();
        for (int i = 0; i < in.length(); i++) {
            JSONObject o = in.getJSONObject(i);
            if (have.add(o.getString("id"))) { all.put(o); added.put(o); }
        }
        if (added.length() == 0) return added;
        int start = Math.max(0, all.length() - MAX);
        JSONArray keep = new JSONArray();
        for (int i = start; i < all.length(); i++) keep.put(all.get(i));
        sp.edit().putString("msgs", keep.toString()).apply();
        return added;
    }

    static synchronized String list(Context ctx) {
        return ctx.getSharedPreferences(PREFS, MODE_PRIVATE).getString("msgs", "[]");
    }

    static synchronized void clear(Context ctx) {
        ctx.getSharedPreferences(PREFS, MODE_PRIVATE).edit().remove("msgs").apply();
    }

    /** Sends a reply through WhatsApp's own notification Reply button. */
    static String reply(Context ctx, String chat, String text) {
        Notification.Action a = replies.get(chat);
        if (a == null) return "no-reply";
        try {
            RemoteInput[] ri = a.getRemoteInputs();
            Intent intent = new Intent();
            Bundle res = new Bundle();
            for (RemoteInput r : ri) res.putCharSequence(r.getResultKey(), text);
            RemoteInput.addResultsToIntent(ri, intent, res);
            a.actionIntent.send(ctx, 0, intent);
            String app = replyApp.get(chat) == null ? "wa" : replyApp.get(chat);
            JSONArray one = new JSONArray();
            one.put(msg(app, chat, "You", text, System.currentTimeMillis(), true, false));
            store(ctx, one);
            return "ok";
        } catch (PendingIntent.CanceledException e) {
            replies.remove(chat);
            return "expired";
        } catch (Throwable e) {
            return "error: " + e.getMessage();
        }
    }

    static boolean enabled(Context ctx) {
        String s = android.provider.Settings.Secure.getString(ctx.getContentResolver(), "enabled_notification_listeners");
        return s != null && s.contains(ctx.getPackageName());
    }
}
