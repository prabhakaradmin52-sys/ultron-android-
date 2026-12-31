package com.ultron.alerts;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.speech.tts.TextToSpeech;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Locale;

/** One simple screen: connect to ServiceDesk Plus once, then start/stop, voice language and the activity log. */
public class MainActivity extends Activity {
    private static final int CY = Color.rgb(95, 215, 255), BG = Color.rgb(4, 10, 18), PANEL = Color.rgb(10, 24, 40), TXT = Color.rgb(215, 235, 250);

    private Store store;
    private TextView status, logView, connectedText;
    private LinearLayout connectBox, connectedBox;
    private Button startBtn, langBtn, batteryBtn;
    private EditText idIn, secretIn, codeIn;
    private TextToSpeech testTts;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable tick = new Runnable() { @Override public void run() { refresh(); ui.postDelayed(this, 3000); } };

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        store = new Store(this);
        UltronService.channels(this);
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(18);
        root.setPadding(pad, dp(28), pad, pad);
        scroll.addView(root);

        TextView title = text("ULTRON", 34, CY);
        title.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        title.setLetterSpacing(0.3f);
        root.addView(title);
        root.addView(text("Ticket alerts for IT Hardware, Applications and Network · speaks until 6 PM India time", 13, Color.rgb(120, 160, 190)));

        status = text("", 15, TXT);
        status.setPadding(0, dp(14), 0, dp(6));
        root.addView(status);

        // --- connect to ServiceDesk Plus (Zoho Self Client) ---
        connectBox = panel(root);
        connectBox.addView(text("Connect to ServiceDesk Plus", 17, CY));
        connectBox.addView(text("From api-console.zoho.com → Self Client: paste the Client ID, Client Secret and a fresh code (scope SDPOnDemand.requests.READ). They stay on this phone only.", 13, Color.rgb(150, 180, 205)));
        idIn = input("Client ID", false);
        secretIn = input("Client Secret", true);
        codeIn = input("Code (valid for a few minutes)", false);
        connectBox.addView(idIn);
        connectBox.addView(secretIn);
        connectBox.addView(codeIn);
        Button connect = button("Connect");
        connect.setOnClickListener(v -> doConnect());
        connectBox.addView(connect);

        connectedBox = panel(root);
        connectedText = text("Connected to ServiceDesk Plus ✓", 15, Color.rgb(95, 255, 160));
        connectedBox.addView(connectedText);
        Button disconnect = button("Disconnect");
        disconnect.setOnClickListener(v -> { stopService(new Intent(this, UltronService.class)); store.disconnect(); store.log("Disconnected."); refresh(); });
        connectedBox.addView(disconnect);

        // --- controls ---
        LinearLayout controls = panel(root);
        startBtn = button("Start");
        startBtn.setOnClickListener(v -> toggle());
        controls.addView(startBtn);
        batteryBtn = button("Allow running with screen off");
        batteryBtn.setOnClickListener(v -> askBattery());
        controls.addView(batteryBtn);
        langBtn = button("");
        langBtn.setOnClickListener(v -> { store.put("lang", store.telugu() ? "en" : "te"); refresh(); });
        controls.addView(langBtn);
        Button test = button("Test voice");
        test.setOnClickListener(v -> testVoice());
        controls.addView(test);
        CheckBox auto = new CheckBox(this);
        auto.setText("Start by myself at 8 AM India time");
        auto.setTextColor(TXT);
        auto.setChecked(store.getBool("auto_start", true));
        auto.setOnCheckedChangeListener((x, on) -> store.putBool("auto_start", on));
        controls.addView(auto);

        root.addView(text("Activity", 17, CY));
        logView = text("", 13, Color.rgb(180, 205, 225));
        logView.setTypeface(Typeface.MONOSPACE);
        root.addView(logView);

