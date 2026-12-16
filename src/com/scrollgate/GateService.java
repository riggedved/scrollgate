package com.scrollgate;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.widget.TextView;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Watches Instagram and limits the endless-scroll parts of it.
 *
 * Block list (everything else is allowed: DMs, Instants, stories, profiles, search, posting):
 *   HOME_FEED     Home tab, top level
 *   EXPLORE_GRID  Search tab, top level, search bar not in use
 *   REELS_TAB     Reels tab
 *   REEL_SWIPED   a reel opened from somewhere else (a DM, a profile) after you swipe to the next one
 *
 * Time on those screens comes out of a daily budget. When it runs out, Home and Explore
 * get covered below the stories / search bar, the Reels tab is blacked out, and
 * swiping past a sent reel goes back.
 */
public class GateService extends AccessibilityService {
    static final String IG = "com.instagram.android";

    enum Screen { NOT_INSTAGRAM, OTHER, HOME_FEED, EXPLORE_GRID, REELS_TAB, SINGLE_REEL, REEL_SWIPED }

    // Bottom tab bar view IDs, and content descriptions as a fallback.
    private static final Map<String, String> TAB_IDS = new HashMap<>();
    private static final Map<String, String> TAB_DESCS = new HashMap<>();

    static {
        TAB_IDS.put("feed_tab", "home");
        TAB_IDS.put("search_tab", "search");
        TAB_IDS.put("clips_tab", "reels");
        TAB_IDS.put("profile_tab", "profile");
        TAB_IDS.put("direct_tab", "dms");
        TAB_IDS.put("creation_tab", "create");
        TAB_DESCS.put("Home", "home");
        TAB_DESCS.put("Search and explore", "search");
        TAB_DESCS.put("Search", "search");
        TAB_DESCS.put("Explore", "search");
        TAB_DESCS.put("Reels", "reels");
        TAB_DESCS.put("Profile", "profile");
        TAB_DESCS.put("Messages", "dms");
    }

    /** What one look at Instagram's screen found. */
    private static final class Snap {
        Rect root = new Rect();
        final Map<String, Rect> ids = new LinkedHashMap<>();
        final List<String> selected = new ArrayList<>();
        String tab;              // selected bottom tab: home, search, reels, ...
        boolean tabBar;          // bottom tab bar is on screen
        boolean tabBarFromId;
        Rect tabBarRect;
        Rect pillRect;           // union of the bottom tab buttons
        AccessibilityNodeInfo homeTab;
        boolean back;            // a back button at the top: we're inside a pushed screen
        boolean clips;           // full-screen reels viewer
        Rect trayRect;           // stories tray on Home
        Rect searchRect;         // search bar on the Search tab
        Rect exploreBarRect;     // the whole strip holding the search bar
        Rect topBarRect;         // Home's or Explore's top bar, whichever is on screen
        boolean searchActive;    // search bar focused or has text
        boolean homeMarker;      // Home feed's own top bar or stories tray is on screen
        int nodes;
    }

    private final Handler handler = new Handler(Looper.getMainLooper());
    private Store store;
    private WindowManager wm;
    private AudioManager audio;
    private PowerManager power;

    private Screen screen = Screen.NOT_INSTAGRAM;
    private Snap lastSnap;
    private boolean igForeground;
    private boolean ticking;
    private long lastTickAt;
    private boolean analyzePending;

    private boolean inClipsViewer;
    private long clipsEnteredAt;
    private boolean swipedInViewer;
    private boolean viewerIsReelsTab;

    private long lastActionAt;
    private long lastDumpAt;
    private String lastScrollInfo = "-";

    private TextView chipView, debugView;
    private boolean chipShown, debugShown, muted;
    private boolean scrolledToTopThisVisit;

    // Reading Instagram's screen can take hundreds of ms while Instagram is busy, so it runs
    // on this worker thread. The main thread stays free for events and overlays.
    private HandlerThread worker;
    private Handler workerHandler;
    private boolean analyzeRunning; // a read is in flight on the worker
    private boolean analyzeDirty;   // something changed while it was running

    // Positions remembered from earlier reads, so a tab tap can be handled without a read.
    // Saved in the Store, so even the first tap after a restart lands in the right place.
    private int lastTrayBottom = -1;
    private int lastSearchBottom = -1;
    private int lastTopBarBottom = -1;

