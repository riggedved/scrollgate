package com.scrollgate;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

/** A single Notion-style page: icon, title, callouts, plain lists, one toggle. */
public class MainActivity extends Activity {

    /** Notion's light and dark palettes. */
    private static final class Palette {
        final int bg, text, gray, faint, divider, card, border, accent;
        final int greenBg, greenText, redBg, redText, yellowBg, yellowText;

        Palette(boolean dark) {
            if (dark) {
                bg = Color.rgb(25, 25, 25);
                text = Color.rgb(212, 212, 212);
                gray = Color.rgb(155, 155, 155);
                faint = Color.rgb(110, 110, 110);
                divider = Color.rgb(47, 47, 47);
                card = Color.rgb(37, 37, 37);
                border = Color.rgb(55, 55, 55);
                accent = Color.rgb(35, 131, 226);
                greenBg = Color.rgb(36, 46, 40);
                greenText = Color.rgb(107, 179, 138);
                redBg = Color.rgb(54, 36, 36);
                redText = Color.rgb(224, 108, 108);
                yellowBg = Color.rgb(56, 49, 30);
                yellowText = Color.rgb(222, 184, 92);
            } else {
                bg = Color.WHITE;
                text = Color.rgb(55, 53, 47);
                gray = Color.rgb(120, 119, 116);
                faint = Color.rgb(155, 154, 151);
                divider = Color.rgb(233, 233, 231);
                card = Color.rgb(247, 246, 243);
                border = Color.rgb(227, 226, 224);
                accent = Color.rgb(35, 131, 226);
                greenBg = Color.rgb(237, 243, 236);
                greenText = Color.rgb(68, 131, 97);
                redBg = Color.rgb(253, 235, 236);
                redText = Color.rgb(212, 76, 71);
                yellowBg = Color.rgb(251, 243, 219);
                yellowText = Color.rgb(203, 145, 47);
            }
        }
    }

    private static final int STEP_MIN = 5;
    private static final int MAX_MIN = 600;

    private Store store;
    private Palette c;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private LinearLayout statusCallout;
    private TextView statusEmoji, statusTitle, statusBody;
    private TextView leftBig, usedCaption;
    private ProgressBar bar;
    private EditText limitInput;
    private TextView saveBtn, pendingNote;
    private int draftLimit;       // -1 while the box is empty
    private boolean settingText;  // we're changing the box ourselves, not the user

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            refreshToday();
            refreshStatus(); // also catches the service coming back right after an app update
            handler.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        store = new Store(this);
        boolean dark = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        c = new Palette(dark);
        styleWindow(dark);

