package com.autoswipe;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayDeque;
import java.util.Random;

/**
 * 核心服务：
 *  - 悬浮球（TYPE_ACCESSIBILITY_OVERLAY，无需悬浮窗权限）
 *  - 单击 = 开始/停止；长按 = 设置面板；拖动 = 移动位置
 *  - 深度拟人化：曲线变速手势 + 正态分布停留 + 偶尔回看
 *  - 智能识别：广告/直播快划、关键词多停留
 *  - 弹窗自动关闭：签到/提示类弹窗自动点掉
 *  - 定时挂机：时段自动启停、单次/每日时长上限
 *  - 息屏自动停止
 */
public class AutoSwipeService extends AccessibilityService {

    public static volatile AutoSwipeService instance;

    private static final String TAG = "AutoSwipe";
    private static final long LONG_PRESS_MS = 450;
    private static final float LOOKBACK_PROB = 0.05f;          // 回看概率
    private static final String[] CLOSE_TEXTS = {
            "跳过", "关闭", "以后再说", "下次再说", "我知道了", "不再提醒",
            "残忍拒绝", "暂不", "以后提醒", "稍后再说", "知道了", "暂不开启"
    };
    private static final String[] AD_WORDS = {"广告", "直播中", "正在直播", "赞助", "推广"};

    private final Random rnd = new Random();
    private Handler ui;
    private WindowManager wm;
    private SharedPreferences sp;

    private BubbleView bubble;
    private int bubbleSide;
    private WindowManager.LayoutParams bp;
    private ScrollView panelRoot;
    private WindowManager.LayoutParams pp;

    private TextView panelStatus;
    private Button panelToggle;
    private EditText etMin, etMax, etKeywords, etSchedStart, etSchedEnd, etRunLimit, etDailyLimit;
    private TextView lbGesture, lbStart, lbEnd;

    private boolean running = false;
    private boolean bubbleLongFired = false;

    // ---- 基础设置 ----
    private float minStay, maxStay;   // 每个视频停留秒数区间
    private int gestureMs;            // 上滑手势时长 ms
    private float startYr, endYr;     // 滑动起点/终点高度比例
    private boolean jitter;           // 随机横向偏移
    // ---- 高级设置 ----
    private boolean humanLike;        // 深度拟人化
    private boolean smartDetect;      // 智能识别
    private String keywords;          // 命中多停留的关键词
    private boolean autoClosePopup;   // 弹窗自动关闭
    private boolean schedEnabled;     // 定时挂机
    private String schedStart, schedEnd; // HH:mm
    private int runLimitMin;          // 单次上限（分钟，0=不限）
    private int dailyLimitMin;        // 每日上限（分钟，0=不限）

    // ---- 运行状态 ----
    private long runStartAt = 0;
    private long dailyUsedMs = 0;
    private String dailyKey = "";
    private long lastPopupCheck = 0;

    private final Runnable tick = new TickRunnable();
    private final Runnable longPressAction = new LongPressRunnable();
    private final Runnable schedulerCheck = new SchedulerCheckRunnable();

    private class TickRunnable implements Runnable {
        @Override
        public void run() {
            if (!running) return;
            performSwipe();
            scheduleNext();
        }
    }

    private class LongPressRunnable implements Runnable {
        @Override
        public void run() {
            bubbleLongFired = true;
            openPanel();
        }
    }

    private class SchedulerCheckRunnable implements Runnable {
        @Override
        public void run() {
            if (schedEnabled && !running && timeInRange(schedStart, schedEnd)) {
                Log.i(TAG, "scheduler -> start");
                startRun();
            } else if (schedEnabled && running && !timeInRange(schedStart, schedEnd)) {
                Log.i(TAG, "scheduler -> stop");
                stopRun();
                toast("已到定时结束时间");
            }
            ui.postDelayed(schedulerCheck, 60_000L);
        }
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        ui = new Handler(Looper.getMainLooper());
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        sp = getSharedPreferences("cfg", MODE_PRIVATE);
        loadPrefs();
        showBubble();
        registerReceiver(screenOffReceiver, new IntentFilter(Intent.ACTION_SCREEN_OFF));
        ui.postDelayed(schedulerCheck, 30_000L);
        Log.i(TAG, "service connected");
        Toast.makeText(this, "自动刷视频：悬浮球已显示（单击=开始/停止，长按=设置）", Toast.LENGTH_LONG).show();
    }

