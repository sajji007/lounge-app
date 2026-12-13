package pk.loungefood.staff;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import org.json.JSONObject;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Duty ON: har ~30 second rider ki location order.loungefood.pk/api/rider/loc par (rider ka login token saath).
 * Foreground service: notification "Duty ON" — phone lock / screen band par bhi chalti hai. "Duty khatam" par band.
 */
public class DutyService extends Service implements LocationListener {
    static final String CH = "duty";
    SharedPreferences prefs;
    LocationManager lm;
    Handler bg;
    HandlerThread th;
    PowerManager.WakeLock wl;
    Location last;
    long lastSent = 0;
    double[] sentAt = null;   /* v1.2: jahan se aakhri dafa bheja (CFG.move meter hilne par hi agla) */
    boolean gpsOn = false;
    boolean gpsSlow = false;   /* v1.4: khali waqt GPS aahista (battery bache) */
    static volatile boolean running = false;   /* v1.1: service sach mein chal rahi hai ya nahi */

    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public void onCreate() {
        super.onCreate();
        prefs = getSharedPreferences("lounge", MODE_PRIVATE);
        th = new HandlerThread("duty-net"); th.start();
        bg = new Handler(th.getLooper());
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String a = intent == null ? "start" : String.valueOf(intent.getAction());
        if ("stop".equals(a) || !prefs.getBoolean("duty", false)) {
            final String tok = prefs.getString("tok", "");
            bg.post(() -> { post(tok, null, false); });
            bg.postDelayed(this::shutdown, 1500);
            return START_NOT_STICKY;
        }
        running = true;
        if ("mode".equals(a)) { applyMode(); return START_STICKY; }
        startFg(act() > 0 ? "🛵 Order par — location ja rahi hai" : "🟢 Duty ON — order ka intezar");
        CallLink.start(this, prefs.getString("tok", ""));   /* v1.7 (pt 171): app call ki ghanti (phone lock par bhi) */
        holdWake();
        final String tok = prefs.getString("tok", "");
        bg.post(() -> { post(tok, null, true); new Handler(Looper.getMainLooper()).post(this::applyMode); });   /* duty darj + server se "kitne order" */
        return START_STICKY;   // phone ne band kiya to khud dobara chalu
    }

