package com.kholil.muslimpath.notify;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Full-screen jamaat reminder page (v2.3), opened by the full-screen
 * intent of the notification JamaatReminder posts when a jamaat silent
 * window starts (jamaat time − 5 minutes). Design follows the sample
 * Khalilur approved on 2026-11-29: dark-green card with a gold border,
 * the app's real launcher icon in a white rounded box at the top, the
 * waqt name + jamaat time, and a gold "ঠিক আছে" button that dismisses
 * the page. Built programmatically so no layout resources are needed.
 */
public class JamaatReminderActivity extends Activity {

    private static final int GOLD = Color.rgb(201, 162, 39);
    private static final int CREAM = Color.rgb(245, 238, 218);
    private static final int PALE_GOLD = Color.rgb(232, 207, 122);
    private static final int MUTED = Color.rgb(189, 180, 154);
    private static final int DARK_TEXT = Color.rgb(29, 26, 8);

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String label = getIntent() == null ? null : getIntent().getStringExtra("label");
        if (label == null || label.isEmpty()) {
            // Never show a broken page without its waqt line.
            finish();
            return;
        }
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.rgb(5, 20, 15));

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setPadding(dp(20), dp(26), dp(20), dp(22));
        GradientDrawable cardBg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{Color.rgb(11, 46, 35), Color.rgb(7, 31, 24)});
        cardBg.setCornerRadius(dp(22));
        cardBg.setStroke(dp(2), GOLD);
        card.setBackground(cardBg);
        FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER);
        cardLp.setMargins(dp(20), dp(20), dp(20), dp(20));
        root.addView(card, cardLp);

        // The app's real launcher icon in a white rounded box.
        LinearLayout iconBox = new LinearLayout(this);
        iconBox.setGravity(Gravity.CENTER);
        iconBox.setPadding(dp(5), dp(5), dp(5), dp(5));
        GradientDrawable iconBg = new GradientDrawable();
        iconBg.setColor(Color.WHITE);
        iconBg.setCornerRadius(dp(20));
        iconBox.setBackground(iconBg);
        ImageView icon = new ImageView(this);
        Drawable iconDrawable = null;
        try {
            iconDrawable = getPackageManager().getApplicationIcon(getPackageName());
        } catch (Exception ignored) {
        }
        if (iconDrawable == null) {
            iconDrawable = getApplicationInfo().loadIcon(getPackageManager());
        }
        icon.setImageDrawable(iconDrawable);
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iconBox.addView(icon, new LinearLayout.LayoutParams(dp(74), dp(74)));
        card.addView(iconBox, new LinearLayout.LayoutParams(dp(84), dp(84)));

        card.addView(text("আসসালামু আলাইকুম", 14, GOLD, false), lp(10));
        card.addView(text("জামাতের আর মাত্র\n৫ মিনিট বাকি", 25, CREAM, true), lp(8));
        card.addView(text(label, 17, PALE_GOLD, false), lp(6));

        View divider = new View(this);
        divider.setBackgroundColor(GOLD);
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(dp(56), dp(2));
        divLp.topMargin = dp(14);
        card.addView(divider, divLp);

        card.addView(text("এখনই অজু করে নামাজের জন্য\nমসজিদের দিকে রওনা হোন",
                16, CREAM, false), lp(14));
        card.addView(text("ফোন এখন সাইলেন্ট মোডে আছে,\nনামাজ শেষে আগের মোডে ফিরে যাবে",
                13.5f, MUTED, false), lp(14));

        TextView ok = text("ঠিক আছে", 16, DARK_TEXT, true);
        GradientDrawable btnBg = new GradientDrawable();
        btnBg.setColor(GOLD);
        btnBg.setCornerRadius(dp(40));
        ok.setBackground(btnBg);
        ok.setPadding(0, dp(11), 0, dp(11));
        ok.setClickable(true);
        ok.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                JamaatReminder.dismiss(JamaatReminderActivity.this);
                finish();
            }
        });
        LinearLayout.LayoutParams okLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        okLp.topMargin = dp(18);
        card.addView(ok, okLp);

        setContentView(root);
    }

    private LinearLayout.LayoutParams lp(int topMarginDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(topMarginDp);
        return p;
    }

    private TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER);
        if (bold) t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return t;
    }
}
