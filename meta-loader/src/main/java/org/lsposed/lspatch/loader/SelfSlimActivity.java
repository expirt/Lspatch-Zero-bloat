package org.lsposed.lspatch.loader;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

/**
 * Visible setup activity shown during first-launch embedded-data extraction,
 * APK slimming, re-signing, and PackageInstaller self-update.
 */
public class SelfSlimActivity extends Activity {

    public interface Callback {
        void onStatus(String status);
        void onFinished();
    }

    public interface Runner {
        void start(SelfSlimActivity activity, Callback callback);
    }

    public static volatile Runner sRunner;
    public static volatile String sTargetLauncherClass;

    private static final int REQ_UNKNOWN_SOURCES = 4991;
    private TextView statusText;
    private Runnable pendingInstallAction;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setGravity(Gravity.CENTER);
        int pad = (int) (24 * getResources().getDisplayMetrics().density);
        layout.setPadding(pad, pad, pad, pad);

        ProgressBar progress = new ProgressBar(this);
        layout.addView(progress);

        TextView title = new TextView(this);
        title.setText("Finishing setup…");
        title.setTextSize(18f);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, pad / 2, 0, pad / 4);
        layout.addView(title);

        statusText = new TextView(this);
        statusText.setText("Preparing app data…");
        statusText.setTextSize(14f);
        statusText.setGravity(Gravity.CENTER);
        layout.addView(statusText);

        setContentView(layout);

        Runner runner = sRunner;
        if (runner == null) {
            launchRealApp();
            return;
        }
        runner.start(this, new Callback() {
            @Override
            public void onStatus(final String status) {
                runOnUiThread(() -> statusText.setText(status));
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