    void shutdown() {
        running = false;
        CallLink.stopAll();
        bg.removeCallbacks(tick); bg.removeCallbacks(idle);
        try { lm.removeUpdates(this); } catch (Exception e) { }
        try { if (wl != null && wl.isHeld()) wl.release(); } catch (Exception e) { }
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE); else stopForeground(true);
        stopSelf();
    }

    void startFg(String text) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CH) == null)
            nm.createNotificationChannel(new NotificationChannel(CH, "Rider duty", NotificationManager.IMPORTANCE_LOW));
        PendingIntent pi = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder nb = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CH) : new Notification.Builder(this);
        Notification n = nb.setContentTitle("Lounge Food · Rider").setContentText(text).setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setOngoing(true).setContentIntent(pi).build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
        else startForeground(1, n);
    }

    void startGps() { startGps(false); }
    void startGps(boolean slow) {
        lm = (LocationManager) getSystemService(LOCATION_SERVICE);
        boolean fine = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
        boolean coarse = checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
        if (!fine && !coarse) { prefs.edit().putString("err", "Location ki ijazat nahi").apply(); return; }
        try { lm.removeUpdates(this); } catch (Exception e) { }
        gpsOn = true; gpsSlow = slow;
        try { if (fine && lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, slow ? 60000 : 10000, slow ? 30 : 10, this, Looper.getMainLooper()); } catch (Exception e) { }
        try { if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, slow ? 60000 : 20000, slow ? 30 : 20, this, Looper.getMainLooper()); } catch (Exception e) { }
        try {   /* shuru mein phone ki aakhri maloom jagah (10 min tak purani) — GPS ke intezar mein khali na rahe */
            for (String pv : new String[]{LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER}) {
                Location k = lm.getLastKnownLocation(pv);
                if (k != null && System.currentTimeMillis() - k.getTime() < 600000 && (last == null || k.getAccuracy() < last.getAccuracy())) last = k;
            }
        } catch (Exception e) { }
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (wl == null) { wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "lounge:duty"); wl.setReferenceCounted(false); }
            if (!wl.isHeld()) wl.acquire(14 * 3600 * 1000L);   // zyada se zyada 14 ghante ki duty
        } catch (Exception e) { }
        boolean gpsOn = false; try { gpsOn = lm.isProviderEnabled(LocationManager.GPS_PROVIDER); } catch (Exception e) { }
        prefs.edit().putString("err", gpsOn ? "" : "Phone ki Location (GPS) band hai — ON karein").apply();
    }

    /* har 30 sec: aakhri location bhejo (GPS na mile to bhi "zinda hoon") */
    int act() { return prefs.getInt("act", 0); }
    /* v1.4: khali waqt bhi location (har cfg.idle min + restaurant se 150 m hilte hi) — rider map par "ghaib" na ho */
    boolean idleLoc() { return prefs.getBoolean("cfg_idleLoc", true); }
    int cfg(String k, int d) { return prefs.getInt("cfg_" + k, d); }
    void holdWake() {
        try { PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (wl == null) { wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "lounge:duty"); wl.setReferenceCounted(false); }
            if (!wl.isHeld()) wl.acquire(14 * 3600 * 1000L); } catch (Exception e) { }
    }
    /* order hai: GPS + har cfg.loc sec (hile to) bhejo. Order nahi: GPS band, har cfg.safe min sirf poochho "order mila?" */
    void applyMode() {
        if (!prefs.getBoolean("duty", false)) return;
        bg.removeCallbacks(tick); bg.removeCallbacks(idle);
        if (act() > 0) { sentAt = null; if (!gpsOn || gpsSlow) startGps(false); startFg("🛵 Order par — location ja rahi hai"); bg.postDelayed(tick, 3000); }
        else if (idleLoc()) { if (!gpsOn || !gpsSlow) startGps(true); startFg("🟢 Duty ON — order ka intezar (location har " + cfg("idle", 3) + " min)"); bg.postDelayed(idle, 20000); }
        else { stopGps(); startFg("🟢 Duty ON — order ka intezar (location band)"); bg.postDelayed(idle, cfg("safe", 3) * 60000L); }
    }
    /* pt 140: duty ka waqt khatam — khud band */
    void offHours() { prefs.edit().putBoolean("duty", false).apply(); final String tok = prefs.getString("tok", ""); bg.post(() -> post(tok, null, false)); new Handler(Looper.getMainLooper()).postDelayed(this::shutdown, 1500); }
    void stopGps() { try { if (lm != null) lm.removeUpdates(this); } catch (Exception e) { } gpsOn = false; }
    final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!prefs.getBoolean("duty", false) || act() <= 0) return;
            if (prefs.getBoolean("cfg_auto", false) && !DutyAlarm.inHours(prefs)) { offHours(); return; }
            Location l = last;
            if (l != null && (sentAt == null || dist(sentAt[0], sentAt[1], l.getLatitude(), l.getLongitude()) >= cfg("move", 50) || System.currentTimeMillis() - lastSent >= 60000)) post(prefs.getString("tok", ""), l, true);   /* v1.5 (pt 156): khara ho tab bhi har 60 sec — customer ko "aakhri" waqt taaza */
            bg.postDelayed(this, cfg("loc", 30) * 1000L);
        }
    };
    final Runnable idle = new Runnable() {
        @Override public void run() {
            if (!prefs.getBoolean("duty", false) || act() > 0) return;
            if (prefs.getBoolean("cfg_auto", false) && !DutyAlarm.inHours(prefs)) { offHours(); return; }
            boolean il = idleLoc();
            if (il && last != null) post(prefs.getString("tok", ""), last, true); else check(prefs.getString("tok", ""));   /* location bhejo (jawab mein "kitne order" bhi) */
            if (act() > 0 || il != idleLoc()) new Handler(Looper.getMainLooper()).post(DutyService.this::applyMode);
            else bg.postDelayed(this, (il ? cfg("idle", 3) : cfg("safe", 3)) * 60000L);
        }
    };
    static double dist(double a, double b, double c, double d) { double R = 6371000, dl = Math.toRadians(c - a), dg = Math.toRadians(d - b), h = Math.sin(dl / 2) * Math.sin(dl / 2) + Math.cos(Math.toRadians(a)) * Math.cos(Math.toRadians(c)) * Math.sin(dg / 2) * Math.sin(dg / 2); return 2 * R * Math.asin(Math.sqrt(h)); }
    static final String BELL_CH = "neworder2";
    void newOrderBell(int n) {
        try {
            android.app.NotificationManager nm = (android.app.NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (Build.VERSION.SDK_INT >= 26) { try { nm.deleteNotificationChannel("neworder"); } catch (Exception e) { }   /* v1.10 (pt 220): purani lambi alarm tone hatao */
              if (nm.getNotificationChannel(BELL_CH) == null) {
                android.app.NotificationChannel ch = new android.app.NotificationChannel(BELL_CH, "Naya order (ghanti)", android.app.NotificationManager.IMPORTANCE_HIGH);
                ch.enableVibration(true); ch.setVibrationPattern(new long[]{0, 180, 120, 180});   /* chhota */
                ch.setSound(android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_NOTIFICATION), new android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_NOTIFICATION).build());   /* phone ki apni notification tone */
                nm.createNotificationChannel(ch);
              } }
            PendingIntent p = PendingIntent.getActivity(this, 3, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            Notification.Builder nb = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, BELL_CH) : new Notification.Builder(this);
            nb.setContentTitle("🛵 Naya order aaya").setContentText(n > 1 ? n + " naye delivery order" : "Aap ko naya delivery order mila").setSmallIcon(android.R.drawable.ic_dialog_info).setAutoCancel(true).setContentIntent(p);
            if (Build.VERSION.SDK_INT < 26) nb.setDefaults(Notification.DEFAULT_ALL).setPriority(Notification.PRIORITY_HIGH);
            nm.notify(5, nb.build());
        } catch (Exception e) { }
    }
    void readResp(HttpURLConnection c) {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"))) {
            StringBuilder b = new StringBuilder(); String ln; while ((ln = r.readLine()) != null) b.append(ln);
            JSONObject j = new JSONObject(b.toString()); SharedPreferences.Editor e = prefs.edit();
            if (j.has("act")) { int na = j.optInt("act", 0), seen = prefs.getInt("act_seen", 0); e.putInt("act", na).putInt("act_seen", na); if (na > seen && !j.optBoolean("off", false) && j.optBoolean("bell", true)) newOrderBell(na - seen); }   /* v1.9 (pt 206): naya order -> ghanti */
            JSONObject cf = j.optJSONObject("cfg"); if (cf != null) { e.putInt("cfg_loc", cf.optInt("loc", 30)); e.putInt("cfg_move", cf.optInt("move", 50)); e.putInt("cfg_safe", cf.optInt("safe", 3)); e.putBoolean("cfg_auto", cf.optBoolean("auto", false)); e.putString("cfg_from", cf.optString("from", "12:00")); e.putString("cfg_to", cf.optString("to", "00:30")); e.putInt("cfg_idle", cf.optInt("idle", 3)); e.putBoolean("cfg_idleLoc", cf.optBoolean("idleLoc", true)); }
            if (j.optBoolean("off", false)) e.putInt("act", 0);
            e.apply(); DutyAlarm.schedule(this);
        } catch (Exception e) { }
    }
    void check(String tok) {
        if (tok == null || tok.isEmpty()) return;
        HttpURLConnection c = null;
        try { c = (HttpURLConnection) new URL(MainActivity.SITE + "/api/rider/active").openConnection(); c.setConnectTimeout(15000); c.setReadTimeout(15000); c.setRequestProperty("x-rider-token", tok);
            int code = c.getResponseCode(); if (code == 200) readResp(c); else if (code == 401) { prefs.edit().putBoolean("duty", false).apply(); new Handler(Looper.getMainLooper()).post(this::shutdown); }
        } catch (Exception e) { } finally { if (c != null) c.disconnect(); }
    }

    @Override
    public void onLocationChanged(Location l) {
        if (last != null && l.getAccuracy() > 100 && last.getAccuracy() < l.getAccuracy() && System.currentTimeMillis() - last.getTime() < 60000) return;   // kharab (network) reading par achhi GPS na badlo
        last = l;
        prefs.edit().putFloat("lat", (float) l.getLatitude()).putFloat("lng", (float) l.getLongitude()).putInt("acc", Math.round(l.getAccuracy())).putLong("fixAt", System.currentTimeMillis()).putString("err", "").apply();
        if (act() > 0 && sentAt == null) { final Location f = l; bg.post(() -> post(prefs.getString("tok", ""), f, true)); }
        else if (act() <= 0 && idleLoc() && (sentAt == null || (dist(sentAt[0], sentAt[1], l.getLatitude(), l.getLongitude()) >= 150 && System.currentTimeMillis() - lastSent > 60000))) {   /* khali: pehli dafa / restaurant se nikla */
            final Location f = l; bg.post(() -> post(prefs.getString("tok", ""), f, true)); }
    }
    @Override public void onProviderEnabled(String p) { startGps(gpsSlow); }
    @Override public void onProviderDisabled(String p) { prefs.edit().putString("err", "Phone ki Location (GPS) band hai — ON karein").apply(); }
    @Override public void onStatusChanged(String p, int s, Bundle e) { }

    int battery() {
        try { Intent b = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED)); int lv = b.getIntExtra(BatteryManager.EXTRA_LEVEL, -1), sc = b.getIntExtra(BatteryManager.EXTRA_SCALE, -1); return lv >= 0 && sc > 0 ? lv * 100 / sc : -1; } catch (Exception e) { return -1; }
    }

    void post(String tok, Location l, boolean duty) {
        if (tok == null || tok.isEmpty()) return;
        HttpURLConnection c = null;
        try {
            StringBuilder j = new StringBuilder("{\"duty\":").append(duty);
            if (duty && l != null) j.append(",\"lat\":").append(l.getLatitude()).append(",\"lng\":").append(l.getLongitude()).append(",\"acc\":").append(Math.round(l.getAccuracy()));
            int bat = battery(); if (bat >= 0) j.append(",\"bat\":").append(bat);
            j.append(",\"src\":\"app\"}");
            c = (HttpURLConnection) new URL(MainActivity.SITE + "/api/rider/loc").openConnection();
            c.setRequestMethod("POST"); c.setConnectTimeout(15000); c.setReadTimeout(15000); c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json"); c.setRequestProperty("x-rider-token", tok);
            byte[] body = j.toString().getBytes("UTF-8");
            try (OutputStream o = c.getOutputStream()) { o.write(body); }
            int code = c.getResponseCode();
            if (code == 200) { lastSent = System.currentTimeMillis(); if (l != null) { sentAt = new double[]{l.getLatitude(), l.getLongitude()}; prefs.edit().putLong("sentAt", lastSent).apply(); }
                int before = act(); readResp(c); if (duty && (before > 0) != (act() > 0)) new Handler(Looper.getMainLooper()).post(this::applyMode); }
            else if (code == 401 && duty) {   // naya din / PIN badla: duty band, rider dobara login kare
                prefs.edit().putBoolean("duty", false).putString("err", "Login khatam — app khol kar dobara login karein").apply();
                new Handler(Looper.getMainLooper()).post(() -> { startFg("⚠ Login khatam — app khol kar dobara login karein"); shutdown(); });
            }
        } catch (Exception e) {
            prefs.edit().putString("err", "Internet nahi — location ruki hui hai").apply();
        } finally { if (c != null) c.disconnect(); }
    }

    @Override
    public void onDestroy() {
        running = false;
        try { lm.removeUpdates(this); } catch (Exception e) { }
        try { if (wl != null && wl.isHeld()) wl.release(); } catch (Exception e) { }
        bg.removeCallbacksAndMessages(null);
        th.quitSafely();
        super.onDestroy();
    }
}
