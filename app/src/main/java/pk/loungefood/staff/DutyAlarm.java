package pk.loungefood.staff;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

import java.util.Calendar;

/**
 * v1.3 (pt 140): restaurant ke waqt (jaise 12:00 se 00:30) duty khud ON / khud OFF.
 * Alarm waqt par aata hai; phone restart ho to dobara lagta hai.
 */
public class DutyAlarm extends BroadcastReceiver {
    static final String START = "pk.loungefood.staff.DUTY_START", STOP = "pk.loungefood.staff.DUTY_STOP";

    static int mins(String s, int d) { try { String[] p = s.split(":"); return Integer.parseInt(p[0]) * 60 + Integer.parseInt(p[1]); } catch (Exception e) { return d; } }
    static boolean inHours(SharedPreferences p) {
        int f = mins(p.getString("cfg_from", "12:00"), 720), t = mins(p.getString("cfg_to", "00:30"), 30);
        Calendar c = Calendar.getInstance(); int m = c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE);
        return f <= t ? (m >= f && m < t) : (m >= f || m < t);
    }
    static long next(int min) {
        Calendar c = Calendar.getInstance(); c.set(Calendar.SECOND, 5); c.set(Calendar.MILLISECOND, 0);
        c.set(Calendar.HOUR_OF_DAY, min / 60); c.set(Calendar.MINUTE, min % 60);
        if (c.getTimeInMillis() <= System.currentTimeMillis() + 1000) c.add(Calendar.DAY_OF_YEAR, 1);
        return c.getTimeInMillis();
    }
    static void set(Context ctx, AlarmManager am, String action, long at, int code) {
        PendingIntent pi = PendingIntent.getBroadcast(ctx, code, new Intent(ctx, DutyAlarm.class).setAction(action), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        try {
            if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
            else if (Build.VERSION.SDK_INT >= 23) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
            else am.setExact(AlarmManager.RTC_WAKEUP, at, pi);
        } catch (Exception e) { try { am.set(AlarmManager.RTC_WAKEUP, at, pi); } catch (Exception x) { } }
    }
    /* agle shuru / khatam ke alarm laga do (auto band ho to hata do) */
    static void schedule(Context ctx) {
        SharedPreferences p = ctx.getSharedPreferences("lounge", Context.MODE_PRIVATE);
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE); if (am == null) return;
        if (!p.getBoolean("cfg_auto", false) || p.getString("tok", "").isEmpty()) {
            for (int i = 1; i <= 2; i++) am.cancel(PendingIntent.getBroadcast(ctx, i, new Intent(ctx, DutyAlarm.class).setAction(i == 1 ? START : STOP), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
            return;
        }
        set(ctx, am, START, next(mins(p.getString("cfg_from", "12:00"), 720)), 1);
        set(ctx, am, STOP, next(mins(p.getString("cfg_to", "00:30"), 30)), 2);
    }
    static void startDuty(Context ctx) {
        SharedPreferences p = ctx.getSharedPreferences("lounge", Context.MODE_PRIVATE);
        if (p.getString("tok", "").isEmpty()) return;
        p.edit().putBoolean("duty", true).apply();
        Intent i = new Intent(ctx, DutyService.class).setAction("start");
        try { if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i); else ctx.startService(i); } catch (Exception e) { }
    }
    static void stopDuty(Context ctx) {
        SharedPreferences p = ctx.getSharedPreferences("lounge", Context.MODE_PRIVATE);
        if (!p.getBoolean("duty", false)) return;
        p.edit().putBoolean("duty", false).apply();
        try { ctx.startService(new Intent(ctx, DutyService.class).setAction("stop")); } catch (Exception e) { }
    }

    @Override
    public void onReceive(Context ctx, Intent in) {
        SharedPreferences p = ctx.getSharedPreferences("lounge", Context.MODE_PRIVATE);
        String a = in == null || in.getAction() == null ? "" : in.getAction();
        if (p.getBoolean("cfg_auto", false)) {
            if (START.equals(a) || (!STOP.equals(a) && inHours(p))) startDuty(ctx);
            else if (STOP.equals(a) || !inHours(p)) stopDuty(ctx);
        }
        schedule(ctx);
        if (p.getBoolean("al_on", false) && !AlertService.running && !STOP.equals(a) && !START.equals(a)) AlertService.start(ctx);
        if (p.getBoolean("sms_on", false) && !SmsService.running && !STOP.equals(a) && !START.equals(a)) SmsService.start(ctx);   /* v1.12: restart ke baad SMS */   /* v1.9: phone restart ke baad alerts dobara */
    }
}
