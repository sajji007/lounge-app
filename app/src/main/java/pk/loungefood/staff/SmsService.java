package pk.loungefood.staff;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.telephony.SmsManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;

/**
 * v1.12 (4.5.18 pt 297): Udhaar SMS — har ~20 second Main PC (Wi-Fi par, Caller ID wala address + code) se
 * SMS ki line dekhta hai aur isi phone ke SIM se bhejta hai. Number sirf dukaan ke andar (LAN) rehta hai.
 */
public class SmsService extends Service {
    static final String CH = "sms_on";
    static volatile boolean running = false;
    SharedPreferences prefs; Handler bg; HandlerThread th;

    @Override public IBinder onBind(Intent i) { return null; }
    static void start(Context c) { Intent i = new Intent(c, SmsService.class); try { if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i); } catch (Exception e) { } }
    static void stop(Context c) { try { c.stopService(new Intent(c, SmsService.class)); } catch (Exception e) { } }

    @Override public void onCreate() {
        super.onCreate(); prefs = getSharedPreferences("lounge", MODE_PRIVATE);
        th = new HandlerThread("sms-net"); th.start(); bg = new Handler(th.getLooper());
        if (Build.VERSION.SDK_INT >= 26) { NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE); if (nm.getNotificationChannel(CH) == null) nm.createNotificationChannel(new NotificationChannel(CH, "Udhaar SMS chalu (chhoti)", NotificationManager.IMPORTANCE_MIN)); }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (!prefs.getBoolean("sms_on", false)) { stopSelf(); return START_NOT_STICKY; }
        running = true;
        PendingIntent pi = PendingIntent.getActivity(this, 8, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder nb = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CH) : new Notification.Builder(this);
        Notification n = nb.setContentTitle("Udhaar SMS chalu").setContentText("POS se aane wale udhaar / wasooli SMS isi phone se jayenge").setSmallIcon(android.R.drawable.sym_action_email).setOngoing(true).setContentIntent(pi).build();
        try { if (Build.VERSION.SDK_INT >= 34) startForeground(3, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE); else startForeground(3, n); } catch (Exception e) { }
        bg.removeCallbacks(tick); bg.post(tick);
        return START_STICKY;
    }

    final Runnable tick = new Runnable() { @Override public void run() {
        if (!prefs.getBoolean("sms_on", false)) { stopSelf(); return; }
        try { check(); } catch (Exception e) { }
        bg.postDelayed(this, 20000);
    } };

    String base() { String lan = prefs.getString("cid_lan", "").trim(); if (lan.isEmpty()) return ""; return (lan.startsWith("http") ? lan : "http://" + lan).replaceAll("/+$", ""); }

    void check() {
        String b = base(), code = prefs.getString("cid_code", "").trim().toUpperCase();
        if (b.isEmpty() || code.isEmpty()) { prefs.edit().putString("sms_st", "Main PC address / code nahi").apply(); return; }
        if (checkSelfPermission(Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) { prefs.edit().putString("sms_st", "SMS ki ijazat nahi").apply(); return; }
        HttpURLConnection c = null; JSONArray list;
        try {
            c = (HttpURLConnection) new URL(b + "/api/sms?k=" + URLEncoder.encode(code, "UTF-8")).openConnection();
            c.setConnectTimeout(5000); c.setReadTimeout(8000);
            int rc = c.getResponseCode(); if (rc != 200) { prefs.edit().putString("sms_st", rc == 403 ? "Code ghalat" : "Main PC jawab: " + rc).apply(); return; }
            StringBuilder sb = new StringBuilder(); try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"))) { String ln; while ((ln = r.readLine()) != null) sb.append(ln); }
            JSONObject j = new JSONObject(sb.toString()); list = j.optJSONArray("list");
            prefs.edit().putLong("sms_seen", System.currentTimeMillis()).putString("sms_st", j.optBoolean("off", false) ? "POS mein SMS switch band" : "juda hua").apply();
        } catch (Exception e) { prefs.edit().putString("sms_st", "Main PC se rabta nahi (Wi-Fi?)").apply(); return; } finally { if (c != null) c.disconnect(); }
        if (list == null || list.length() == 0) return;
        JSONArray ack = new JSONArray(); SmsManager sm;
        try { sm = Build.VERSION.SDK_INT >= 31 ? getSystemService(SmsManager.class) : SmsManager.getDefault(); } catch (Exception e) { sm = SmsManager.getDefault(); }
        int sent = 0;
        for (int i = 0; i < list.length(); i++) {
            JSONObject x = list.optJSONObject(i); if (x == null) continue; JSONObject a = new JSONObject();
            try {
                a.put("id", x.optString("id"));
                String ph = x.optString("ph"), msg = x.optString("msg");
                if (!ph.matches("03\\d{9}") || msg.isEmpty()) { a.put("ok", false); a.put("err", "number / message ghalat"); }
                else { ArrayList<String> parts = sm.divideMessage(msg); if (parts.size() > 1) sm.sendMultipartTextMessage(ph, null, parts, null, null); else sm.sendTextMessage(ph, null, msg, null, null); a.put("ok", true); sent++; }
                Thread.sleep(1500);
            } catch (Exception e) { try { a.put("ok", false); a.put("err", String.valueOf(e.getMessage())); } catch (Exception z) { } }
            ack.put(a);
        }
        prefs.edit().putInt("sms_sent", prefs.getInt("sms_sent", 0) + sent).putLong("sms_last", System.currentTimeMillis()).apply();
        try {
            JSONObject body = new JSONObject(); body.put("k", code); body.put("list", ack);
            CallerId.post(b + "/api/sms/ack", body.toString(), 8000);
        } catch (Exception e) { }
    }

    @Override public void onDestroy() { running = false; try { bg.removeCallbacks(tick); th.quitSafely(); } catch (Exception e) { } super.onDestroy(); }
}
