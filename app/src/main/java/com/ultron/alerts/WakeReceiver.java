package com.ultron.alerts;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Starts ULTRON at 08:00 India time each day, and re-arms that alarm after the phone restarts. */
public class WakeReceiver extends BroadcastReceiver {
    public static final String ACTION_MORNING = "com.ultron.alerts.MORNING";

    @Override public void onReceive(Context c, Intent intent) {
        Store s = new Store(c);
        UltronService.scheduleNextStart(c);
        if (!s.connected() || !s.getBool("auto_start", true)) return;
        if (!Store.workHours()) return;
        try {
            c.startForegroundService(new Intent(c, UltronService.class));
        } catch (Exception e) {
            // Android refused a background start (battery optimisation still on): ask with a tap instead
            UltronService.channels(c);
            PendingIntent pi = PendingIntent.getActivity(c, 3, new Intent(c, MainActivity.class).putExtra("start", true), PendingIntent.FLAG_IMMUTABLE);
            Notification n = new Notification.Builder(c, UltronService.CH_ALERT)
                    .setSmallIcon(R.drawable.ic_stat)
                    .setContentTitle("Good morning, sir")
                    .setContentText("Tap to start ULTRON for today.")
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .build();
            c.getSystemService(NotificationManager.class).notify(2, n);
        }
    }
}
