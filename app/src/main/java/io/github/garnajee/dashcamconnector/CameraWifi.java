package io.github.garnajee.dashcamconnector;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.wifi.ScanResult;
import android.net.wifi.WifiManager;
import android.net.wifi.WifiNetworkSpecifier;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/** Owns the system network request while any screen is using the camera. */
final class CameraWifi {
    private static CameraWifi instance;
    private static final long SCAN_TIMEOUT_MS = 8500;
    private static final int CONNECT_TIMEOUT_MS = 60000;

    private final Application app;
    private final WifiManager wifi;
    private final ConnectivityManager connectivity;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, Boolean> wpa3Only = new HashMap<>();
    private final List<Runnable> listeners = new ArrayList<>();
    private ConnectivityManager.NetworkCallback request;
    private Network cameraNetwork;
    private String ssid;
    private String state = "wifi_idle";

    static synchronized CameraWifi get(Context context) {
        if (instance == null) {
            instance = new CameraWifi((Application) context.getApplicationContext());
        }
        return instance;
    }

    private CameraWifi(Application app) {
        this.app = app;
        wifi = app.getSystemService(WifiManager.class);
        connectivity = app.getSystemService(ConnectivityManager.class);
    }

    String[] missingScanPermissions() {
        return locationPermissions();
    }

    String[] missingConnectionPermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            String permission = Manifest.permission.NEARBY_WIFI_DEVICES;
            return granted(permission) ? new String[0] : new String[]{permission};
        }
        return locationPermissions();
    }

    private String[] locationPermissions() {
        if (granted(Manifest.permission.ACCESS_FINE_LOCATION)) {
            return new String[0];
        }
        return new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION};
    }

    private boolean granted(String permission) {
        return app.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    @SuppressLint("MissingPermission")
    @SuppressWarnings("deprecation")
    void scan(Consumer<List<String>> onResults, Runnable onFailure) {
        if (wifi == null || !wifi.isWifiEnabled() || missingScanPermissions().length != 0) {
            onFailure.run();
            return;
        }
        final class Scan extends BroadcastReceiver implements Runnable {
            boolean registered;
            boolean finished;

            @Override
            public void onReceive(Context context, Intent intent) {
                run();
            }

            @Override
            public void run() {
                if (finished) return;
                finished = true;
                main.removeCallbacks(this);
                if (registered) app.unregisterReceiver(this);
                try {
                    Map<String, Boolean> networks = new HashMap<>();
                    for (ScanResult result : wifi.getScanResults()) {
                        if (result.SSID == null || result.SSID.isEmpty()) continue;
                        String security = result.capabilities;
                        boolean saeOnly = security != null && security.contains("SAE") && !security.contains("PSK");
                        networks.merge(result.SSID, saeOnly, (a, b) -> a && b);
                    }
                    wpa3Only.clear();
                    wpa3Only.putAll(networks);
                    List<String> names = new ArrayList<>(networks.keySet());
                    names.sort(Comparator.comparing((String name) -> !looksLikeCamera(name))
                            .thenComparing(String.CASE_INSENSITIVE_ORDER));
                    onResults.accept(names);
                } catch (SecurityException exception) {
                    onFailure.run();
                }
            }
        }

        Scan receiver = new Scan();
        try {
            IntentFilter filter = new IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                app.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
            } else {
                app.registerReceiver(receiver, filter);
            }
            receiver.registered = true;
            if (wifi.startScan()) {
                main.postDelayed(receiver, SCAN_TIMEOUT_MS);
            } else {
                receiver.run();
            }
        } catch (SecurityException exception) {
            receiver.run();
        }
    }

    static boolean looksLikeCamera(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.contains("baseus") || lower.contains("dashcam") || lower.contains("dash cam");
    }

    @SuppressLint("MissingPermission")
    void connect(String name, String passphrase) {
        if (wifi == null || connectivity == null || !wifi.isWifiEnabled()) {
            throw new IllegalStateException("Wi-Fi unavailable");
        }
        if (missingConnectionPermissions().length != 0) {
            throw new SecurityException("Wi-Fi permission required");
        }
        WifiNetworkSpecifier.Builder specifier = new WifiNetworkSpecifier.Builder().setSsid(name);
        if (!passphrase.isEmpty()) {
            if (Boolean.TRUE.equals(wpa3Only.get(name))) {
                specifier.setWpa3Passphrase(passphrase);
            } else {
                specifier.setWpa2Passphrase(passphrase);
            }
        }
        NetworkRequest target = new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .setNetworkSpecifier(specifier.build())
                .build();

        releaseRequest();
        ssid = name;
        request = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(Network network) {
                if (request != this) return;
                cameraNetwork = network;
                update("wifi_connected");
            }

            @Override
            public void onLost(Network network) {
                if (request != this || !network.equals(cameraNetwork)) return;
                cameraNetwork = null;
                update("wifi_lost");
            }

            @Override
            public void onUnavailable() {
                if (request != this) return;
                request = null;
                cameraNetwork = null;
                update("wifi_unavailable");
            }
        };
        try {
            connectivity.requestNetwork(target, request, main, CONNECT_TIMEOUT_MS);
            update("wifi_connecting");
        } catch (RuntimeException exception) {
            releaseRequest();
            update("wifi_unavailable");
            throw exception;
        }
    }

    void disconnect() {
        releaseRequest();
        ssid = null;
        update("wifi_idle");
    }

    private void releaseRequest() {
        if (request != null) {
            try {
                connectivity.unregisterNetworkCallback(request);
            } catch (IllegalArgumentException ignored) {
                // Android has already ended the request.
            }
            request = null;
        }
        cameraNetwork = null;
    }

    @SuppressWarnings("deprecation")
    Network network() {
        if (request != null) return cameraNetwork;
        if (connectivity == null) return null;
        Network active = connectivity.getActiveNetwork();
        if (isWifi(active)) return active;
        for (Network network : connectivity.getAllNetworks()) {
            if (isWifi(network)) return network;
        }
        return null;
    }

    private boolean isWifi(Network network) {
        if (network == null) return false;
        NetworkCapabilities capabilities = connectivity.getNetworkCapabilities(network);
        return capabilities != null && capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
    }

    String stateKey() { return state; }
    String ssid() { return ssid; }

    void setListener(Runnable listener) {
        if (!listeners.contains(listener)) listeners.add(listener);
    }

    void clearListener(Runnable listener) {
        listeners.remove(listener);
    }

    private void update(String next) {
        state = next;
        for (Runnable listener : new ArrayList<>(listeners)) listener.run();
    }
}