    @Override
    public void onDestroy() {
        stopRun();
        try { unregisterReceiver(screenOffReceiver); } catch (Exception ignored) { }
        ui.removeCallbacks(schedulerCheck);
        instance = null;
        closePanel();
        if (wm != null && bubble != null) {
            try { wm.removeView(bubble); } catch (Exception ignored) { }
        }
        bubble = null;
        super.onDestroy();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        try {
            if (!autoClosePopup) return;
            if (event == null || event.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;
            CharSequence pkg = event.getPackageName();
            if (pkg != null && pkg.toString().equals(getPackageName())) return; // 排除自身
            long now = System.currentTimeMillis();
            if (now - lastPopupCheck < 800) return;   // 节流
            lastPopupCheck = now;
            tryClosePopup();
        } catch (Throwable t) {
            Log.w(TAG, "onAccessibilityEvent ignored: " + t);
        }
    }

    @Override
    public void onInterrupt() { }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        // 旋转屏幕时把悬浮球拉回屏幕内，避免保存的坐标越界导致看得见点不着
        if (bubble != null && bp != null && wm != null) {
            bp.x = clampX(bp.x);
            bp.y = clampY(bp.y);
            try { wm.updateViewLayout(bubble, bp); } catch (Exception ignored) { }
        }
    }

