package com.ultron.alerts;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.speech.tts.TextToSpeech;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Runs in the foreground (with a small permanent notification) and checks ServiceDesk Plus every minute,
 * even with the screen off. Speaks and notifies: new tickets in the 3 teams, tickets assigned to me,
 * tickets someone takes from the queue, and SLA warnings. Stops itself at 18:00 India time.
 */
public class UltronService extends Service {
    public static final String CH_ALERT = "alerts", CH_RUN = "running";
    public static final String ACTION_STOP = "com.ultron.alerts.STOP";
    private static final int FG_ID = 1;
    private static final long EVERY_MS = 60_000L;

    public static volatile boolean running = false;

    private Store store;
    private TextToSpeech tts;
    private volatile boolean ttsReady = false;
    private final List<String[]> pendingSpeech = new ArrayList<>();
    private PowerManager.WakeLock wake;
    private Thread worker;
    private volatile boolean alive = false;
    private int alertId = 100;

    // in-memory state; the first check after a start only records what exists (no flood of old alerts)
    private Set<String> seenNew = null, seenMine = null;
    private Map<String, String[]> unq = null; // number -> {id, group}
    private final Map<String, Long> takenWait = new HashMap<>();

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        store = new Store(this);
        channels(this);
        tts = new TextToSpeech(this, status -> {
            if (status == TextToSpeech.SUCCESS) {
                tts.setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
                tts.setSpeechRate(store.telugu() ? 1.15f : 1.0f);
                ttsReady = true;
                synchronized (pendingSpeech) { for (String[] s : pendingSpeech) say(s[0], s[1]); pendingSpeech.clear(); }
            }
        });
    }

    public static void channels(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        NotificationChannel a = new NotificationChannel(CH_ALERT, "Ticket alerts", NotificationManager.IMPORTANCE_HIGH);
        a.setDescription("New tickets, tickets taken, SLA warnings");
        nm.createNotificationChannel(a);
        NotificationChannel r = new NotificationChannel(CH_RUN, "ULTRON running", NotificationManager.IMPORTANCE_LOW);
        r.setDescription("Shows while ULTRON is watching your tickets");
        nm.createNotificationChannel(r);
    }

    private Notification runningNote(String text) {
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 1, new Intent(this, UltronService.class).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CH_RUN)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("ULTRON is watching your tickets")
                .setContentText(text)
                .setContentIntent(open)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "Stop", stop).build())
                .build();
    }

    private void updateRunning(String text) {
        getSystemService(NotificationManager.class).notify(FG_ID, runningNote(text));
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            store.putBool("want_run", false);
            cancelWatchdog(this);
            store.log("Stopped.");
            stopSelf();
            return START_NOT_STICKY;
        }
        Notification n = runningNote("Starting…");
        if (Build.VERSION.SDK_INT >= 29) startForeground(FG_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        else startForeground(FG_ID, n);
        if (!alive) {
            alive = true;
            running = true;
            store.putBool("want_run", true);
            PowerManager pm = getSystemService(PowerManager.class);
            wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ultron:watch");
            wake.acquire(11 * 60 * 60 * 1000L);
            worker = new Thread(this::loop, "ultron-watch");
            worker.start();
            store.log("Started. Checking every minute until 6 PM India time.");
        }
        scheduleNextStart(this);
        scheduleWatchdog(this, WATCHDOG_MS);
        return START_STICKY;
    }

    /** Swiped away from recent apps: keep going, and if Android ends the process anyway, come back in a few seconds. */
    @Override public void onTaskRemoved(Intent rootIntent) {
        if (store.getBool("want_run", false) && Store.workHours()) {
            store.log("App closed — I keep watching in the background.");
            scheduleWatchdog(this, 3_000L);
        }
        super.onTaskRemoved(rootIntent);
    }

    private static final long WATCHDOG_MS = 5 * 60_000L;

    /**
     * Safety net: an alarm that fires only if ULTRON stops checking (each check pushes it 5 minutes further on).
     * If it fires while ULTRON should be running, WakeReceiver starts him again.
     */
    public static void scheduleWatchdog(Context c, long inMs) {
        c.getSystemService(AlarmManager.class).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + inMs, watchdogIntent(c));
    }

    public static void cancelWatchdog(Context c) {
        c.getSystemService(AlarmManager.class).cancel(watchdogIntent(c));
    }

    private static PendingIntent watchdogIntent(Context c) {
        return PendingIntent.getBroadcast(c, 8, new Intent(c, WakeReceiver.class).setAction(WakeReceiver.ACTION_WATCHDOG),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    @Override public void onDestroy() {
        alive = false;
        running = false;
        if (worker != null) worker.interrupt();
        if (wake != null && wake.isHeld()) wake.release();
        if (tts != null) tts.shutdown();
        super.onDestroy();
    }

    /** Alarm for the next 08:00 India time, so ULTRON starts itself each morning. */
    public static void scheduleNextStart(Context c) {
        AlarmManager am = c.getSystemService(AlarmManager.class);
        PendingIntent pi = PendingIntent.getBroadcast(c, 7, new Intent(c, WakeReceiver.class).setAction(WakeReceiver.ACTION_MORNING),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, Store.nextStart(), pi);
    }

    private void loop() {
        while (alive) {
            if (!Store.workHours()) {
                if (seenMine != null) {
                    store.log("It's 6 PM India time. Going quiet until 8 AM.");
                    String[] bye = goodbye();
                    say(bye[0], bye[1]);
                    try { Thread.sleep(8000); } catch (InterruptedException e) { /* stopping */ }
                } else {
                    store.log("Outside 8 AM – 6 PM India time. I'll start by myself at 8 AM.");
                }
                alive = false;
                stopSelf();
                return;
            }
            scheduleWatchdog(this, WATCHDOG_MS);
            greetOnce();
            try {
                check();
                updateRunning("Last check " + hhmm() + " · next in 1 min · stops 6 PM IST");
            } catch (Sdp.SdpException e) {
                store.log("⚠ " + e.getMessage());
                updateRunning("Problem at " + hhmm() + ": " + e.getMessage());
                if (e.auth && !store.getBool("auth_warned", false)) {
                    store.putBool("auth_warned", true);
                    alert("ULTRON can't sign in to ServiceDesk Plus", "Open ULTRON and connect again.", null);
                }
            } catch (Exception e) {
                store.log("⚠ Check failed: " + e.getClass().getSimpleName() + " " + (e.getMessage() == null ? "" : e.getMessage()));
                updateRunning("No connection at " + hhmm() + " · retrying");
            }
            try { Thread.sleep(EVERY_MS); } catch (InterruptedException e) { return; }
        }
    }

    /** Once a day, the first time ULTRON runs in work hours: good morning (or afternoon) plus any festival, holiday or weekday line. */
    private void greetOnce() {
        java.util.Calendar c = java.util.Calendar.getInstance(Store.IST);
        String day = c.get(java.util.Calendar.YEAR) + "-" + c.get(java.util.Calendar.DAY_OF_YEAR);
        if (day.equals(store.get("greeted_day"))) return;
        store.put("greeted_day", day);
        int h = c.get(java.util.Calendar.HOUR_OF_DAY);
        String en = h < 12 ? "Good morning, sir." : h < 17 ? "Good afternoon, sir." : "Good evening, sir.";
        String te = h < 12 ? "శుభోదయం సార్." : h < 17 ? "నమస్కారం సార్." : "శుభ సాయంత్రం సార్.";
        String[] oc = occasion(c);
        if (oc != null) { en += " " + oc[0]; te += " " + oc[1]; }
        en += " ULTRON is online and watching your tickets.";
        te += " అల్ట్రాన్ సిద్ధంగా ఉంది, మీ టికెట్లను గమనిస్తున్నాను.";
        store.log("👋 " + en);
        say(en, te);
        if (oc != null) alert(oc[0], "ULTRON wishes you a great day.", null);
    }

    /** Festivals and national holidays on fixed dates (India time), otherwise a Monday or Friday line; null on an ordinary day. */
    static String[] occasion(java.util.Calendar c) {
        int m = c.get(java.util.Calendar.MONTH) + 1, d = c.get(java.util.Calendar.DAY_OF_MONTH), y = c.get(java.util.Calendar.YEAR);
        int wd = c.get(java.util.Calendar.DAY_OF_WEEK);
        if (m == 1 && d == 1) return new String[]{"Happy New Year, sir! Wishing you a wonderful " + y + ".", "నూతన సంవత్సర శుభాకాంక్షలు సార్! " + y + " మీకు అద్భుతంగా ఉండాలి."};
        if (m == 12 && d == 31) return new String[]{"It is New Year's Eve, sir, the last day of " + y + ". Let us finish the year strong.", "ఈ రోజు " + y + " చివరి రోజు సార్. సంవత్సరాన్ని బాగా ముగిద్దాం."};
        if (m == 1 && (d == 14 || d == 15)) return new String[]{"Happy Sankranti, sir!", "సంక్రాంతి శుభాకాంక్షలు సార్!"};
        if (m == 1 && d == 26) return new String[]{"Happy Republic Day, sir!", "గణతంత్ర దినోత్సవ శుభాకాంక్షలు సార్!"};
        if (m == 5 && d == 1) return new String[]{"Happy Labour Day, sir. Thank you for all the hard work.", "కార్మిక దినోత్సవ శుభాకాంక్షలు సార్."};
        if (m == 8 && d == 15) return new String[]{"Happy Independence Day, sir!", "స్వాతంత్ర్య దినోత్సవ శుభాకాంక్షలు సార్!"};
        if (m == 10 && d == 2) return new String[]{"Happy Gandhi Jayanti, sir.", "గాంధీ జయంతి శుభాకాంక్షలు సార్."};
        if (m == 12 && d == 24) return new String[]{"It is Christmas Eve, sir.", "ఈ రోజు క్రిస్మస్ ఈవ్ సార్."};
        if (m == 12 && d == 25) return new String[]{"Merry Christmas, sir!", "క్రిస్మస్ శుభాకాంక్షలు సార్!"};
        if (wd == java.util.Calendar.MONDAY) return new String[]{"A fresh week begins.", "కొత్త వారం మొదలైంది."};
        if (wd == java.util.Calendar.FRIDAY) return new String[]{"It is Friday, sir, the weekend is almost here.", "ఈ రోజు శుక్రవారం సార్, వారాంతం దగ్గర్లోనే ఉంది."};
        return null;
    }

    /** The 6 PM goodbye, with a weekend or New Year touch. */
    private static String[] goodbye() {
        java.util.Calendar c = java.util.Calendar.getInstance(Store.IST);
        int m = c.get(java.util.Calendar.MONTH) + 1, d = c.get(java.util.Calendar.DAY_OF_MONTH), wd = c.get(java.util.Calendar.DAY_OF_WEEK);
        String en = "It is six o'clock, sir. I will go quiet now. ", te = "సార్, ఆరు అయ్యింది. ఇక నేను నిశ్శబ్దంగా ఉంటాను. ";
        if (m == 12 && d == 31) { en += "Happy New Year in advance, enjoy the celebrations!"; te += "ముందుగానే నూతన సంవత్సర శుభాకాంక్షలు!"; }
        else if (wd == java.util.Calendar.FRIDAY) { en += "Have a lovely weekend."; te += "వారాంతం బాగా గడపండి."; }
        else { en += "Have a good evening. Back at eight tomorrow morning."; te += "శుభ సాయంత్రం. రేపు ఉదయం ఎనిమిదికి మళ్ళీ వస్తాను."; }
        return new String[]{en, te};
    }

    private static String hhmm() {
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("HH:mm", Locale.US);
        f.setTimeZone(Store.IST);
        return f.format(new java.util.Date());
    }

    private void check() throws Exception {
        JSONArray newer = Sdp.list(store, Sdp.Q_NEW);
        JSONArray queue = Sdp.list(store, Sdp.Q_UNASSIGNED);
        JSONArray mine = Sdp.list(store, Sdp.Q_MINE);
        store.putBool("auth_warned", false);

        Set<String> mineNums = new HashSet<>();
        for (int i = 0; i < mine.length(); i++) mineNums.add(Sdp.num(mine.getJSONObject(i)));

        List<String[]> lines = new ArrayList<>(); // {english, telugu}

        // 1. new tickets raised in the 3 teams (said first)
        Set<String> nowNew = new HashSet<>();
        List<JSONObject> fresh = new ArrayList<>();
        for (int i = 0; i < newer.length(); i++) {
            JSONObject r = newer.getJSONObject(i);
            String n = Sdp.num(r);
            nowNew.add(n);
            if (seenNew != null && !seenNew.contains(n)) fresh.add(r);
        }
        if (seenNew == null) seenNew = nowNew; else seenNew.addAll(nowNew);
        if (!fresh.isEmpty()) {
            StringBuilder en = new StringBuilder(fresh.size() == 1 ? "Sir, new ticket raised. " : "Sir, " + fresh.size() + " new tickets raised. ");
            StringBuilder te = new StringBuilder(fresh.size() == 1 ? "సార్, కొత్త టికెట్ వచ్చింది. " : "సార్, " + fresh.size() + " కొత్త టికెట్లు వచ్చాయి. ");
            for (int i = 0; i < fresh.size(); i++) {
                JSONObject r = fresh.get(i);
                String n = Sdp.num(r), team = Sdp.team(Sdp.name(r, "group")), subj = r.optString("subject", ""), by = Sdp.name(r, "requester");
                if (i < 5) {
                    en.append("Ticket ").append(Sdp.digits(n)).append(", ").append(team).append(": ").append(subj.isEmpty() ? "no subject" : subj)
                            .append(". From ").append(by.isEmpty() ? "a user" : by).append(". ");
                    te.append("టికెట్ ").append(Sdp.digits(n)).append(", ").append(team).append(". ").append(subj).append(". ");
                }
                alert("New ticket #" + n + " · " + team, subj + (by.isEmpty() ? "" : " — " + by), r.optString("id"));
                store.log("NEW #" + n + " " + team + ": " + subj);
            }
            if (fresh.size() > 5) en.append("And ").append(fresh.size() - 5).append(" more.");
            lines.add(new String[]{en.toString(), te.toString()});
        }

        // 2. tickets someone took from the queue (checked again for a minute or two so the technician has loaded)
        if (queue.length() < 100) {
            Map<String, String[]> cur = new HashMap<>();
            for (int i = 0; i < queue.length(); i++) {
                JSONObject r = queue.getJSONObject(i);
                cur.put(Sdp.num(r), new String[]{r.optString("id"), Sdp.name(r, "group")});
            }
            if (unq != null) {
                for (Map.Entry<String, String[]> e : unq.entrySet())
                    if (!cur.containsKey(e.getKey()) && !takenWait.containsKey(e.getKey())) takenWait.put(e.getKey(), System.currentTimeMillis());
                for (String n : cur.keySet()) takenWait.remove(n);
                Map<String, String[]> known = new HashMap<>(unq);
                known.putAll(cur);
                List<String> done = new ArrayList<>();
                List<String[]> taken = new ArrayList<>();
                for (Map.Entry<String, Long> w : takenWait.entrySet()) {
                    String n = w.getKey();
                    String[] info = known.get(n);
                    if (info == null) { done.add(n); continue; }
                    String tech = "";
                    try { tech = Sdp.name(Sdp.request(store, info[0]), "technician"); } catch (Exception ignored) { /* try again next minute */ }
                    boolean waitedEnough = System.currentTimeMillis() - w.getValue() > 150_000L;
                    if (tech.isEmpty() && !waitedEnough) continue;
                    done.add(n);
                    if (mineNums.contains(n)) continue; // assigned to me: covered by "you have a new ticket"
                    String team = Sdp.team(info[1]);
                    if (!tech.isEmpty()) {
                        taken.add(new String[]{"Ticket " + Sdp.digits(n) + ", " + team + ", has been taken by " + tech + ".",
                                "టికెట్ " + Sdp.digits(n) + ", " + team + ", " + tech + " తీసుకున్నారు."});
                        alert("#" + n + " taken by " + tech, team, info[0]);
                        store.log("TAKEN #" + n + " by " + tech);
                    } else {
                        taken.add(new String[]{"Ticket " + Sdp.digits(n) + ", " + team + ", is no longer waiting in the queue.",
                                "టికెట్ " + Sdp.digits(n) + ", " + team + ", క్యూలో లేదు."});
                        store.log("LEFT QUEUE #" + n);
                    }
                }
                for (String n : done) takenWait.remove(n);
                if (taken.size() > 4) lines.add(new String[]{"Sir, " + taken.size() + " tickets were picked up from the queue.", "సార్, " + taken.size() + " టికెట్లు క్యూలో నుండి తీసుకున్నారు."});
                else for (int i = 0; i < taken.size(); i++) lines.add(i == 0 ? new String[]{"Sir, " + taken.get(i)[0], "సార్, " + taken.get(i)[1]} : taken.get(i));
                for (String n : done) known.remove(n);
            }
            unq = cur;
        }

        // 3. tickets newly assigned to me
        List<JSONObject> mineNew = new ArrayList<>();
        for (int i = 0; i < mine.length(); i++) {
            JSONObject r = mine.getJSONObject(i);
            if (seenMine != null && !seenMine.contains(Sdp.num(r))) mineNew.add(r);
        }
        if (seenMine == null) seenMine = new HashSet<>(mineNums); else seenMine.addAll(mineNums);
        if (!mineNew.isEmpty()) {
            JSONObject r = mineNew.get(0);
            lines.add(mineNew.size() == 1
                    ? new String[]{"You have one new ticket, sir. " + r.optString("subject", "") + ".", "సార్, మీకు ఒక కొత్త టికెట్ వచ్చింది."}
                    : new String[]{"You have " + mineNew.size() + " new tickets, sir. The latest: " + r.optString("subject", "") + ".", "సార్, మీకు " + mineNew.size() + " కొత్త టికెట్లు వచ్చాయి."});
            for (JSONObject m : mineNew) {
                alert("Assigned to you: #" + Sdp.num(m), m.optString("subject", ""), m.optString("id"));
                store.log("MINE #" + Sdp.num(m) + ": " + m.optString("subject", ""));
            }
        }

        // 4. SLA warnings: 2 hours and 30 minutes before the due time (On Hold skipped)
        Set<String> warned = store.warned();
        boolean changed = false;
        long now = System.currentTimeMillis();
        for (int i = 0; i < mine.length(); i++) {
            JSONObject r = mine.getJSONObject(i);
            long due = Sdp.time(r, "due_by_time");
            if (due == 0 || "On Hold".equals(Sdp.name(r, "status")) || r.optBoolean("is_overdue", false)) continue;
            long left = due - now;
            String n = Sdp.num(r), key = n + "@" + due;
            if (left > 30 * 60_000L && left <= 2 * 3_600_000L && !warned.contains(key + "@2h") && !warned.contains(key)) {
                warned.add(key + "@2h"); changed = true;
                long mins = left / 60_000L;
                lines.add(new String[]{"Sir, ticket " + Sdp.digits(n) + " breaches its SLA in about " + (mins >= 90 ? "2 hours" : mins >= 60 ? "1 hour" : mins + " minutes") + ". " + r.optString("subject", "") + ".",
                        "సార్, టికెట్ " + Sdp.digits(n) + " గడువు సుమారు " + mins + " నిమిషాల్లో ముగుస్తుంది."});
                alert("SLA in " + mins + " min · #" + n, r.optString("subject", ""), r.optString("id"));
            }
            if (left > 0 && left <= 30 * 60_000L && !warned.contains(key)) {
                warned.add(key); changed = true;
                long mins = Math.max(1, left / 60_000L);
                lines.add(new String[]{"Sir, ticket " + Sdp.digits(n) + " is due in " + mins + (mins == 1 ? " minute. " : " minutes. ") + r.optString("subject", "") + ".",
                        "సార్, టికెట్ " + Sdp.digits(n) + " గడువు ఇంకా " + mins + " నిమిషాల్లో ముగుస్తుంది."});
                alert("Due in " + mins + " min · #" + n, r.optString("subject", ""), r.optString("id"));
            }
        }
        if (changed) store.saveWarned(warned);

        for (String[] l : lines) say(l[0], l[1]);
    }

    private void alert(String title, String text, String id) {
        Intent view = new Intent(Intent.ACTION_VIEW, Uri.parse(Store.ticketUrl(id)));
        PendingIntent pi = PendingIntent.getActivity(this, alertId, view, PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, CH_ALERT)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build();
        getSystemService(NotificationManager.class).notify(alertId++, n);
        if (alertId > 900) alertId = 100;
    }

    private void say(String en, String te) {
        if (!ttsReady) { synchronized (pendingSpeech) { pendingSpeech.add(new String[]{en, te}); } return; }
        boolean useTe = store.telugu() && te != null && !te.isEmpty() && tts.isLanguageAvailable(new Locale("te", "IN")) >= TextToSpeech.LANG_AVAILABLE;
        useVoice(tts, useTe ? new Locale("te", "IN") : Locale.UK);
        tts.speak(useTe ? te : en, TextToSpeech.QUEUE_ADD, null, "u" + System.nanoTime());
    }

    /** ULTRON speaks with a male voice when the phone has one for that language; otherwise the default voice, pitched down a little. */
    public static void useVoice(TextToSpeech t, Locale want) {
        android.speech.tts.Voice v = maleVoice(t, want);
        if (v != null && t.setVoice(v) == TextToSpeech.SUCCESS) { t.setPitch(0.95f); return; }
        t.setLanguage(want);
        t.setPitch(0.85f);
    }

    private static android.speech.tts.Voice maleVoice(TextToSpeech t, Locale want) {
        try {
            Set<android.speech.tts.Voice> vs = t.getVoices();
            if (vs == null) return null;
            android.speech.tts.Voice best = null;
            int bestScore = -1;
            for (android.speech.tts.Voice v : vs) {
                Locale l = v.getLocale();
                if (l == null || !want.getLanguage().equals(l.getLanguage())) continue;
                Set<String> f = v.getFeatures();
                if (f != null && f.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)) continue;
                String n = v.getName().toLowerCase(Locale.US);
                // Google voices: en-gb-x-gbb / gbd / rjs and en-us-x-iol / iom / tpd / tpf are male; Samsung uses "SMTm"
                boolean male = (n.contains("male") && !n.contains("female")) || n.matches(".*-x-(gbb|gbd|rjs|iol|iom|tpd|tpf|tem)(-.*)?") || n.matches(".*smtm\\d.*");
                if (!male) continue;
                int score = (want.getCountry().equals(l.getCountry()) ? 2 : 0) + (v.isNetworkConnectionRequired() ? 0 : 1);
                if (score > bestScore) { best = v; bestScore = score; }
            }
            return best;
        } catch (Exception e) {
            return null;
        }
    }
}
