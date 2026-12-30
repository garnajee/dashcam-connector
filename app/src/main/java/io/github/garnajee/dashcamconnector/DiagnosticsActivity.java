package io.github.garnajee.dashcamconnector;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PersistableBundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

public final class DiagnosticsActivity extends Activity {
    static final String EXTRA_LANGUAGE = "language";
    private static final String STATE_EXPORT_SNAPSHOT = "export_snapshot";
    private static final int CREATE_DIAGNOSTICS_DOCUMENT = 1;
    private static final int TEXT_COLOR = 0xff101c31;
    private static final int MUTED_COLOR = 0xff40536c;

    private Strings strings;
    private DiagnosticsLog log;
    private ListView events;
    private ArrayAdapter<String> rows;
    private TextView status;
    private Button copy;
    private Button share;
    private Button export;
    private Button clear;
    private String snapshot = "";
    private String exportSnapshot;
    private boolean exporting;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        strings = new Strings(this, getIntent().getStringExtra(EXTRA_LANGUAGE));
        log = DiagnosticsLog.initialize(this);
        if (state != null) exportSnapshot = state.getString(STATE_EXPORT_SNAPSHOT);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setOnApplyWindowInsetsListener(this::applyInsets);
        root.setPadding(dp(16), dp(12), dp(16), dp(8));

        TextView heading = label("diagnostics_title", 24, TEXT_COLOR);
        heading.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        heading.setAccessibilityHeading(true);
        root.addView(heading);
        setTitle(heading.getText());

        TextView summary = label("diagnostics_summary", 15, MUTED_COLOR);
        summary.setPadding(0, dp(4), 0, dp(12));
        root.addView(summary);
        root.addView(eventPanel(), new LinearLayout.LayoutParams(-1, 0, 1));

