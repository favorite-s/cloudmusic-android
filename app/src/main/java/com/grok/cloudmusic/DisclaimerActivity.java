/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * 公开发布版首次启动/每次升级后的强制免责声明。
 * 必须把正文滚动到最后，同意按钮才可用；拒绝则直接退出，不使用本软件。
 */
public class DisclaimerActivity extends Activity {
    private static final String PREF = "public_disclaimer";
    private static final String KEY_VERSION = "accepted_version";
    private ScrollView scroll;
    private Button agree;
    private boolean reachedBottom;

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ThemeKit.applyWindow(this);
        if (getSharedPreferences(PREF, MODE_PRIVATE).getInt(KEY_VERSION, 0) == BuildConfig.VERSION_CODE) {
            enterMain();
            return;
        }
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(ThemeKit.pageBackground(this));
        root.setPadding(dp(20), dp(22), dp(20), dp(26));
        root.setFitsSystemWindows(true);
        // 9.20.3：额外吸收底部系统导航栏/手势条 inset，避免全面屏圆角或手势条盖住同意按钮。
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int bottom = 0;
            try { bottom = insets.getSystemWindowInsetBottom(); } catch (Throwable ignored) { }
            v.setPadding(dp(20), dp(22), dp(20), dp(26) + Math.max(0, bottom));
            return insets;
        });

        TextView title = new TextView(this);
        title.setText("使用前请阅读并同意");
        title.setTextSize(23);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(ThemeKit.text(this));
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("云盘音乐 · 学习研究版");
        sub.setTextSize(13);
        sub.setTextColor(ThemeKit.accent(this));
        sub.setPadding(0, dp(4), 0, dp(10));
        root.addView(sub);

        TextView notice = new TextView(this);
        notice.setText(DISCLAIMER);
        notice.setTextSize(15);
        notice.setTextColor(ThemeKit.text(this));
        notice.setLineSpacing(dp(5), 1.08f);
        notice.setPadding(dp(2), dp(4), dp(2), dp(24));
        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(true);
        scroll.addView(notice, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        TextView tip = new TextView(this);
        tip.setText("请阅读完成全部内容；阅读完成后即可点击同意，不同意请选择拒绝并退出。");
        tip.setTextSize(12);
        tip.setTextColor(ThemeKit.sub(this));
        tip.setGravity(Gravity.CENTER);
        tip.setPadding(dp(4), dp(8), dp(4), dp(14));
        root.addView(tip);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        Button reject = new Button(this);
        reject.setText("拒绝并退出");
        reject.setAllCaps(false);
        reject.setTextSize(15);
        reject.setTextColor(ThemeKit.text(this));
        reject.setBackground(Glass.pill(this, false));
        reject.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finishAndRemoveTask();
            }
        });
        agree = new Button(this);
        agree.setText("我已阅读并同意");
        agree.setAllCaps(false);
        agree.setTextSize(15);
        agree.setTextColor(ThemeKit.onAccent(this));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(ThemeKit.accent(this));
        bg.setCornerRadius(dp(24));
        agree.setBackground(bg);
        agree.setEnabled(false);
        agree.setAlpha(0.38f);
        agree.setSingleLine(true);
        reject.setSingleLine(true);
        agree.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!reachedBottom) return;
                getSharedPreferences(PREF, MODE_PRIVATE).edit()
                        .putInt(KEY_VERSION, BuildConfig.VERSION_CODE)
                        .putLong("accepted_at", System.currentTimeMillis()).apply();
                enterMain();
            }
        });
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, dp(48), 1f);
        lp1.rightMargin = dp(8);
        actions.addView(reject, lp1);
        actions.addView(agree, new LinearLayout.LayoutParams(0, dp(52), 1.55f));
        LinearLayout.LayoutParams actionsLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        actionsLp.bottomMargin = dp(8);
        root.addView(actions, actionsLp);
        setContentView(root);

        scroll.setOnScrollChangeListener(new View.OnScrollChangeListener() {
            @Override
            public void onScrollChange(View v, int scrollX, int scrollY, int oldScrollX, int oldScrollY) {
                checkBottom();
            }
        });
        scroll.getViewTreeObserver().addOnGlobalLayoutListener(this::checkBottom);
    }

    private void checkBottom() {
        if (scroll == null || agree == null || scroll.getChildCount() == 0) return;
        View child = scroll.getChildAt(0);
        int viewport = scroll.getHeight();
        if (viewport <= 0 || child.getHeight() <= 0) return;
        // 必须实际滚动到底部附近；正文高度不足一屏时仍要求先触发一次滚动布局，避免未读就亮按钮。
        boolean bottom = scroll.getScrollY() + viewport >= child.getHeight() - dp(24);
        if (bottom && child.getHeight() > viewport - dp(4)) {
            if (!reachedBottom) {
                reachedBottom = true;
                agree.setEnabled(true);
                agree.setAlpha(1f);
            }
        }
    }

    private void enterMain() {
        Intent i = new Intent(this, MainActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        startActivity(i);
        finish();
    }

    @Override
    public void onBackPressed() {
        finishAndRemoveTask();
    }

    private static final String DISCLAIMER =
            "一、用途与传播\n"
            + "本软件为免费开源的 Android 个人学习、技术研究与测试工具，仅供学习交流使用，不用于任何商业用途。请于下载/安装后 24 小时内自行删除；若继续使用，请确保你已获得相关服务的合法授权并遵守所在地法律法规。\n\n"
            + "二、AI 生成说明与可能存在的错误\n"
            + "本软件由 DSH 生成，并经过自动化测试与人工调试，但受生成式技术及外部接口变化影响，仍可能存在程序缺陷、逻辑错误、兼容性问题、数据丢失风险或文档遗漏，不能保证绝对正确、稳定或适用于你的设备、账号与使用环境。使用前请自行审阅代码、评估风险并备份重要数据；若发现错误，欢迎反馈以便持续改进。\n\n"
            + "三、不内置账号与音源\n"
            + "本公开发布版不内置任何云盘账号、Cookie、Token、第三方音乐源、LX 脚本或音乐文件。登录均由你在各云盘官方网站自行完成，在线音源需由你自行配置；作者不运营、不托管、不推荐任何第三方音源或音乐内容。\n\n"
            + "四、音乐版权与用户责任\n"
            + "所有音乐、歌词、封面等作品版权归原作者及版权方所有。是否搜索、试听、缓存、下载、上传、分享或删除任何内容由你自行决定并独立负责；请勿用于侵权、盗版、二次传播或商业用途，音乐版权及相关纠纷由用户自行承担。因使用第三方脚本、在线源或云盘服务产生的任何后果由使用者自行负责。\n\n"
            + "五、数据与账号安全\n"
            + "本软件按“现状”提供，不保证各云盘/音源长期可用，不保证数据绝不丢失。云盘整理、上传、下载、同步前请自行备份重要数据。移动云盘授权仅保存在本机并加密；你仍应妥善保管设备与账号，使用本软件产生的账号风控、数据丢失或其他风险由用户自行评估承担。\n\n"
            + "六、第三方开源致谢\n"
            + "本软件感谢开源社区。自定义音源兼容层的接口设计与实现思路参考了 LX Music（洛雪音乐助手，作者 lyswhut / 落雪无痕）公开的 LX 自定义音源脚本规范及相关生态；经代码检索，本仓库未包含其程序源码、图形资源或预置音源脚本，也未获得其官方背书。LX Music 采用 Apache License 2.0 及补充协议，详见其官方仓库与许可页。其他第三方脚本、歌词/搜索接口与云盘服务归各自权利人所有。\n\n"
            + "七、无担保与责任限制\n"
            + "在法律允许的最大范围内，开发者不对使用或无法使用本软件造成的任何直接、间接、附带或后续损失承担责任。若你不同意本声明全部内容，请立即点击“拒绝并退出”并卸载本软件。";
}