    private final BroadcastReceiver screenOffReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (running) Log.i(TAG, "screen off -> auto stop");
            stopRun();
        }
    };

    // ---------------- 设置存取 ----------------

    private void loadPrefs() {
        minStay = sp.getFloat("minStay", 6f);
        maxStay = sp.getFloat("maxStay", 12f);
        gestureMs = sp.getInt("gestureMs", 350);
        startYr = sp.getFloat("startY", 0.75f);
        endYr = sp.getFloat("endY", 0.22f);
        jitter = sp.getBoolean("jitter", true);
        humanLike = sp.getBoolean("humanLike", true);
        smartDetect = sp.getBoolean("smartDetect", true);
        keywords = sp.getString("keywords", "");
        autoClosePopup = sp.getBoolean("autoClosePopup", true);
        schedEnabled = sp.getBoolean("schedEnabled", false);
        schedStart = sp.getString("schedStart", "20:00");
        schedEnd = sp.getString("schedEnd", "23:00");
        runLimitMin = sp.getInt("runLimitMin", 0);
        dailyLimitMin = sp.getInt("dailyLimitMin", 0);
        if (maxStay < minStay) { float t = minStay; minStay = maxStay; maxStay = t; }
    }

    private void savePrefs() {
        sp.edit()
                .putFloat("minStay", minStay)
                .putFloat("maxStay", maxStay)
                .putInt("gestureMs", gestureMs)
                .putFloat("startY", startYr)
                .putFloat("endY", endYr)
                .putBoolean("jitter", jitter)
                .putBoolean("humanLike", humanLike)
                .putBoolean("smartDetect", smartDetect)
                .putString("keywords", keywords)
                .putBoolean("autoClosePopup", autoClosePopup)
                .putBoolean("schedEnabled", schedEnabled)
                .putString("schedStart", schedStart)
                .putString("schedEnd", schedEnd)
                .putInt("runLimitMin", runLimitMin)
                .putInt("dailyLimitMin", dailyLimitMin)
                .apply();
    }

    // ---------------- 悬浮球 ----------------

    private void showBubble() {
        if (bubble != null) return;
        DisplayMetrics dm = getResources().getDisplayMetrics();

        bubble = new BubbleView();
        bubbleSide = bubble.side;

        bp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT);
        bp.gravity = Gravity.TOP | Gravity.START;

        int bx = sp.getInt("bx", Integer.MIN_VALUE);
        int by = sp.getInt("by", Integer.MIN_VALUE);
        if (bx == Integer.MIN_VALUE || by == Integer.MIN_VALUE) {
            bx = dm.widthPixels - bubbleSide - dp(14);
            by = (int) (dm.heightPixels * 0.40f);
        }
        bp.x = clampX(bx);
        bp.y = clampY(by);

        final int slop = ViewConfiguration.get(this).getScaledTouchSlop();

        bubble.setOnTouchListener(new View.OnTouchListener() {
            float dRawX, dRawY;
            int wStartX, wStartY;
            boolean moved;

            @Override
            public boolean onTouch(View v, MotionEvent ev) {
                switch (ev.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        dRawX = ev.getRawX();
                        dRawY = ev.getRawY();
                        wStartX = bp.x;
                        wStartY = bp.y;
                        moved = false;
                        bubbleLongFired = false;
                        ui.postDelayed(longPressAction, LONG_PRESS_MS);
                        return true;
                    case MotionEvent.ACTION_MOVE: {
                        float dx = ev.getRawX() - dRawX;
                        float dy = ev.getRawY() - dRawY;
                        if (!moved && Math.hypot(dx, dy) > slop) {
                            moved = true;
                            ui.removeCallbacks(longPressAction);
                        }
                        if (moved && !bubbleLongFired) {
                            bp.x = clampX((int) (wStartX + dx));
                            bp.y = clampY((int) (wStartY + dy));
                            try { wm.updateViewLayout(bubble, bp); } catch (Exception ignored) { }
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL: {
                        ui.removeCallbacks(longPressAction);
                        if (!bubbleLongFired) {
                            if (moved) {
                                sp.edit().putInt("bx", bp.x).putInt("by", bp.y).apply();
                            } else if (ev.getActionMasked() == MotionEvent.ACTION_UP) {
                                toggleRun();
                            }
                        }
                        return true;
                    }
                    default:
                        return false;
                }
            }
        });

        wm.addView(bubble, bp);
    }

    private int clampX(int x) {
        int max = getResources().getDisplayMetrics().widthPixels - bubbleSide;
        return Math.max(0, Math.min(max, x));
    }

    private int clampY(int y) {
        int max = getResources().getDisplayMetrics().heightPixels - bubbleSide;
        return Math.max(0, Math.min(max, y));
    }

    private class BubbleView extends View {
        final int side;
        final float dens;
        final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint fg = new Paint(Paint.ANTI_ALIAS_FLAG);

        BubbleView() {
            super(AutoSwipeService.this);
            dens = getResources().getDisplayMetrics().density;
            side = (int) (56 * dens);
            fg.setColor(Color.WHITE);
            fg.setTextAlign(Paint.Align.CENTER);
            fg.setFakeBoldText(true);
            fg.setTextSize(17 * dens);
        }

        @Override
        protected void onMeasure(int w, int h) {
            setMeasuredDimension(side, side);
        }

        @Override
        protected void onDraw(Canvas c) {
            float r = side / 2f;
            bg.setColor(running ? 0xF01FA75A : 0xE0222222);
            c.drawCircle(r, r, r - 2, bg);
            if (running) {
                Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
                ring.setColor(0xAAFFFFFF);
                ring.setStyle(Paint.Style.STROKE);
                ring.setStrokeWidth(3 * dens);
                c.drawCircle(r, r, r - 8, ring);
            }
            Paint.FontMetrics fm = fg.getFontMetrics();
            float ty = r - (fm.ascent + fm.descent) / 2f;
            c.drawText(running ? "停" : "刷", r, ty, fg);
        }
    }

    private void refreshBubble() {
        if (bubble != null) bubble.invalidate();
    }

    // ---------------- 运行控制 ----------------

    void toggleRun() {
        if (running) stopRun();
        else startRun();
    }

    private void startRun() {
        if (running) return;
        running = true;
        runStartAt = System.currentTimeMillis();
        refreshBubble();
        refreshPanelStatus();
        toast("开始自动刷视频");
        Log.i(TAG, "RUN start");
        ui.postDelayed(tick, 500);
    }

    private void stopRun() {
        if (!running) return;
        running = false;
        long elapsed = System.currentTimeMillis() - runStartAt;
        if (runStartAt > 0 && elapsed > 0) accumulateDaily(elapsed);
        if (ui != null) ui.removeCallbacks(tick);
        refreshBubble();
        refreshPanelStatus();
        toast("已停止");
        Log.i(TAG, "RUN stop");
    }

    private void accumulateDaily(long ms) {
        String today = new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
                .format(new java.util.Date());
        if (!today.equals(dailyKey)) {
            dailyKey = today;
            dailyUsedMs = 0;
        }
        dailyUsedMs += ms;
        sp.edit().putString("dailyKey", dailyKey).putLong("dailyUsedMs", dailyUsedMs).apply();
    }

    private void scheduleNext() {
        if (!running) return;

        // 运行时长限制检查
        long elapsed = System.currentTimeMillis() - runStartAt;
        if (runLimitMin > 0 && elapsed >= runLimitMin * 60_000L) {
            stopRun();
            toast("已达单次运行上限，自动停止");
            return;
        }
        long todayUsed = dailyUsedMs + elapsed;
        if (dailyLimitMin > 0 && todayUsed >= dailyLimitMin * 60_000L) {
            stopRun();
            toast("已达每日运行上限，自动停止");
            return;
        }
        if (schedEnabled && !timeInRange(schedStart, schedEnd)) {
            stopRun();
            toast("已到定时结束时间");
            return;
        }

        // 停留采样 + 智能识别调整
        double stay = sampleStay();
        if (smartDetect) {
            String text = scanScreenText();
            if (containsAny(text, AD_WORDS)) {
                stay = 1.5 + rnd.nextDouble() * 1.5;   // 广告/直播：1.5~3s 快划
                Log.d(TAG, "ad detected -> fast swipe");
            } else if (!TextUtils.isEmpty(keywords) && text != null && text.contains(keywords)) {
                stay = Math.min(maxStay, stay * 2);     // 命中关键词：多停留
                Log.d(TAG, "keyword hit -> longer stay");
            }
        }

        long delay = (long) (stay * 1000L);
        Log.d(TAG, "next swipe in " + delay + " ms");
        ui.postDelayed(tick, delay);
    }

    /** 停留时间采样：拟人化=正态分布，否则均匀分布 */
    private double sampleStay() {
        double lo = minStay, hi = Math.max(minStay + 0.1f, maxStay);
        if (!humanLike) {
            return lo + rnd.nextDouble() * (hi - lo);
        }
        // Box-Muller 正态分布：均值居中，99% 落在区间内
        double mean = (lo + hi) / 2;
        double sd = (hi - lo) / 4;
        double u1 = Math.max(1e-9, rnd.nextDouble());
        double u2 = rnd.nextDouble();
        double z = Math.sqrt(-2 * Math.log(u1)) * Math.cos(2 * Math.PI * u2);
        double v = mean + z * sd;
        return Math.max(lo, Math.min(hi, v));
    }

    private boolean containsAny(String text, String[] words) {
        if (text == null || text.isEmpty()) return false;
        for (String w : words) {
            if (text.contains(w)) return true;
        }
        return false;
    }

    // ---------------- 滑动手势 ----------------

    private void performSwipe() {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int W = dm.widthPixels;
        int H = dm.heightPixels;

        boolean lookback = humanLike && rnd.nextDouble() < LOOKBACK_PROB;
        int x = W / 2 + (jitter ? rnd.nextInt(121) - 60 : 0);
        float syr = startYr, eyr = endYr;
        if (lookback) {
            syr = 0.35f; eyr = 0.72f;   // 回看：短距离下滑
        }
        int sy = (int) (H * syr);
        int ey = (int) (H * eyr);
        if (!lookback && sy - ey < H * 0.25f) {
            ey = Math.max(dp(60), sy - (int) (H * 0.25f));
        }

        int ms = Math.max(80, gestureMs);
        if (humanLike) ms = (int) (ms * (0.7 + rnd.nextDouble() * 0.6));  // 时长 ±30%

        Path path = new Path();
        path.moveTo(x, sy);
        if (humanLike) {
            // S 形曲线：两个随机侧偏控制点，模拟手指弧线
            int o1 = (rnd.nextInt(121) - 60);
            int o2 = (rnd.nextInt(121) - 60);
            float mid1Y = sy + (ey - sy) * 0.35f;
            float mid2Y = sy + (ey - sy) * 0.72f;
            path.quadTo(x + o1, mid1Y, x + o2, mid2Y);
            path.quadTo(x + o2 / 2, (mid2Y + ey) / 2, x, ey);
        } else {
            path.lineTo(x, ey);
        }

        GestureDescription.StrokeDescription stroke =
                new GestureDescription.StrokeDescription(path, 0, ms);
        GestureDescription gd = new GestureDescription.Builder().addStroke(stroke).build();
        boolean ok = dispatchGesture(gd, null, null);
        Log.i(TAG, (lookback ? "lookback " : "swipe ") + sy + " -> " + ey
                + "  x=" + x + "  ms=" + ms + "  dispatched=" + ok);
    }

    // ---------------- 智能识别 ----------------

    /** 收集当前屏幕可见文本（限节点数防卡顿） */
    private String scanScreenText() {
        try {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) return null;
            StringBuilder sb = new StringBuilder();
            ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
            q.add(root);
            int count = 0;
            while (!q.isEmpty() && count < 150) {
                AccessibilityNodeInfo n = q.poll();
                if (n == null) continue;
                count++;
                CharSequence t = n.getText();
                if (t != null && t.length() > 0) sb.append(t).append(' ');
                CharSequence d = n.getContentDescription();
                if (d != null && d.length() > 0) sb.append(d).append(' ');
                for (int i = 0; i < n.getChildCount() && count < 150; i++) {
                    AccessibilityNodeInfo c = n.getChild(i);
                    if (c != null) q.offer(c);
                }
            }
            return sb.toString();
        } catch (Exception e) {
            return null;
        }
    }

    // ---------------- 弹窗自动关闭 ----------------

    private void tryClosePopup() {
        try {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) return;
            AccessibilityNodeInfo target = findCloseButton(root, 0);
            if (target != null) {
                boolean ok = target.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                Log.i(TAG, "popup close clicked, ok=" + ok);
            }
        } catch (Exception ignored) { }
    }

    /** 广度优先查找文本命中关闭文案的可点击节点 */
    private AccessibilityNodeInfo findCloseButton(AccessibilityNodeInfo node, int depth) {
        if (node == null || depth > 12) return null;
        ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(node);
        int count = 0;
        while (!q.isEmpty() && count < 100) {
            AccessibilityNodeInfo n = q.poll();
            if (n == null) continue;
            count++;
            CharSequence t = n.getText();
            CharSequence d = n.getContentDescription();
            boolean hit = false;
            if (t != null) {
                String s = t.toString().trim();
                for (String c : CLOSE_TEXTS) {
                    if (s.equals(c) || s.startsWith(c)) { hit = true; break; }
                }
            }
            if (!hit && d != null) {
                String s = d.toString().trim();
                for (String c : CLOSE_TEXTS) {
                    if (s.equals(c) || s.startsWith(c)) { hit = true; break; }
                }
            }
            if (hit && n.isClickable()) return n;
            if (hit) {
                // 文本命中但不可点击：向上找可点击父节点（限深度防环）
                AccessibilityNodeInfo p = n.getParent();
                int up = 0;
                while (p != null && up++ < 10) {
                    if (p.isClickable()) return p;
                    p = p.getParent();
                }
            }
            for (int i = 0; i < n.getChildCount(); i++) {
                AccessibilityNodeInfo c = n.getChild(i);
                if (c != null) q.offer(c);
            }
        }
        return null;
    }

    // ---------------- 定时挂机 ----------------

    private static int parseHM(String s) {
        try {
            String[] p = s.trim().split(":");
            return Integer.parseInt(p[0]) * 60 + Integer.parseInt(p[1]);
        } catch (Exception e) {
            return -1;
        }
    }

    /** 支持跨天区间（如 22:00-08:00） */
    private boolean timeInRange(String start, String end) {
        int s = parseHM(start), e = parseHM(end);
        if (s < 0 || e < 0) return false;
        java.util.Calendar c = java.util.Calendar.getInstance();
        int now = c.get(java.util.Calendar.HOUR_OF_DAY) * 60 + c.get(java.util.Calendar.MINUTE);
        if (s == e) return true;
        if (s < e) return now >= s && now < e;
        return now >= s || now < e;
    }

    // ---------------- 设置面板 ----------------

    private void openPanel() {
        if (panelRoot != null) return;
        DisplayMetrics dm = getResources().getDisplayMetrics();

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFFFFFFFF);
        bg.setCornerRadius(dp(16));

        panelRoot = new ScrollView(this);
        panelRoot.setBackground(bg);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int p = dp(16);
        root.setPadding(p, dp(10), p, dp(12));
        panelRoot.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView title = new TextView(this);
        title.setText("刷视频设置");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        title.setTypeface(null, Typeface.BOLD);
        title.setGravity(Gravity.CENTER);
        title.setTextColor(0xFF222222);
        root.addView(title, mw());

        panelStatus = new TextView(this);
        panelStatus.setPadding(0, dp(8), 0, 0);
        panelStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        root.addView(panelStatus, mw());

        panelToggle = new Button(this);
        panelToggle.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { toggleRun(); }
        });
        root.addView(panelToggle, mw());

        root.addView(label("每个视频停留时间（秒）"), mw());

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        etMin = numInput(String.valueOf(minStay), "最小秒数");
        etMax = numInput(String.valueOf(maxStay), "最大秒数");
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        half.setMargins(dp(4), 0, dp(4), 0);
        row.addView(etMin, half);
        row.addView(etMax, half);
        root.addView(row, mw());

        lbGesture = label("");
        root.addView(lbGesture, mw());
        SeekBar sbGesture = new SeekBar(this);
        sbGesture.setMax(1150);
        sbGesture.setProgress(Math.max(0, Math.min(1150, gestureMs - 50)));
        sbGesture.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int prog, boolean fromUser) {
                gestureMs = prog + 50;
                lbGesture.setText("上滑手势时长：" + gestureMs + " ms");
            }
            @Override
            public void onStartTrackingTouch(SeekBar s) { }
            @Override
            public void onStopTrackingTouch(SeekBar s) { }
        });
        root.addView(sbGesture, mw());
        lbGesture.setText("上滑手势时长：" + gestureMs + " ms");

        lbStart = label("");
        root.addView(lbStart, mw());
        SeekBar sbStart = new SeekBar(this);
        sbStart.setMax(45);
        sbStart.setProgress(Math.max(0, Math.min(45, (int) (startYr * 100) - 50)));
        sbStart.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int prog, boolean fromUser) {
                startYr = (prog + 50) / 100f;
                lbStart.setText("滑动起点高度：" + (prog + 50) + "%");
            }
            @Override
            public void onStartTrackingTouch(SeekBar s) { }
            @Override
            public void onStopTrackingTouch(SeekBar s) { }
        });
        root.addView(sbStart, mw());
        lbStart.setText("滑动起点高度：" + (int) (startYr * 100) + "%");

        lbEnd = label("");
        root.addView(lbEnd, mw());
        SeekBar sbEnd = new SeekBar(this);
        sbEnd.setMax(40);
        sbEnd.setProgress(Math.max(0, Math.min(40, (int) (endYr * 100) - 5)));
        sbEnd.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int prog, boolean fromUser) {
                endYr = (prog + 5) / 100f;
                lbEnd.setText("滑动终点高度：" + (prog + 5) + "%");
            }
            @Override
            public void onStartTrackingTouch(SeekBar s) { }
            @Override
            public void onStopTrackingTouch(SeekBar s) { }
        });
        root.addView(sbEnd, mw());
        lbEnd.setText("滑动终点高度：" + (int) (endYr * 100) + "%");

        root.addView(check("随机横向偏移（更像真人）", jitter, new Checker() {
            @Override public void on(boolean v) { jitter = v; }
        }), mw());

        root.addView(section("高级功能"), mw());

        root.addView(check("深度拟人化：曲线手势 · 正态停留 · 偶尔回看", humanLike, new Checker() {
            @Override public void on(boolean v) { humanLike = v; }
        }), mw());

        root.addView(check("智能识别：广告/直播快划", smartDetect, new Checker() {
            @Override public void on(boolean v) { smartDetect = v; }
        }), mw());

        etKeywords = textInput(keywords, "关键词（逗号分隔，命中多停留）");
        root.addView(etKeywords, mw());

        root.addView(check("自动关闭签到/提示类弹窗", autoClosePopup, new Checker() {
            @Override public void on(boolean v) { autoClosePopup = v; }
        }), mw());

        root.addView(section("定时挂机"), mw());

        root.addView(check("在设定时段内自动开始/停止", schedEnabled, new Checker() {
            @Override public void on(boolean v) { schedEnabled = v; }
        }), mw());

        LinearLayout rowSched = new LinearLayout(this);
        rowSched.setOrientation(LinearLayout.HORIZONTAL);
        etSchedStart = textInput(schedStart, "开始 HH:mm");
        etSchedEnd = textInput(schedEnd, "结束 HH:mm");
        rowSched.addView(etSchedStart, half);
        rowSched.addView(etSchedEnd, half);
        root.addView(rowSched, mw());

        LinearLayout rowLimit = new LinearLayout(this);
        rowLimit.setOrientation(LinearLayout.HORIZONTAL);
        etRunLimit = numInput(runLimitMin == 0 ? "" : String.valueOf(runLimitMin), "单次上限(分钟)");
        etDailyLimit = numInput(dailyLimitMin == 0 ? "" : String.valueOf(dailyLimitMin), "每日上限(分钟)");
        rowLimit.addView(etRunLimit, half);
        rowLimit.addView(etDailyLimit, half);
        root.addView(rowLimit, mw());

        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        Button save = new Button(this);
        save.setText("保存并应用");
        save.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { applySettings(); }
        });
        Button close = new Button(this);
        close.setText("关闭");
        close.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { closePanel(); }
        });
        LinearLayout.LayoutParams halfBtn = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        halfBtn.setMargins(dp(4), 0, dp(4), 0);
        btns.addView(save, halfBtn);
        btns.addView(close, halfBtn);
        root.addView(btns, mw());

        Button exit = new Button(this);
        exit.setText("退出服务（移除悬浮球）");
        exit.setTextColor(0xFFC62828);
        exit.setAllCaps(false);
        exit.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closePanel();
                disableSelf();
            }
        });
        root.addView(exit, mw());

        pp = new WindowManager.LayoutParams(
                Math.min(dm.widthPixels - dp(24), dp(360)),
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                0,
                PixelFormat.TRANSLUCENT);
        pp.gravity = Gravity.CENTER;

        wm.addView(panelRoot, pp);
        refreshPanelStatus();
        Log.i(TAG, "panel opened");
    }

    private void closePanel() {
        if (panelRoot != null && wm != null) {
            try { wm.removeView(panelRoot); } catch (Exception ignored) { }
        }
        panelRoot = null;
        panelStatus = null;
        panelToggle = null;
        etMin = null;
        etMax = null;
        etKeywords = null;
        etSchedStart = null;
        etSchedEnd = null;
        etRunLimit = null;
        etDailyLimit = null;
        lbGesture = null;
        lbStart = null;
        lbEnd = null;
    }

    private void refreshPanelStatus() {
        if (panelStatus == null) return;
        panelStatus.setText("状态：" + (running ? "运行中" : "已停止"));
        panelStatus.setTextColor(running ? 0xFF1B8A3A : 0xFF888888);
        if (panelToggle != null) {
            panelToggle.setText(running ? "■ 停止刷视频" : "▶ 开始刷视频");
        }
    }

    private void applySettings() {
        float mn = parseNum(etMin, minStay);
        float mx = parseNum(etMax, maxStay);
        if (mx < mn) { float t = mn; mn = mx; mx = t; }
        mn = Math.max(1f, Math.min(600f, mn));
        mx = Math.max(mn, Math.min(600f, mx));
        minStay = mn;
        maxStay = mx;
        if (etKeywords != null) keywords = etKeywords.getText().toString().trim();
        if (etSchedStart != null) {
            String s = etSchedStart.getText().toString().trim();
            if (parseHM(s) >= 0) schedStart = s;
        }
        if (etSchedEnd != null) {
            String s = etSchedEnd.getText().toString().trim();
            if (parseHM(s) >= 0) schedEnd = s;
        }
        if (etRunLimit != null) {
            int v = (int) parseNum(etRunLimit, runLimitMin);
            runLimitMin = Math.max(0, Math.min(720, v));
        }
        if (etDailyLimit != null) {
            int v = (int) parseNum(etDailyLimit, dailyLimitMin);
            dailyLimitMin = Math.max(0, Math.min(1440, v));
        }
        savePrefs();
        toast("设置已保存并应用");
        Log.i(TAG, "settings: stay=" + minStay + "~" + maxStay + "s, gesture=" + gestureMs
                + "ms, start=" + startYr + ", end=" + endYr + ", jitter=" + jitter
                + ", human=" + humanLike + ", smart=" + smartDetect + ", popup=" + autoClosePopup
                + ", sched=" + schedEnabled + " " + schedStart + "-" + schedEnd
                + ", limits=" + runLimitMin + "/" + dailyLimitMin);
    }

    private float parseNum(EditText e, float def) {
        try {
            String s = e.getText().toString().trim();
            if (s.isEmpty()) return def;
            return Float.parseFloat(s);
        } catch (Exception ex) {
            return def;
        }
    }

    private TextView label(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        t.setTextColor(0xFF444444);
        t.setPadding(0, dp(10), 0, dp(2));
        return t;
    }

    private TextView section(String s) {
        TextView t = new TextView(this);
        t.setText("—— " + s + " ——");
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        t.setTypeface(null, Typeface.BOLD);
        t.setTextColor(0xFF1B8A3A);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(14), 0, dp(2));
        return t;
    }

    private EditText numInput(String val, String hint) {
        EditText e = new EditText(this);
        e.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        e.setText(val);
        e.setHint(hint);
        e.setSingleLine(true);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        return e;
    }

    private EditText textInput(String val, String hint) {
        EditText e = new EditText(this);
        e.setText(val);
        e.setHint(hint);
        e.setSingleLine(true);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        return e;
    }

    private interface Checker {
        void on(boolean v);
    }

    private CheckBox check(String text, boolean val, final Checker c) {
        CheckBox cb = new CheckBox(this);
        cb.setText(text);
        cb.setChecked(val);
        cb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        cb.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton b, boolean v) { c.on(v); }
        });
        return cb;
    }

    private LinearLayout.LayoutParams mw() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
}
