package org.lsposed.lspatch.loader;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

/**
 * Material-styled setup activity shown during first-launch embedded-data extraction
 * with a live horizontal progress bar and percentage, followed by the slim-APK install prompt.
 */
public class SelfSlimActivity extends Activity {

    public interface Callback {
        void onProgress(int percent, String status);
        void onStatus(String status);
        void onExtractionComplete(Runnable onOk);
        void onPromptRetryInstall(Runnable onInstall, Runnable onSkip);
        void onFinished();
    }

    public interface Runner {
        void start(SelfSlimActivity activity, Callback callback);
    }

    public static volatile Runner sRunner;
    public static volatile String sTargetLauncherClass;

    private static final int REQ_UNKNOWN_SOURCES = 4991;
    private ProgressBar progressBar;
    private TextView percentText;
    private TextView statusText;
    private Runnable pendingInstallAction;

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
            public void onExtractionComplete(final Runnable onOk) {
                runOnUiThread(() -> {
                    progressBar.setProgress(100);
                    percentText.setText("100%");
                    statusText.setText("Extraction succeeded");
                    new android.app.AlertDialog.Builder(SelfSlimActivity.this)
                            .setTitle("Setup")
                            .setMessage("Extraction succeeded")
                            .setCancelable(false)
                            .setPositiveButton("OK", (d1, w) -> {
                                if (onOk != null) onOk.run();
                            })
                            .show();
                });
            }

            @Override
            public void onPromptRetryInstall(final Runnable onInstall, final Runnable onSkip) {
                runOnUiThread(() -> {
                    new android.app.AlertDialog.Builder(SelfSlimActivity.this)
                            .setTitle("Slim APK")
                            .setMessage("Do you still want to install the slim APK or skip?")
                            .setCancelable(false)
                            .setPositiveButton("Install", (d1, w) -> {
                                if (onInstall != null) onInstall.run();
                            })
                            .setNegativeButton("Skip", (d1, w) -> {
                                if (onSkip != null) onSkip.run();
                            })
                            .show();
                });
            }

            @Override
            public void onFinished() {
                runOnUiThread(() -> launchRealApp());
            }
        });
    }

    public void requestInstallPermissionAndRun(Runnable action) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !getPackageManager().canRequestPackageInstalls()) {
            pendingInstallAction = action;
            Intent intent = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + getPackageName()));
            startActivityForResult(intent, REQ_UNKNOWN_SOURCES);
        } else {
            action.run();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_UNKNOWN_SOURCES) {
            Runnable action = pendingInstallAction;
            pendingInstallAction = null;
            if (action != null) {
                action.run();
            } else {
                launchRealApp();
            }
        }
    }

    public void launchRealApp() {
        try {
            if (sTargetLauncherClass != null) {
                Intent intent = new Intent();
                intent.setClassName(this, sTargetLauncherClass);
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                startActivity(intent);
            }
        } catch (Throwable ignored) {}
        finish();
    }
}
