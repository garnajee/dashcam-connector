package io.github.garnajee.dashcamconnector;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Network;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.webkit.MimeTypeMap;
import android.widget.ArrayAdapter;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

import io.github.garnajee.dashcamconnector.DashcamClient.CameraException;
import io.github.garnajee.dashcamconnector.DashcamClient.CameraSetting;
import io.github.garnajee.dashcamconnector.DashcamClient.Channel;
import io.github.garnajee.dashcamconnector.DashcamClient.Kind;
import io.github.garnajee.dashcamconnector.DashcamClient.Profile;
import io.github.garnajee.dashcamconnector.DashcamClient.Recording;
import io.github.garnajee.dashcamconnector.DashcamClient.WifiPasswordResult;
import io.github.garnajee.dashcamconnector.IncidentStore.Clip;
import io.github.garnajee.dashcamconnector.CameraWifi.Vd1Route;

public final class MainActivity extends Activity {
    private static final int NAVY = 0xff101c31;
    private static final int INK = 0xff15263e;
    private static final int MUTED = 0xff4a5d77;
    private static final int BLUE = 0xff175cd3;
    private static final int PANEL = 0xffeef3fa;
    private static final int ON_NAVY = 0xffdeebff;
    private static final int PERMISSION_WIFI = 40;
    private static final String[] LANGUAGES = {Strings.SYSTEM, Strings.FRENCH, Strings.ENGLISH};
    private static IncidentStore incidentStore;

