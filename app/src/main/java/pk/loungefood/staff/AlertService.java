package pk.loungefood.staff;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.RingtoneManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * v1.9 (pt 205): Owner alerts — app band ho tab bhi. Har ~60 second website se naye alert
 * (/api/owner/alerts, owner ka login token) aur asli Android notification (awaaz + vibration).
 * Upar chhoti notification "Lounge alerts chalu" rehti hai taake phone service band na kare.
 */
public class AlertService extends Service {
    static final String CH_FG = "alerts_on", CH_AL = "alerts";
    static volatile boolean running = false;
    SharedPreferences prefs;
    Handler bg;
    HandlerThread th;
    int nid = 100;

    @Override public IBinder onBind(Intent i) { return null; }

    static void start(Context c) {
        Intent i = new Intent(c, AlertService.class);
        try { if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i); } catch (Exception e) { }
    }
    static void stop(Context c) { try { c.stopService(new Intent(c, AlertService.class)); } catch (Exception e) { } }

    @Override public void onCreate() {
        super.onCreate();
        prefs = getSharedPreferences("lounge", MODE_PRIVATE);
        th = new HandlerThread("alerts-net"); th.start(); bg = new Handler(th.getLooper());
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            if (nm.getNotificationChannel(CH_FG) == null) nm.createNotificationChannel(new NotificationChannel(CH_FG, "Alerts chalu (chhoti)", NotificationManager.IMPORTANCE_MIN));
            if (nm.getNotificationChannel(CH_AL) == null) {
                NotificationChannel ch = new NotificationChannel(CH_AL, "Lounge alerts", NotificationManager.IMPORTANCE_HIGH);
                ch.enableVibration(true); ch.setVibrationPattern(new long[]{0, 400, 200, 400});
                ch.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION), new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build());
                nm.createNotificationChannel(ch);
            }
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (!prefs.getBoolean("al_on", false) || prefs.getString("otok", "").isEmpty()) { stopSelf(); return START_NOT_STICKY; }
        running = true;
        PendingIntent pi = PendingIntent.getActivity(this, 7, new Intent(this, MainActivity.class).putExtra("panel", "owner"), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder nb = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CH_FG) : new Notification.Builder(this);
        Notification n = nb.setContentTitle("Lounge alerts chalu").setContentText("Zaroori baat par yahan bataya jayega").setSmallIcon(android.R.drawable.ic_popup_reminder).setOngoing(true).setContentIntent(pi).build();
        try { if (Build.VERSION.SDK_INT >= 34) startForeground(2, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE); else startForeground(2, n); } catch (Exception e) { }
        bg.removeCallbacks(tick); bg.post(tick);
        return START_STICKY;
    }

    final Runnable tick = new Runnable() { @Override public void run() {
        if (!prefs.getBoolean("al_on", false)) { stopSelf(); return; }
        try { check(); } catch (Exception e) { }
        bg.postDelayed(this, 60000);
    } };

    void check() {
        String tok = prefs.getString("otok", ""); if (tok.isEmpty()) return;
        long since = prefs.getLong("al_since", 0);
        if (since == 0) { since = System.currentTimeMillis() - 10 * 60000; }
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(MainActivity.SITE + "/api/owner/alerts?since=" + since).openConnection();
            c.setConnectTimeout(15000); c.setReadTimeout(15000); c.setRequestProperty("x-owner-token", tok);
            int code = c.getResponseCode();
            if (code == 401) { prefs.edit().putBoolean("al_on", false).apply(); note("Owner login khatam", "Alerts ke liye app mein Owner panel dobara login karein", 99); stopSelf(); return; }
            if (code != 200) return;
            StringBuilder b = new StringBuilder(); try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"))) { String ln; while ((ln = r.readLine()) != null) b.append(ln); }
            JSONObject j = new JSONObject(b.toString()); JSONArray a = j.optJSONArray("alerts"); long mx = since;
            if (a != null) for (int i = 0; i < a.length() && i < 10; i++) { JSONObject x = a.getJSONObject(i); long at = x.optLong("at", 0); if (at <= since) continue; mx = Math.max(mx, at); note(x.optString("title", "Lounge alert"), x.optString("t", ""), nid++); }
            prefs.edit().putLong("al_since", Math.max(mx, j.optLong("now", mx))).apply();
        } catch (Exception e) { } finally { if (c != null) c.disconnect(); }
    }

    void note(String title, String text, int id) {
        PendingIntent pi = PendingIntent.getActivity(this, id, new Intent(this, MainActivity.class).putExtra("panel", "owner"), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder nb = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CH_AL) : new Notification.Builder(this);
        nb.setContentTitle(title).setContentText(text).setStyle(new Notification.BigTextStyle().bigText(text)).setSmallIcon(android.R.drawable.ic_dialog_alert).setAutoCancel(true).setContentIntent(pi);
        if (Build.VERSION.SDK_INT < 26) nb.setDefaults(Notification.DEFAULT_ALL).setPriority(Notification.PRIORITY_HIGH);
        try { ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(id, nb.build()); } catch (Exception e) { }
    }

    @Override public void onDestroy() { running = false; try { bg.removeCallbacks(tick); th.quitSafely(); } catch (Exception e) { } super.onDestroy(); }
}
