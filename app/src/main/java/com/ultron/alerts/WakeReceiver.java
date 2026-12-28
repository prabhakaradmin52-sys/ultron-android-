package com.ultron.alerts;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Starts FRIDAY at 08:00 India time each day, re-arms that alarm after the phone restarts,
 * and brings FRIDAY back if Android closed her while she should be watching (watchdog).
 */
public class WakeReceiver extends BroadcastReceiver {
    public static final String ACTION_MORNING = "com.ultron.alerts.MORNING";
    public static final String ACTION_WATCHDOG = "com.ultron.alerts.WATCHDOG";

    @Override public void onReceive(Context c, Intent intent) {
        Store s = new Store(c);
        boolean watchdog = intent != null && ACTION_WATCHDOG.equals(intent.getAction());
        UltronService.scheduleNextStart(c);
        if (!s.connected() || !Store.workHours()) return;
        if (watchdog) {
            if (!s.getBool("want_run", false) || UltronService.running) return; // stopped on purpose, or still fine
            s.log("FRIDAY was closed by the phone — starting again.");
        } else if (!s.getBool("auto_start", true)) {
            return; // morning start switched off by the user
        }
        try {
            c.startForegroundService(new Intent(c, UltronService.class));
        } catch (Exception e) {
            // Android refused a background start (battery optimisation still on): ask with a tap instead
            UltronService.channels(c);
            PendingIntent pi = PendingIntent.getActivity(c, 3, new Intent(c, MainActivity.class).putExtra("start", true), PendingIntent.FLAG_IMMUTABLE);
            Notification n = new Notification.Builder(c, UltronService.CH_ALERT)
                    .setSmallIcon(R.drawable.ic_stat)
                    .setContentTitle(watchdog ? "FRIDAY stopped" : "Good morning, sir")
                    .setContentText(watchdog ? "Tap to start FRIDAY again. Tip: allow running with screen off." : "Tap to start FRIDAY for today.")
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .build();
            c.getSystemService(NotificationManager.class).notify(2, n);
        }
    }
}