        copy = button("diagnostics_copy", this::copyText);
        share = button("diagnostics_share", this::shareText);
        export = button("diagnostics_export", this::chooseExportDocument);
        clear = button("diagnostics_clear", this::confirmClear);
        root.addView(actionRow(copy, share, export));
        root.addView(actionRow(clear, button("diagnostics_close", this::finish)));
        setContentView(root);
        root.requestApplyInsets();
    }

    @Override protected void onStart() {
        super.onStart();
        refresh();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString(STATE_EXPORT_SNAPSHOT, exportSnapshot);
    }

    @SuppressWarnings("deprecation")
    private WindowInsets applyInsets(View view, WindowInsets insets) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            var bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            view.setPadding(dp(16) + bars.left, dp(12) + bars.top,
                    dp(16) + bars.right, dp(8) + bars.bottom);
        } else {
            view.setPadding(dp(16) + insets.getSystemWindowInsetLeft(),
                    dp(12) + insets.getSystemWindowInsetTop(), dp(16) + insets.getSystemWindowInsetRight(),
                    dp(8) + insets.getSystemWindowInsetBottom());
        }
        return insets;
    }

    private FrameLayout eventPanel() {
        FrameLayout panel = new FrameLayout(this);
        GradientDrawable surface = new GradientDrawable();
        surface.setColor(Color.WHITE);
        surface.setCornerRadius(dp(12));
        surface.setStroke(dp(1), 0xffc7d7e9);
        panel.setBackground(surface);
        panel.setClipToOutline(true);
        panel.setPadding(dp(1), dp(1), dp(1), dp(1));

        events = new ListView(this);
        rows = new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1) {
            @Override public View getView(int position, View recycled, ViewGroup parent) {
                TextView row = (TextView) super.getView(position, recycled, parent);
                row.setTypeface(Typeface.MONOSPACE);
                row.setTextDirection(View.TEXT_DIRECTION_LTR);
                row.setTextColor(TEXT_COLOR);
                row.setTextSize(13);
                return row;
            }
        };
        events.setAdapter(rows);
        panel.addView(events, new FrameLayout.LayoutParams(-1, -1));

        status = label("diagnostics_loading", 15, MUTED_COLOR);
        status.setGravity(Gravity.CENTER);
        status.setPadding(dp(16), dp(16), dp(16), dp(16));
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        panel.addView(status, new FrameLayout.LayoutParams(-1, -1));
        events.setEmptyView(status);
        return panel;
    }

    private void refresh() {
        showLoading();
        log.read(text -> {
            if (isFinishing() || isDestroyed()) return;
            snapshot = text == null ? "" : text;
            boolean hasText = !snapshot.isEmpty();
            status.setText(strings.text(text == null ? "diagnostics_read_error" : "diagnostics_empty"));
            copy.setEnabled(hasText);
            share.setEnabled(hasText);
            updateExportButton();
            clear.setEnabled(hasText || text == null);
            rows.clear();
            if (hasText) {
                rows.addAll(snapshot.split("\n"));
                events.setSelection(rows.getCount() - 1);
            }
        });
    }

    private void showLoading() {
        snapshot = "";
        status.setText(strings.text("diagnostics_loading"));
        copy.setEnabled(false);
        share.setEnabled(false);
        updateExportButton();
        clear.setEnabled(false);
        rows.clear();
    }

    private void copyText() {
        if (snapshot.isEmpty()) return;
        ClipboardManager clipboard = getSystemService(ClipboardManager.class);
        if (clipboard == null) {
            toast("diagnostics_copy_error");
            return;
        }
        ClipData clip = ClipData.newPlainText(strings.text("diagnostics_title"), snapshot);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            PersistableBundle extras = new PersistableBundle();
            extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true);
            clip.getDescription().setExtras(extras);
        }
        try {
            clipboard.setPrimaryClip(clip);
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) toast("diagnostics_copied");
        } catch (SecurityException error) {
            toast("diagnostics_copy_error");
        }
    }

    private void shareText() {
        if (snapshot.isEmpty()) return;
        Intent send = new Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, snapshot);
        try {
            startActivity(Intent.createChooser(send, strings.text("diagnostics_share")));
        } catch (ActivityNotFoundException error) {
            toast("diagnostics_share_error");
        }
    }

    @SuppressWarnings("deprecation")
    private void chooseExportDocument() {
        if (snapshot.isEmpty() || exportSnapshot != null || exporting) return;
        exportSnapshot = snapshot;
        updateExportButton();
        Intent create = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_TITLE, "dashcam-diagnostics.txt")
                .putExtra(Intent.EXTRA_LOCAL_ONLY, true);
        try {
            startActivityForResult(create, CREATE_DIAGNOSTICS_DOCUMENT);
        } catch (ActivityNotFoundException | SecurityException error) {
            exportSnapshot = null;
            updateExportButton();
            toast("diagnostics_export_error");
        }
    }

    @SuppressWarnings("deprecation")
    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != CREATE_DIAGNOSTICS_DOCUMENT) return;
        String text = exportSnapshot;
        exportSnapshot = null;
        if (resultCode != RESULT_OK) {
            updateExportButton();
            return;
        }
        Uri document = data == null ? null : data.getData();
        if (document == null || !ContentResolver.SCHEME_CONTENT.equals(document.getScheme()) || text == null) {
            updateExportButton();
            toast("diagnostics_export_error");
            return;
        }
        exporting = true;
        updateExportButton();
        log.exportTo(document, text, success -> {
            exporting = false;
            if (isFinishing() || isDestroyed()) return;
            updateExportButton();
            toast(success ? "diagnostics_exported" : "diagnostics_export_error");
        });
    }

    private void updateExportButton() {
        export.setEnabled(!snapshot.isEmpty() && exportSnapshot == null && !exporting);
    }

    private void confirmClear() {
        new AlertDialog.Builder(this)
                .setTitle(strings.text("diagnostics_clear_prompt"))
                .setNegativeButton(strings.text("diagnostics_cancel"), null)
                .setPositiveButton(strings.text("diagnostics_clear"), (dialog, button) -> {
                    showLoading();
                    log.clear(success -> {
                        if (isFinishing() || isDestroyed()) return;
                        if (!success) toast("diagnostics_clear_error");
                        refresh();
                    });
                })
                .show();
    }

    private LinearLayout actionRow(Button... buttons) {
        LinearLayout row = new LinearLayout(this);
        for (Button button : buttons) row.addView(button, new LinearLayout.LayoutParams(0, -2, 1));
        return row;
    }

    private Button button(String key, Runnable action) {
        Button button = new Button(this);
        button.setText(strings.text(key));
        button.setAllCaps(false);
        button.setMinHeight(dp(48));
        button.setOnClickListener(view -> action.run());
        return button;
    }

    private TextView label(String key, int size, int color) {
        TextView view = new TextView(this);
        view.setText(strings.text(key));
        view.setTextSize(size);
        view.setTextColor(color);
        return view;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void toast(String key) {
        Toast.makeText(this, strings.text(key), Toast.LENGTH_SHORT).show();
    }
}
