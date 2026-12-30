package io.github.garnajee.dashcamconnector;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Application;
import android.content.Context;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.InetAddresses;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.RouteInfo;
import android.net.wifi.WifiManager;
import android.net.wifi.WifiNetworkSpecifier;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/** Owns the camera request and observes Wi-Fi selected in system settings. */
final class CameraWifi {
    private static final int CONNECT_TIMEOUT_MS = 60_000;
    private static final InetAddress VD1_DEFAULT = InetAddresses.parseNumericAddress(DashcamClient.Profile.VD1_PRO_4K.defaultHost);
    private static CameraWifi instance;

    private final Application app;
    private final WifiManager wifi;
    private final ConnectivityManager connectivity;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Runnable> listeners = new ArrayList<>();
    private final Set<Network> observedWifi = new HashSet<>();
    private final Map<Network, String> observedGateways = new HashMap<>();
    private final Map<Network, LinkProperties> observedLinks = new HashMap<>();
    private ConnectivityManager.NetworkCallback request;
    private Network cameraNetwork;
    private String cameraGateway;
    private LinkProperties cameraLink;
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
        if (connectivity != null) observeSystemWifi();
    }

    boolean supportsInAppConnection() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU;
    }

    String[] missingConnectionPermissions() {
        if (!supportsInAppConnection()) return new String[0];
        String permission = Manifest.permission.NEARBY_WIFI_DEVICES;
        if (app.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) {
            return new String[0];
        }
        return new String[]{permission};
    }

    @SuppressLint("MissingPermission")
    void connect(String name, String passphrase) {
        if (!supportsInAppConnection()) {
            throw new IllegalStateException("Use Android Wi-Fi settings on this version");
        }
        if (wifi == null || connectivity == null || !wifi.isWifiEnabled()) {
            throw new IllegalStateException("Wi-Fi unavailable");
        }
        if (missingConnectionPermissions().length != 0) {
            throw new SecurityException("Nearby Wi-Fi permission required");
        }
        if (name == null || name.isEmpty()) {
            throw new IllegalArgumentException("Wi-Fi network name required");
        }
        WifiNetworkSpecifier.Builder specifier = new WifiNetworkSpecifier.Builder().setSsid(name);
        if (!passphrase.isEmpty()) specifier.setWpa2Passphrase(passphrase);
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
                if (request != this || network.equals(cameraNetwork)) return;
                cameraNetwork = network;
                cameraGateway = null;
                cameraLink = null;
                if (!state.equals("wifi_connecting")) update("wifi_connecting");
            }

            @Override
            public void onLinkPropertiesChanged(Network network, LinkProperties properties) {
                if (request != this || !network.equals(cameraNetwork)) return;
                // This snapshot follows onAvailable and already includes the current routes.
                String gateway = ipv4Gateway(properties);
                boolean changed = !Objects.equals(cameraLink, properties);
                cameraLink = properties;
                cameraGateway = gateway;
                if (!state.equals("wifi_connected")) update("wifi_connected");
                else if (changed) notifyListeners();
            }

            @Override
            public void onLost(Network network) {
                if (request != this || !network.equals(cameraNetwork)) return;
                forgetCameraNetwork();
                update("wifi_lost");
            }

            @Override
            public void onUnavailable() {
                if (request != this) return;
                request = null;
                forgetCameraNetwork();
                update("wifi_unavailable");
            }
        };
        try {
            connectivity.requestNetwork(target, request, main, CONNECT_TIMEOUT_MS);
        } catch (RuntimeException exception) {
            releaseRequest();
            update("wifi_unavailable");
            throw exception;
        }
        update("wifi_connecting");
    }

    void disconnect() {
        releaseRequest();
        ssid = null;
        update("wifi_idle");
    }

    private void releaseRequest() {
        ConnectivityManager.NetworkCallback previous = request;
        request = null;
        forgetCameraNetwork();
        if (previous != null) {
            try {
                connectivity.unregisterNetworkCallback(previous);
            } catch (IllegalArgumentException ignored) {
                // Android has already ended the request.
            }
        }
    }

    private void forgetCameraNetwork() {
        observedWifi.remove(cameraNetwork);
        observedGateways.remove(cameraNetwork);
        observedLinks.remove(cameraNetwork);
        cameraNetwork = null;
        cameraGateway = null;
        cameraLink = null;
    }

    private void observeSystemWifi() {
        NetworkRequest wifiNetworks = new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build();
        connectivity.registerNetworkCallback(wifiNetworks, new ConnectivityManager.NetworkCallback() {
            @Override
            public void onCapabilitiesChanged(Network network, NetworkCapabilities capabilities) {
                boolean changed = isWifi(capabilities)
                        ? observedWifi.add(network) : observedWifi.remove(network);
                if (!observedWifi.contains(network)) {
                    observedGateways.remove(network);
                    observedLinks.remove(network);
                }
                if (changed) notifyListeners();
            }

            @Override
            public void onLinkPropertiesChanged(Network network, LinkProperties properties) {
                if (!observedWifi.contains(network)) return;
                String gateway = ipv4Gateway(properties);
                observedGateways.put(network, gateway);
                LinkProperties previous = observedLinks.put(network, properties);
                if (ssid == null && !Objects.equals(previous, properties)) notifyListeners();
            }

            @Override
            public void onLost(Network network) {
                observedGateways.remove(network);
                observedLinks.remove(network);
                if (observedWifi.remove(network)) notifyListeners();
            }
        }, main);
    }

    Network network() {
        // Keep an explicit camera selection exclusive until the user returns to system Wi-Fi.
        if (ssid != null) return state.equals("wifi_connected") ? cameraNetwork : null;
        if (connectivity == null) return null;
        Network active = connectivity.getActiveNetwork();
        if (active != null && isWifi(connectivity.getNetworkCapabilities(active))) return active;
        if (observedWifi.size() != 1) return null;
        Network wifiNetwork = observedWifi.iterator().next();
        return isWifi(connectivity.getNetworkCapabilities(wifiNetwork)) ? wifiNetwork : null;
    }

    record Vd1Route(Network network, String address, String source) {
        boolean matches(Network link, String authority) {
            return network.equals(link) && address.equals(authority);
        }
    }

    List<Vd1Route> vd1Routes(String manualAddress) {
        if (connectivity == null) return List.of();
        if (ssid != null) {
            Network selected = network();
            return selected == null ? List.of() : vd1Routes(selected, cameraLink, manualAddress);
        }
        Network active = connectivity.getActiveNetwork();
        List<Network> systems = new ArrayList<>(observedWifi);
        if (active != null && !systems.contains(active)) systems.add(active);
        Map<Network, Integer> priority = new HashMap<>();
        for (Network candidate : systems) {
            NetworkCapabilities capabilities = connectivity.getNetworkCapabilities(candidate);
            if (!isWifi(capabilities)) continue;
            int rank = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ? 2 : 0;
            if (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) rank += 2;
            if (!candidate.equals(active)) rank++;
            priority.put(candidate, rank);
        }
        return priority.keySet().stream()
                .sorted(Comparator.<Network>comparingInt(priority::get).thenComparingLong(Network::getNetworkHandle))
                .limit(2)
                .flatMap(candidate -> {
                    LinkProperties properties = observedLinks.get(candidate);
                    if (properties == null) properties = connectivity.getLinkProperties(candidate);
                    return vd1Routes(candidate, properties, manualAddress).stream();
                })
                .limit(6)
                .collect(Collectors.toList());
    }

    private static List<Vd1Route> vd1Routes(Network network, LinkProperties properties, String manualAddress) {
        if (!manualAddress.isEmpty()) return List.of(new Vd1Route(network, manualAddress, "manual"));
        if (properties == null) return List.of();
        Map<String, Vd1Route> routes = new LinkedHashMap<>();
        for (RouteInfo route : properties.getRoutes()) {
            if (route.isDefaultRoute()) addVd1Route(routes, network, route.getGateway(), "gateway");
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            addVd1Route(routes, network, properties.getDhcpServerAddress(), "dhcp");
        }
        for (RouteInfo route : properties.getRoutes()) {
            if (!route.hasGateway() && !route.isDefaultRoute() && route.getDestination().contains(VD1_DEFAULT)) {
                addVd1Route(routes, network, VD1_DEFAULT, "fixed");
                break;
            }
        }
        return new ArrayList<>(routes.values());
    }

    private static void addVd1Route(Map<String, Vd1Route> routes, Network network, InetAddress address, String source) {
        if (address instanceof Inet4Address && (address.isSiteLocalAddress() || address.isLinkLocalAddress())) {
            routes.putIfAbsent(address.getHostAddress(), new Vd1Route(network, address.getHostAddress(), source));
        }
    }

    private static boolean isWifi(NetworkCapabilities capabilities) {
        return capabilities != null
                && capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                && !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN);
    }

    String stateKey() { return state; }
    String ssid() { return ssid; }

    String gateway(Network network) {
        if (connectivity == null || network == null) return null;
        if (network.equals(cameraNetwork)) return cameraGateway;
        if (observedGateways.containsKey(network)) return observedGateways.get(network);
        return ipv4Gateway(connectivity.getLinkProperties(network));
    }

    private static String ipv4Gateway(LinkProperties properties) {
        if (properties == null) return null;
        for (RouteInfo route : properties.getRoutes()) {
            if (route.isDefaultRoute() && route.getGateway() instanceof Inet4Address address && !address.isAnyLocalAddress()) {
                return address.getHostAddress();
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Inet4Address address = properties.getDhcpServerAddress();
            if (address != null && !address.isAnyLocalAddress()) return address.getHostAddress();
        }
        return null;
    }

    void setListener(Runnable listener) {
        if (!listeners.contains(listener)) listeners.add(listener);
    }

    void clearListener(Runnable listener) {
        listeners.remove(listener);
    }

    private void update(String next) {
        state = next;
        notifyListeners();
    }

    private void notifyListeners() {
        main.post(() -> {
            for (Runnable listener : new ArrayList<>(listeners)) listener.run();
        });
    }
}
