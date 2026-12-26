package org.lsposed.spoof.tester;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity {

    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private List<TestCategory> mCategories;
    private LinearLayout mContentLayout;
    private TextView mTvSummary;
    private ProgressBar mProgressBar;
    private Button mBtnRun;
    private boolean mIsRunning = false;

    private static final int PERMISSION_REQ_CODE = 1001;
    private static final String[] TEST_PERMISSIONS = {
            android.Manifest.permission.READ_PHONE_STATE,
            android.Manifest.permission.READ_CONTACTS,
            android.Manifest.permission.READ_CALENDAR,
            android.Manifest.permission.ACCESS_FINE_LOCATION,
            android.Manifest.permission.CAMERA
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        mCategories = SpoofProbe.buildCategories();
        buildUI();
        runProbesAsync();
    }

    private void buildUI() {
        ScrollView scrollView = new ScrollView(this);
        scrollView.setBackgroundColor(MaterialThemeHelper.C_BG);
        scrollView.setFillViewport(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = MaterialThemeHelper.dp(this, 16);
        root.setPadding(pad, pad * 2, pad, pad * 3);

        // Header Section
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setPadding(0, 0, 0, MaterialThemeHelper.dp(this, 16));

        TextView tvTitle = new TextView(this);
        tvTitle.setText("Spoof Tester");
        tvTitle.setTextSize(26);
        tvTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tvTitle.setTextColor(MaterialThemeHelper.C_TEXT_PRIMARY);
        header.addView(tvTitle);

        TextView tvSubtitle = new TextView(this);
        tvSubtitle.setText("LSPatch Identity, Anti-Detection & Privacy Verification Suite");
        tvSubtitle.setTextSize(13);
        tvSubtitle.setTextColor(MaterialThemeHelper.C_TEXT_SECONDARY);
        tvSubtitle.setPadding(0, MaterialThemeHelper.dp(this, 4), 0, MaterialThemeHelper.dp(this, 12));
        header.addView(tvSubtitle);

        // Progress bar
        mProgressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        mProgressBar.setIndeterminate(true);
        mProgressBar.setVisibility(View.GONE);
        header.addView(mProgressBar);

        // Action Bar (Buttons)
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER_VERTICAL);

        mBtnRun = new Button(this);
        mBtnRun.setText("Run All Probes");
        mBtnRun.setTextColor(MaterialThemeHelper.C_ON_PRIMARY);
        mBtnRun.setTextSize(13);
        mBtnRun.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        mBtnRun.setBackground(MaterialThemeHelper.createRippleButton(
                this, MaterialThemeHelper.C_PRIMARY, 0x33FFFFFF, 12));
        mBtnRun.setPadding(MaterialThemeHelper.dp(this, 16), 0, MaterialThemeHelper.dp(this, 16), 0);
        mBtnRun.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                runProbesAsync();
            }
        });

        LinearLayout.LayoutParams lpBtnRun = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, MaterialThemeHelper.dp(this, 44));
        lpBtnRun.setMargins(0, 0, MaterialThemeHelper.dp(this, 8), 0);
        actions.addView(mBtnRun, lpBtnRun);

        Button btnPerms = new Button(this);
        btnPerms.setText("Req Perms");
        btnPerms.setTextColor(MaterialThemeHelper.C_TEXT_PRIMARY);
        btnPerms.setTextSize(13);
        btnPerms.setBackground(MaterialThemeHelper.createRippleButton(
                this, MaterialThemeHelper.C_SURFACE_HIGH, 0x33FFFFFF, 12));
        btnPerms.setPadding(MaterialThemeHelper.dp(this, 14), 0, MaterialThemeHelper.dp(this, 14), 0);
        btnPerms.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                requestPermissions(TEST_PERMISSIONS, PERMISSION_REQ_CODE);
            }
        });

        LinearLayout.LayoutParams lpBtnPerms = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, MaterialThemeHelper.dp(this, 44));
        lpBtnPerms.setMargins(0, 0, MaterialThemeHelper.dp(this, 8), 0);
        actions.addView(btnPerms, lpBtnPerms);

        Button btnCopy = new Button(this);
        btnCopy.setText("Copy Report");
        btnCopy.setTextColor(MaterialThemeHelper.C_TEXT_PRIMARY);
        btnCopy.setTextSize(13);
        btnCopy.setBackground(MaterialThemeHelper.createRippleButton(
                this, MaterialThemeHelper.C_SURFACE_HIGH, 0x33FFFFFF, 12));
        btnCopy.setPadding(MaterialThemeHelper.dp(this, 14), 0, MaterialThemeHelper.dp(this, 14), 0);
        btnCopy.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                copyReportToClipboard();
            }
        });

        LinearLayout.LayoutParams lpBtnCopy = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, MaterialThemeHelper.dp(this, 44));
        actions.addView(btnCopy, lpBtnCopy);

        header.addView(actions);

        // Summary Card
        mTvSummary = new TextView(this);
        mTvSummary.setText("Probing environment...");
        mTvSummary.setTextSize(12);
        mTvSummary.setTextColor(MaterialThemeHelper.C_ACCENT);
        mTvSummary.setPadding(MaterialThemeHelper.dp(this, 12), MaterialThemeHelper.dp(this, 8),
                MaterialThemeHelper.dp(this, 12), MaterialThemeHelper.dp(this, 8));
        mTvSummary.setBackground(MaterialThemeHelper.createCardDrawable(
                this, MaterialThemeHelper.C_SURFACE, MaterialThemeHelper.C_OUTLINE, 10));

        LinearLayout.LayoutParams lpSummary = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lpSummary.setMargins(0, MaterialThemeHelper.dp(this, 12), 0, 0);
        header.addView(mTvSummary, lpSummary);

        root.addView(header);

        // Content Categories
        mContentLayout = new LinearLayout(this);
        mContentLayout.setOrientation(LinearLayout.VERTICAL);
        root.addView(mContentLayout);

        scrollView.addView(root);
        setContentView(scrollView);
    }

    private void runProbesAsync() {
        if (mIsRunning) return;
        mIsRunning = true;
        mProgressBar.setVisibility(View.VISIBLE);
        mBtnRun.setEnabled(false);
        mBtnRun.setText("Probing...");

        new Thread(new Runnable() {
            @Override
            public void run() {
                long start = System.currentTimeMillis();
                SpoofProbe.runAllProbes(MainActivity.this, mCategories);
                long elapsed = System.currentTimeMillis() - start;

                mHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        mIsRunning = false;
                        mProgressBar.setVisibility(View.GONE);
                        mBtnRun.setEnabled(true);
                        mBtnRun.setText("Run All Probes");
                        renderResults(elapsed);
                    }
                });
            }
        }).start();
    }

    private void renderResults(long elapsedMs) {
        mContentLayout.removeAllViews();

        int totalItems = 0;
        int detectedCount = 0;

        for (TestCategory cat : mCategories) {
            View card = createCategoryCard(cat);
            mContentLayout.addView(card);
            totalItems += cat.items.size();
            for (TestItem it : cat.items) {
                if (!"ERROR".equals(it.status) && !"PENDING".equals(it.status) && !"SKIPPED".equals(it.status)) {
                    detectedCount++;
                }
            }
        }

        mTvSummary.setText(String.format(
                "✓ Probe Completed in %d ms | Total Checks: %d | Active / Probed: %d",
                elapsedMs, totalItems, detectedCount));
    }

    private View createCategoryCard(TestCategory cat) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(MaterialThemeHelper.createCardDrawable(
                this, MaterialThemeHelper.C_SURFACE, MaterialThemeHelper.C_OUTLINE, 16));
        int pad = MaterialThemeHelper.dp(this, 16);
        card.setPadding(pad, pad, pad, pad);

        LinearLayout.LayoutParams lpCard = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lpCard.setMargins(0, 0, 0, MaterialThemeHelper.dp(this, 14));
        card.setLayoutParams(lpCard);

        // Header Title
        TextView tvTitle = new TextView(this);
        tvTitle.setText(cat.title);
        tvTitle.setTextSize(16);
        tvTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tvTitle.setTextColor(MaterialThemeHelper.C_PRIMARY);
        card.addView(tvTitle);

        TextView tvSubtitle = new TextView(this);
        tvSubtitle.setText(cat.subtitle);
        tvSubtitle.setTextSize(12);
        tvSubtitle.setTextColor(MaterialThemeHelper.C_TEXT_MUTED);
        tvSubtitle.setPadding(0, MaterialThemeHelper.dp(this, 2), 0, MaterialThemeHelper.dp(this, 12));
        card.addView(tvSubtitle);

        // Items
        for (int i = 0; i < cat.items.size(); i++) {
            TestItem item = cat.items.get(i);
            card.addView(createItemView(item));

            if (i < cat.items.size() - 1) {
                View divider = new View(this);
                divider.setBackgroundColor(MaterialThemeHelper.C_SURFACE_VARIANT);
                LinearLayout.LayoutParams lpDiv = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, MaterialThemeHelper.dp(this, 1));
                lpDiv.setMargins(0, MaterialThemeHelper.dp(this, 10), 0, MaterialThemeHelper.dp(this, 10));
                card.addView(divider);
            }
        }

        return card;
    }

    private View createItemView(TestItem item) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);

        // Top line: Title + Status Pill Badge
        LinearLayout headerRow = new LinearLayout(this);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView tvTitle = new TextView(this);
        tvTitle.setText(item.title);
        tvTitle.setTextSize(14);
        tvTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tvTitle.setTextColor(MaterialThemeHelper.C_TEXT_PRIMARY);

        LinearLayout.LayoutParams lpTitle = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f);
        headerRow.addView(tvTitle, lpTitle);

        TextView tvBadge = new TextView(this);
        tvBadge.setText(item.status);
        tvBadge.setTextSize(10);
        tvBadge.setTypeface(Typeface.DEFAULT_BOLD);
        tvBadge.setTextColor(item.statusColor);
        tvBadge.setPadding(
                MaterialThemeHelper.dp(this, 8),
                MaterialThemeHelper.dp(this, 2),
                MaterialThemeHelper.dp(this, 8),
                MaterialThemeHelper.dp(this, 2));
        tvBadge.setBackground(MaterialThemeHelper.createPillDrawable(
                this, MaterialThemeHelper.C_SURFACE_VARIANT, 6));
        headerRow.addView(tvBadge);

        row.addView(headerRow);

        // API Description
        TextView tvDesc = new TextView(this);
        tvDesc.setText(item.description);
        tvDesc.setTextSize(11);
        tvDesc.setTextColor(MaterialThemeHelper.C_TEXT_MUTED);
        tvDesc.setPadding(0, MaterialThemeHelper.dp(this, 2), 0, MaterialThemeHelper.dp(this, 4));
        row.addView(tvDesc);

        // Value Container (Click to Copy)
        TextView tvVal = new TextView(this);
        tvVal.setText(item.value);
        tvVal.setTextSize(12);
        tvVal.setTypeface(Typeface.MONOSPACE);
        tvVal.setTextColor(MaterialThemeHelper.C_TEXT_PRIMARY);
        tvVal.setPadding(
                MaterialThemeHelper.dp(this, 10),
                MaterialThemeHelper.dp(this, 8),
                MaterialThemeHelper.dp(this, 10),
                MaterialThemeHelper.dp(this, 8));
        tvVal.setBackground(MaterialThemeHelper.createCardDrawable(
                this, MaterialThemeHelper.C_SURFACE_VARIANT, MaterialThemeHelper.C_OUTLINE, 8));
        tvVal.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                copyText(item.title, item.value);
                Toast.makeText(MainActivity.this, "Copied " + item.title, Toast.LENGTH_SHORT).show();
            }
        });

        LinearLayout.LayoutParams lpVal = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lpVal.setMargins(0, MaterialThemeHelper.dp(this, 4), 0, 0);
        row.addView(tvVal, lpVal);

        return row;
    }

    private void copyText(String label, String text) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText(label, text));
        }
    }

    private void copyReportToClipboard() {
        try {
            JSONObject report = new JSONObject();
            report.put("device_model", android.os.Build.MODEL);
            report.put("device_brand", android.os.Build.BRAND);
            report.put("android_version", android.os.Build.VERSION.RELEASE);
            report.put("timestamp", System.currentTimeMillis());

            JSONArray cats = new JSONArray();
            for (TestCategory cat : mCategories) {
                JSONObject catObj = new JSONObject();
                catObj.put("id", cat.id);
                catObj.put("title", cat.title);
                JSONArray items = new JSONArray();
                for (TestItem item : cat.items) {
                    JSONObject itemObj = new JSONObject();
                    itemObj.put("key", item.key);
                    itemObj.put("title", item.title);
                    itemObj.put("value", item.value);
                    itemObj.put("status", item.status);
                    items.put(itemObj);
                }
                catObj.put("items", items);
                cats.put(catObj);
            }
            report.put("categories", cats);

            copyText("Spoof Tester Report", report.toString(2));
            Toast.makeText(this, "JSON Report copied to clipboard", Toast.LENGTH_LONG).show();
        } catch (Throwable t) {
            Toast.makeText(this, "Error exporting report: " + t.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == PERMISSION_REQ_CODE) {
            Toast.makeText(this, "Permissions updated! Re-probing...", Toast.LENGTH_SHORT).show();
            runProbesAsync();
        }
    }
}
