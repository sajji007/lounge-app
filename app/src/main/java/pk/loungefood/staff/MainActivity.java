package pk.loungefood.staff;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.View;
import android.view.WindowManager;
import android.webkit.GeolocationPermissions;
import android.webkit.PermissionRequest;
import android.media.AudioManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

/**
 * Lounge Staff: ek hi app mein Rider / Owner / Kitchen / Waiter / Dispatch panel (order.loungefood.pk).
 * Rider "Duty shuru" kare to DutyService (foreground) location bhejti rehti hai — phone lock ho tab bhi.
 */
public class MainActivity extends Activity {
    static final String SITE = "https://order.loungefood.pk";
    static final String HOME = "file:///android_asset/home.html";
    WebView web;
    SharedPreferences prefs;
    String pendingTok = null;
    PermissionRequest pendingMic = null;   /* v1.7: app call ka mic */
    static volatile boolean resumed = false;
    static volatile boolean alive = false;   /* v1.8: app khuli hai (band / swipe = false) */
    android.os.PowerManager.WakeLock prox = null;
    volatile boolean inCall = false;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences("lounge", MODE_PRIVATE);
        getWindow().setStatusBarColor(0xFF14110F);
        callWake(getIntent());
        alive = true;
        web = new WebView(this);
        setContentView(web);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setGeolocationEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setUserAgentString(s.getUserAgentString() + " LoungeStaff/1.11");
        web.addJavascriptInterface(new Bridge(), "LoungeNative");
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onGeolocationPermissionsShowPrompt(String origin, GeolocationPermissions.Callback cb) {
                askLocation();
                cb.invoke(origin, true, true);
            }
            @Override
            public void onPermissionRequest(final PermissionRequest req) {   /* v1.7 (pt 171): app call — sirf mic, sirf apni website */
                runOnUiThread(() -> {
                    boolean audio = false; for (String r : req.getResources()) if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(r)) audio = true;
                    String h = req.getOrigin() == null ? "" : String.valueOf(req.getOrigin().getHost());
                    if (!audio || !"order.loungefood.pk".equals(h)) { req.deny(); return; }
                    if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) req.grant(new String[]{PermissionRequest.RESOURCE_AUDIO_CAPTURE});
                    else { pendingMic = req; requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 77); }
                });
            }
        });
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                String sch = u.getScheme() == null ? "" : u.getScheme();
                if (sch.equals("file")) return false;
                if (sch.equals("https") && "order.loungefood.pk".equals(u.getHost())) return false;
                try { startActivity(new Intent(Intent.ACTION_VIEW, u)); } catch (Exception e) { }   // call, Google Maps, WhatsApp
                return true;
            }
        });
        String last = prefs.getString("panel", "");
        { String ip = getIntent() == null ? null : getIntent().getStringExtra("panel"); if ("owner".equals(ip)) { last = "owner"; prefs.edit().putString("panel", "owner").apply(); b = null; } }   /* v1.9: alert dabaya -> Owner panel */
        if (b != null) web.restoreState(b);
        else web.loadUrl(last.isEmpty() ? HOME : SITE + "/" + last);
        keepScreen();
    }

    void route(AudioManager am, boolean spk) {
        if (Build.VERSION.SDK_INT >= 31) {
            android.media.AudioDeviceInfo pick = null, ear = null, sp = null;
            for (android.media.AudioDeviceInfo d : am.getAvailableCommunicationDevices()) {
                int t = d.getType();
                if (t == android.media.AudioDeviceInfo.TYPE_BUILTIN_EARPIECE) ear = d;
                else if (t == android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) sp = d;
                else if (t == android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET || t == android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES || t == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO || t == android.media.AudioDeviceInfo.TYPE_USB_HEADSET || t == 26 /* BLE headset */) pick = d;
            }
            android.media.AudioDeviceInfo want = spk ? sp : (pick != null ? pick : ear);
            if (want != null) am.setCommunicationDevice(want);
        } else {
            am.setSpeakerphoneOn(spk);
        }
    }
    void proximity(boolean on) {
        try {
            if (on) { if (prox == null) { android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE); if (pm.isWakeLockLevelSupported(android.os.PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) prox = pm.newWakeLock(android.os.PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "lounge:call"); } if (prox != null && !prox.isHeld()) prox.acquire(60 * 60 * 1000L); }
            else if (prox != null && prox.isHeld()) prox.release();
        } catch (Exception e) { }
    }
    void callWake(Intent i) {   /* v1.7: call ki ghanti se khuli to lock screen ke oopar */
        if (i == null || i.getIntExtra("call", 0) != 1) return;
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true); }
        else getWindow().addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
    }
    @Override protected void onDestroy() { alive = false; try { proximity(false); } catch (Exception e) { } super.onDestroy(); }
    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); setIntent(i); callWake(i); if (i != null && "owner".equals(i.getStringExtra("panel"))) { prefs.edit().putString("panel", "owner").apply(); web.post(() -> web.loadUrl(SITE + "/owner")); } }

    void keepScreen() {
        boolean kitchen = "kitchen".equals(prefs.getString("panel", ""));
        if (kitchen) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    @Override
    protected void onSaveInstanceState(Bundle o) { super.onSaveInstanceState(o); web.saveState(o); }

    @Override
    public void onBackPressed() {
        String u = web.getUrl() == null ? "" : web.getUrl();
        if (u.startsWith(HOME)) { super.onBackPressed(); return; }
        if (web.canGoBack() && !isPanelRoot(u)) { web.goBack(); return; }
        // panel ke shuru par Back = panel badlein (home)
        web.loadUrl(HOME);
    }

    boolean isPanelRoot(String u) {
        String p = u.replace(SITE, "").replaceAll("[?#].*$", "").replaceAll("/$", "");
        return p.equals("/rider") || p.equals("/owner") || p.equals("/kitchen") || p.equals("/waiter") || p.equals("/dispatch") || p.equals("/store");
    }

    void askLocation() {
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            String[] p = Build.VERSION.SDK_INT >= 33
                ? new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.POST_NOTIFICATIONS}
                : new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION};
            requestPermissions(p, 7);
        }
    }

    /* pt 140: duty khud chalu ho sake — location "Allow all the time" (ek dafa poochhte hain) */
    void askBackground() {
        if (Build.VERSION.SDK_INT < 29 || prefs.getBoolean("askedBg", false)) return;
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return;
        if (checkSelfPermission("android.permission.ACCESS_BACKGROUND_LOCATION") == PackageManager.PERMISSION_GRANTED) return;
        prefs.edit().putBoolean("askedBg", true).apply();
        new android.app.AlertDialog.Builder(this).setTitle("Duty khud chalu ho")
            .setMessage("Restaurant ke waqt par duty khud ON ho sake, is ke liye agle page par Location mein \"Allow all the time\" chunein.")
            .setPositiveButton("Theek hai", (d, w) -> { try { requestPermissions(new String[]{"android.permission.ACCESS_BACKGROUND_LOCATION"}, 9); } catch (Exception e) { } })
            .setNegativeButton("Baad mein", null).show();
    }
    void askBattery() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (Build.VERSION.SDK_INT >= 23 && pm != null && !pm.isIgnoringBatteryOptimizations(getPackageName())) {
                Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                i.setData(Uri.parse("package:" + getPackageName()));
                startActivity(i);
            }
        } catch (Exception e) { }
    }

    void startDuty(String tok) {
        prefs.edit().putString("tok", tok).putBoolean("duty", true).apply();
        Intent i = new Intent(this, DutyService.class).setAction("start");
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i); else startService(i);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        if (code == 77 && pendingMic != null) {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) pendingMic.grant(new String[]{PermissionRequest.RESOURCE_AUDIO_CAPTURE}); else pendingMic.deny();
            pendingMic = null; return;
        }
        if (code == 91) { web.post(() -> web.evaluateJavascript("window.onNativeResume && onNativeResume()", null)); return; }
        if (code == 7 && pendingTok != null) {
            boolean ok = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
            if (ok) { startDuty(pendingTok); askBattery(); }
            final boolean fOk = ok;
            web.post(() -> web.evaluateJavascript("window.onNativeDuty && onNativeDuty(" + fOk + ")", null));
            pendingTok = null;
        }
    }

    class Bridge {
        @JavascriptInterface public String ver() { return "1.11"; }
        /* v1.11 (pt 291): Caller ID setup (assets/cid.html) */
        @JavascriptInterface public void openCid() { prefs.edit().putString("panel", "").apply(); web.post(() -> { keepScreen(); web.loadUrl("file:///android_asset/cid.html"); }); }
        @JavascriptInterface public String cidGet() {
            return "{\"code\":" + CallerId.q(prefs.getString("cid_code", "")) + ",\"lan\":" + CallerId.q(prefs.getString("cid_lan", "")) + ",\"on\":" + prefs.getBoolean("cid_on", false)
                + ",\"perm\":" + cidPerm() + ",\"last\":" + prefs.getLong("cid_last", 0) + ",\"lastOk\":" + prefs.getBoolean("cid_lastOk", false)
                + ",\"sms\":" + prefs.getBoolean("sms_on", false) + ",\"smsPerm\":" + (checkSelfPermission(Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED) + ",\"smsSeen\":" + prefs.getLong("sms_seen", 0) + ",\"smsSent\":" + prefs.getInt("sms_sent", 0) + ",\"smsSt\":" + CallerId.q(prefs.getString("sms_st", "")) + "}";
        }
        @JavascriptInterface public void cidSave(String code, String lan, boolean on) {
            prefs.edit().putString("cid_code", code == null ? "" : code.trim().toUpperCase()).putString("cid_lan", lan == null ? "" : lan.trim()).putBoolean("cid_on", on).apply();
            if (on && !cidPerm()) runOnUiThread(() -> requestPermissions(new String[]{Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_CALL_LOG}, 91));
        }
        /* v1.12 (4.5.18 pt 297): udhaar SMS isi phone se */
        @JavascriptInterface public void smsSave(boolean on) {
            prefs.edit().putBoolean("sms_on", on).apply();
            runOnUiThread(() -> { if (on) { if (checkSelfPermission(Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) requestPermissions(new String[]{Manifest.permission.SEND_SMS}, 92); SmsService.start(MainActivity.this); askBattery(); } else SmsService.stop(MainActivity.this); });
        }
        @JavascriptInterface public void cidTest() { new Thread(() -> { boolean ok = CallerId.send(MainActivity.this, "03000000000", "t" + System.currentTimeMillis(), "TEST"); web.post(() -> web.evaluateJavascript("window.onCidTest && onCidTest(" + ok + ")", null)); }).start(); }
        /* v1.10 (pt 220): rider apni ghanti ki awaaz khud chune */
        @JavascriptInterface public void bellSettings() { runOnUiThread(() -> { try {
            if (Build.VERSION.SDK_INT >= 26) { android.app.NotificationManager nm = (android.app.NotificationManager) getSystemService(NOTIFICATION_SERVICE);
              if (nm.getNotificationChannel(DutyService.BELL_CH) == null) { android.app.NotificationChannel ch = new android.app.NotificationChannel(DutyService.BELL_CH, "Naya order (ghanti)", android.app.NotificationManager.IMPORTANCE_HIGH); ch.enableVibration(true); ch.setVibrationPattern(new long[]{0, 180, 120, 180}); nm.createNotificationChannel(ch); }
              startActivity(new Intent(android.provider.Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, getPackageName()).putExtra(android.provider.Settings.EXTRA_CHANNEL_ID, DutyService.BELL_CH)); }
            else startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS).setData(android.net.Uri.parse("package:" + getPackageName())));
          } catch (Exception e) { } }); }
        /* v1.9 (pt 205): Owner alerts — app band ho tab bhi notification */
        @JavascriptInterface public boolean alertsOn() { return prefs.getBoolean("al_on", false) && AlertService.running; }
        @JavascriptInterface public void setAlerts(String tok, boolean on) {
            if (on && (tok == null || tok.isEmpty())) return;
            SharedPreferences.Editor e = prefs.edit().putBoolean("al_on", on); if (on) e.putString("otok", tok).putLong("al_since", System.currentTimeMillis()); e.apply();
            if (on) {
                if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                    runOnUiThread(() -> requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 8));
                runOnUiThread(() -> { AlertService.start(MainActivity.this); askBattery(); });
            } else AlertService.stop(MainActivity.this);
        }
        @JavascriptInterface public void ownerToken(String tok) { if (tok != null && !tok.isEmpty() && prefs.getBoolean("al_on", false)) { prefs.edit().putString("otok", tok).apply(); if (!AlertService.running) runOnUiThread(() -> AlertService.start(MainActivity.this)); } }
        /* v1.7 (pt 171): app call */
        @JavascriptInterface public void callRing(String label) { if (!resumed) CallLink.ring(MainActivity.this, label == null ? "Call" : label); }
        @JavascriptInterface public void callStop() { CallLink.cancel(MainActivity.this); }
        /* v1.8 (pt 175): asli call jaisa — earpiece (kaan) se awaaz; headphone / bluetooth ho to us se; 🔊 = speaker; kaan se lagao to screen band */
        @JavascriptInterface public void callOn(boolean on) { inCall = on; runOnUiThread(() -> {
            AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
            try { if (on) { am.setMode(AudioManager.MODE_IN_COMMUNICATION); route(am, false); } else { if (Build.VERSION.SDK_INT >= 31) am.clearCommunicationDevice(); am.setSpeakerphoneOn(false); am.setMode(AudioManager.MODE_NORMAL); } } catch (Exception e) { }
            proximity(on);
            if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); else keepScreen(); }); }
        @JavascriptInterface public void speaker(boolean on) { runOnUiThread(() -> { try { route((AudioManager) getSystemService(AUDIO_SERVICE), on); } catch (Exception e) { } proximity(inCall && !on); }); }
        @JavascriptInterface public boolean idleGps() { return true; }
        /* home.html: panel chunein */
        @JavascriptInterface public void open(String panel) {
            if (!panel.matches("rider|owner|kitchen|waiter|dispatch|store")) return;
            prefs.edit().putString("panel", panel).apply();
            web.post(() -> { keepScreen(); web.loadUrl(SITE + "/" + panel); });
        }
        @JavascriptInterface public void home() { prefs.edit().putString("panel", "").apply(); web.post(() -> { keepScreen(); web.loadUrl(HOME); }); }
        /* rider.html: Duty shuru / khatam */
        @JavascriptInterface public boolean isDuty() { return prefs.getBoolean("duty", false); }
        @JavascriptInterface public boolean alive() { return DutyService.running; }
        /* duty yaad hai lekin service band (phone ne band ki) -> dobara chalu */
        @JavascriptInterface public void ensure() { runOnUiThread(MainActivity.this::ensureDuty); }
        @JavascriptInterface public void startDuty(String tok) {
            if (tok == null || tok.isEmpty()) return;
            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED
                && checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                pendingTok = tok; runOnUiThread(MainActivity.this::askLocation); return;
            }
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                runOnUiThread(() -> requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 8));
            runOnUiThread(() -> { MainActivity.this.startDuty(tok); askBattery(); });
            web.post(() -> web.evaluateJavascript("window.onNativeDuty && onNativeDuty(true)", null));
        }
        /* v1.2: rider page batata hai kitne order hain + timing (POS settings) */
        @JavascriptInterface public void setActive(int n) {
            int was = prefs.getInt("act", 0); prefs.edit().putInt("act", Math.max(0, n)).apply();
            if ((was > 0) != (n > 0) && prefs.getBoolean("duty", false) && DutyService.running) startService(new Intent(MainActivity.this, DutyService.class).setAction("mode"));
        }
        @JavascriptInterface public void setCfg(String js) {
            try { org.json.JSONObject j = new org.json.JSONObject(js); prefs.edit().putInt("cfg_loc", j.optInt("loc", 30)).putInt("cfg_move", j.optInt("move", 50)).putInt("cfg_safe", j.optInt("safe", 3))
                .putBoolean("cfg_auto", j.optBoolean("auto", false)).putString("cfg_from", j.optString("from", "12:00")).putString("cfg_to", j.optString("to", "00:30")).putInt("cfg_idle", j.optInt("idle", 3)).putBoolean("cfg_idleLoc", j.optBoolean("idleLoc", true)).apply();
                DutyAlarm.schedule(MainActivity.this); if (j.optBoolean("auto", false)) runOnUiThread(MainActivity.this::askBackground); } catch (Exception e) { }
        }
        @JavascriptInterface public void setToken(String tok) { if (tok != null && !tok.isEmpty()) prefs.edit().putString("tok", tok).apply(); }
        @JavascriptInterface public void stopDuty() {
            prefs.edit().putBoolean("duty", false).apply();
            startService(new Intent(MainActivity.this, DutyService.class).setAction("stop"));
        }
        /* aakhri location (rider page par dikhane aur "Delivered" ke saath bhejne ke liye) */
        @JavascriptInterface public String lastFix() {
            return "{\"lat\":" + prefs.getFloat("lat", 0) + ",\"lng\":" + prefs.getFloat("lng", 0) + ",\"acc\":" + prefs.getInt("acc", 0)
                + ",\"at\":" + prefs.getLong("fixAt", 0) + ",\"sent\":" + prefs.getLong("sentAt", 0) + ",\"err\":\"" + prefs.getString("err", "").replace("\"", "'") + "\"}";
        }
    }

    boolean cidPerm() { return checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED && checkSelfPermission(Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED; }

    void ensureDuty() {
        if (!prefs.getBoolean("duty", false) || DutyService.running) return;
        String tok = prefs.getString("tok", "");
        if (tok.isEmpty()) return;
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED
            && checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) return;
        try { startDuty(tok); } catch (Exception e) { }
    }

    @Override
    protected void onResume() { super.onResume(); resumed = true; CallLink.cancel(this); DutyAlarm.schedule(this); ensureDuty(); web.resumeTimers(); web.onResume(); web.evaluateJavascript("window.onNativeResume && onNativeResume()", null); }
    @Override
    protected void onPause() { resumed = false; if (!inCall) { web.onPause(); web.pauseTimers(); } super.onPause(); }   /* v1.7: call chal rahi ho to page na ruke */   /* app peeche = page kuch na poochhe (location service alag chalti hai) */
}