    private static final long VD1_HEARTBEAT_MS = 10_000;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final ScheduledExecutorService heartbeatWorker = Executors.newSingleThreadScheduledExecutor();
    private final Object heartbeatLock = new Object();
    private final Runnable wifiListener = this::networkChanged;
    private List<Recording> recordings = Collections.emptyList();
    private List<Clip> incidents = Collections.emptyList();
    private final Set<Recording> selected = new LinkedHashSet<>();
    private boolean selecting;
    private boolean showingIncidents;
    private boolean vd1PlaybackCatalogue;
    private Vd1Route catalogueVd1Route;
    private SharedPreferences settings;
    private CameraWifi wifi;
    private Strings strings;
    private Profile profile;
    private Channel channel;
    private Kind kind;
    private Channel proChannel;
    private Kind proKind;
    private String host;
    private String language;
    private int timeout;
    private String priorWifiState;
    private Network priorNetwork;
    private String priorAddress;
    private List<Vd1Route> priorVd1Routes = List.of();
    private volatile VerifiedVd1 verifiedVd1;
    private ScheduledFuture<?> foregroundHeartbeat;
    private volatile SentHeartbeat lastHeartbeat;
    private Runnable permissionAction;
    private AtomicBoolean cancellation;
    private boolean busy;
    private boolean allowCancellation;
    private TextView profileLabel;
    private TextView wifiLabel;
    private TextView listStatus;
    private Button configure;
    private Button wifiMenu;
    private Button live;
    private Button capture;
    private Button refresh;
    private Button filters;
    private Button cancel;
    private Button cameraTab;
    private Button incidentsTab;
    private Button selectVideos;
    private Button saveIncidents;
    private LinearLayout cameraActions;
    private LinearLayout catalogHeader;
    private ProgressBar progress;
    private ListView list;
    private RecordingsAdapter adapter;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        DiagnosticsLog.initialize(this);
        settings = getSharedPreferences("dashcam", MODE_PRIVATE);
        if (incidentStore == null) incidentStore = new IncidentStore(getNoBackupFilesDir().toPath().resolve("incidents"));
        wifi = CameraWifi.get(this);
        readPreferences();
        strings = new Strings(this, language);
        buildScreen();
    }

    @Override protected void onStart() {
        super.onStart();
        wifi.setListener(wifiListener);
        networkChanged();
        foregroundHeartbeat = heartbeatWorker.scheduleAtFixedRate(this::maintainVd1Link, 0, 1, TimeUnit.SECONDS);
    }

    @Override protected void onResume() {
        super.onResume();
        networkChanged();
    }

    @Override protected void onStop() {
        if (foregroundHeartbeat != null) {
            foregroundHeartbeat.cancel(false);
            foregroundHeartbeat = null;
        }
        wifi.clearListener(wifiListener);
        super.onStop();
    }

    @Override protected void onDestroy() {
        if (cancellation != null) cancellation.set(true);
        io.shutdownNow();
        heartbeatWorker.shutdownNow();
        permissionAction = null;
        super.onDestroy();
    }

    private void readPreferences() {
        Profile previous = settings.getBoolean("mini", false) ? Profile.V2_MINI : Profile.V2_PRO;
        try {
            profile = Profile.valueOf(settings.getString("model", previous.name()));
        } catch (IllegalArgumentException exception) {
            profile = previous;
        }
        channel = settings.getBoolean("rear", false) ? Channel.REAR : Channel.FRONT;
        int savedKind = settings.getInt("kind", 0);
        kind = Kind.values()[Math.max(0, Math.min(savedKind, Kind.values().length - 1))];
        int savedProChannel = settings.getInt("pro_channel", -1);
        proChannel = savedProChannel < 0 || savedProChannel >= Channel.values().length ? null : Channel.values()[savedProChannel];
        int savedProKind = settings.getInt("pro_kind", -1);
        proKind = savedProKind < 0 || savedProKind >= Kind.values().length ? null : Kind.values()[savedProKind];
        host = settings.getString("host", "");
        language = settings.getString("language", Strings.SYSTEM);
        timeout = settings.getInt("timeout", 10);
    }

    private void buildScreen() {
        getWindow().getDecorView().setSystemUiVisibility(0);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(NAVY);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                var bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            } else {
                view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                        insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            }
            return insets;
        });
        LinearLayout page = column();
        page.setBackgroundColor(PANEL);
        root.addView(page, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout header = row();
        header.setBackgroundColor(NAVY);
        header.setPadding(dp(16), dp(12), dp(12), dp(14));
        ImageView mark = new ImageView(this);
        mark.setImageResource(R.drawable.ic_launcher);
        header.addView(mark, new LinearLayout.LayoutParams(dp(42), dp(42)));
        LinearLayout heading = column();
        heading.setPadding(dp(10), 0, dp(4), 0);
        TextView title = label("Dashcam Connector", 19, Color.WHITE, true);
        title.setAccessibilityHeading(true);
        heading.addView(title);
        profileLabel = label("", 13, ON_NAVY, false);
        heading.addView(profileLabel);
        header.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
        configure = button("settings", 0xff243652, Color.WHITE, this::showSettingsMenu);
        header.addView(configure);
        page.addView(header, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout wifiCard = row();
        wifiCard.setPadding(dp(12), dp(6), dp(6), dp(6));
        wifiCard.setBackground(rounded(Color.WHITE, 14));
        wifiLabel = label("", 14, INK, true);
        wifiLabel.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        wifiCard.addView(wifiLabel, new LinearLayout.LayoutParams(0, -2, 1));
        wifiMenu = button("wifi_menu", 0xffe6effe, BLUE, this::showWifiMenu);
        wifiCard.addView(wifiMenu);
        page.addView(wifiCard, spaced(12, 12, 12, 0));

        cameraActions = row();
        live = button("open_live", BLUE, Color.WHITE, this::openLive);
        cameraActions.addView(live, new LinearLayout.LayoutParams(0, -2, 1));
        capture = button("capture", 0xffdce9fc, BLUE, this::capturePhoto);
        LinearLayout.LayoutParams captureParams = new LinearLayout.LayoutParams(0, -2, 1);
        captureParams.leftMargin = dp(8);
        cameraActions.addView(capture, captureParams);
        refresh = button("refresh", 0xffdce9fc, BLUE, this::loadCatalog);
        LinearLayout.LayoutParams refreshParams = new LinearLayout.LayoutParams(0, -2, 1);
        refreshParams.leftMargin = dp(8);
        cameraActions.addView(refresh, refreshParams);
        page.addView(cameraActions, spaced(12, 8, 12, 0));

        LinearLayout tabs = row();
        cameraTab = button("catalog", 0xffdce9fc, BLUE, () -> switchCatalogue(false));
        incidentsTab = button("incidents", 0xffdce9fc, BLUE, () -> switchCatalogue(true));
        tabs.addView(cameraTab, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout.LayoutParams secondTab = new LinearLayout.LayoutParams(0, -2, 1);
        secondTab.leftMargin = dp(8);
        tabs.addView(incidentsTab, secondTab);
        page.addView(tabs, spaced(12, 8, 12, 0));

        catalogHeader = row();
        selectVideos = button("select_videos", 0xffdce9fc, BLUE, () -> {
            selecting = !selecting;
            selected.clear();
            adapter.notifyDataSetChanged();
            updateControls();
        });
        catalogHeader.addView(selectVideos, new LinearLayout.LayoutParams(0, -2, 1));
        saveIncidents = button("save_incidents", BLUE, Color.WHITE, this::saveSelectedIncidents);
        LinearLayout.LayoutParams catalogButton = new LinearLayout.LayoutParams(0, -2, 1);
        catalogButton.leftMargin = dp(8);
        catalogHeader.addView(saveIncidents, catalogButton);
        filters = button("filters", 0xffdce9fc, BLUE, this::showFilters);
        LinearLayout.LayoutParams filterButton = new LinearLayout.LayoutParams(0, -2, 1);
        filterButton.leftMargin = dp(8);
        catalogHeader.addView(filters, filterButton);
        page.addView(catalogHeader, spaced(14, 6, 12, 0));

        LinearLayout statusRow = row();
        listStatus = label(strings.text("catalog_hint"), 13, MUTED, false);
        listStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        statusRow.addView(listStatus, new LinearLayout.LayoutParams(0, -2, 1));
        cancel = button("cancel", 0xfffae7e6, 0xff8a201c, () -> {
            if (cancellation != null) cancellation.set(true);
            listStatus.setText(strings.text("cancelling"));
            cancel.setEnabled(false);
        });
        cancel.setVisibility(View.GONE);
        statusRow.addView(cancel);
        page.addView(statusRow, spaced(14, 0, 12, 4));
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setProgressTintList(ColorStateList.valueOf(BLUE));
        progress.setVisibility(View.GONE);
        page.addView(progress, spaced(12, 0, 12, 6));

        list = new ListView(this);
        list.setDivider(null);
        list.setClipToPadding(false);
        list.setPadding(dp(12), 0, dp(12), dp(8));
        adapter = new RecordingsAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, position, id) -> {
            if (busy) return;
            if (showingIncidents) showIncident(incidents.get(position));
            else if (selecting) toggleRecording(recordings.get(position));
            else showRecording(recordings.get(position));
        });
        list.setOnItemLongClickListener((parent, view, position, id) -> {
            if (busy || showingIncidents || !isVideo(recordings.get(position))) return false;
            selecting = true;
            toggleRecording(recordings.get(position));
            return true;
        });
        page.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);
        root.requestApplyInsets();
        updateControls();
    }

    private void networkChanged() {
        String state = wifi.stateKey();
        String networkName = wifi.ssid();
        Network network = wifi.network();
        String address = addressFor(network);
        boolean vd1 = profile == Profile.VD1_PRO_4K;
        List<Vd1Route> vd1Routes = vd1 ? wifi.vd1Routes(host) : List.of();
        VerifiedVd1 last = verifiedVd1;
        if (last != null && !vd1Routes.contains(last.route())) verifiedVd1 = null;
        boolean networkPresent = vd1 ? !vd1Routes.isEmpty() : network != null;
        if (state.equals("wifi_connected") && networkName != null) {
            wifiLabel.setText(strings.text("wifi_named", networkName));
            if (!state.equals(priorWifiState)) settings.edit().putString("last_ssid", networkName).apply();
        } else if (state.equals("wifi_idle") && networkPresent) {
            wifiLabel.setText(strings.text("wifi_system_ready"));
        } else {
            wifiLabel.setText(strings.text(state));
        }
        boolean sourceChanged = vd1 ? !vd1Routes.equals(priorVd1Routes)
                : !Objects.equals(priorNetwork, network) || !address.equals(priorAddress);
        boolean justConnected = state.equals("wifi_connected") && (sourceChanged || !state.equals(priorWifiState));
        if (sourceChanged || !state.equals(priorWifiState)) {
            DiagnosticsLog.record("wifi", "state=" + state + " networkPresent=" + networkPresent
                    + " profile=" + profile + " automaticAddress=" + host.isEmpty()
                    + " count=" + vd1Routes.size()
                    + " gatewayPresent=" + (wifi.gateway(network) != null));
        }
        priorNetwork = network;
        priorAddress = address;
        priorVd1Routes = vd1Routes;
        priorWifiState = state;
        if (sourceChanged) resetCatalog();
        updateControls();
        if (justConnected && !busy && !showingIncidents) loadCatalog();
    }

    private void updateControls() {
        profileLabel.setText(strings.text("profile_and_host", profileName(profile), shownHost()));
        configure.setEnabled(!busy);
        wifiMenu.setEnabled(!busy);
        live.setEnabled(!busy);
        capture.setEnabled(!busy);
        refresh.setEnabled(!busy && !selecting);
        cameraActions.setVisibility(showingIncidents ? View.GONE : View.VISIBLE);
        catalogHeader.setVisibility(showingIncidents ? View.GONE : View.VISIBLE);
        cameraTab.setSelected(!showingIncidents);
        incidentsTab.setSelected(showingIncidents);
        cameraTab.setEnabled(!busy && showingIncidents);
        incidentsTab.setEnabled(!busy && !showingIncidents);
        selectVideos.setEnabled(!busy && !recordings.isEmpty());
        selectVideos.setText(strings.text(selecting ? "exit_selection" : "select_videos"));
        saveIncidents.setVisibility(selecting ? View.VISIBLE : View.GONE);
        saveIncidents.setEnabled(!busy && !selected.isEmpty());
        saveIncidents.setText(strings.text("save_incidents", selected.size()));
        filters.setVisibility(selecting ? View.GONE : View.VISIBLE);
        filters.setEnabled(!busy);
        Channel selected = catalogueChannel();
        Kind category = profile == Profile.V2_MINI ? kind : proKind;
        filters.setText(strings.text("catalog_filter_summary", channelName(selected), kindName(category)));
        list.setEnabled(!busy);
        cancel.setVisibility(busy && allowCancellation ? View.VISIBLE : View.GONE);
        cancel.setEnabled(busy && allowCancellation && cancellation != null && !cancellation.get());
        progress.setVisibility(busy ? View.VISIBLE : View.GONE);
    }

    private void showWifiMenu() {
        List<String> options = new ArrayList<>();
        options.add("wifi_system");
        if (wifi.supportsInAppConnection()) options.add("wifi_manual");
        if (wifi.ssid() != null) options.add("wifi_disconnect");
        String[] choices = labels(options.toArray(new String[0]));
        new AlertDialog.Builder(this).setTitle(strings.text("wifi_menu")).setItems(choices, (dialog, position) -> {
            switch (options.get(position)) {
                case "wifi_system" -> openSystemWifi();
                case "wifi_manual" -> showConnection(settings.getString("last_ssid", ""));
                case "wifi_disconnect" -> wifi.disconnect();
                default -> { }
            }
        }).setNegativeButton(strings.text("cancel"), null).show();
    }

    private void openSystemWifi() {
        if (wifi.ssid() != null) wifi.disconnect();
        try {
            startActivity(new Intent(Settings.Panel.ACTION_WIFI));
        } catch (ActivityNotFoundException exception) {
            startActivity(new Intent(Settings.ACTION_WIFI_SETTINGS));
        }
    }

    private void requestWifiPermission(String[] missing, Runnable action) {
        if (missing.length == 0) {
            action.run();
            return;
        }
        new AlertDialog.Builder(this).setTitle(strings.text("wifi_permission_title"))
                .setMessage(strings.text("wifi_permission"))
                .setNegativeButton(strings.text("cancel"), null)
                .setPositiveButton(strings.text("continue"), (dialog, which) -> {
                    permissionAction = action;
                    requestPermissions(missing, PERMISSION_WIFI);
                }).show();
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(requestCode, permissions, grants);
        if (requestCode != PERMISSION_WIFI) return;
        Runnable action = permissionAction;
        permissionAction = null;
        boolean granted = grants.length > 0 && wifi.missingConnectionPermissions().length == 0;
        if (granted && action != null) action.run();
        else message("wifi_permission_denied");
    }

    private void showConnection(String picked) {
        LinearLayout form = form();
        EditText ssid = edit(form, "wifi_ssid", picked == null ? "" : picked, InputType.TYPE_CLASS_TEXT);
        EditText pass = edit(form, "wifi_password", "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        form.addView(label(strings.text("wifi_password_help"), 13, MUTED, false));
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(strings.text("wifi_connect"))
                .setView(scrolling(form)).setNegativeButton(strings.text("cancel"), null)
                .setPositiveButton(strings.text("wifi_connect"), null).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String name = ssid.getText().toString();
            if (name.trim().isEmpty()) {
                ssid.setError(strings.text("wifi_ssid_required"));
                return;
            }
            String password = pass.getText().toString();
            pass.setText("");
            dialog.dismiss();
            requestWifiPermission(wifi.missingConnectionPermissions(), () -> connect(name, password));
        });
    }

    private void connect(String name, String password) {
        try {
            wifi.connect(name, password);
            Profile guessed = Profile.suggestedForSsid(name, profile);
            if (guessed != profile && host.isEmpty()) {
                profile = guessed;
                settings.edit().putString("model", guessed.name()).apply();
                resetCatalog();
            }
            updateControls();
        } catch (IllegalArgumentException exception) {
            message("wifi_credentials");
        } catch (IllegalStateException | SecurityException exception) {
            message("wifi_unavailable");
        }
    }

    private void showSettingsMenu() {
        String[] keys = profile == Profile.VD1_PRO_4K
                ? new String[]{"app_settings", "camera_settings", "wifi_password_change", "sd_playback_mode", "diagnostics"}
                : profile.hasCameraSettings()
                ? new String[]{"app_settings", "camera_settings", "wifi_password_change", "diagnostics"}
                : new String[]{"app_settings", "wifi_password_change", "diagnostics"};
        String[] options = labels(keys);
        new AlertDialog.Builder(this).setTitle(strings.text("settings")).setItems(options, (dialog, selected) -> {
            switch (keys[selected]) {
                case "app_settings" -> showSettings();
                case "camera_settings" -> loadCameraSettings();
                case "wifi_password_change" -> showWifiPassword();
                case "sd_playback_mode" -> {
                    if (showingIncidents) switchCatalogue(false);
                    confirmSdPlayback(() -> loadCatalog(true));
                }
                case "diagnostics" -> startActivity(new Intent(this, DiagnosticsActivity.class)
                        .putExtra(DiagnosticsActivity.EXTRA_LANGUAGE, language));
                default -> { }
            }
        }).setNegativeButton(strings.text("cancel"), null).show();
    }

    private void loadCameraSettings() {
        work("camera_settings_loading", (client, network, cancelled) -> {
            Map<CameraSetting, Integer> current = client.cameraSettings();
            return () -> {
                if (current.isEmpty()) {
                    listStatus.setText(strings.text("unsupported_camera_setting"));
                    return;
                }
                listStatus.setText(strings.text("camera_settings_loaded"));
                List<CameraSetting> settings = new ArrayList<>(current.keySet());
                String[] choices = new String[settings.size()];
                for (int i = 0; i < choices.length; i++) {
                    CameraSetting setting = settings.get(i);
                    choices[i] = strings.text("camera_setting_value", strings.text(settingKey(setting)),
                            settingValues(setting)[current.get(setting)]);
                }
                new AlertDialog.Builder(this).setTitle(strings.text("camera_settings"))
                        .setItems(choices, (dialog, index) -> {
                            CameraSetting setting = settings.get(index);
                            editCameraSetting(setting, current.get(setting));
                        }).setNegativeButton(strings.text("cancel"), null).show();
            };
        });
    }

    private void editCameraSetting(CameraSetting setting, int current) {
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(strings.text(settingKey(setting)))
                .setSingleChoiceItems(settingValues(setting), current, null)
                .setNegativeButton(strings.text("cancel"), null)
                .setPositiveButton(strings.text("save"), (choice, button) -> {
                    int selected = ((AlertDialog) choice).getListView().getCheckedItemPosition();
                    if (selected < 0 || selected == current) return;
                    work("camera_setting_saving", false, (client, network, cancelled) -> {
                        client.setCameraSetting(setting, selected);
                        return () -> listStatus.setText(strings.text("camera_setting_saved"));
                    });
                }).create();
        dialog.show();
    }

    private String settingKey(CameraSetting setting) {
        return switch (setting) {
            case VIDEO_QUALITY -> "camera_quality";
            case LOOP_DURATION -> "camera_loop";
            case MICROPHONE -> "camera_microphone";
        };
    }

    private String[] settingValues(CameraSetting setting) {
        return switch (setting) {
            case VIDEO_QUALITY -> labels("quality_uhd", "quality_wqhd", "quality_fhd");
            case LOOP_DURATION -> labels("loop_one", "loop_three", "loop_five");
            case MICROPHONE -> labels("setting_off", "setting_on");
        };
    }

    private void showWifiPassword() {
        if (wifi.network() == null) {
            message("wifi_required");
            return;
        }
        LinearLayout form = form();
        form.addView(label(strings.text("wifi_password_rules"), 14, INK, false));
        int passwordType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD;
        EditText first = edit(form, "wifi_password_new", "", passwordType);
        EditText second = edit(form, "wifi_password_repeat", "", passwordType);
        for (EditText field : new EditText[]{first, second}) {
            field.setSaveEnabled(false);
            field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        }
        form.addView(label(strings.text("wifi_password_reconnect_hint"), 13, MUTED, false));
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(strings.text("wifi_password_change"))
                .setView(scrolling(form)).setNegativeButton(strings.text("cancel"), null)
                .setPositiveButton(strings.text("wifi_password_apply"), null).create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String password = first.getText().toString();
            if (!DashcamClient.validWifiPassword(password)) {
                first.setError(strings.text("wifi_password_rules"));
                return;
            }
            if (!password.contentEquals(second.getText())) {
                second.setError(strings.text("wifi_password_mismatch"));
                return;
            }
            first.setText("");
            second.setText("");
            dialog.dismiss();
            changeWifiPassword(password);
        });
    }

    private void changeWifiPassword(String password) {
        work("wifi_password_changing", false, (client, network, cancelled) -> {
            WifiPasswordResult result = client.changeWifiPassword(password);
            return () -> {
                String status = switch (result) {
                    case ACKNOWLEDGED -> "wifi_password_changed";
                    case RESTART_UNCONFIRMED -> "wifi_password_restart_unconfirmed";
                    case CHANGE_UNCONFIRMED -> "wifi_password_change_unconfirmed";
                };
                listStatus.setText(strings.text(status));
                new AlertDialog.Builder(this).setTitle(strings.text("wifi_password_change"))
                        .setMessage(strings.text(status)).setNegativeButton(strings.text("done"), null)
                        .setPositiveButton(strings.text("wifi_system"), (dialog, button) -> openSystemWifi()).show();
            };
        });
    }

    private void showSettings() {
        LinearLayout form = form();
        Profile[] models = Profile.values();
        String[] names = new String[models.length];
        for (int i = 0; i < names.length; i++) names[i] = profileName(models[i]);
        Spinner profiles = spinner(form, "profile", names, profile.ordinal());
        EditText authority = edit(form, "host", host, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        authority.setHint(strings.text("host_default"));
        EditText delay = edit(form, "timeout", Integer.toString(timeout), InputType.TYPE_CLASS_NUMBER);
        int languageIndex = Strings.FRENCH.equals(language) ? 1 : Strings.ENGLISH.equals(language) ? 2 : 0;
        Spinner languages = spinner(form, "language", new String[]{strings.text("language_system"), "Français (France)", "English (US)"}, languageIndex);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(strings.text("settings")).setView(scrolling(form))
                .setNegativeButton(strings.text("cancel"), null).setPositiveButton(strings.text("save"), null).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            Profile nextProfile = models[profiles.getSelectedItemPosition()];
            String nextHost = authority.getText().toString().trim();
            int nextDelay;
            try {
                nextDelay = Integer.parseInt(delay.getText().toString());
                if (nextDelay < 1 || nextDelay > 60) throw new NumberFormatException();
            } catch (NumberFormatException exception) {
                delay.setError(strings.text("timeout_range"));
                return;
            }
            try {
                new DashcamClient(nextProfile, nextHost, nextDelay * 1000, null);
            } catch (CameraException exception) {
                authority.setError(strings.text(exception.code()));
                return;
            }
            String nextLocale = LANGUAGES[languages.getSelectedItemPosition()];
            settings.edit().putString("model", nextProfile.name()).putString("host", nextHost)
                    .putInt("timeout", nextDelay).putString("language", nextLocale).apply();
            dialog.dismiss();
            if (!language.equals(nextLocale)) {
                recreate();
            } else {
                if (profile != nextProfile || !host.equals(nextHost)) resetCatalog();
                readPreferences();
                updateControls();
            }
        });
    }

    private void showFilters() {
        LinearLayout form = form();
        boolean mini = profile == Profile.V2_MINI;
        Channel selectedChannel = catalogueChannel();
        String[] channelNames = mini ? labels("front", "rear") : profile == Profile.VD1_PRO_4K
                ? labels("all_channels", "front", "rear") : labels("all_channels", "front", "rear", "cabin");
        Spinner channels = spinner(form, "channel", channelNames,
                mini ? channel.ordinal() : selectedChannel == null ? 0 : selectedChannel.ordinal() + 1);
        Spinner kinds = spinner(form, "kind", mini ? labels("normal", "event", "photo") : labels("all_recordings", "normal", "event", "photo"),
                mini ? kind.ordinal() : proKind == null ? 0 : proKind.ordinal() + 1);
        new AlertDialog.Builder(this).setTitle(strings.text("filters")).setView(form)
                .setNegativeButton(strings.text("cancel"), null).setPositiveButton(strings.text("apply"), (dialog, which) -> {
                    int selected = channels.getSelectedItemPosition();
                    int category = kinds.getSelectedItemPosition();
                    if (mini) {
                        channel = Channel.values()[selected];
                        kind = Kind.values()[category];
                        settings.edit().putBoolean("rear", channel == Channel.REAR).putInt("kind", kind.ordinal()).apply();
                    } else {
                        proChannel = selected == 0 ? null : Channel.values()[selected - 1];
                        proKind = category == 0 ? null : Kind.values()[category - 1];
                        settings.edit().putInt("pro_channel", selected - 1).putInt("pro_kind", category - 1).apply();
                    }
                    resetCatalog();
                    updateControls();
                    if (wifi.network() != null) loadCatalog();
                }).show();
    }

    private void resetCatalog() {
        recordings = Collections.emptyList();
        vd1PlaybackCatalogue = false;
        catalogueVd1Route = null;
        selecting = false;
        selected.clear();
        adapter.notifyDataSetChanged();
        if (!showingIncidents && !busy) listStatus.setText(strings.text("catalog_hint"));
    }

    private void loadCatalog() {
        loadCatalog(false);
    }

    private void loadCatalog(boolean playbackMode) {
        Channel selected = catalogueChannel();
        Kind category = profile == Profile.V2_MINI ? kind : proKind;
        boolean vd1 = profile == Profile.VD1_PRO_4K;
        String address = shownHost();
        work(playbackMode ? "sd_playback_mode" : "loading", (client, network, cancelled) -> {
            List<Recording> result = playbackMode ? client.listRecordingsInPlaybackMode(selected, category)
                    : client.listRecordings(selected, category);
            if (cancelled.get()) throw new InterruptedIOException();
            return () -> {
                Vd1Route route = vd1 ? wifi.vd1Routes(host).stream()
                        .filter(candidate -> candidate.matches(network, client.authority())).findFirst().orElse(null) : null;
                if (vd1 ? route == null : !Objects.equals(network, wifi.network()) || !address.equals(shownHost())) {
                    resetCatalog();
                    updateControls();
                    return;
                }
                recordings = result;
                vd1PlaybackCatalogue = playbackMode;
                catalogueVd1Route = route;
                adapter.notifyDataSetChanged();
                updateControls();
                list.setSelection(0);
                listStatus.setText(result.isEmpty() ? strings.text("catalog_empty") : strings.text("catalog_count", result.size()));
            };
        });
    }

    private void confirmSdPlayback(Runnable action) {
        new AlertDialog.Builder(this).setTitle(strings.text("sd_playback_mode"))
                .setMessage(strings.text("sd_playback_prompt")).setNegativeButton(strings.text("cancel"), null)
                .setPositiveButton(strings.text("continue_action"), (dialog, which) -> action.run()).show();
    }

    private void capturePhoto() {
        work("capture_pending", false, (client, network, cancelled) -> {
            client.capturePhoto();
            return () -> listStatus.setText(strings.text("capture_saved"));
        });
    }

    private void openLive() {
        Channel selected = channel;
        work("live_connecting", (client, network, cancelled) -> {
            URI address = client.streamUrl(selected);
            if (cancelled.get()) throw new InterruptedIOException();
            return () -> {
                listStatus.setText(strings.text("live_ready"));
                openPlayer(address.toASCIIString(), network, null, client.authority(), false);
            };
        });
    }

    private Channel catalogueChannel() {
        if (profile == Profile.V2_MINI) return channel;
        return profile == Profile.VD1_PRO_4K && proChannel == Channel.CABIN ? null : proChannel;
    }

    private String addressFor(Network network) {
        if (!host.isEmpty()) return host;
        if (profile == Profile.VD1_PRO_4K) {
            String gateway = wifi.gateway(network);
            if (gateway != null) return gateway;
        }
        return profile.defaultHost;
    }

    private String shownHost() {
        VerifiedVd1 last = verifiedVd1;
        if (profile == Profile.VD1_PRO_4K && last != null && wifi.vd1Routes(host).contains(last.route())) {
            return last.route().address();
        }
        return addressFor(wifi.network());
    }

    private void showRecording(Recording item) {
        AlertDialog.Builder menu = new AlertDialog.Builder(this).setTitle(item.name()).setMessage(item.path())
                .setNegativeButton(strings.text("cancel"), null)
                .setPositiveButton(strings.text("download"), (dialog, which) -> download(item));
        if (isVideo(item)) menu.setNeutralButton(strings.text("watch_recording"), (dialog, which) -> watchRecording(item));
        menu.show();
    }

    private void toggleRecording(Recording item) {
        if (!isVideo(item)) return;
        if (!selected.add(item)) selected.remove(item);
        adapter.notifyDataSetChanged();
        updateControls();
    }

    private void switchCatalogue(boolean toIncidents) {
        if (busy) return;
        showingIncidents = toIncidents;
        selecting = false;
        selected.clear();
        adapter.notifyDataSetChanged();
        list.setSelection(0);
        updateControls();
        if (toIncidents) {
            runWork("incidents_loading", false, "incidents_storage_error", cancelled -> loadIncidents());
        } else {
            listStatus.setText(recordings.isEmpty() ? strings.text("catalog_hint")
                    : strings.text("catalog_count", recordings.size()));
        }
    }

    private Runnable loadIncidents() throws IOException {
        List<Clip> result = incidentStore.list();
        return () -> {
            incidents = result;
            adapter.notifyDataSetChanged();
            listStatus.setText(result.isEmpty() ? strings.text("incidents_empty")
                    : strings.text("incidents_count", result.size()));
        };
    }

    private void showIncident(Clip clip) {
        new AlertDialog.Builder(this).setTitle(clip.name())
                .setMessage(strings.text("incident_on_phone"))
                .setNegativeButton(strings.text("cancel"), null)
                .setNeutralButton(strings.text("delete_incident"), (dialog, which) -> confirmDeleteIncident(clip))
                .setPositiveButton(strings.text("watch_recording"),
                        (dialog, which) -> openPlayer(Uri.fromFile(clip.path().toFile()).toString(), null, clip.name()))
                .show();
    }

    private void confirmDeleteIncident(Clip clip) {
        new AlertDialog.Builder(this).setTitle(clip.name())
                .setMessage(strings.text("incident_delete_confirm"))
                .setNegativeButton(strings.text("cancel"), null)
                .setPositiveButton(strings.text("delete_incident"), (dialog, which) ->
                        runWork("incidents_loading", false, "incidents_storage_error", cancelled -> {
                            incidentStore.delete(clip);
                            return loadIncidents();
                        }))
                .show();
    }

    private void saveSelectedIncidents() {
        List<Recording> batch = List.copyOf(selected);
        if (batch.isEmpty()) return;
        workWithSdPlayback("download_start", (client, network, cancelled) -> {
            List<Recording> saved = new ArrayList<>();
            int failed = 0;
            for (int i = 0; i < batch.size() && !cancelled.get(); i++) {
                Recording item = batch.get(i);
                int current = i + 1;
                var report = transferProgress(cancelled,
                        received -> strings.text("incident_progress", current, batch.size(), received));
                try {
                    incidentStore.save(item.name(), item.sizeBytes(),
                            output -> client.download(item, output, report, cancelled::get), cancelled::get);
                    saved.add(item);
                } catch (IOException exception) {
                    if (!cancelled.get()) failed++;
                }
            }
            int failures = failed;
            return () -> {
                selected.removeAll(saved);
                if (selected.isEmpty()) selecting = false;
                adapter.notifyDataSetChanged();
                updateControls();
                String result = strings.text("incidents_result", saved.size(), failures);
                if (cancelled.get()) result += " " + strings.text("cancelled");
                listStatus.setText(result);
            };
        });
    }

    private static boolean isVideo(Recording item) {
        String name = item.path().toLowerCase(Locale.ROOT);
        int dot = name.lastIndexOf('.');
        if (dot < 0) return false;
        String type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substring(dot + 1));
        return (type != null && type.startsWith("video/")) || name.endsWith(".ts") || name.endsWith(".m4v");
    }

    private void watchRecording(Recording item) {
        boolean playbackMode = vd1PlaybackCatalogue;
        Vd1Route route = catalogueVd1Route;
        Runnable start = () -> openRecording(item, playbackMode, route);
        if (playbackMode) confirmSdPlayback(start);
        else start.run();
    }

    private void openRecording(Recording item, boolean playbackMode, Vd1Route route) {
        work("recording_connecting", true, route, (client, network, cancelled) -> {
            URI address = client.recordingUri(item);
            if (cancelled.get()) throw new InterruptedIOException();
            return () -> {
                listStatus.setText(strings.text("catalog_count", recordings.size()));
                openPlayer(address.toASCIIString(), network, item.name(), client.authority(), playbackMode);
            };
        });
    }

    private void openPlayer(String address, Network network, String title) {
        openPlayer(address, network, title, addressFor(network), false);
    }

    private void openPlayer(String address, Network network, String title, String controlHost, boolean sdPlayback) {
        Intent player = new Intent(this, LiveActivity.class)
                .putExtra(LiveActivity.EXTRA_URL, address)
                .putExtra(LiveActivity.EXTRA_LANGUAGE, language)
                .putExtra(LiveActivity.EXTRA_NETWORK, network)
                .putExtra(LiveActivity.EXTRA_TIMEOUT, timeout * 1000);
        if (network != null && profile == Profile.VD1_PRO_4K) {
            player.putExtra(LiveActivity.EXTRA_VD1_CONTROL_HOST, controlHost)
                    .putExtra(LiveActivity.EXTRA_SD_PLAYBACK, sdPlayback);
            SentHeartbeat last = lastHeartbeat;
            if (last != null && last.route().matches(network, controlHost)) {
                player.putExtra(LiveActivity.EXTRA_VD1_HEARTBEAT_SENT_AT, last.sentAt());
            }
        }
        if (title != null) player.putExtra(LiveActivity.EXTRA_RECORDING, true).putExtra(LiveActivity.EXTRA_TITLE, title);
        startActivity(player);
    }

    private void download(Recording item) {
        workWithSdPlayback("download_start", (client, network, cancelled) -> {
            String filename = item.path().substring(item.path().lastIndexOf('/') + 1);
            filename = Uri.decode(filename).replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_");
            if (filename.isEmpty() || filename.equals(".") || filename.equals("..")) filename = "recording";
            int dot = filename.lastIndexOf('.');
            String extension = dot > -1 ? filename.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
            String mediaType = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension);
            String mime = mediaType == null ? "application/octet-stream" : mediaType;
            ContentResolver resolver = getApplicationContext().getContentResolver();
            ContentValues values = new ContentValues();
            values.put(MediaStore.Downloads.DISPLAY_NAME, filename);
            values.put(MediaStore.Downloads.MIME_TYPE, mime);
            values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Dashcam Connector");
            values.put(MediaStore.Downloads.IS_PENDING, 1);
            Uri destination = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (destination == null) throw new IOException("No download destination");
            boolean complete = false;
            try {
                try (OutputStream output = resolver.openOutputStream(destination, "w")) {
                    if (output == null) throw new IOException("Destination cannot be opened");
                    client.download(item, output, transferProgress(cancelled,
                            received -> strings.text("download_progress", received)), cancelled::get);
                }
                if (cancelled.get()) throw new InterruptedIOException();
                ContentValues publish = new ContentValues();
                publish.put(MediaStore.Downloads.IS_PENDING, 0);
                if (resolver.update(destination, publish, null, null) != 1) throw new IOException("Destination cannot be published");
                complete = true;
            } finally {
                if (!complete) resolver.delete(destination, null, null);
            }
            return () -> {
                listStatus.setText(strings.text("download_saved"));
                new AlertDialog.Builder(this).setTitle(strings.text("download_saved"))
                        .setMessage(strings.text("download_folder"))
                        .setNegativeButton(strings.text("done"), null)
                        .setPositiveButton(strings.text("open"), (dialog, which) -> openDownload(destination, mime)).show();
            };
        });
    }

    private DashcamClient.ProgressListener transferProgress(AtomicBoolean token, Function<String, String> format) {
        return new DashcamClient.ProgressListener() {
            private long lastUpdate;

            @Override public void onProgress(long received, long total) {
                long now = SystemClock.elapsedRealtime();
                if (now - lastUpdate < 150 && received != total) return;
                lastUpdate = now;
                runOnUiThread(() -> {
                    if (isDestroyed() || cancellation != token || token.get()) return;
                    progress.setIndeterminate(total <= 0);
                    if (total > 0) progress.setProgress((int) Math.min(100, received * 100.0 / total));
                    listStatus.setText(format.apply(readableSize(received)));
                });
            }
        };
    }

    private void openDownload(Uri destination, String mime) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(destination, mime)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
        } catch (ActivityNotFoundException exception) {
            message("no_viewer");
        }
    }

    private interface Work {
        Runnable perform(DashcamClient client, Network network, AtomicBoolean cancelled) throws IOException;
    }

    private interface BackgroundWork {
        Runnable perform(AtomicBoolean cancelled) throws IOException;
    }

    private void work(String status, Work action) {
        work(status, true, action);
    }

    private void workWithSdPlayback(String status, Work action) {
        Vd1Route required = catalogueVd1Route;
        if (vd1PlaybackCatalogue) {
            confirmSdPlayback(() -> work(status, true, required, (client, network, cancelled) ->
                    client.withVd1PlaybackMode(() -> action.perform(client, network, cancelled))));
        } else {
            work(status, true, required, action);
        }
    }

    private void work(String status, boolean cancellable, Work action) {
        work(status, cancellable, null, action);
    }

    private record VerifiedVd1(Vd1Route route, long checkedAt) { }
    private record SentHeartbeat(Vd1Route route, long sentAt) { }

    private void work(String status, boolean cancellable, Vd1Route required, Work action) {
        if (busy) return;
        Network network = wifi.network();
        Profile selectedProfile = profile;
        List<Vd1Route> routes = selectedProfile == Profile.VD1_PRO_4K ? wifi.vd1Routes(host) : List.of();
        if (selectedProfile == Profile.VD1_PRO_4K && required != null) {
            if (!routes.contains(required)) {
                resetCatalog();
                updateControls();
                message("vd1_camera_missing");
                return;
            }
            routes = List.of(required);
        }
        if (selectedProfile == Profile.VD1_PRO_4K ? routes.isEmpty() : network == null) {
            DiagnosticsLog.record("operation", "name=" + status + " result=no_wifi");
            message("wifi_required");
            return;
        }
        AtomicBoolean token = new AtomicBoolean();
        String selectedAddress = addressFor(network);
        int timeoutMs = timeout * 1000;
        List<Vd1Route> candidates = routes;
        runWork(status, cancellable, "network_error", token, cancelled -> {
            if (selectedProfile != Profile.VD1_PRO_4K) {
                return action.perform(cameraClient(selectedProfile, selectedAddress, network, timeoutMs, cancelled),
                        network, cancelled);
            }
            Vd1Route route = verifyVd1Route(candidates, timeoutMs, cancelled);
            DashcamClient client = cameraClient(selectedProfile, route.address(), route.network(), timeoutMs, cancelled);
            try {
                sendVd1HeartbeatIfDue(route, client);
                return action.perform(client, route.network(), cancelled);
            } catch (IOException exception) {
                if (!(exception instanceof CameraException problem) || "http_error".equals(problem.code())) {
                    verifiedVd1 = null;
                }
                throw exception;
            }
        });
    }

    private void maintainVd1Link() {
        VerifiedVd1 last = verifiedVd1;
        if (last == null) return;
        Vd1Route route = last.route();
        if (!isVd1HeartbeatDue(route, SystemClock.elapsedRealtime())) return;
        try {
            sendVd1HeartbeatIfDue(route,
                    cameraClient(Profile.VD1_PRO_4K, route.address(), route.network(), 4000, new AtomicBoolean()));
        } catch (IOException | SecurityException exception) {
            DiagnosticsLog.record("camera_mode", "command=3016 result=" + DashcamClient.failureCode(exception));
        }
    }

    private void sendVd1HeartbeatIfDue(Vd1Route route, DashcamClient client) throws InterruptedIOException {
        synchronized (heartbeatLock) {
            long now = SystemClock.elapsedRealtime();
            if (!isVd1HeartbeatDue(route, now)) return;
            lastHeartbeat = new SentHeartbeat(route, now);
            client.sendVd1Heartbeat();
        }
    }

    private boolean isVd1HeartbeatDue(Vd1Route route, long now) {
        SentHeartbeat last = lastHeartbeat;
        return last == null || !route.equals(last.route()) || now - last.sentAt() >= VD1_HEARTBEAT_MS;
    }

    private static DashcamClient cameraClient(Profile model, String address, Network network, int timeoutMs,
                                               AtomicBoolean cancelled) throws CameraException {
        return new DashcamClient(model, address, timeoutMs,
                url -> (HttpURLConnection) network.openConnection(url, Proxy.NO_PROXY), cancelled::get,
                DiagnosticsLog::record);
    }

    private Vd1Route verifyVd1Route(List<Vd1Route> routes, int timeoutMs, AtomicBoolean cancelled) throws IOException {
        VerifiedVd1 last = verifiedVd1;
        if (last != null && routes.contains(last.route())) {
            if (SystemClock.elapsedRealtime() - last.checkedAt() < 15_000) return last.route();
            routes = new ArrayList<>(routes);
            routes.remove(last.route());
            routes.add(0, last.route());
        }
        verifiedVd1 = null;
        int attempt = 0;
        for (Vd1Route route : routes) {
            if (cancelled.get() || Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            attempt++;
            DiagnosticsLog.record("camera_route", "attempt=" + attempt + " hostSource=" + route.source() + " phase=start");
            try {
                cameraClient(Profile.VD1_PRO_4K, route.address(), route.network(), timeoutMs, cancelled).verifyVd1Identity();
                verifiedVd1 = new VerifiedVd1(route, SystemClock.elapsedRealtime());
                DiagnosticsLog.record("camera_route", "attempt=" + attempt + " hostSource=" + route.source() + " result=verified");
                return route;
            } catch (IOException exception) {
                if (cancelled.get() || Thread.currentThread().isInterrupted()) throw exception;
                DiagnosticsLog.record("camera_route", "attempt=" + attempt + " hostSource=" + route.source() + " result="
                        + DashcamClient.failureCode(exception));
            }
        }
        throw new CameraException("vd1_camera_missing");
    }

    private void runWork(String status, boolean cancellable, String ioError, BackgroundWork action) {
        runWork(status, cancellable, ioError, new AtomicBoolean(), action);
    }

    private void runWork(String status, boolean cancellable, String ioError, AtomicBoolean token, BackgroundWork action) {
        if (busy) return;
        cancellation = token;
        busy = true;
        allowCancellation = cancellable;
        progress.setIndeterminate(true);
        listStatus.setText(strings.text(status));
        updateControls();
        io.execute(() -> {
            long start = SystemClock.elapsedRealtime();
            String result = "success";
            DiagnosticsLog.record("operation", "name=" + status + " phase=start");
            Runnable completion;
            try {
                completion = action.perform(token);
            } catch (CameraException exception) {
                result = exception.code();
                boolean restoreFailed = exception.code().equals("camera_mode_restore_failed");
                completion = () -> {
                    listStatus.setText(token.get() && !restoreFailed ? strings.text("cancelled") : cameraError(exception));
                    if (!token.get() && profile == Profile.VD1_PRO_4K
                            && "loading".equals(status) && canOfferVd1Playback(exception)) {
                        confirmSdPlayback(() -> loadCatalog(true));
                    }
                };
            } catch (IOException | SecurityException exception) {
                result = exception.getClass().getSimpleName();
                completion = () -> listStatus.setText(strings.text(token.get() ? "cancelled" : ioError));
            }
            DiagnosticsLog.record("operation", "name=" + status + " result=" + (token.get() ? "cancelled" : result)
                    + " elapsedMs=" + (SystemClock.elapsedRealtime() - start));
            Runnable outcome = completion;
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                busy = false;
                cancellation = null;
                updateControls();
                outcome.run();
            });
        });
    }

    private static boolean canOfferVd1Playback(CameraException exception) {
        if (!"3015".equals(exception.command())) return false;
        return ("camera_status".equals(exception.code()) && !Integer.valueOf(-22).equals(exception.status()))
                || ("http_error".equals(exception.code()) && Integer.valueOf(404).equals(exception.status()));
    }

    private String cameraError(CameraException exception) {
        if (exception.status() != null && exception.command() != null) {
            if ("2017".equals(exception.command()) && exception.status() == -5) {
                return strings.text("photo_file_error");
            }
            String key = exception.code().equals("http_error") ? "http_status_detail" : "camera_status_detail";
            return strings.text(key, exception.command(), exception.status());
        }
        return strings.text(exception.code());
    }

    private final class RecordingsAdapter extends BaseAdapter {
        @Override public int getCount() { return showingIncidents ? incidents.size() : recordings.size(); }
        @Override public Object getItem(int position) {
            return showingIncidents ? incidents.get(position) : recordings.get(position);
        }
        @Override public long getItemId(int position) { return position; }
        @Override public View getView(int position, View recycled, ViewGroup parent) {
            FrameLayout outer;
            TextView title;
            TextView details;
            CheckBox checked;
            if (recycled instanceof FrameLayout frame) {
                outer = frame;
                RowViews views = (RowViews) frame.getTag();
                title = views.title();
                details = views.details();
                checked = views.checked();
            } else {
                outer = new FrameLayout(MainActivity.this);
                outer.setPadding(0, 0, 0, dp(6));
                LinearLayout card = row();
                card.setPadding(dp(12), dp(10), dp(12), dp(10));
                card.setBackground(rounded(Color.WHITE, 12));
                checked = new CheckBox(MainActivity.this);
                checked.setClickable(false);
                checked.setFocusable(false);
                checked.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                card.addView(checked);
                LinearLayout text = column();
                title = label("", 15, INK, true);
                details = label("", 12, MUTED, false);
                text.addView(title);
                text.addView(details);
                card.addView(text, new LinearLayout.LayoutParams(0, -2, 1));
                outer.addView(card);
                outer.setTag(new RowViews(title, details, checked));
            }
            if (showingIncidents) {
                Clip clip = incidents.get(position);
                checked.setVisibility(View.GONE);
                outer.setSelected(false);
                title.setText(clip.name());
                details.setText(readableSize(clip.size()));
            } else {
                Recording item = recordings.get(position);
                checked.setVisibility(selecting && isVideo(item) ? View.VISIBLE : View.GONE);
                checked.setChecked(selected.contains(item));
                outer.setSelected(checked.isChecked());
                title.setText(item.name());
                String description = item.time().isEmpty() ? item.path() : item.time();
                if (item.sizeBytes() >= 0) description += " · " + readableSize(item.sizeBytes());
                details.setText(description);
            }
            return outer;
        }
    }

    private record RowViews(TextView title, TextView details, CheckBox checked) {}

    private String readableSize(long size) {
        if (size >= 1024 * 1024) return strings.text("size_mib", size / (1024.0 * 1024));
        if (size >= 1024) return strings.text("size_kib", size / 1024.0);
        return strings.text("size_bytes", size);
    }

    private String kindName(Kind value) {
        return strings.text(value == null ? "all_recordings" : value.name().toLowerCase(Locale.ROOT));
    }

    private String channelName(Channel value) {
        return strings.text(value == null ? "all_channels" : value.name().toLowerCase(Locale.ROOT));
    }
    private String profileName(Profile value) {
        return switch (value) {
            case V2_PRO -> "Baseus V2 Pro";
            case V2_MINI -> "Baseus V2 Mini";
            case VD1_PRO_4K -> "Baseus VD1 Pro 4K";
        };
    }
    private void message(String key) { Toast.makeText(this, strings.text(key), Toast.LENGTH_LONG).show(); }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private String[] labels(String... keys) {
        List<String> values = new ArrayList<>(keys.length);
        for (String key : keys) values.add(strings.text(key));
        return values.toArray(new String[0]);
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout row() {
        LinearLayout layout = new LinearLayout(this);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        return layout;
    }

    private LinearLayout form() {
        LinearLayout form = column();
        form.setPadding(dp(22), dp(12), dp(22), dp(4));
        return form;
    }

    private ScrollView scrolling(LinearLayout content) {
        ScrollView scroll = new ScrollView(this);
        scroll.addView(content);
        return scroll;
    }

    private TextView label(String content, int size, int color, boolean bold) {
        TextView text = new TextView(this);
        text.setText(content);
        text.setTextSize(size);
        text.setTextColor(color);
        if (bold) text.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return text;
    }

    private GradientDrawable rounded(int fill, int radius) {
        GradientDrawable background = new GradientDrawable();
        background.setColor(fill);
        background.setCornerRadius(dp(radius));
        return background;
    }

    private Button button(String key, int fill, int foreground, Runnable press) {
        Button button = new Button(this);
        button.setAllCaps(false);
        button.setText(strings.text(key));
        button.setTextSize(13);
        button.setTextColor(foreground);
        button.setMinHeight(dp(48));
        button.setMinimumHeight(dp(48));
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setPadding(dp(10), 0, dp(10), 0);
        button.setBackground(new android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(0x301b315c),
                rounded(fill, 10), null));
        button.setOnClickListener(view -> press.run());
        return button;
    }

    private LinearLayout.LayoutParams spaced(int left, int top, int right, int bottom) {
        LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(-1, -2);
        layout.setMargins(dp(left), dp(top), dp(right), dp(bottom));
        return layout;
    }

    private EditText edit(LinearLayout parent, String key, String value, int type) {
        TextView label = label(strings.text(key), 14, INK, true);
        parent.addView(label);
        EditText edit = new EditText(this);
        edit.setId(View.generateViewId());
        label.setLabelFor(edit.getId());
        edit.setInputType(type);
        edit.setSingleLine(true);
        edit.setText(value);
        parent.addView(edit, spaced(0, 0, 0, 6));
        return edit;
    }

    private Spinner spinner(LinearLayout parent, String key, String[] choices, int position) {
        TextView label = label(strings.text(key), 14, INK, true);
        parent.addView(label);
        Spinner spinner = new Spinner(this);
        spinner.setId(View.generateViewId());
        label.setLabelFor(spinner.getId());
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, choices);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        spinner.setSelection(position);
        parent.addView(spinner, spaced(0, 0, 0, 10));
        return spinner;
    }
}
