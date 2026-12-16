package com.scrollgate;

import android.content.Context;
import android.content.SharedPreferences;

import java.time.LocalDate;

/** Daily scroll budget and settings, kept in SharedPreferences. */
final class Store {
    static final int DEFAULT_LIMIT_MIN = 10;

    private final SharedPreferences p;

    Store(Context c) {
        p = c.getSharedPreferences("scrollgate", Context.MODE_PRIVATE);
    }

    /** Starts a new day: resets used time and applies a raised limit that was waiting. */
    private void rollover() {
        String today = LocalDate.now().toString();
        if (today.equals(p.getString("day", ""))) return;
        SharedPreferences.Editor e = p.edit().putString("day", today).putLong("usedMs", 0);
        int pending = p.getInt("pendingLimit", -1);
        if (pending >= 0) e.putInt("limitMin", pending).remove("pendingLimit");
        e.apply();
    }

    int limitMinutes() {
        rollover();
        return p.getInt("limitMin", DEFAULT_LIMIT_MIN);
    }

    int pendingLimit() {
        rollover();
        return p.getInt("pendingLimit", -1);
    }

    long usedMs() {
        rollover();
        return p.getLong("usedMs", 0);
    }

    long remainingMs() {
        return Math.max(0, limitMinutes() * 60_000L - usedMs());
    }

    void addUsed(long ms) {
        if (ms <= 0) return;
        rollover();
        p.edit().putLong("usedMs", p.getLong("usedMs", 0) + ms).apply();
    }

    /**
     * Lowering the limit applies now. Raising it waits until tomorrow, so it can't be
     * used to get more scrolling today. The very first setting always applies now.
     * Returns true if the new limit applies now.
     */
    boolean setLimit(int minutes) {
        rollover();
        boolean firstTime = !p.contains("limitMin");
        if (firstTime || minutes <= limitMinutes()) {
            p.edit().putInt("limitMin", minutes).remove("pendingLimit").apply();
            return true;
        }
        p.edit().putInt("pendingLimit", minutes).apply();
        return false;
    }

    boolean debug() {
        return p.getBoolean("debug", false);
    }

    void setDebug(boolean on) {
        p.edit().putBoolean("debug", on).apply();
    }

    String lastDump() {
        return p.getString("lastDump", "");
    }

    void setLastDump(String s) {
        p.edit().putString("lastDump", s).apply();
    }

    /** A remembered on-screen position (pixels), or -1 if not known yet. */
    int position(String key) {
        return p.getInt("pos_" + key, -1);
    }

    void setPosition(String key, int px) {
        p.edit().putInt("pos_" + key, px).apply();
    }

    int savedVolume() {
        return p.getInt("savedVolume", -1);
    }

    void setSavedVolume(int v) {
        p.edit().putInt("savedVolume", v).apply();
    }
}