        ScrollView scroll = new ScrollView(this);
        scroll.setFitsSystemWindows(true);
        scroll.setBackgroundColor(c.bg);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(22), dp(20), dp(22), dp(24));
        scroll.addView(page);

        // ---- page header
        text(page, "ScrollGate", 28, c.text, true);
        TextView sub = text(page, "Instagram, without the endless scroll.", 14, c.gray, false);
        sub.setPadding(0, dp(2), 0, dp(14));

        // ---- status callout
        statusCallout = new LinearLayout(this);
        statusCallout.setOrientation(LinearLayout.HORIZONTAL);
        statusCallout.setPadding(dp(12), dp(10), dp(12), dp(10));
        statusEmoji = text(statusCallout, "", 16, c.text, false);
        statusEmoji.setPadding(0, 0, dp(12), 0);
        LinearLayout statusTexts = new LinearLayout(this);
        statusTexts.setOrientation(LinearLayout.VERTICAL);
        statusTitle = text(statusTexts, "", 15, c.text, true);
        statusBody = text(statusTexts, "", 14, c.gray, false);
        statusBody.setPadding(0, dp(3), 0, 0);
        statusCallout.addView(statusTexts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        statusCallout.setOnClickListener(v -> {
            if (!serviceEnabled()) startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
        });
        page.addView(statusCallout);

        // ---- today
        heading(page, "Today");
        LinearLayout bigRow = new LinearLayout(this);
        bigRow.setOrientation(LinearLayout.HORIZONTAL);
        bigRow.setBaselineAligned(true);
        leftBig = text(bigRow, "", 34, c.text, true);
        TextView leftWord = text(bigRow, "  left", 16, c.gray, false);
        leftWord.setGravity(Gravity.BOTTOM);
        page.addView(bigRow);
        bar = new ProgressBar(this);
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(6));
        barLp.topMargin = dp(6);
        page.addView(bar, barLp);
        usedCaption = text(page, "", 13, c.gray, false);
        usedCaption.setPadding(0, dp(6), 0, 0);

        // ---- daily limit
        heading(page, "Daily scroll time");
        LinearLayout stepper = new LinearLayout(this);
        stepper.setOrientation(LinearLayout.HORIZONTAL);
        stepper.setGravity(Gravity.CENTER_VERTICAL);
        TextView minus = squareButton(stepper, "−");
        // Type any number of minutes, or use − / + for steps of 5.
        limitInput = new EditText(this);
        limitInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        limitInput.setImeOptions(EditorInfo.IME_ACTION_DONE);
        limitInput.setFilters(new InputFilter[]{new InputFilter.LengthFilter(3)});
        limitInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        limitInput.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        limitInput.setTextColor(c.text);
        limitInput.setGravity(Gravity.CENTER);
        limitInput.setSelectAllOnFocus(true);
        limitInput.setPadding(dp(4), dp(6), dp(4), dp(6));
        setRounded(limitInput, c.card, 0);
        LinearLayout.LayoutParams inLp = new LinearLayout.LayoutParams(dp(72), dp(44));
        inLp.leftMargin = dp(10);
        stepper.addView(limitInput, inLp);
        TextView minLabel = text(stepper, "min", 16, c.gray, false);
        minLabel.setPadding(dp(8), 0, dp(10), 0);
        TextView plus = squareButton(stepper, "+");
        limitInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int d) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int d) { }
            @Override
            public void afterTextChanged(Editable s) {
                if (settingText) return;
                int v;
                try {
                    v = Integer.parseInt(s.toString().trim());
                } catch (NumberFormatException e) {
                    v = -1; // empty: nothing to save yet
                }
                draftLimit = Math.min(MAX_MIN, v);
                refreshLimit(false);
            }
        });
        limitInput.setOnEditorActionListener((v, actionId, ev) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                hideKeyboard();
                if (saveBtn.getVisibility() == View.VISIBLE) saveLimit();
                return true;
            }
            return false;
        });
        View spacer = new View(this);
        stepper.addView(spacer, new LinearLayout.LayoutParams(dp(12), 1, 1));
        saveBtn = pill(stepper, "Save", c.accent, Color.WHITE);
        minus.setOnClickListener(v -> stepLimit(-1));
        plus.setOnClickListener(v -> stepLimit(+1));
        saveBtn.setOnClickListener(v -> saveLimit());
        page.addView(stepper);
        TextView rule = text(page, "Type any minutes or use − / +. Lowering applies now, "
                + "raising starts tomorrow.", 13, c.gray, false);
        rule.setPadding(0, dp(8), 0, 0);
        pendingNote = callout(page, "🕐", "", null, c.yellowBg, c.yellowText);

        // ---- what's limited / open, side by side
        LinearLayout cols = new LinearLayout(this);
        cols.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout limited = column(cols);
        LinearLayout open = column(cols);
        page.addView(cols);
        heading(limited, "Limited");
        row(limited, "🏠", "Home feed");
        row(limited, "🎬", "Reels tab");
        row(limited, "🧭", "Explore");
        row(limited, "👆", "Swiping more reels");
        heading(open, "Always open");
        row(open, "💬", "DMs & Instants");
        row(open, "📨", "Sent reels");
        row(open, "⭕", "Stories");
        row(open, "👤", "Profiles");
        row(open, "🔍", "Search");
        row(open, "➕", "Posting");

        // ---- footer, then the troubleshooting toggle last (the only part that may scroll)
        TextView foot = text(page, "🔒  No internet access. Nothing leaves your phone.", 13, c.faint, false);
        foot.setPadding(0, dp(14), 0, 0);
        divider(page, dp(14));
        final LinearLayout advanced = new LinearLayout(this);
        advanced.setOrientation(LinearLayout.VERTICAL);
        advanced.setVisibility(View.GONE);
        final TextView toggle = text(page, "▸  Troubleshooting", 15, c.text, true);
        toggle.setPadding(0, dp(12), 0, dp(8));
        toggle.setOnClickListener(v -> {
            boolean show = advanced.getVisibility() != View.VISIBLE;
            advanced.setVisibility(show ? View.VISIBLE : View.GONE);
            toggle.setText(show ? "▾  Troubleshooting" : "▸  Troubleshooting");
            if (show) scroll.post(() -> scroll.smoothScrollTo(0, scroll.getChildAt(0).getHeight()));
        });
        page.addView(advanced);
        advanced.setPadding(dp(22), 0, 0, 0);

        Switch debug = new Switch(this);
        debug.setText("Show debug info on Instagram");
        debug.setTextColor(c.text);
        debug.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        debug.setChecked(store.debug());
        int[][] states = {{android.R.attr.state_checked}, {}};
        debug.setThumbTintList(new ColorStateList(states, new int[]{c.accent, c.faint}));
        debug.setTrackTintList(new ColorStateList(states, new int[]{c.accent, c.divider}));
        debug.setOnCheckedChangeListener((b, on) -> store.setDebug(on));
        debug.setPadding(0, dp(4), 0, dp(4));
        advanced.addView(debug);
        TextView copy = pill(advanced, "Copy last Instagram screen info", c.card, c.text);
        ((LinearLayout.LayoutParams) copy.getLayoutParams()).topMargin = dp(10);
        copy.setOnClickListener(v -> copyDump());
        text(advanced, "Something blocked that shouldn't be? Turn on debug, open that screen in "
                + "Instagram, come back and tap Copy.", 13, c.gray, false).setPadding(0, dp(10), 0, 0);

        setContentView(scroll);
    }

    @Override
    protected void onResume() {
        super.onResume();
        int pending = store.pendingLimit();
        draftLimit = pending >= 0 ? pending : store.limitMinutes();
        refreshStatus();
        refreshLimit(true);
        handler.post(ticker);
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(ticker);
    }

    // ---------------------------------------------------------------- state

    private Boolean shownOn;

    private void refreshStatus() {
        boolean on = serviceEnabled();
        if (shownOn != null && shownOn == on) return;
        shownOn = on;
        setRounded(statusCallout, on ? c.greenBg : c.redBg, 0);
        statusEmoji.setText(on ? "✅" : "⚠️");
        statusTitle.setText(on ? "On · watching Instagram only" : "ScrollGate is off");
        statusTitle.setTextColor(on ? c.greenText : c.redText);
        statusBody.setVisibility(on ? View.GONE : View.VISIBLE);
        statusBody.setText("Tap here and turn ScrollGate on. Greyed out? Settings → Apps → "
                + "ScrollGate → ⋮ → Allow restricted settings.");
    }

    private void refreshToday() {
        int limit = store.limitMinutes();
        long left = store.remainingMs();
        long sec = left / 1000;
        leftBig.setText((sec / 60) + ":" + String.format("%02d", sec % 60));
        leftBig.setTextColor(left > 0 ? c.text : c.redText);
        float usedFrac = limit == 0 ? 1f : Math.min(1f, store.usedMs() / (limit * 60_000f));
        bar.set(usedFrac, left > 0 ? c.text : c.redText);
        long usedMin = store.usedMs() / 60_000;
        usedCaption.setText(limit == 0 ? "Scrolling is off today · resets at midnight"
                : usedMin + " of " + limit + " min used · resets at midnight");
    }

    /** @param updateText false while the user is typing, so we don't fight their cursor. */
    private void refreshLimit(boolean updateText) {
        if (updateText) {
            settingText = true;
            limitInput.setText(String.valueOf(draftLimit));
            settingText = false;
        }
        int current = store.limitMinutes();
        int pending = store.pendingLimit();
        int saved = pending >= 0 ? pending : current;
        boolean changed = draftLimit >= 0 && draftLimit != saved;
        saveBtn.setVisibility(changed ? View.VISIBLE : View.INVISIBLE);
        if (changed && draftLimit > current) {
            setCallout(pendingNote, "Saving this starts tomorrow. Today stays " + current + " min.");
        } else if (pending >= 0) {
            setCallout(pendingNote, "Tomorrow your limit becomes " + pending + " min.");
        } else {
            setCallout(pendingNote, null);
        }
    }

    private void stepLimit(int dir) {
        int base = Math.max(0, draftLimit);
        int next = base + dir * STEP_MIN;
        if (dir < 0 && base % STEP_MIN != 0) next = base - base % STEP_MIN;      // 12 → 10
        if (dir > 0 && base % STEP_MIN != 0) next = base + STEP_MIN - base % STEP_MIN; // 12 → 15
        draftLimit = Math.max(0, Math.min(MAX_MIN, next));
        limitInput.clearFocus();
        refreshLimit(true);
    }

    private void saveLimit() {
        if (draftLimit < 0) return;
        boolean now = store.setLimit(draftLimit);
        Toast.makeText(this, now ? "Saved" : "Saved · starts tomorrow", Toast.LENGTH_SHORT).show();
        limitInput.clearFocus();
        hideKeyboard();
        refreshLimit(true);
        refreshToday();
    }

    private void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        imm.hideSoftInputFromWindow(limitInput.getWindowToken(), 0);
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

    // ---------------------------------------------------------------- building blocks

    private void styleWindow(boolean dark) {
        Window w = getWindow();
        w.getDecorView().setBackgroundColor(c.bg);
        w.setStatusBarColor(c.bg);
        w.setNavigationBarColor(c.bg);
        if (!dark) {
            int flags = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            if (Build.VERSION.SDK_INT >= 26) flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            w.getDecorView().setSystemUiVisibility(flags);
        }
    }

    private TextView text(ViewGroup parent, String t, int sp, int color, boolean bold) {
        TextView tv = new TextView(this);
        tv.setText(t);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTextColor(color);
        tv.setTypeface(Typeface.create("sans-serif", bold ? Typeface.BOLD : Typeface.NORMAL));
        tv.setLineSpacing(0, 1.15f);
        parent.addView(tv);
        return tv;
    }

    private void heading(LinearLayout parent, String t) {
        TextView tv = text(parent, t, 17, c.text, true);
        tv.setPadding(0, dp(18), 0, dp(6));
    }

    private void row(LinearLayout parent, String emoji, String label) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, dp(3), 0, dp(3));
        TextView e = text(r, emoji, 14, c.text, false);
        e.setMinWidth(dp(26));
        text(r, label, 14, c.text, false);
        parent.addView(r);
    }

    private LinearLayout column(LinearLayout parent) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        parent.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        return col;
    }

    /** A callout block; returns its text view. Hidden while it has no text. */
    private TextView callout(LinearLayout parent, String emoji, String body, String unused, int bg, int fg) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setPadding(dp(14), dp(12), dp(14), dp(12));
        setRounded(box, bg, 0);
        TextView e = text(box, emoji, 15, fg, false);
        e.setPadding(0, 0, dp(10), 0);
        TextView t = new TextView(this);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        t.setTextColor(fg);
        t.setText(body);
        box.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        parent.addView(box, lp);
        return t;
    }

    private void setCallout(TextView t, String body) {
        View box = (View) t.getParent();
        if (body == null) {
            box.setVisibility(View.GONE);
        } else {
            t.setText(body);
            box.setVisibility(View.VISIBLE);
        }
    }

    private TextView squareButton(LinearLayout parent, String label) {
        TextView b = text(parent, label, 20, c.text, false);
        b.setGravity(Gravity.CENTER);
        setRounded(b, c.bg, c.border);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(44), dp(44));
        b.setLayoutParams(lp);
        b.setClickable(true);
        return b;
    }

    private TextView pill(LinearLayout parent, String label, int bg, int fg) {
        TextView b = text(parent, label, 15, fg, true);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(16), dp(10), dp(16), dp(10));
        setRounded(b, bg, 0);
        b.setClickable(true);
        b.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return b;
    }

    private void divider(LinearLayout parent, int topMargin) {
        View d = new View(this);
        d.setBackgroundColor(c.divider);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        lp.topMargin = topMargin;
        parent.addView(d, lp);
    }

    private void setRounded(View v, int fill, int stroke) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(8));
        if (stroke != 0) g.setStroke(dp(1), stroke);
        v.setBackground(g);
    }

    /** A thin rounded progress bar. */
    private final class ProgressBar extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private float frac;
        private int fill;

        ProgressBar(Context ctx) {
            super(ctx);
        }

        void set(float f, int color) {
            frac = f;
            fill = color;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float h = getHeight(), rad = h / 2f;
            paint.setColor(c.divider);
            r.set(0, 0, getWidth(), h);
            canvas.drawRoundRect(r, rad, rad, paint);
            if (frac > 0) {
                paint.setColor(fill);
                r.set(0, 0, Math.max(h, getWidth() * frac), h);
                canvas.drawRoundRect(r, rad, rad, paint);
            }
        }
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
