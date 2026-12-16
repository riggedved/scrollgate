package com.scrollgate;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.util.TypedValue;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

public class MainActivity extends Activity {
    private Store store;
    private TextView status, usage, pendingNote;
    private EditText limitInput;
    private Button enableBtn;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        store = new Store(this);

        ScrollView scroll = new ScrollView(this);
        scroll.setFitsSystemWindows(true);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(20), dp(20), dp(20), dp(32));
        scroll.addView(col);

        TextView title = text(col, "ScrollGate", 26);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        text(col, "Instagram without the endless scroll.", 15);

        header(col, "Status");
        status = text(col, "", 16);
        enableBtn = new Button(this);
        enableBtn.setText("Open Accessibility settings");
        enableBtn.setOnClickListener(v -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        col.addView(enableBtn);
        small(col, "In Accessibility settings, find ScrollGate (sometimes under \"Downloaded apps\" or "
                + "\"Installed apps\") and turn it on.\n\nIf the switch is greyed out (Android 13 and newer): "
                + "open Settings > Apps > ScrollGate, tap ⋮ at the top right, choose \"Allow restricted settings\", "
                + "then try again.");

        header(col, "Today");
        usage = text(col, "", 16);

        header(col, "Daily scroll time (minutes)");
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        limitInput = new EditText(this);
        limitInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        limitInput.setEms(4);
        row.addView(limitInput);
        Button save = new Button(this);
        save.setText("Save");
        save.setOnClickListener(v -> saveLimit());
        row.addView(save);
        col.addView(row);
        pendingNote = small(col, "");
        small(col, "Lowering the limit works right away. Raising it starts tomorrow, "
                + "so you can't give yourself more time in the moment. 0 means no scrolling at all.");

        header(col, "What ScrollGate does");
        text(col, "Uses scroll time, then blocked:\n"
                + "  • Home feed\n  • Reels tab\n  • Explore grid\n"
                + "  • Swiping to more reels after one someone sent you\n\n"
                + "Always allowed:\n"
                + "  • DMs and Instants\n  • Reels sent to you in DMs\n  • Stories\n"
                + "  • Profiles\n  • Search\n  • Posting", 15);

        header(col, "Troubleshooting");
        Switch debug = new Switch(this);
        debug.setText("Show debug info on Instagram");
        debug.setChecked(store.debug());
        debug.setOnCheckedChangeListener((b, on) -> store.setDebug(on));
        col.addView(debug);
        Button copy = new Button(this);
        copy.setText("Copy last Instagram screen info");
        copy.setOnClickListener(v -> copyDump());
        col.addView(copy);
        small(col, "If something is blocked that shouldn't be (or the other way round): turn on debug, "
                + "open that screen in Instagram, come back here, tap Copy and send the text to whoever is fixing the app.");

        setContentView(scroll);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    private void refresh() {
        boolean on = serviceEnabled();
        status.setText(on ? "✅ ScrollGate is ON" : "❌ ScrollGate is OFF. Turn it on below.");
        enableBtn.setVisibility(on ? View.GONE : View.VISIBLE);
        int limit = store.limitMinutes();
        long usedMin = store.usedMs() / 60000;
        long leftSec = store.remainingMs() / 1000;
        usage.setText("Used " + usedMin + " of " + limit + " min. "
                + (leftSec / 60) + ":" + String.format("%02d", leftSec % 60) + " left.");
        limitInput.setText(String.valueOf(limit));
        int pending = store.pendingLimit();
        pendingNote.setText(pending >= 0 ? "Tomorrow the limit becomes " + pending + " min." : "");
        pendingNote.setVisibility(pending >= 0 ? View.VISIBLE : View.GONE);
    }

    private void saveLimit() {
        int v;
        try {
            v = Integer.parseInt(limitInput.getText().toString().trim());
        } catch (NumberFormatException e) {
            Toast.makeText(this, "Enter a number of minutes", Toast.LENGTH_SHORT).show();
            return;
        }
        if (v < 0 || v > 600) {
            Toast.makeText(this, "Use 0 to 600 minutes", Toast.LENGTH_SHORT).show();
            return;
        }
        boolean now = store.setLimit(v);
        Toast.makeText(this, now ? "Saved" : "Saved. The higher limit starts tomorrow.", Toast.LENGTH_SHORT).show();
        refresh();
    }

    private void copyDump() {
        String d = store.lastDump();
        if (d.isEmpty()) {
            Toast.makeText(this, "Nothing yet. Turn on debug and open Instagram first.", Toast.LENGTH_LONG).show();
            return;
        }
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        cm.setPrimaryClip(ClipData.newPlainText("ScrollGate screen info", d));
        Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show();
    }

    private boolean serviceEnabled() {
        String s = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (s == null) return false;
        ComponentName cn = new ComponentName(this, GateService.class);
        return s.contains(cn.flattenToString()) || s.contains(cn.flattenToShortString());
    }

    private TextView text(LinearLayout parent, String t, int sp) {
        TextView tv = new TextView(this);
        tv.setText(t);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setPadding(0, dp(4), 0, dp(4));
        parent.addView(tv);
        return tv;
    }

    private TextView small(LinearLayout parent, String t) {
        TextView tv = text(parent, t, 13);
        tv.setAlpha(0.7f);
        return tv;
    }

    private void header(LinearLayout parent, String t) {
        TextView tv = text(parent, t, 18);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(0, dp(20), 0, dp(4));
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
