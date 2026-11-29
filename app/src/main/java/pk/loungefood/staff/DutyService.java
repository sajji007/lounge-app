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

import java.io.OutputStream;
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
        startFg("🟢 Duty ON — location ja rahi hai");
        startGps();
        bg.removeCallbacks(tick); bg.post(tick);
        return START_STICKY;   // phone ne band kiya to khud dobara chalu
    }

    void shutdown() {
        running = false;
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

    void startGps() {
        lm = (LocationManager) getSystemService(LOCATION_SERVICE);
        boolean fine = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
        boolean coarse = checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
        if (!fine && !coarse) { prefs.edit().putString("err", "Location ki ijazat nahi").apply(); return; }
        try { lm.removeUpdates(this); } catch (Exception e) { }
        try { if (fine && lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 10000, 10, this, Looper.getMainLooper()); } catch (Exception e) { }
        try { if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 20000, 20, this, Looper.getMainLooper()); } catch (Exception e) { }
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
    final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!prefs.getBoolean("duty", false)) return;
            Location l = last;
            if (System.currentTimeMillis() - lastSent >= 25000) post(prefs.getString("tok", ""), l, true);
            bg.postDelayed(this, 30000);
        }
    };

    @Override
    public void onLocationChanged(Location l) {
        if (last != null && l.getAccuracy() > 100 && last.getAccuracy() < l.getAccuracy() && System.currentTimeMillis() - last.getTime() < 60000) return;   // kharab (network) reading par achhi GPS na badlo
        last = l;
        prefs.edit().putFloat("lat", (float) l.getLatitude()).putFloat("lng", (float) l.getLongitude()).putInt("acc", Math.round(l.getAccuracy())).putLong("fixAt", System.currentTimeMillis()).putString("err", "").apply();
        if (System.currentTimeMillis() - lastSent >= 25000) { final Location f = l; bg.post(() -> post(prefs.getString("tok", ""), f, true)); }
    }
    @Override public void onProviderEnabled(String p) { startGps(); }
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
            if (code == 200) { lastSent = System.currentTimeMillis(); if (l != null) prefs.edit().putLong("sentAt", lastSent).apply(); }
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
