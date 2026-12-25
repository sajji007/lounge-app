package pk.loungefood.staff;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.telephony.TelephonyManager;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * v1.11 (pt 291): Caller ID — is phone par call aaye to number Lounge POS (Main PC) ko.
 * 1) Wi-Fi par seedha Main PC (PC address diya ho to)  2) website ke zariye — number taala-band (AES), website parh nahi sakti.
 * Server same call id ko aik hi dafa ginta hai, is liye dono raste saath chalte hain.
 */
public class CallerId extends BroadcastReceiver {
    static long lastAt = 0; static String lastNo = "";

    @Override
    public void onReceive(Context ctx, Intent in) {
        if (in == null || !TelephonyManager.ACTION_PHONE_STATE_CHANGED.equals(in.getAction())) return;
        if (!TelephonyManager.EXTRA_STATE_RINGING.equals(in.getStringExtra(TelephonyManager.EXTRA_STATE))) return;
        String no = in.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER);
        if (no == null || no.trim().isEmpty()) return;   // number baghair wala broadcast (doosra number ke saath aata hai)
        SharedPreferences p = ctx.getSharedPreferences("lounge", Context.MODE_PRIVATE);
        if (!p.getBoolean("cid_on", false) || p.getString("cid_code", "").isEmpty()) return;
        long now = System.currentTimeMillis();
        if (no.equals(lastNo) && now - lastAt < 25000) return;
        lastNo = no; lastAt = now;
        final PendingResult pr = goAsync();
        final String id = "c" + Long.toString(now, 36) + Integer.toString(new SecureRandom().nextInt(46655), 36);
        new Thread(() -> { try { send(ctx, no, id, ""); } finally { pr.finish(); } }).start();
    }

    /** dono raste; true = kam az kam aik pohancha */
    static boolean send(Context ctx, String no, String id, String line) {
        SharedPreferences p = ctx.getSharedPreferences("lounge", Context.MODE_PRIVATE);
        String code = p.getString("cid_code", "").trim().toUpperCase(), lan = p.getString("cid_lan", "").trim();
        final boolean[] ok = {false};
        Thread t = null;
        if (!lan.isEmpty()) {
            final String u = (lan.startsWith("http") ? lan : "http://" + lan).replaceAll("/+$", "") + "/api/cid";
            t = new Thread(() -> { try {
                String body = "{\"k\":" + q(code) + ",\"ph\":" + q(no) + ",\"id\":" + q(id) + ",\"line\":" + q(line) + "}";
                if (post(u, body, 2500) == 200) ok[0] = true; } catch (Exception e) { } });
            t.start();
        }
        try {
            byte[] key = MessageDigest.getInstance("SHA-256").digest(("lounge-cid:" + code).getBytes(StandardCharsets.UTF_8));
            byte[] iv = new byte[12]; new SecureRandom().nextBytes(iv);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
            String js = "{\"ph\":" + q(no) + ",\"id\":" + q(id) + ",\"line\":" + q(line) + ",\"at\":" + System.currentTimeMillis() + "}";
            byte[] ct = c.doFinal(js.getBytes(StandardCharsets.UTF_8));
            String body = "{\"c\":\"" + android.util.Base64.encodeToString(ct, android.util.Base64.NO_WRAP) + "\",\"iv\":\"" + android.util.Base64.encodeToString(iv, android.util.Base64.NO_WRAP) + "\"}";
            if (post(MainActivity.SITE + "/api/cid", body, 8000) == 200) ok[0] = true;
        } catch (Exception e) { }
        try { if (t != null) t.join(3000); } catch (Exception e) { }
        p.edit().putLong("cid_last", System.currentTimeMillis()).putBoolean("cid_lastOk", ok[0]).apply();
        return ok[0];
    }

    static int post(String url, String body, int ms) throws Exception {
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        h.setConnectTimeout(ms); h.setReadTimeout(ms); h.setRequestMethod("POST"); h.setDoOutput(true);
        h.setRequestProperty("Content-Type", "application/json");
        try (OutputStream o = h.getOutputStream()) { o.write(body.getBytes(StandardCharsets.UTF_8)); }
        int r = h.getResponseCode(); h.disconnect(); return r;
    }
    static String q(String s) { return "\"" + String.valueOf(s == null ? "" : s).replace("\\", "").replace("\"", "") + "\""; }
}
