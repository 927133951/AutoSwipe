package com.autoswipe;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MainActivity extends Activity {

    private static final String REPO_OWNER = "927133951";
    private static final String REPO_NAME = "AutoSwipe";
    private static final String RELEASE_API =
            "https://api.github.com/repos/" + REPO_OWNER + "/" + REPO_NAME + "/releases/latest";
    private static final String RELEASE_PAGE =
            "https://github.com/" + REPO_OWNER + "/" + REPO_NAME + "/releases/latest";
    private static final String APK_URL =
            "https://github.com/" + REPO_OWNER + "/" + REPO_NAME + "/releases/latest/download/AutoSwipe.apk";

    private TextView status;
    private final Handler main = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        root.setPadding(pad, dp(28), pad, pad);
        setContentView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        TextView title = new TextView(this);
        title.setText("自动刷视频");
        title.setTextSize(24);
        title.setTypeface(null, Typeface.BOLD);
        title.setGravity(Gravity.CENTER);
        root.addView(title, mw());

        TextView ver = new TextView(this);
        ver.setText("当前版本 v" + versionName() + " · 启动时自动检测更新");
        ver.setTextSize(12);
        ver.setTextColor(0xFF888888);
        ver.setGravity(Gravity.CENTER);
        ver.setPadding(0, dp(4), 0, 0);
        root.addView(ver, mw());

        status = new TextView(this);
        status.setPadding(0, dp(16), 0, dp(16));
        status.setTextSize(15);
        root.addView(status, mw());

        Button openAcc = new Button(this);
        openAcc.setText("① 开启无障碍服务");
        openAcc.setOnClickListener(v -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        root.addView(openAcc, mw());

        Button goHome = new Button(this);
        goHome.setText("② 回到桌面，任选一个应用开始刷");
        goHome.setOnClickListener(v -> goHome());
        root.addView(goHome, mw());

        Button checkUpd = new Button(this);
        checkUpd.setText("检查更新");
        checkUpd.setOnClickListener(v -> {
            toast("正在检查更新…");
            checkUpdate(true);
        });
        root.addView(checkUpd, mw());

        TextView accFix = new TextView(this);
        accFix.setText("无法开启无障碍 / 提示敏感权限被拒？点此查看解决方法");
        accFix.setTextSize(13);
        accFix.setTextColor(0xFF1565C0);
        accFix.setPadding(0, dp(10), 0, 0);
        accFix.setOnClickListener(v -> showAccHelp());
        root.addView(accFix, mw());

        TextView tip = new TextView(this);
        tip.setText("使用说明：\n"
                + "· 悬浮球是全局浮层：开启无障碍服务后\n  自动出现，所有应用都能用\n"
                + "· 想刷哪个 App 就打开哪个 App，在它\n  的界面里点悬浮球即可\n"
                + "· 单击悬浮球：开始 / 停止自动上滑\n"
                + "· 长按悬浮球：打开设置面板\n"
                + "· 按住拖动：移动悬浮球位置\n"
                + "· 设置面板可调：每个视频停留秒数、\n  上滑手势时长、滑动起止高度、随机偏移\n"
                + "· 息屏自动停止；关闭无障碍服务即\n  移除悬浮球");
        tip.setTextSize(13);
        tip.setTextColor(0xFF555555);
        root.addView(tip, mw());

        checkUpdate(false);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 服务绑定是异步的：立即刷一次，稍后再刷一次，避免误报「未显示」
        refreshStatus();
        main.postDelayed(this::refreshStatus, 800);
    }

    private void refreshStatus() {
        boolean on = AutoSwipeService.instance != null;
        status.setText(on
                ? "● 悬浮球已显示：打开任意应用，点悬浮球开始刷"
                : "○ 悬浮球未显示：请点上方 ① 按钮，在列表中找到「自动刷视频」并开启");
        status.setTextColor(on ? 0xFF1B8A3A : 0xFFC62828);
    }

    private void goHome() {
        Intent i = new Intent(Intent.ACTION_MAIN);
        i.addCategory(Intent.CATEGORY_HOME);
        startActivity(i);
    }

    // ---------------- 无障碍开启被拒解决指南 ----------------

    private void showAccHelp() {
        String msg = "该提示是系统对「非应用商店安装」应用的敏感权限管控，不是应用故障。"
                + "请按您的手机品牌尝试：\n\n"
                + "【华为 / 鸿蒙 HarmonyOS】\n"
                + "· 设置 → 安全 → 更多安全设置 → 关闭「纯净模式」\n"
                + "· 屏幕右下角下滑打开「应用管控中心」→ 找到本应用 → 解除管控\n"
                + "· 弹窗如出现「仍要开启」请直接选它\n\n"
                + "【小米 / 红米 MIUI·HyperOS】\n"
                + "· 设置 → 应用设置 → 应用管理 → 自动刷视频 → 权限管理 → 允许无障碍\n"
                + "· 安装时如提示风险，选「继续安装」\n\n"
                + "【OPPO / 一加 / realme ColorOS】\n"
                + "· 设置 → 权限与隐私 → 权限管理 → 允许本应用相关权限\n"
                + "· 弹窗选「仍要开启」；关闭「应用行为记录」拦截\n\n"
                + "【vivo / iQOO OriginOS】\n"
                + "· 设置 → 快捷与辅助 → 无障碍 → 已下载的应用 → 开启\n"
                + "· i管家 → 权限管理 → 信任本应用\n\n"
                + "【三星 One UI】\n"
                + "· 设置 → 辅助功能 → 已安装的服务 → 自动刷视频\n\n"
                + "【通用】\n"
                + "· 请从官方 Release 下载安装最新 APK\n"
                + "· 在系统设置 → 应用管理 → 本应用 → 手动开启无障碍\n"
                + "· 重启手机后再试";
        new AlertDialog.Builder(this)
                .setTitle("开启无障碍被拒？")
                .setMessage(msg)
                .setPositiveButton("知道了", null)
                .show();
    }

    // ---------------- 版本更新检测 ----------------

    private String versionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "1.0";
        }
    }

    /** silent=false 时在界面上给出可感知的提示 */
    private void checkUpdate(final boolean manual) {
        final String local = versionName();
        new Thread(() -> {
            String tag = null;
            String notes = null;
            try {
                JSONObject o = new JSONObject(httpGet(RELEASE_API));
                tag = o.optString("tag_name", null);
                notes = o.optString("body", "");
            } catch (Exception ignored) { }
            if (tag == null) {
                // GitHub API 匿名限流时，回退到 releases/latest 页面重定向提取 tag
                try {
                    HttpURLConnection c = (HttpURLConnection) new URL(RELEASE_PAGE).openConnection();
                    c.setConnectTimeout(8000);
                    c.setReadTimeout(8000);
                    c.setRequestProperty("User-Agent", "AutoSwipe");
                    c.getResponseCode();
                    String finalUrl = c.getURL().toString();
                    Matcher m = Pattern.compile("/tag/(v[0-9][0-9.]*)").matcher(finalUrl);
                    if (m.find()) tag = m.group(1);
                } catch (Exception ignored) { }
            }
            final String fTag = tag;
            final String fNotes = notes == null ? "" : notes;
            if (fTag == null || !isNewer(fTag, local)) {
                if (manual) {
                    main.post(() -> dlg("检查更新", "当前已是最新版本 v" + local, "好", null, null));
                }
                return;
            }
            main.post(() -> {
                String msg = "当前版本 v" + local + "\n最新版本 " + fTag + "\n\n"
                        + (fNotes.length() > 400 ? fNotes.substring(0, 400) + "…" : fNotes);
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("发现新版本 " + fTag)
                        .setMessage(msg)
                        .setPositiveButton("去下载", (d, w) ->
                                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(APK_URL))))
                        .setNegativeButton("下次再说", null)
                        .show();
            });
        }, "update-check").start();
    }

    private String httpGet(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(8000);
        c.setRequestProperty("Accept", "application/vnd.github+json");
        c.setRequestProperty("User-Agent", "AutoSwipe/" + versionName());
        InputStream in = c.getResponseCode() >= 400 ? c.getErrorStream() : c.getInputStream();
        BufferedReader r = new BufferedReader(new InputStreamReader(in, "UTF-8"));
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = r.readLine()) != null) sb.append(line);
        r.close();
        return sb.toString();
    }

    /** 比较 "v1.2.3" 与本地 "1.1.0"，tag 更新则返回 true */
    private static boolean isNewer(String tag, String local) {
        int[] a = parseVer(tag);
        int[] b = parseVer(local);
        int n = Math.max(a.length, b.length);
        for (int i = 0; i < n; i++) {
            int x = i < a.length ? a[i] : 0;
            int y = i < b.length ? b[i] : 0;
            if (x != y) return x > y;
        }
        return false;
    }

    private static int[] parseVer(String s) {
        String t = s.trim().toLowerCase();
        if (t.startsWith("v")) t = t.substring(1);
        String[] parts = t.split("\\.");
        int[] out = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            try { out[i] = Integer.parseInt(parts[i].trim()); }
            catch (Exception e) { out[i] = 0; }
        }
        return out;
    }

    private void dlg(String title, String msg, String pos, String neg, Runnable onPos) {
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(msg)
                .setPositiveButton(pos, (d, w) -> { if (onPos != null) onPos.run(); });
        if (neg != null) b.setNegativeButton(neg, null);
        b.show();
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private LinearLayout.LayoutParams mw() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }
}