    /** Where the Explore block starts: right under the strip holding the search bar. */
    private int exploreTop(Snap s) {
        if (s.exploreBarRect != null) return s.exploreBarRect.bottom;
        if (s.searchRect != null) return s.searchRect.bottom + dp(7);
        return lastSearchBottom > 0 ? lastSearchBottom : s.root.top + dp(96);
    }

    private final Runnable analyzeRunnable = this::startAnalyze;

    private final Runnable tickRunnable = new Runnable() {
        @Override
        public void run() {
            if (!igForeground) {
                ticking = false;
                return;
            }
            long now = SystemClock.elapsedRealtime();
            long dt = Math.min(now - lastTickAt, 2500);
            lastTickAt = now;
            if (power.isInteractive() && isScrollZone(screen) && store.remainingMs() > 0) {
                store.addUsed(dt);
            }
            requestAnalyze();
            handler.postDelayed(this, 1000);
        }
    };

    // ---------------------------------------------------------------- lifecycle

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        store = new Store(this);
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        audio = (AudioManager) getSystemService(AUDIO_SERVICE);
        power = (PowerManager) getSystemService(POWER_SERVICE);
        worker = new HandlerThread("scrollgate-read");
        worker.start();
        workerHandler = new Handler(worker.getLooper());
        lastTrayBottom = store.position("trayBottom");
        lastSearchBottom = store.position("searchBottom");
        lastTopBarBottom = store.position("topBarBottom");
        // If we were killed while the sound was muted, give the volume back.
        int saved = store.savedVolume();
        if (saved > 0 && audio.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) {
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, saved, 0);
        }
        store.setSavedVolume(-1);
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (worker != null) worker.quitSafely();
        leaveInstagram();
        super.onDestroy();
    }

    // ---------------------------------------------------------------- events

    @Override
    public void onAccessibilityEvent(AccessibilityEvent e) {
        if (e == null || store == null) return;
        String pkg = e.getPackageName() == null ? "" : e.getPackageName().toString();
        if (pkg.equals(getPackageName())) return;
        int type = e.getEventType();
        // The service config limits events to Instagram (android:packageNames), so other
        // apps' events never reach us. This check is just a safety net.
        if (!IG.equals(pkg)) return;
        lastEventTime = e.getEventTime();
        if (type == AccessibilityEvent.TYPE_VIEW_SCROLLED) onScroll(e);
        if (type == AccessibilityEvent.TYPE_VIEW_CLICKED && onTabClicked(e)) return;
        requestAnalyze();
    }

    // ---------------------------------------------------------------- leaving Instagram

    // Instagram sends no event when you leave it, and we get no other app's events. So while
    // Instagram is open we check, every LEAVE_CHECK_MS, only WHICH app is in front: its package
    // name, without reading any of that app's screen. Once it isn't Instagram we stop checking.
    private static final long LEAVE_CHECK_MS = 250;
    private boolean leaveChecking;

    private final Runnable leaveCheck = new Runnable() {
        @Override
        public void run() {
            if (!igForeground) {
                leaveChecking = false;
                return;
            }
            workerHandler.post(() -> {
                String pkg = activePackage();
                handler.post(() -> {
                    if (pkg != null && !IG.equals(pkg)) {
                        leaveInstagram();
                    }
                    if (igForeground) handler.postDelayed(leaveCheck, LEAVE_CHECK_MS);
                    else leaveChecking = false;
                });
            });
        }
    };

    private void startLeaveCheck() {
        if (leaveChecking) return;
        leaveChecking = true;
        handler.postDelayed(leaveCheck, LEAVE_CHECK_MS);
    }

    static final String OTHER_APP = "(other app)";

    /**
     * Which app is in front: IG, OTHER_APP, or null if unknown. Runs on the worker thread.
     *
     * Because the service is limited to Instagram, Android gives us no content (not even a
     * package name) for other apps' windows. So we look at the window list: if the active
     * window is Instagram's we can read its top element; if it's a window we can't read, or
     * no Instagram window is active, another app is in front.
     */
    private String activePackage() {
        try {
            List<AccessibilityWindowInfo> windows = getWindows();
            if (windows == null || windows.isEmpty()) return OTHER_APP;
            for (AccessibilityWindowInfo w : windows) {
                if (!w.isActive()) continue;
                AccessibilityNodeInfo root = Build.VERSION.SDK_INT >= 33 ? w.getRoot(0) : w.getRoot();
                if (root == null || root.getPackageName() == null) return OTHER_APP;
                return root.getPackageName().toString();
            }
            return OTHER_APP; // no active window we're allowed to see
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static final long MIN_GAP_MS = 100;
    private long lastAnalyzeAt;

    /**
     * Single flight: at most one read runs at a time, and changes that arrive meanwhile are
     * folded into one more read afterwards. Nothing can pile up, however busy Instagram is.
     */
    private void requestAnalyze() {
        if (analyzeRunning) {
            analyzeDirty = true;
            return;
        }
        if (analyzePending) return;
        long wait = lastAnalyzeAt + MIN_GAP_MS - SystemClock.elapsedRealtime();
        if (wait <= 0) {
            startAnalyze();
        } else {
            analyzePending = true;
            handler.postDelayed(analyzeRunnable, wait);
        }
    }

    /** What one read of Instagram's screen found. Made on the worker, used on the main thread. */
    private static final class Read {
        String pkg; // package of the active window, null if unknown
        Snap snap;  // only when pkg is Instagram
    }

    private void startAnalyze() {
        handler.removeCallbacks(analyzeRunnable);
        analyzePending = false;
        analyzeRunning = true;
        analyzeDirty = false;
        final long eventTime = lastEventTime;
        final int gen = tapGeneration;
        workerHandler.post(() -> {
            long t0 = SystemClock.elapsedRealtime();
            Read r = readScreen();
            long cost = SystemClock.elapsedRealtime() - t0;
            handler.post(() -> onRead(r, cost, eventTime, gen));
        });
    }

    /** Bumped on every tab tap: a read that started before the tap shows the old screen. */
    private int tapGeneration;

    /** Runs on the worker thread. */
    private Read readScreen() {
        Read r = new Read();
        try {
            // First only ask which app is in front; read the screen only if it's Instagram.
            r.pkg = activePackage();
            if (!IG.equals(r.pkg)) return r;
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null || root.getPackageName() == null
                    || !IG.equals(root.getPackageName().toString())) {
                r.pkg = null;
                return r;
            }
            r.snap = snapshot(root);
        } catch (RuntimeException ex) {
            Log.w(TAG, "read failed: " + ex);
            r.pkg = null;
        }
        return r;
    }

    /** Runs on the main thread. */
    private void onRead(Read r, long cost, long eventTime, int gen) {
        analyzeRunning = false;
        lastAnalyzeAt = SystemClock.elapsedRealtime();
        lastAnalyzeCost = cost;
        if (gen != tapGeneration) {
            // Stale: read before a tab tap. Don't undo the tap's instant result; read again.
            startAnalyze();
            return;
        }
        apply(r);
        if (igForeground) {
            Snap s = r.snap;
            Log.d(TAG, "read " + cost + "ms screen=" + screen
                    + (s != null ? " tab=" + s.tab + " tabBar=" + s.tabBar + " back=" + s.back
                    + " home=" + s.homeMarker + " clips=" + s.clips + " nodes=" + s.nodes : "")
                    + " total=" + (SystemClock.uptimeMillis() - eventTime) + "ms");
        }
        if (analyzeDirty) {
            analyzeDirty = false;
            requestAnalyze();
        }
    }

    /**
     * A tab tap tells us where the user is going before Instagram draws anything, so the
     * block goes up (or comes down) right away. A read afterwards confirms it.
     */
    private boolean onTabClicked(AccessibilityEvent e) {
        AccessibilityNodeInfo src = e.getSource();
        String tab = src == null ? null : TAB_IDS.get(shortId(src.getViewIdResourceName()));
        if (tab == null) return false;
        tapGeneration++;
        Snap s = lastSnap;
        if (s != null) {
            Screen next = "home".equals(tab) ? Screen.HOME_FEED
                    : "search".equals(tab) ? Screen.EXPLORE_GRID
                    : "reels".equals(tab) ? Screen.REELS_TAB
                    : Screen.OTHER;
            screen = next;
            boolean out = store.remainingMs() <= 0;
            if (!out || next == Screen.OTHER) {
                hideBlock();
            } else if (next == Screen.REELS_TAB) {
                showBlock(s, s.root.top, REELS_MSG);
            } else if (next == Screen.HOME_FEED) {
                showBlock(s, lastTrayBottom > 0 ? lastTrayBottom : s.root.top, HOME_MSG);
            } else {
                int top = lastSearchBottom > 0 ? lastSearchBottom
                        : lastTopBarBottom > 0 ? lastTopBarBottom
                        : s.root.top + dp(96);
                showBlock(s, top, EXPLORE_MSG);
            }
            updateIndicators();
            Log.d(TAG, "tab tap " + tab + " handled " + (SystemClock.uptimeMillis() - e.getEventTime()) + "ms after tap");
        }
        requestAnalyze();
        return true;
    }

    /** A vertical swipe in the full-screen reels viewer means "next reel". */
    private void onScroll(AccessibilityEvent e) {
        if (!inClipsViewer) return;
        AccessibilityNodeInfo src = e.getSource();
        Rect b = new Rect();
        String id = null;
        if (src != null) {
            src.getBoundsInScreen(b);
            id = src.getViewIdResourceName();
        }
        int screenH = lastSnap != null ? lastSnap.root.height() : getResources().getDisplayMetrics().heightPixels;
        boolean big = b.height() > screenH * 0.6f || (id != null && id.contains("clips_viewer"));
        boolean horizontal = Build.VERSION.SDK_INT >= 28 && e.getScrollDeltaX() > 0 && e.getScrollDeltaY() == 0;
        boolean afterGrace = SystemClock.elapsedRealtime() - clipsEnteredAt > 900;
        lastScrollInfo = "id=" + shortId(id) + " h=" + b.height() + " cls=" + e.getClassName()
                + " big=" + big + " horiz=" + horizontal + " grace=" + !afterGrace;
        if (big && !horizontal && afterGrace) swipedInViewer = true;
    }

    // ---------------------------------------------------------------- analysis

    static final String TAG = "ScrollGate";
    private long lastAnalyzeCost;
    private volatile long lastEventTime; // uptimeMillis of the latest Instagram event

    private void apply(Read r) {
        if (r.pkg == null) return;
        if (!IG.equals(r.pkg)) {
            leaveInstagram();
            return;
        }
        igForeground = true;
        startTicking();
        startLeaveCheck();

        Snap s = r.snap;
        lastSnap = s;
        if (s.trayRect != null && s.trayRect.bottom != lastTrayBottom) {
            lastTrayBottom = s.trayRect.bottom;
            store.setPosition("trayBottom", lastTrayBottom);
        }
        if ((s.exploreBarRect != null || s.searchRect != null) && exploreTop(s) != lastSearchBottom) {
            lastSearchBottom = exploreTop(s);
            store.setPosition("searchBottom", lastSearchBottom);
        }
        if (s.topBarRect != null && s.topBarRect.bottom != lastTopBarBottom) {
            lastTopBarBottom = s.topBarRect.bottom;
            store.setPosition("topBarBottom", lastTopBarBottom);
        }
        long now = SystemClock.elapsedRealtime();
        if (s.clips && !inClipsViewer) {
            inClipsViewer = true;
            clipsEnteredAt = now;
            swipedInViewer = false;
        } else if (!s.clips && inClipsViewer) {
            inClipsViewer = false;
            swipedInViewer = false;
            viewerIsReelsTab = false;
        }

        screen = classify(s);
        if (screen != Screen.HOME_FEED) scrolledToTopThisVisit = false;
        enforce(s, now);
        updateIndicators();

        if (store.debug() && now - lastDumpAt > 1500) {
            lastDumpAt = now;
            store.setLastDump(dump(s));
        }
    }

    private Snap snapshot(AccessibilityNodeInfo root) {
        Snap s = new Snap();
        root.getBoundsInScreen(s.root);
        int h = Math.max(1, s.root.height());
        ArrayDeque<AccessibilityNodeInfo> stack = new ArrayDeque<>();
        stack.push(root);
        while (!stack.isEmpty() && s.nodes < 5000) {
            AccessibilityNodeInfo n = stack.pop();
            s.nodes++;
            if (!n.isVisibleToUser()) continue;
            Rect b = new Rect();
            n.getBoundsInScreen(b);
            String id = shortId(n.getViewIdResourceName());
            CharSequence dcs = n.getContentDescription();
            String desc = dcs == null ? null : dcs.toString();

            if (id != null) {
                if (!s.ids.containsKey(id)) s.ids.put(id, b);
                if (id.equals("tab_bar")) {
                    s.tabBar = true;
                    s.tabBarFromId = true;
                    s.tabBarRect = new Rect(b);
                }
                String tab = TAB_IDS.get(id);
                if (tab != null && b.top > s.root.top + h * 0.6f) { // bottom tabs only
                    s.tabBar = true;
                    s.pillRect = union(s.pillRect, b);
                    if (!s.tabBarFromId) s.tabBarRect = union(s.tabBarRect, b);
                    if (n.isSelected()) s.tab = tab;
                    if ("home".equals(tab)) s.homeTab = n;
                }
                if (id.equals("action_bar_button_back")) s.back = true;
                if (id.equals("reels_tray_container")) {
                    s.trayRect = b;
                    s.homeMarker = true;
                }
                if (id.equals("main_feed_action_bar") || id.equals("title_logo")) s.homeMarker = true;
                if (id.equals("main_feed_action_bar")) s.topBarRect = b;
                if (id.equals("explore_action_bar")) {
                    s.exploreBarRect = b;
                    s.topBarRect = b;
                }
                if (id.equals("action_bar_search_edit_text")) {
                    s.searchRect = b;
                    CharSequence t = n.getText();
                    boolean hint = Build.VERSION.SDK_INT >= 26 && n.isShowingHintText();
                    if (n.isFocused() || (t != null && t.length() > 0 && !hint)) s.searchActive = true;
                }
                if (id.contains("clips_viewer") && b.height() > h * 0.6f) s.clips = true;
            }
            if (desc != null) {
                if (n.isSelected() && s.tab == null && b.top > s.root.top + h * 0.8f) {
                    String tab = TAB_DESCS.get(desc);
                    if (tab != null) s.tab = tab;
                }
                if (desc.equals("Back") && b.top < s.root.top + h * 0.2f) s.back = true;
            }
            if (n.isSelected() && s.selected.size() < 12) {
                s.selected.add((id != null ? id : "?") + (desc != null ? " \"" + desc + "\"" : ""));
            }
            for (int i = n.getChildCount() - 1; i >= 0; i--) {
                AccessibilityNodeInfo c = n.getChild(i);
                if (c != null) stack.push(c);
            }
        }
        return s;
    }

    private Screen classify(Snap s) {
        if (s.clips) {
            // Instagram sometimes drops the tab selection for a moment; once this viewer was
            // seen as the Reels tab, it stays the Reels tab until the viewer closes.
            if ("reels".equals(s.tab)) viewerIsReelsTab = true;
            if (viewerIsReelsTab && (s.tab == null || "reels".equals(s.tab))) return Screen.REELS_TAB;
            return swipedInViewer ? Screen.REEL_SWIPED : Screen.SINGLE_REEL;
        }
        if (s.tabBar && !s.back) {
            // Right after launch Instagram may not mark any tab as selected yet, so the
            // Home feed's own top bar / stories tray count too.
            if ("home".equals(s.tab) || (s.tab == null && s.homeMarker)) return Screen.HOME_FEED;
            if ("search".equals(s.tab) && !s.searchActive) return Screen.EXPLORE_GRID;
        }
        return Screen.OTHER;
    }

    private static boolean isScrollZone(Screen sc) {
        return sc == Screen.HOME_FEED || sc == Screen.EXPLORE_GRID
                || sc == Screen.REELS_TAB || sc == Screen.REEL_SWIPED;
    }

    // ---------------------------------------------------------------- blocking

    private void enforce(Snap s, long now) {
        boolean out = store.remainingMs() <= 0;
        if (!out || !isScrollZone(screen)) {
            hideBlock();
            return;
        }
        switch (screen) {
            case HOME_FEED: {
                // Feed scrolled down, stories off screen: tap Home once so Instagram jumps to the top.
                if (s.trayRect == null && s.homeTab != null && !scrolledToTopThisVisit) {
                    scrolledToTopThisVisit = true;
                    s.homeTab.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                }
                int top = s.trayRect != null ? s.trayRect.bottom : s.root.top;
                showBlock(s, top, HOME_MSG);
                break;
            }
            case EXPLORE_GRID: {
                int top = exploreTop(s);
                showBlock(s, top, EXPLORE_MSG);
                break;
            }
            case REELS_TAB:
                showBlock(s, s.root.top, REELS_MSG);
                break;
            case REEL_SWIPED:
                hideBlock();
                if (now - lastActionAt > 1200) {
                    lastActionAt = now;
                    flashChip(chipText("🚫  Can't watch more reels", " today"), 2500);
                    performGlobalAction(GLOBAL_ACTION_BACK);
                }
                break;
            default:
                hideBlock();
        }
    }

    private static final String REELS_MSG = "Reels are closed for today.\n\n"
            + "Reels sent to you in DMs still play.";
    private static final String HOME_MSG = "Home feed is closed for today.\n\n"
            + "Stories, DMs, profiles and search still work.";
    private static final String EXPLORE_MSG = "Explore is closed for today.\n\n"
            + "Tap the search bar to find someone.";

    private void leaveInstagram() {
        igForeground = false;
        screen = Screen.NOT_INSTAGRAM;
        inClipsViewer = false;
        swipedInViewer = false;
        viewerIsReelsTab = false;
        hideBlock();
        hideChip();
        hideDebug();
    }

    private void startTicking() {
        if (ticking) return;
        ticking = true;
        lastTickAt = SystemClock.elapsedRealtime();
        handler.postDelayed(tickRunnable, 1000);
    }

    // ---------------------------------------------------------------- overlays

    private WindowManager.LayoutParams overlayParams(int w, int h, boolean touchable) {
        int flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;
        if (!touchable) flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(w, h,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, flags, PixelFormat.TRANSLUCENT);
        if (Build.VERSION.SDK_INT >= 28) {
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        lp.windowAnimations = 0; // appear and disappear instantly, no fade
        return lp;
    }

    static final int BLOCK_COLOR = Color.rgb(18, 18, 18);

    /** One overlay window at a fixed screen rectangle. */
    private final class Win {
        final View view;
        final boolean touchable;
        Rect rect;

        Win(View view, boolean touchable) {
            this.view = view;
            this.touchable = touchable;
        }

        void show(Rect r) {
            if (r.width() <= 0 || r.height() <= 0) {
                hide();
                return;
            }
            if (r.equals(rect)) return;
            WindowManager.LayoutParams lp = overlayParams(r.width(), r.height(), touchable);
            lp.gravity = Gravity.TOP | Gravity.START;
            lp.x = r.left;
            lp.y = r.top;
            try {
                if (rect == null) wm.addView(view, lp);
                else wm.updateViewLayout(view, lp);
                rect = new Rect(r);
            } catch (Exception ex) {
                rect = null;
            }
        }

        void hide() {
            if (rect == null) return;
            try {
                wm.removeView(view);
            } catch (Exception ignored) {
            }
            rect = null;
        }
    }

    /** Fills its window with the block colour, except for a capsule-shaped hole (the nav pill). */
    private static final class HoleView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF hole = new RectF();
        private final Path path = new Path();

        HoleView(Context c) {
            super(c);
            paint.setColor(BLOCK_COLOR);
        }

        void setHole(Rect r) {
            if (hole.left == r.left && hole.top == r.top && hole.right == r.right && hole.bottom == r.bottom) return;
            hole.set(r);
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            path.reset();
            path.setFillType(Path.FillType.EVEN_ODD);
            path.addRect(0, 0, getWidth(), getHeight(), Path.Direction.CW);
            float rad = hole.height() / 2f;
            path.addRoundRect(hole, rad, rad, Path.Direction.CW);
            c.drawPath(path, paint);
        }
    }

    private TextView blockText;
    private HoleView holeView;
    private Win mainWin, frameWin, leftWin, rightWin, belowWin;

    private void ensureBlockWindows() {
        if (mainWin != null) return;
        blockText = new TextView(this);
        blockText.setBackgroundColor(BLOCK_COLOR);
        blockText.setTextColor(Color.WHITE);
        blockText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        blockText.setGravity(Gravity.CENTER);
        blockText.setPadding(dp(32), dp(32), dp(32), dp(32));
        blockText.setClickable(true); // eat touches so the feed can't scroll underneath
        mainWin = new Win(blockText, true);
        holeView = new HoleView(this);
        frameWin = new Win(holeView, false);   // draws around the pill, lets touches through
        leftWin = new Win(touchEater(), true);  // invisible strips that stop touches beside
        rightWin = new Win(touchEater(), true); // and below the pill from reaching the feed
        belowWin = new Win(touchEater(), true);
    }

    private View touchEater() {
        View v = new View(this);
        v.setClickable(true);
        return v;
    }

    /** The nav pill on screen: the bottom tab buttons plus the pill's own padding. */
    private Rect pillRect(Snap s) {
        if (s.pillRect == null) return null;
        Rect p = new Rect(s.pillRect);
        p.inset(-dp(7), -dp(3)); // a hair inside the pill's real edge, so no feed peeks out
        return p;
    }

    /** Covers everything from {@code top} to the bottom of the screen except the nav pill. */
    private void showBlock(Snap s, int top, String msg) {
        ensureBlockWindows();
        Rect pill = pillRect(s);
        int w = s.root.width();
        int bottom = s.root.bottom;
        int mainBottom = pill != null ? pill.top : bottom;
        if (mainBottom - top < dp(80)) {
            hideBlock();
            return;
        }
        blockText.setText(msg);
        boolean wasHidden = mainWin.rect == null;
        mainWin.show(new Rect(0, top, w, mainBottom));
        if (wasHidden) {
            Log.d(TAG, "block shown " + (SystemClock.uptimeMillis() - lastEventTime) + "ms after event");
        }
        if (pill != null) {
            Rect frame = new Rect(0, pill.top, w, bottom);
            Rect hole = new Rect(pill);
            hole.offset(-frame.left, -frame.top);
            holeView.setHole(hole);
            frameWin.show(frame);
            leftWin.show(new Rect(0, pill.top, pill.left, bottom));
            rightWin.show(new Rect(pill.right, pill.top, w, bottom));
            belowWin.show(new Rect(pill.left, pill.bottom, pill.right, bottom));
        } else {
            frameWin.hide();
            leftWin.hide();
            rightWin.hide();
            belowWin.hide();
        }
        mute();
    }

    private void hideBlock() {
        if (mainWin != null) {
            mainWin.hide();
            frameWin.hide();
            leftWin.hide();
            rightWin.hide();
            belowWin.hide();
        }
        unmute();
    }

    private void updateIndicators() {
        long rem = store.remainingMs();
        CharSequence chip = null;
        if (igForeground && SystemClock.elapsedRealtime() < flashUntil) {
            chip = flashText;
        } else if (igForeground && isScrollZone(screen) && rem > 0) {
            chip = chipText("⏳  " + fmt(rem) + " left", "  today");
        }
        // A reel someone sent you plays with nothing on top; a message shows only if you
        // try to swipe on to more reels (see enforce, REEL_SWIPED).
        if (chip != null) showChip(chip);
        else hideChip();

        if (igForeground && store.debug()) showDebug(debugText());
        else hideDebug();
    }

    private CharSequence flashText;
    private long flashUntil;

    /** Shows a chip message for a few seconds, over whatever screen comes next. */
    private void flashChip(CharSequence text, long ms) {
        flashText = text;
        flashUntil = SystemClock.elapsedRealtime() + ms;
        updateIndicators();
        handler.postDelayed(this::updateIndicators, ms + 50);
    }

    /** A bold lead followed by softer detail text. */
    private static CharSequence chipText(String lead, String detail) {
        SpannableStringBuilder sb = new SpannableStringBuilder(lead);
        sb.setSpan(new StyleSpan(Typeface.BOLD), 0, lead.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        int start = sb.length();
        sb.append(detail);
        sb.setSpan(new ForegroundColorSpan(Color.argb(190, 255, 255, 255)), start, sb.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return sb;
    }

    private void showChip(CharSequence text) {
        if (chipView == null) {
            chipView = new TextView(this);
            chipView.setTextColor(Color.WHITE);
            chipView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            chipView.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
            chipView.setPadding(dp(14), dp(7), dp(14), dp(7));
            // Never wider than the screen; a long message wraps instead of being cut off.
            chipView.setMaxWidth(getResources().getDisplayMetrics().widthPixels - dp(40));
            chipView.setGravity(Gravity.CENTER);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(Color.argb(225, 25, 25, 25));
            bg.setStroke(dp(1), Color.argb(45, 255, 255, 255));
            bg.setCornerRadius(dp(20));
            chipView.setBackground(bg);
        }
        if (!text.toString().equals(chipView.getText().toString())) chipView.setText(text);
        if (chipShown) return;
        WindowManager.LayoutParams lp = overlayParams(WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT, false);
        lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        lp.y = dp(44);
        try {
            wm.addView(chipView, lp);
            chipShown = true;
        } catch (Exception ignored) {
        }
    }

    private void hideChip() {
        if (!chipShown) return;
        try {
            wm.removeView(chipView);
        } catch (Exception ignored) {
        }
        chipShown = false;
    }

    private void showDebug(String text) {
        if (debugView == null) {
            debugView = new TextView(this);
            debugView.setTextColor(Color.GREEN);
            debugView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
            debugView.setBackgroundColor(Color.argb(170, 0, 0, 0));
            debugView.setPadding(dp(6), dp(4), dp(6), dp(4));
        }
        debugView.setText(text);
        if (debugShown) return;
        WindowManager.LayoutParams lp = overlayParams(WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT, false);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.y = dp(90);
        try {
            wm.addView(debugView, lp);
            debugShown = true;
        } catch (Exception ignored) {
        }
    }

    private void hideDebug() {
        if (!debugShown) return;
        try {
            wm.removeView(debugView);
        } catch (Exception ignored) {
        }
        debugShown = false;
    }

    // ---------------------------------------------------------------- sound

    private void mute() {
        if (muted) return;
        int v = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
        store.setSavedVolume(v);
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0);
        muted = true;
    }

    private void unmute() {
        if (!muted) return;
        int v = store.savedVolume();
        if (v > 0 && audio.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) {
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0);
        }
        store.setSavedVolume(-1);
        muted = false;
    }

    // ---------------------------------------------------------------- debug

    private String debugText() {
        Snap s = lastSnap;
        if (s == null) return "ScrollGate: no data yet";
        return "ScrollGate debug\n"
                + "screen: " + screen + "\n"
                + "tab: " + s.tab + "  tabBar: " + s.tabBar + "  back: " + s.back + "\n"
                + "clips: " + s.clips + "  swiped: " + swipedInViewer + "\n"
                + "search active: " + s.searchActive + "  tray: " + (s.trayRect != null) + "\n"
                + "left today: " + fmt(store.remainingMs()) + "  nodes: " + s.nodes
                + "  took: " + lastAnalyzeCost + "ms";
    }

    private String dump(Snap s) {
        StringBuilder sb = new StringBuilder();
        sb.append("ScrollGate screen info\n");
        sb.append("screen=").append(screen).append(" tab=").append(s.tab)
                .append(" tabBar=").append(s.tabBar).append(" back=").append(s.back)
                .append(" clips=").append(s.clips).append(" swiped=").append(swipedInViewer)
                .append(" searchActive=").append(s.searchActive).append(" nodes=").append(s.nodes)
                .append(" root=").append(s.root.toShortString()).append('\n');
        sb.append("last scroll: ").append(lastScrollInfo).append('\n');
        sb.append("selected: ").append(s.selected).append('\n');
        sb.append("ids:\n");
        List<String> keys = new ArrayList<>(s.ids.keySet());
        Collections.sort(keys);
        for (String k : keys) {
            if (sb.length() > 7000) {
                sb.append("...\n");
                break;
            }
            sb.append(k).append(' ').append(s.ids.get(k).toShortString()).append('\n');
        }
        return sb.toString();
    }

    // ---------------------------------------------------------------- helpers

    private static String shortId(String full) {
        if (full == null) return null;
        int i = full.indexOf(":id/");
        return i >= 0 ? full.substring(i + 4) : full;
    }

    private static Rect union(Rect a, Rect b) {
        if (a == null) return new Rect(b);
        a.union(b);
        return a;
    }

    private static String fmt(long ms) {
        long sec = ms / 1000;
        return (sec / 60) + ":" + String.format("%02d", sec % 60);
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
