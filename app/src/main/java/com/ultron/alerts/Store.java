package com.ultron.alerts;

import android.content.Context;
import android.content.SharedPreferences;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;

/** Settings and small state, kept in this app's private storage on the phone only. */
public final class Store {
    public static final String SDP_BASE = "https://sdpondemand.manageengine.com/app/itdesk";
    public static final String ACCOUNTS = "https://accounts.zoho.com";
    public static final TimeZone IST = TimeZone.getTimeZone("Asia/Kolkata");
    /** Spoken alerts stop at 18:00 India time; the service starts again at 08:00. */
    public static final int END_MIN = 18 * 60, START_MIN = 8 * 60;

    private final SharedPreferences p;

    public Store(Context c) {
        p = c.getApplicationContext().getSharedPreferences("ultron", Context.MODE_PRIVATE);
    }

    public String get(String k) { return p.getString(k, ""); }
    public void put(String k, String v) { p.edit().putString(k, v).apply(); }
    public long getLong(String k) { return p.getLong(k, 0L); }
    public void putLong(String k, long v) { p.edit().putLong(k, v).apply(); }
    public boolean getBool(String k, boolean d) { return p.getBoolean(k, d); }
    public void putBool(String k, boolean v) { p.edit().putBoolean(k, v).apply(); }

    public boolean connected() { return !get("refresh").isEmpty(); }
    public boolean telugu() { return "te".equals(get("lang")); }

    public void disconnect() {
        p.edit().remove("refresh").remove("access").remove("access_exp")
                .remove("client_id").remove("client_secret").apply();
    }

    public Set<String> warned() { return new HashSet<>(p.getStringSet("warned", new HashSet<>())); }
    public void saveWarned(Set<String> s) {
        List<String> l = new ArrayList<>(s);
        if (l.size() > 300) l = l.subList(l.size() - 300, l.size());
        p.edit().putStringSet("warned", new HashSet<>(l)).apply();
    }

    /** Activity log shown on the app screen, newest first, last 60 lines. */
    public synchronized void log(String line) {
        SimpleDateFormat f = new SimpleDateFormat("HH:mm", Locale.US);
        f.setTimeZone(IST);
        String all = f.format(new Date()) + "  " + line + "\n" + get("log");
        List<String> lines = new ArrayList<>(Arrays.asList(all.split("\n")));
        if (lines.size() > 60) lines = lines.subList(0, 60);
        put("log", String.join("\n", lines));
    }

    public static int istMinutes() {
        Calendar c = Calendar.getInstance(IST);
        return c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE);
    }

    public static boolean workHours() {
        int m = istMinutes();
        return m >= START_MIN && m < END_MIN;
    }

    /** Next 08:00 India time, as a wall-clock millisecond value. */
    public static long nextStart() {
        Calendar c = Calendar.getInstance(IST);
        c.set(Calendar.HOUR_OF_DAY, START_MIN / 60);
        c.set(Calendar.MINUTE, START_MIN % 60);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        if (c.getTimeInMillis() <= System.currentTimeMillis()) c.add(Calendar.DAY_OF_MONTH, 1);
        return c.getTimeInMillis();
    }

    public static String ticketUrl(String id) {
        return id != null && id.matches("[0-9]+") ? SDP_BASE + "/ui/requests/" + id + "/details" : SDP_BASE + "/ui/requests";
    }
}
