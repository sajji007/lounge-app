package pk.loungefood.staff;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.util.Base64;

import org.json.JSONObject;

import java.io.InputStream;
import java.io.OutputStream;
import java.security.SecureRandom;

import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * v1.7 (pt 171): App ke andar call ki GHANTI jab app peeche ho / phone lock ho (rider ki duty ke dauran).
 * Duty service ke saath aik chhota sa live link (WebSocket) order.loungefood.pk/api/call/ws — sirf "call aa rahi hai" sunne ke liye.
 * Call aaye to poori screen wali notification + ringtone; dabane par app khulti hai aur wahin "Utha lein".
 * Awaaz (WebRTC) app ke page mein hi chalti hai.
 */
public class CallLink {
    static final String HOST = "order.loungefood.pk";
    static final String CH = "call2";
    static final int NID = 7701;
    static volatile CallLink cur = null;
    final Context ctx;
    final String tok;
    volatile boolean stop = false;
    SSLSocket sock;
    OutputStream out;
    String ringCid = null;
    final SecureRandom rnd = new SecureRandom();

    CallLink(Context c, String t) { ctx = c.getApplicationContext(); tok = t; }

    static synchronized void start(Context c, String tok) {
        if (tok == null || tok.isEmpty()) return;
        if (cur != null && tok.equals(cur.tok) && !cur.stop) return;
        stopAll();
        cur = new CallLink(c, tok);
        final CallLink me = cur;
        new Thread(me::loop, "call-link").start();
    }
    static synchronized void stopAll() { if (cur != null) { cur.stop = true; try { cur.sock.close(); } catch (Exception e) { } cur = null; } }

    void loop() {
        int tries = 0;
        while (!stop) {
            try { run(); tries = 0; } catch (Exception e) { }
            if (stop) break;
            tries++;
            try { Thread.sleep(Math.min(60000, 3000L * tries)); } catch (InterruptedException e) { break; }
        }
    }

    void run() throws Exception {
        sock = (SSLSocket) SSLSocketFactory.getDefault().createSocket(HOST, 443);
        sock.setSoTimeout(25000);
        sock.startHandshake();
        out = sock.getOutputStream();
        InputStream in = sock.getInputStream();
        byte[] k = new byte[16]; rnd.nextBytes(k);
        String key = Base64.encodeToString(k, Base64.NO_WRAP);
        String req = "GET /api/call/ws HTTP/1.1\r\nHost: " + HOST + "\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: " + key + "\r\nSec-WebSocket-Version: 13\r\nUser-Agent: LoungeStaff/1.8\r\n\r\n";
        out.write(req.getBytes("UTF-8")); out.flush();
        StringBuilder h = new StringBuilder();
        while (!h.toString().endsWith("\r\n\r\n")) { int b = in.read(); if (b < 0) throw new Exception("closed"); h.append((char) b); if (h.length() > 8000) throw new Exception("hdr"); }
        if (!h.toString().startsWith("HTTP/1.1 101")) throw new Exception("no ws");
        JSONObject a = new JSONObject(); a.put("t", "cauth"); a.put("tok", tok); a.put("native", true);
        sendText(a.toString());
        long lastPing = System.currentTimeMillis();
        while (!stop) {
            if (System.currentTimeMillis() - lastPing > 30000) { sendText("ping"); lastPing = System.currentTimeMillis(); }
            int b0;
            try { b0 = in.read(); } catch (java.net.SocketTimeoutException te) { continue; }
            if (b0 < 0) throw new Exception("eof");
            int b1 = in.read(); int op = b0 & 0x0F; long len = b1 & 0x7F;
            if (len == 126) len = (in.read() << 8) | in.read();
            else if (len == 127) { len = 0; for (int i = 0; i < 8; i++) len = (len << 8) | in.read(); }
            boolean masked = (b1 & 0x80) != 0; byte[] mk = new byte[4]; if (masked) readFully(in, mk);
            if (len > 200000) throw new Exception("big");
            byte[] p = new byte[(int) len]; readFully(in, p);
            if (masked) for (int i = 0; i < p.length; i++) p[i] ^= mk[i % 4];
            if (op == 8) throw new Exception("close");
            if (op == 9) { sendFrame(10, p); continue; }
            if (op == 1) onText(new String(p, "UTF-8"));
        }
    }
    static void readFully(InputStream in, byte[] b) throws Exception { int o = 0; while (o < b.length) { int n = in.read(b, o, b.length - o); if (n < 0) throw new Exception("eof"); o += n; } }
    synchronized void sendText(String s) throws Exception { sendFrame(1, s.getBytes("UTF-8")); }
    synchronized void sendFrame(int op, byte[] p) throws Exception {
        java.io.ByteArrayOutputStream f = new java.io.ByteArrayOutputStream();
        f.write(0x80 | op);
        if (p.length < 126) f.write(0x80 | p.length);
        else { f.write(0x80 | 126); f.write((p.length >> 8) & 0xFF); f.write(p.length & 0xFF); }
        byte[] mk = new byte[4]; rnd.nextBytes(mk); f.write(mk);
        for (int i = 0; i < p.length; i++) f.write(p[i] ^ mk[i % 4]);
        out.write(f.toByteArray()); out.flush();
    }

    void onText(String s) {
        if ("pong".equals(s)) return;
        try {
            JSONObject m = new JSONObject(s); String t = m.optString("t");
            if ("inv".equals(t)) { if (MainActivity.alive && !MainActivity.resumed) {   /* v1.8: app band = ghanti nahi */ ringCid = m.optString("cid"); ring(ctx, m.optString("label", "Call")); } }
            else if (("taken".equals(t) || "end".equals(t) || "rej".equals(t)) && m.optString("cid").equals(ringCid)) { ringCid = null; cancel(ctx); }
        } catch (Exception e) { }
    }

    /* ---- poori screen wali ghanti (ringtone baar baar) ---- */
    static void ring(Context c, String label) {
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        Uri tone = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE);
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CH) == null) {
            NotificationChannel ch = new NotificationChannel(CH, "App call (ghanti)", NotificationManager.IMPORTANCE_HIGH);
            ch.setSound(tone, new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build());
            ch.enableVibration(true); ch.setVibrationPattern(new long[]{0, 800, 400, 800});
            ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            nm.createNotificationChannel(ch);
        }
        Intent i = new Intent(c, MainActivity.class).putExtra("call", 1).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int fl = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        PendingIntent pi = PendingIntent.getActivity(c, 71, i, fl);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(c, CH) : new Notification.Builder(c);
        b.setSmallIcon(android.R.drawable.sym_call_incoming).setContentTitle("📞 " + label).setContentText("App call aa rahi hai — dabayein")
            .setCategory(Notification.CATEGORY_CALL).setPriority(Notification.PRIORITY_MAX).setOngoing(true).setAutoCancel(true)
            .setContentIntent(pi).setFullScreenIntent(pi, true).setVisibility(Notification.VISIBILITY_PUBLIC);
        if (Build.VERSION.SDK_INT >= 26) b.setTimeoutAfter(45000); else { b.setSound(tone); b.setVibrate(new long[]{0, 800, 400, 800}); }
        Notification n = b.build(); n.flags |= Notification.FLAG_INSISTENT;
        try { nm.notify(NID, n); } catch (Exception e) { }
    }
    static void cancel(Context c) { try { ((NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE)).cancel(NID); } catch (Exception e) { } }
}
