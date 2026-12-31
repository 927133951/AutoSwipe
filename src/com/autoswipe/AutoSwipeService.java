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
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Random;

/**
 * 核心服务：
 *  - 悬浮球（TYPE_ACCESSIBILITY_OVERLAY，无需悬浮窗权限）
 *  - 单击 = 开始/停止自动上滑；长按 = 设置面板；拖动 = 移动位置
 *  - 通过 dispatchGesture 执行上滑，每个视频停留时间随机取区间值
 */
public class AutoSwipeService extends AccessibilityService {

    public static volatile AutoSwipeService instance;

    private static final String TAG = "AutoSwipe";
    private static final long LONG_PRESS_MS = 450;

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
    private EditText etMin, etMax;
    private TextView lbGesture, lbStart, lbEnd;

    private boolean running = false;
    private boolean bubbleLongFired = false;

    // 设置项
    private float minStay, maxStay;   // 每个视频停留秒数区间
    private int gestureMs;            // 上滑手势时长 ms
    private float startYr, endYr;     // 滑动起点/终点高度比例
    private boolean jitter;           // 随机横向偏移

    private final Runnable tick = new TickRunnable();
    private final Runnable longPressAction = new LongPressRunnable();

    private final BroadcastReceiver screenOffReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (running) Log.i(TAG, "screen off -> auto stop");
            stopRun();
        }
    };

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
        Log.i(TAG, "service connected");
        Toast.makeText(this, "自动刷视频：悬浮球已显示（单击=开始/停止，长按=设置）", Toast.LENGTH_LONG).show();
    }

    @Override
    public void onDestroy() {
        stopRun();
        try { unregisterReceiver(screenOffReceiver); } catch (Exception ignored) { }
        instance = null;
        closePanel();
        if (wm != null && bubble != null) {
            try { wm.removeView(bubble); } catch (Exception ignored) { }
        }
        bubble = null;
        super.onDestroy();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) { }

    @Override
    public void onInterrupt() { }

    // ---------------- 设置存取 ----------------

    private void loadPrefs() {
        minStay = sp.getFloat("minStay", 6f);
        maxStay = sp.getFloat("maxStay", 12f);
        gestureMs = sp.getInt("gestureMs", 350);
        startYr = sp.getFloat("startY", 0.75f);
        endYr = sp.getFloat("endY", 0.22f);
        jitter = sp.getBoolean("jitter", true);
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
        bp.x = bx;
        bp.y = by;
        Log.i(TAG, "bubble at " + bx + "," + by);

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
                                Log.i(TAG, "bubble moved to " + bp.x + "," + bp.y);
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
        refreshBubble();
        refreshPanelStatus();
        toast("开始自动刷视频");
        Log.i(TAG, "RUN start");
        ui.postDelayed(tick, 500);
    }

    private void stopRun() {
        if (!running) return;
        running = false;
        if (ui != null) ui.removeCallbacks(tick);
        refreshBubble();
        refreshPanelStatus();
        toast("已停止");
        Log.i(TAG, "RUN stop");
    }

    private void scheduleNext() {
        if (!running) return;
        double stay = minStay + rnd.nextDouble() * Math.max(0f, maxStay - minStay);
        long delay = (long) (stay * 1000L);
        Log.d(TAG, "next swipe in " + delay + " ms");
        ui.postDelayed(tick, delay);
    }

    private void performSwipe() {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int W = dm.widthPixels;
        int H = dm.heightPixels;
        int x = W / 2 + (jitter ? rnd.nextInt(121) - 60 : 0);
        int sy = (int) (H * startYr);
        int ey = (int) (H * endYr);
        if (sy - ey < H * 0.25f) {
            ey = Math.max(dp(60), sy - (int) (H * 0.25f));
        }
        Path path = new Path();
        path.moveTo(x, sy);
        path.lineTo(x, ey);
        GestureDescription.StrokeDescription stroke =
                new GestureDescription.StrokeDescription(path, 0, Math.max(80, gestureMs));
        GestureDescription gd = new GestureDescription.Builder().addStroke(stroke).build();
        boolean ok = dispatchGesture(gd, null, null);
        Log.i(TAG, "swipe " + sy + " -> " + ey + "  x=" + x + "  ms=" + gestureMs + "  dispatched=" + ok);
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

        root.addView(label("每个视频停留时间（秒），随机取区间值"), mw());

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

        CheckBox cb = new CheckBox(this);
        cb.setText("随机横向偏移（更像真人）");
        cb.setChecked(jitter);
        cb.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton b, boolean c) { jitter = c; }
        });
        root.addView(cb, mw());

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
                Math.min(dm.widthPixels - dp(24), dp(340)),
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
        savePrefs();
        toast("设置已保存并应用");
        Log.i(TAG, "settings: stay=" + minStay + "~" + maxStay + "s, gesture=" + gestureMs
                + "ms, start=" + startYr + ", end=" + endYr + ", jitter=" + jitter);
    }

    private float parseNum(EditText e, float def) {
        try {
            return Float.parseFloat(e.getText().toString().trim());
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

    private EditText numInput(String val, String hint) {
        EditText e = new EditText(this);
        e.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        e.setText(val);
        e.setHint(hint);
        e.setSingleLine(true);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        return e;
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
