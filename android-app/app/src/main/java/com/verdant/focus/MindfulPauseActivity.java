package com.verdant.focus;

import android.animation.ObjectAnimator;
import android.animation.PropertyValuesHolder;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.CountDownTimer;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

public class MindfulPauseActivity extends Activity {
    public static final String EXTRA_PACKAGE = "extra_package";
    public static final String EXTRA_APP_LABEL = "extra_app_label";
    public static final String EXTRA_PAUSE_SECONDS = "extra_pause_seconds";
    public static final String EXTRA_HARD_BLOCK = "extra_hard_block";

    private CountDownTimer timer;
    private ObjectAnimator breathAnim;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        final String targetPkg = getIntent().getStringExtra(EXTRA_PACKAGE) != null
            ? getIntent().getStringExtra(EXTRA_PACKAGE) : "";
        final String appLabel = getIntent().getStringExtra(EXTRA_APP_LABEL) != null
            ? getIntent().getStringExtra(EXTRA_APP_LABEL) : "this app";
        final int pauseSecs = Math.max(5, Math.min(60, getIntent().getIntExtra(EXTRA_PAUSE_SECONDS, 12)));
        final boolean hardBlock = getIntent().getBooleanExtra(EXTRA_HARD_BLOCK, false);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setBackgroundColor(Color.parseColor("#06100B"));
        root.setPadding(dp(28), dp(48), dp(28), dp(48));

        final TextView orb = new TextView(this);
        orb.setText(hardBlock ? "LOCKED" : (pauseSecs + "s"));
        orb.setTextColor(Color.parseColor("#08120D"));
        orb.setTextSize(hardBlock ? 16f : 26f);
        orb.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        orb.setGravity(Gravity.CENTER);
        GradientDrawable orbBg = new GradientDrawable();
        orbBg.setShape(GradientDrawable.OVAL);
        orbBg.setColor(Color.parseColor("#D6B46C"));
        orbBg.setStroke(dp(3), Color.parseColor("#EAD094"));
        orb.setBackground(orbBg);

        LinearLayout.LayoutParams orbParams = new LinearLayout.LayoutParams(dp(124), dp(124));
        orbParams.bottomMargin = dp(28);
        root.addView(orb, orbParams);

        breathAnim = ObjectAnimator.ofPropertyValuesHolder(
            orb,
            PropertyValuesHolder.ofFloat(View.SCALE_X, 0.88f, 1.12f),
            PropertyValuesHolder.ofFloat(View.SCALE_Y, 0.88f, 1.12f)
        );
        breathAnim.setDuration(3000L);
        breathAnim.setRepeatCount(ValueAnimator.INFINITE);
        breathAnim.setRepeatMode(ValueAnimator.REVERSE);
        breathAnim.start();

        TextView eyebrow = new TextView(this);
        eyebrow.setText(hardBlock ? "VERDANT STRICT SHIELD" : "VERDANT MINDFUL PAUSE");
        eyebrow.setTextColor(Color.parseColor("#D6B46C"));
        eyebrow.setTextSize(12f);
        eyebrow.setLetterSpacing(0.16f);
        eyebrow.setGravity(Gravity.CENTER);
        root.addView(eyebrow);

        TextView title = new TextView(this);
        title.setText(hardBlock ? (appLabel + " is locked for now") : ("Take a slow breath before " + appLabel));
        title.setTextColor(Color.parseColor("#F4EFE4"));
        title.setTextSize(24f);
        title.setTypeface(Typeface.SERIF);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, dp(10), 0, dp(10));
        root.addView(title);

        TextView subtitle = new TextView(this);
        subtitle.setText(hardBlock
            ? "Your active focus schedule or strict lock is protecting your attention."
            : ("Inhale slowly, exhale fully. Notice if opening " + appLabel + " is truly intentional."));
        subtitle.setTextColor(Color.parseColor("#C7C5BA"));
        subtitle.setTextSize(14f);
        subtitle.setGravity(Gravity.CENTER);
        subtitle.setPadding(dp(8), 0, dp(8), dp(28));
        root.addView(subtitle);

        Button returnBtn = new Button(this);
        returnBtn.setText("Return to Focus");
        returnBtn.setTextColor(Color.parseColor("#08120D"));
        returnBtn.setTextSize(15f);
        returnBtn.setAllCaps(false);
        returnBtn.setTypeface(Typeface.DEFAULT_BOLD);
        GradientDrawable retBg = new GradientDrawable();
        retBg.setCornerRadius(dp(14));
        retBg.setColor(Color.parseColor("#D6B46C"));
        returnBtn.setBackground(retBg);
        returnBtn.setOnClickListener(v -> {
            Intent home = new Intent(Intent.ACTION_MAIN);
            home.addCategory(Intent.CATEGORY_HOME);
            home.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(home);
            finish();
        });
        LinearLayout.LayoutParams btnParams = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(52)
        );
        btnParams.bottomMargin = dp(12);
        root.addView(returnBtn, btnParams);

        if (!hardBlock) {
            final Button continueBtn = new Button(this);
            continueBtn.setText("Continue unlocks in " + pauseSecs + "s");
            continueBtn.setEnabled(false);
            continueBtn.setAlpha(0.5f);
            continueBtn.setTextColor(Color.parseColor("#EAD094"));
            continueBtn.setTextSize(14f);
            continueBtn.setAllCaps(false);
            GradientDrawable contBg = new GradientDrawable();
            contBg.setCornerRadius(dp(14));
            contBg.setColor(Color.parseColor("#13291F"));
            contBg.setStroke(dp(1), Color.parseColor("#D6B46C"));
            continueBtn.setBackground(contBg);
            continueBtn.setOnClickListener(v -> {
                if (!targetPkg.isEmpty()) {
                    FocusGuardService.grantTimedPass(targetPkg, 5);
                }
                finish();
            });
            root.addView(continueBtn, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(48)
            ));

            timer = new CountDownTimer(pauseSecs * 1000L, 1000L) {
                @Override
                public void onTick(long millisUntilFinished) {
                    int left = (int) ((millisUntilFinished + 999L) / 1000L);
                    orb.setText(left + "s");
                    continueBtn.setText("Continue unlocks in " + left + "s");
                }

                @Override
                public void onFinish() {
                    orb.setText("✓");
                    continueBtn.setEnabled(true);
                    continueBtn.setAlpha(1f);
                    continueBtn.setText("Continue to " + appLabel + " (5 min pass)");
                }
            }.start();
        }

        setContentView(root);
    }

    @Override
    protected void onDestroy() {
        if (timer != null) timer.cancel();
        if (breathAnim != null) breathAnim.cancel();
        super.onDestroy();
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density);
    }
}
