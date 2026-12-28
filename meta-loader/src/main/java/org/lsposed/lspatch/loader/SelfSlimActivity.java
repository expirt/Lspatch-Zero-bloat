package org.lsposed.lspatch.loader;

import android.app.Activity;
import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

/**
 * Material-styled setup activity shown during first-launch embedded-data extraction
 * and verification, then automatically restarts the app into a fresh process.
 */
public class SelfSlimActivity extends Activity {

    public interface Callback {
        void onProgress(int percent, String status);
        void onStatus(String status);
        void onVerificationComplete();
        void onExtractionFailed(Runnable onRetry);
        void onFinished();
    }

    public interface Runner {
        void start(SelfSlimActivity activity, Callback callback);
    }

    public static volatile Runner sRunner;
    public static volatile String sTargetLauncherClass;

    private ProgressBar progressBar;
    private TextView percentText;
    private TextView statusText;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        float d = getResources().getDisplayMetrics().density;
        int pad = (int) (24 * d);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setBackgroundColor(Color.parseColor("#121318"));
        root.setPadding(pad, pad, pad, pad);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(pad, pad, pad, pad);
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(Color.parseColor("#1E2028"));
        cardBg.setCornerRadius(24 * d);
        card.setBackground(cardBg);
        card.setElevation(8 * d);
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        root.addView(card, cardLp);

        TextView title = new TextView(this);
        title.setText("Finishing setup…");
        title.setTextColor(Color.parseColor("#E6E1E5"));
        title.setTextSize(20f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        card.addView(title);

        statusText = new TextView(this);
        statusText.setText("Preparing app data…");
        statusText.setTextColor(Color.parseColor("#CAC4D0"));
        statusText.setTextSize(14f);
        statusText.setPadding(0, (int) (8 * d), 0, (int) (16 * d));
        card.addView(statusText);

        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setProgress(0);
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (int) (8 * d));
        card.addView(progressBar, pbLp);

        percentText = new TextView(this);
        percentText.setText("0%");
        percentText.setTextColor(Color.parseColor("#D0BCFF"));
        percentText.setTextSize(14f);
        percentText.setTypeface(Typeface.DEFAULT_BOLD);
        percentText.setGravity(Gravity.END);
        percentText.setPadding(0, (int) (8 * d), 0, 0);
        card.addView(percentText);

        setContentView(root);

        Runner runner = sRunner;
        if (runner == null) {
            launchRealApp();
            return;
        }
        runner.start(this, new Callback() {
            @Override
            public void onProgress(final int percent, final String status) {
                runOnUiThread(() -> {
                    int clamped = Math.max(0, Math.min(100, percent));
                    progressBar.setProgress(clamped);
                    percentText.setText(clamped + "%");
                    if (status != null) statusText.setText(status);
                });
            }

            @Override
            public void onStatus(final String status) {
                runOnUiThread(() -> statusText.setText(status));
            }

            @Override
            public void onVerificationComplete() {
                runOnUiThread(() -> {
                    progressBar.setProgress(100);
                    percentText.setText("100%");
                    statusText.setText("Data verified! Restarting…");
                    mainHandler.postDelayed(SelfSlimActivity.this::restartApp, 600L);
                });
            }

            @Override
            public void onExtractionFailed(final Runnable onRetry) {
                runOnUiThread(() -> {
                    statusText.setText("Setup interrupted — verification failed");
                    new android.app.AlertDialog.Builder(SelfSlimActivity.this)
                            .setTitle("Setup interrupted")
                            .setMessage("Extracting or verifying embedded app data was interrupted. It will retry automatically on next launch, or you can retry now.")
                            .setCancelable(false)
                            .setPositiveButton("Retry", (d1, w) -> {
                                progressBar.setProgress(0);
                                percentText.setText("0%");
                                statusText.setText("Retrying extraction…");
                                if (onRetry != null) onRetry.run();
                            })
                            .setNegativeButton("Close", (d1, w) -> finish())
                            .show();
                });
            }

            @Override
            public void onFinished() {
                runOnUiThread(SelfSlimActivity.this::launchRealApp);
            }
        });
    }

    @Override
    public void onBackPressed() {
        // Prevent interrupting active data extraction/verification with the Back button.
    }

    private Intent buildTargetIntent() {
        Intent intent = null;
        if (sTargetLauncherClass != null) {
            intent = new Intent();
            intent.setClassName(this, sTargetLauncherClass);
        } else {
            intent = getPackageManager().getLaunchIntentForPackage(getPackageName());
        }
        if (intent != null) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        }
        return intent;
    }

    public void restartApp() {
        Intent intent = buildTargetIntent();
        boolean scheduled = false;
        if (intent != null) {
            try {
                int flags = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                        ? PendingIntent.FLAG_ONE_SHOT | PendingIntent.FLAG_IMMUTABLE
                        : PendingIntent.FLAG_ONE_SHOT;
                PendingIntent pi = PendingIntent.getActivity(this, 0x51A8, intent, flags);
                AlarmManager am = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
                if (am != null) {
                    am.set(AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + 450L, pi);
                    scheduled = true;
                }
            } catch (Throwable ignored) {}
        }

        if (!scheduled && intent != null) {
            try {
                startActivity(intent);
            } catch (Throwable ignored) {}
        }

        finish();
        if (scheduled) {
            mainHandler.postDelayed(() -> {
                Process.killProcess(Process.myPid());
                System.exit(0);
            }, 120L);
        }
    }

    public void launchRealApp() {
        try {
            Intent intent = buildTargetIntent();
            if (intent != null) startActivity(intent);
        } catch (Throwable ignored) {}
        finish();
    }
}