        setContentView(scroll);
        UltronService.scheduleNextStart(this);
        if (getIntent().getBooleanExtra("start", false) && store.connected()) startForegroundService(new Intent(this, UltronService.class));
    }

    @Override protected void onResume() { super.onResume(); ui.post(tick); }
    @Override protected void onPause() { ui.removeCallbacks(tick); super.onPause(); }
    @Override protected void onDestroy() { if (testTts != null) testTts.shutdown(); super.onDestroy(); }

    private void refresh() {
        boolean on = UltronService.running, conn = store.connected();
        connectBox.setVisibility(conn ? View.GONE : View.VISIBLE);
        connectedBox.setVisibility(conn ? View.VISIBLE : View.GONE);
        startBtn.setEnabled(conn);
        startBtn.setText(on ? "Stop ULTRON" : "Start ULTRON");
        langBtn.setText(store.telugu() ? "Voice: Telugu (tap for English)" : "Voice: English (tap for Telugu)");
        PowerManager pm = getSystemService(PowerManager.class);
        boolean free = pm.isIgnoringBatteryOptimizations(getPackageName());
        batteryBtn.setVisibility(free ? View.GONE : View.VISIBLE);
        String st = !conn ? "Not connected yet." : on ? "● Watching your tickets every minute." : Store.workHours() ? "○ Stopped. Tap Start." : "○ Quiet hours. Starts at 8 AM India time.";
        if (conn && !free) st += "\n⚠ Tap “Allow running with screen off”, or Android may pause me.";
        status.setText(st);
        logView.setText(store.get("log"));
    }

    private void toggle() {
        Intent i = new Intent(this, UltronService.class);
        if (UltronService.running) { i.setAction(UltronService.ACTION_STOP); startService(i); }
        else startForegroundService(i);
        ui.postDelayed(this::refresh, 800);
    }

    private void askBattery() {
        try {
            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + getPackageName())));
        } catch (Exception e) {
            startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        }
    }

    private void doConnect() {
        final String id = idIn.getText().toString().trim(), secret = secretIn.getText().toString().trim(), code = codeIn.getText().toString().trim();
        if (id.isEmpty() || secret.isEmpty() || code.isEmpty()) { status.setText("Fill in all three boxes."); return; }
        status.setText("Connecting…");
        new Thread(() -> {
            String msg;
            try {
                Sdp.connect(store, id, secret, code);
                Sdp.list(store, Sdp.Q_MINE); // proves the token can read requests
                msg = "Connected ✓ Now tap Start ULTRON.";
                store.log("Connected to ServiceDesk Plus.");
            } catch (Exception e) {
                msg = "Could not connect: " + e.getMessage();
            }
            final String m = msg;
            ui.post(() -> { codeIn.setText(""); secretIn.setText(""); refresh(); status.setText(m); });
        }).start();
    }

    private void testVoice() {
        final boolean te = store.telugu();
        if (testTts != null) testTts.shutdown();
        testTts = new TextToSpeech(this, s -> {
            if (s != TextToSpeech.SUCCESS) return;
            Locale l = te && testTts.isLanguageAvailable(new Locale("te", "IN")) >= TextToSpeech.LANG_AVAILABLE ? new Locale("te", "IN") : Locale.UK;
            UltronService.useVoice(testTts, l);
            testTts.speak(l.getLanguage().equals("te") ? "నమస్కారం సార్. నేను అల్ట్రాన్. మీ టికెట్లను గమనిస్తున్నాను." : "Good day, sir. ULTRON here. I will keep an eye on your tickets.",
                    TextToSpeech.QUEUE_FLUSH, null, "test");
        });
    }

    // ---- tiny view helpers ----
    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private TextView text(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setPadding(0, dp(4), 0, dp(4));
        return t;
    }

    private LinearLayout panel(LinearLayout root) {
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        p.setPadding(dp(14), dp(12), dp(14), dp(12));
        GradientDrawable g = new GradientDrawable();
        g.setColor(PANEL);
        g.setStroke(dp(1), Color.rgb(26, 59, 90));
        p.setBackground(g);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(8), 0, dp(8));
        root.addView(p, lp);
        return p;
    }

    private EditText input(String hint, boolean secret) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setHintTextColor(Color.rgb(90, 120, 145));
        e.setTextColor(TXT);
        e.setSingleLine(true);
        e.setInputType(secret ? InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD : InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        return e;
    }

    private Button button(String s) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextColor(BG);
        b.setGravity(Gravity.CENTER);
        GradientDrawable g = new GradientDrawable();
        g.setColor(CY);
        g.setCornerRadius(dp(6));
        b.setBackground(g);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(46));
        lp.setMargins(0, dp(6), 0, dp(6));
        b.setLayoutParams(lp);
        return b;
    }
}
